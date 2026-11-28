package com.overthinker.bot.hardware.lidar

import com.overthinker.bot.core.DataSource
import com.overthinker.bot.core.DirectionalSectorStatus
import com.overthinker.bot.core.RobotDirection
import com.overthinker.bot.core.RobotScan
import com.overthinker.bot.core.RobotSector

enum class LidarDirection { FRONT, REAR, LEFT, RIGHT }
enum class SectorStatus { CLEAR, BLOCKED, UNKNOWN }

data class SectorWindow(
    val centerDegrees: Float?,
    val halfWidthDegrees: Float?
)

data class LidarSectorConfiguration(
    val windows: Map<LidarDirection, SectorWindow>,
    val minimumPointCount: Int?,
    val maximumScanAgeMillis: Long?,
    val clearanceMeters: Map<LidarDirection, Double?>,
    val expectedPointsPer360Scan: Int? = null
)

data class LidarSector(
    val direction: LidarDirection,
    val minimumDistanceMeters: Double?,
    val pointCount: Int,
    val expectedPointCount: Int,
    val timestampElapsedRealtimeMillis: Long,
    val source: DataSource?,
    val status: SectorStatus
)

data class ClassifiedLidarScan(
    val sectors: Map<LidarDirection, LidarSector>,
    val points360: List<LidarPoint>,
    val source: DataSource?,
    val timestampElapsedRealtimeMillis: Long,
    val complete: Boolean
)

class LidarSectorClassifier(
    private val configuration: LidarSectorConfiguration,
    private val monotonicClock: () -> Long = { System.nanoTime() / NANOS_PER_MILLISECOND }
) {
    fun classify(scan: LidarScan): ClassifiedLidarScan {
        val now = monotonicClock()
        val ageMillis = now - scan.timestampElapsedRealtimeMillis
        val ageAllowed = scan.timestampElapsedRealtimeMillis <= now &&
            configuration.maximumScanAgeMillis?.let { it >= 0L && ageMillis <= it } == true
        val validSource = scan.source == DataSource.REAL
        val sectors = LidarDirection.entries.associateWith { direction ->
            classifySector(scan, direction, ageAllowed, validSource)
        }
        return ClassifiedLidarScan(
            sectors = sectors,
            points360 = scan.points.toList(),
            source = scan.source,
            timestampElapsedRealtimeMillis = scan.timestampElapsedRealtimeMillis,
            complete = scan.complete
        )
    }

    fun toRobotScan(scanId: String, classified: ClassifiedLidarScan): RobotScan {
        fun sector(direction: LidarDirection) = classified.sectors.getValue(direction)
        val sectors = LidarDirection.entries.associate { direction ->
            val sourceSector = sector(direction)
            val robotDirection = when (direction) {
                LidarDirection.FRONT -> RobotDirection.FRONT
                LidarDirection.REAR -> RobotDirection.REAR
                LidarDirection.LEFT -> RobotDirection.LEFT
                LidarDirection.RIGHT -> RobotDirection.RIGHT
            }
            robotDirection to RobotSector(
                minimumDistanceMeters = sourceSector.minimumDistanceMeters,
                pointCount = sourceSector.pointCount,
                expectedPointCount = sourceSector.expectedPointCount,
                timestampElapsedRealtimeMs = sourceSector.timestampElapsedRealtimeMillis,
                source = sourceSector.source ?: classified.source ?: DataSource.SIMULATION,
                status = when (sourceSector.status) {
                    SectorStatus.CLEAR -> DirectionalSectorStatus.CLEAR
                    SectorStatus.BLOCKED -> DirectionalSectorStatus.BLOCKED
                    SectorStatus.UNKNOWN -> DirectionalSectorStatus.UNKNOWN
                }
            )
        }
        val front = sectors.getValue(RobotDirection.FRONT).minimumDistanceMeters
        val rear = sectors.getValue(RobotDirection.REAR).minimumDistanceMeters
        val left = sectors.getValue(RobotDirection.LEFT).minimumDistanceMeters
        val right = sectors.getValue(RobotDirection.RIGHT).minimumDistanceMeters
        return RobotScan(
            scanId = scanId,
            valid = classified.complete,
            ageMillis = 0L,
            frontMeters = front,
            rearMeters = rear,
            leftMeters = left,
            rightMeters = right,
            source = classified.source ?: DataSource.SIMULATION,
            capturedAtElapsedRealtimeMs = classified.timestampElapsedRealtimeMillis,
            sectors = sectors
        )
    }

    private fun classifySector(
        scan: LidarScan,
        direction: LidarDirection,
        ageAllowed: Boolean,
        validSource: Boolean
    ): LidarSector {
        val window = configuration.windows[direction]
        val center = window?.centerDegrees
        val halfWidth = window?.halfWidthDegrees
        val clearance = configuration.clearanceMeters[direction]
        val minimumPointsRequired = configuration.minimumPointCount
        val expectedPointsPerScan = configuration.expectedPointsPer360Scan
        val expectedCount = if (halfWidth != null && halfWidth.isFinite() &&
            halfWidth > 0f && halfWidth <= 180f &&
            expectedPointsPerScan != null && expectedPointsPerScan > 0
        ) {
            kotlin.math.ceil(expectedPointsPerScan * (halfWidth * 2.0 / 360.0))
                .toInt().coerceAtLeast(1)
        } else 0
        val points = if (center != null && halfWidth != null) {
            scan.points.filter { point ->
                point.distance.isFinite() && point.distance > 0f &&
                    angularDistance(point.angle, center) <= halfWidth
            }
        } else emptyList()
        val minimumMeters = points.minOfOrNull { it.distance.toDouble() / MILLIMETERS_PER_METER }
        val status = when {
            !scan.complete || !validSource || !ageAllowed || center == null ||
                !center.isFinite() || halfWidth == null || clearance == null ||
                !clearance.isFinite() || clearance < 0.0 ||
                minimumPointsRequired == null || minimumPointsRequired <= 0 ||
                expectedCount == 0 || points.size < minimumPointsRequired ||
                points.size < expectedCount -> SectorStatus.UNKNOWN
            minimumMeters != null && minimumMeters <= clearance -> SectorStatus.BLOCKED
            else -> SectorStatus.CLEAR
        }
        return LidarSector(
            direction = direction,
            minimumDistanceMeters = minimumMeters,
            pointCount = points.size,
            expectedPointCount = expectedCount,
            timestampElapsedRealtimeMillis = scan.timestampElapsedRealtimeMillis,
            source = scan.source.takeIf { validSource },
            status = status
        )
    }

    private fun angularDistance(first: Float, second: Float): Float {
        val difference = ((first - second) % 360f + 360f) % 360f
        return minOf(difference, 360f - difference)
    }

    companion object {
        private const val MILLIMETERS_PER_METER = 1000.0
        private const val NANOS_PER_MILLISECOND = 1_000_000L
    }
}
