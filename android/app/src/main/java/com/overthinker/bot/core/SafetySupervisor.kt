package com.overthinker.bot.core

class SafetySupervisor(
    private val simulationObstacleThresholdMeters: Double = 0.5
) {
    fun validateCurrentProposal(
        gate: RobotSafetyGate,
        response: com.overthinker.bot.ai.OverthinkerResponse,
        expectedScanIdAtRequest: String,
        latestContext: RobotContext,
        currentAllowedActions: Set<String>
    ): SafetyVerdict = gate.validateResponse(
        response,
        expectedScanIdAtRequest,
        latestContext,
        currentAllowedActions
    )

    fun evaluate(
        userMessage: String,
        context: RobotContext,
        conversationOnly: Boolean
    ): SupervisorDecision {
        val requestedAction = requestedAction(userMessage)
        val scan = context.scan
        val usableScan = scan != null && scan.valid && !scan.stale
        val blocked = linkedSetOf<String>()

        if (!usableScan) {
            blocked += DIRECTIONAL_ACTIONS
        } else if (context.source == DataSource.REAL) {
            val directionByAction = mapOf(
                "FORWARD" to RobotDirection.FRONT,
                "BACKWARD" to RobotDirection.REAR,
                "LEFT" to RobotDirection.LEFT,
                "RIGHT" to RobotDirection.RIGHT
            )
            directionByAction.forEach { (action, direction) ->
                if (scan.sectors[direction]?.let {
                        it.source == DataSource.REAL &&
                            it.status == DirectionalSectorStatus.CLEAR &&
                            it.pointCount > 0 &&
                            it.expectedPointCount > 0
                    } != true
                ) {
                    blocked += action
                }
            }
        } else {
            val distances = mapOf(
                "FORWARD" to scan.frontMeters,
                "BACKWARD" to scan.rearMeters,
                "LEFT" to scan.leftMeters,
                "RIGHT" to scan.rightMeters
            )
            distances.forEach { (action, distance) ->
                if (distance == null || distance < simulationObstacleThresholdMeters) {
                    blocked += action
                }
            }
        }

        val allowed = if (conversationOnly || requestedAction == null || requestedAction == "STOP") {
            setOf("STOP")
        } else {
            DIRECTIONAL_ACTIONS - blocked + "STOP"
        }

        return SupervisorDecision(
            allowedActions = allowed,
            blockedActions = blocked,
            requestedAction = requestedAction
        )
    }

    fun safeActionIfSensorSafetyFails(moving: Boolean, scan: SimulatedScan?): String? {
        val scanIsSafe = scan != null && scan.source == DataSource.REAL && scan.valid && !scan.stale
        return if (!scanIsSafe && moving) "STOP" else null
    }

    fun formatPromptContext(
        userMessage: String,
        mode: PersonalityMode,
        repeatCount: Int,
        previousCommand: String?,
        robotContext: RobotContext,
        supervisor: SupervisorDecision
    ): String = buildString {
        appendLine(
            if (robotContext.source == DataSource.SIMULATION) {
                "SIMULATION CONTEXT — MOCK DATA ONLY; NO HARDWARE IS CONNECTED."
            } else {
                "REAL ROBOT CONTEXT — sensor values are from source REAL; do not infer missing data."
            }
        )
        appendLine("user_message: $userMessage")
        appendLine("mode: ${mode.label}")
        appendLine("repeat_count: $repeatCount")
        appendLine("previous_command: ${previousCommand ?: "none"}")
        appendLine("robot_state: moving=${robotContext.moving}, last_action=${robotContext.lastAction}")
        appendLine("simulation_scenario: ${robotContext.scenarioLabel}")
        appendLine("data_source: ${robotContext.source}")
        appendLine("scan:")
        val scan = robotContext.scan
        if (scan == null) {
            appendLine("  available: false")
            appendLine("  scan_id: \"\"")
            appendLine("  valid: UNKNOWN")
            appendLine("  age_ms: UNKNOWN")
            appendLine("  distances: UNKNOWN")
        } else {
            appendLine("  available: true")
            appendLine("  scan_id: ${scan.scanId}")
            appendLine("  valid: ${scan.valid}")
            appendLine("  stale: ${scan.stale}")
            appendLine("  age_ms: ${scan.ageMillis}")
            appendLine("  front_distance_m: ${scan.frontMeters ?: "UNKNOWN"}")
            appendLine("  rear_distance_m: ${scan.rearMeters ?: "UNKNOWN"}")
            appendLine("  left_distance_m: ${scan.leftMeters ?: "UNKNOWN"}")
            appendLine("  right_distance_m: ${scan.rightMeters ?: "UNKNOWN"}")
            appendLine("  directional_sectors:")
            RobotDirection.entries.forEach { direction ->
                val sector = scan.sectors[direction]
                appendLine(
                    "    ${direction.name}: status=${sector?.status ?: "UNKNOWN"}, " +
                        "points=${sector?.pointCount ?: 0}/${sector?.expectedPointCount ?: "UNKNOWN"}"
                )
            }
        }
        appendLine("supervisor:")
        appendLine("  allowed_actions: ${supervisor.allowedActions.sorted().joinToString().ifEmpty { "none" }}")
        appendLine("  blocked_actions: ${supervisor.blockedActions.sorted().joinToString().ifEmpty { "none" }}")
        if (robotContext.source == DataSource.SIMULATION) {
            append("All listed sensor values and permissions are simulated fixtures, never live telemetry.")
        } else {
            append("Treat UNKNOWN sectors as blocked. Android-side permissions are not actuator authority.")
        }
    }

    private fun requestedAction(message: String): String? {
        val normalized = message.lowercase()
        return when {
            Regex("\\b(stop|halt|stay)\\b").containsMatchIn(normalized) -> "STOP"
            Regex("\\b(backward|backwards|reverse|move back)\\b").containsMatchIn(normalized) -> "BACKWARD"
            Regex("\\b(left|turn left)\\b").containsMatchIn(normalized) -> "LEFT"
            Regex("\\b(right|turn right)\\b").containsMatchIn(normalized) -> "RIGHT"
            Regex("\\b(forward|forwards|ahead|move|go)\\b").containsMatchIn(normalized) -> "FORWARD"
            else -> null
        }
    }

    companion object {
        val DIRECTIONAL_ACTIONS = setOf("FORWARD", "BACKWARD", "LEFT", "RIGHT")
    }
}
