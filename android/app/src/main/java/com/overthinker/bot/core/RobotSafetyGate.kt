package com.overthinker.bot.core

import com.overthinker.bot.ai.OverthinkerResponse

data class ClearanceConfiguration(
    val forwardMeters: Double?,
    val backwardMeters: Double?,
    val leftMeters: Double?,
    val rightMeters: Double?,
    val stoppingMarginMeters: Double?
) {
    fun stoppingDistanceFor(action: String): Double? = when (action) {
        "FORWARD" -> forwardMeters
        "BACKWARD" -> backwardMeters
        "LEFT" -> leftMeters
        "RIGHT" -> rightMeters
        else -> null
    }

    fun requiredFor(action: String, geometry: RobotGeometry): Double? {
        if (stoppingMarginMeters?.let { it.isFinite() && it >= 0.0 } != true) return null
        val direction = when (action) {
            "FORWARD" -> RobotDirection.FRONT
            "BACKWARD" -> RobotDirection.REAR
            "LEFT" -> RobotDirection.LEFT
            "RIGHT" -> RobotDirection.RIGHT
            else -> null
        }
        val stoppingDistance = stoppingDistanceFor(action)
        val robotExtent = direction?.let(geometry::supportDistanceAlong)
        return if (stoppingDistance?.let { it.isFinite() && it >= 0.0 } == true && robotExtent != null) {
            (stoppingDistance + stoppingMarginMeters!! + robotExtent)
                .takeIf { it.isFinite() && it >= 0.0 }
        } else null
    }
}

data class SafetyConfiguration(
    val maximumScanAgeMillis: Long?,
    val clearances: ClearanceConfiguration,
    val geometry: RobotGeometry?,
    val turnClearanceMeters: Double?
)

data class HardwareReadiness(
    val esp32Connected: Boolean,
    val esp32Ready: Boolean,
    val emergencyStopReleased: Boolean,
    val physicalProtocolVerified: Boolean
)

