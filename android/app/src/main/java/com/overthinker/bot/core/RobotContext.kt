package com.overthinker.bot.core

enum class DataSource { REAL, SIMULATION }
enum class RobotDirection { FRONT, REAR, LEFT, RIGHT }
enum class DirectionalSectorStatus { CLEAR, BLOCKED, UNKNOWN }

data class RobotSector(
    val minimumDistanceMeters: Double?,
    val pointCount: Int,
    val expectedPointCount: Int,
    val timestampElapsedRealtimeMs: Long,
    val source: DataSource,
    val status: DirectionalSectorStatus
)

data class RobotScan(
    val scanId: String,
    val valid: Boolean,
    val ageMillis: Long,
    val frontMeters: Double?,
    val rearMeters: Double?,
    val leftMeters: Double?,
    val rightMeters: Double?,
    val source: DataSource = DataSource.SIMULATION,
    val capturedAtElapsedRealtimeMs: Long = System.nanoTime() / NANOS_PER_MILLISECOND,
    val sectors: Map<RobotDirection, RobotSector> = emptyMap()
) {
    val stale: Boolean
        get() = effectiveAgeMillis > MAX_SCAN_AGE_MILLIS

    val effectiveAgeMillis: Long
        get() = effectiveAgeMillis(System.nanoTime() / NANOS_PER_MILLISECOND)

    fun effectiveAgeMillis(nowElapsedRealtimeMs: Long): Long =
        ageMillis + (nowElapsedRealtimeMs - capturedAtElapsedRealtimeMs)
            .coerceAtLeast(0L)

    companion object {
        const val MAX_SCAN_AGE_MILLIS = 2_000L
        private const val NANOS_PER_MILLISECOND = 1_000_000L
    }
}

typealias SimulatedScan = RobotScan

data class RobotContext(
    val scenarioLabel: String,
    val moving: Boolean,
    val lastAction: String,
    val scan: RobotScan?,
    val source: DataSource = DataSource.SIMULATION
) {
    init {
        require(scan == null || scan.source == source) {
            "Robot context and scan data sources must match."
        }
    }
}

data class SupervisorDecision(
    val allowedActions: Set<String>,
    val blockedActions: Set<String>,
    val requestedAction: String?
)

data class RobotGeometry(
    val widthMeters: Double?,
    val lengthMeters: Double?,
    val lidarForwardOffsetMeters: Double?,
    val lidarLateralOffsetMeters: Double?,
    val lidarYawOffsetDegrees: Double?
) {
    val isConfigured: Boolean
        get() = listOf(
            widthMeters,
            lengthMeters,
            lidarForwardOffsetMeters,
            lidarLateralOffsetMeters,
            lidarYawOffsetDegrees
        ).all { it != null && it.isFinite() } &&
            widthMeters!! > 0.0 && lengthMeters!! > 0.0

    fun supportDistanceAlong(direction: RobotDirection): Double? {
        if (!isConfigured) return null
        val yawRadians = Math.toRadians(lidarYawOffsetDegrees!!)
        val forwardSupport = lengthMeters!! / 2.0 * kotlin.math.abs(kotlin.math.cos(yawRadians)) +
            widthMeters!! / 2.0 * kotlin.math.abs(kotlin.math.sin(yawRadians))
        val lateralSupport = widthMeters!! / 2.0 * kotlin.math.abs(kotlin.math.cos(yawRadians)) +
            lengthMeters!! / 2.0 * kotlin.math.abs(kotlin.math.sin(yawRadians))
        val forwardSensorOffset = lidarForwardOffsetMeters!! * kotlin.math.cos(yawRadians) +
            lidarLateralOffsetMeters!! * kotlin.math.sin(yawRadians)
        val lateralSensorOffset = -lidarForwardOffsetMeters!! * kotlin.math.sin(yawRadians) +
            lidarLateralOffsetMeters!! * kotlin.math.cos(yawRadians)
        return when (direction) {
            RobotDirection.FRONT -> (forwardSupport - forwardSensorOffset).coerceAtLeast(0.0)
            RobotDirection.REAR -> (forwardSupport + forwardSensorOffset).coerceAtLeast(0.0)
            RobotDirection.LEFT -> (lateralSupport - lateralSensorOffset).coerceAtLeast(0.0)
            RobotDirection.RIGHT -> (lateralSupport + lateralSensorOffset).coerceAtLeast(0.0)
        }
    }
}