class RobotSafetyGate(
    private val stateManager: RobotStateManager,
    private val configuration: SafetyConfiguration,
    private val hardwareReadiness: () -> HardwareReadiness,
    private val monotonicClock: () -> Long = { System.nanoTime() / NANOS_PER_MILLISECOND },
    private val physicalMovementEnabled: Boolean = false
) {
    fun validateResponse(
        response: OverthinkerResponse,
        expectedScanIdAtRequest: String,
        latestContext: RobotContext,
        currentAllowedActions: Set<String>
    ): SafetyVerdict {
        if (response.scanId != expectedScanIdAtRequest) {
            return SafetyVerdict(false, "Response scan ID does not match the request.")
        }
        if (response.outcome != "PROCEED" ||
            response.decision in setOf("DO_NOTHING", "STOP")
        ) {
            return SafetyVerdict(false, "Response is not an actionable movement proposal.")
        }
        if (response.decision !in currentAllowedActions) {
            return SafetyVerdict(false, "Current local supervisor permissions do not include this action.")
        }
        return authorizeAction(response.decision, expectedScanIdAtRequest, latestContext)
    }

    fun authorizeAction(
        action: String,
        expectedScanIdAtRequest: String,
        latestContext: RobotContext
    ): SafetyVerdict {
        if (expectedScanIdAtRequest.isBlank()) {
            return SafetyVerdict(false, "Request scan ID is missing.")
        }
        if (action !in SafetySupervisor.DIRECTIONAL_ACTIONS) {
            return SafetyVerdict(false, "Action is not a directional movement.")
        }
        if (!physicalMovementEnabled) {
            return SafetyVerdict(false, "Physical movement is disabled pending hardware verification.")
        }
        if (stateManager.state.value != RobotOperatingState.ARMED) {
            return SafetyVerdict(false, "Robot state is not ARMED.")
        }
        val hardware = hardwareReadiness()
        if (!hardware.esp32Connected || !hardware.esp32Ready) {
            return SafetyVerdict(false, "ESP32 is not connected and ready.")
        }
        if (!hardware.emergencyStopReleased || stateManager.state.value == RobotOperatingState.ESTOP_LATCHED) {
            return SafetyVerdict(false, "Emergency stop is active.")
        }
        if (!hardware.physicalProtocolVerified) {
            return SafetyVerdict(false, "ESP32 sequence, TTL, acknowledgement, and watchdog protocol is unverified.")
        }
        val scan = latestContext.scan
            ?: return SafetyVerdict(false, "Current sensor data is missing.")
        if (latestContext.source != DataSource.REAL || scan.source != DataSource.REAL) {
            return SafetyVerdict(false, "Simulation data cannot authorize physical movement.")
        }
        if (!scan.valid) return SafetyVerdict(false, "Current sensor scan is invalid.")
        if (scan.scanId != expectedScanIdAtRequest) {
            return SafetyVerdict(false, "The request scan changed before the response arrived.")
        }
        val maxAge = configuration.maximumScanAgeMillis
            ?: return SafetyVerdict(false, "Scan freshness threshold is not configured.")
        if (maxAge < 0L) return SafetyVerdict(false, "Scan freshness threshold is invalid.")
        val now = monotonicClock()
        if (scan.ageMillis < 0L || scan.capturedAtElapsedRealtimeMs > now ||
            scan.effectiveAgeMillis(now) > maxAge
        ) {
            return SafetyVerdict(false, "Current sensor scan is stale.")
        }
        val geometry = configuration.geometry
            ?.takeIf { it.isConfigured }
            ?: return SafetyVerdict(false, "Robot geometry or LiDAR calibration is not configured.")
        val direction = when (action) {
            "FORWARD" -> RobotDirection.FRONT
            "BACKWARD" -> RobotDirection.REAR
            "LEFT" -> RobotDirection.LEFT
            "RIGHT" -> RobotDirection.RIGHT
            else -> return SafetyVerdict(false, "Action has no directional sector.")
        }
        val requiredDirections = if (action == "LEFT" || action == "RIGHT") {
            RobotDirection.entries
        } else {
            listOf(direction)
        }
        var measuredClearance = Double.POSITIVE_INFINITY
        for (requiredDirection in requiredDirections) {
            val sector = scan.sectors[requiredDirection]
                ?: return SafetyVerdict(false, "$requiredDirection sector is missing.")
            if (sector.source != DataSource.REAL) {
                return SafetyVerdict(false, "$requiredDirection sector is not sourced from real sensor data.")
            }
            if (sector.status != DirectionalSectorStatus.CLEAR) {
                return SafetyVerdict(false, "$requiredDirection sector is ${sector.status}.")
            }
            if (sector.pointCount <= 0 || sector.expectedPointCount <= 0) {
                return SafetyVerdict(false, "$requiredDirection sector has insufficient sensor coverage.")
            }
            if (sector.timestampElapsedRealtimeMs > now ||
                now - sector.timestampElapsedRealtimeMs > maxAge
            ) {
                return SafetyVerdict(false, "$requiredDirection sector is stale.")
            }
            val sectorClearance = sector.minimumDistanceMeters
                ?.takeIf { it.isFinite() && it >= 0.0 }
                ?: return SafetyVerdict(false, "$requiredDirection clearance is unknown.")
            measuredClearance = minOf(measuredClearance, sectorClearance)
        }
        val requiredClearance = when (action) {
            "LEFT", "RIGHT" -> {
                val turnClearance = configuration.turnClearanceMeters
                    ?.takeIf { it.isFinite() && it >= 0.0 }
                    ?: return SafetyVerdict(false, "Turning swept-footprint clearance is not configured.")
                val directionalStoppingDistance = configuration.clearances.stoppingDistanceFor(action)
                    ?.takeIf { it.isFinite() && it >= 0.0 }
                    ?: return SafetyVerdict(false, "Turning stopping clearance is not configured.")
                val stoppingMargin = configuration.clearances.stoppingMarginMeters
                    ?.takeIf { it.isFinite() && it >= 0.0 }
                    ?: return SafetyVerdict(false, "Stopping margin is not configured.")
                val halfDiagonal = kotlin.math.hypot(
                    geometry.widthMeters!! / 2.0,
                    geometry.lengthMeters!! / 2.0
                )
                val sensorOffset = kotlin.math.hypot(
                    geometry.lidarForwardOffsetMeters!!,
                    geometry.lidarLateralOffsetMeters!!
                )
                halfDiagonal + sensorOffset + turnClearance +
                    directionalStoppingDistance + stoppingMargin
            }
            else -> configuration.clearances.requiredFor(action, geometry)
                ?: return SafetyVerdict(false, "Directional clearance threshold is not configured.")
        }
        return if (measuredClearance >= requiredClearance) {
            SafetyVerdict(true, "Fresh real scan and configured clearance permit the proposal.")
        } else {
            SafetyVerdict(false, "Obstacle violates configured clearance.")
        }
    }

    companion object {
        private const val NANOS_PER_MILLISECOND = 1_000_000L
    }
}
