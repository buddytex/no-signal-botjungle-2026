package com.overthinker.bot.core

enum class SimulationScenario(val label: String) {
    CLEAR_PATH("CLEAR PATH"),
    OBSTACLE_AHEAD("OBSTACLE AHEAD"),
    OBSTACLE_BEHIND("OBSTACLE BEHIND"),
    STALE_SCAN("STALE SCAN"),
    INVALID_SCAN("INVALID SCAN"),
    NO_SENSOR_DATA("NO SENSOR DATA"),
    CONVERSATION_ONLY("CONVERSATION ONLY")
}

class SimulationManager {
    fun createContext(scenario: SimulationScenario, scanId: String): RobotContext {
        val scan = when (scenario) {
            SimulationScenario.CLEAR_PATH -> SimulatedScan(
                scanId = scanId,
                valid = true,
                ageMillis = 100,
                frontMeters = 2.0,
                rearMeters = 1.5,
                leftMeters = 1.2,
                rightMeters = 1.8
            )
            SimulationScenario.OBSTACLE_AHEAD -> SimulatedScan(
                scanId, true, 100, 0.25, 1.5, 1.2, 1.8
            )
            SimulationScenario.OBSTACLE_BEHIND -> SimulatedScan(
                scanId, true, 100, 2.0, 0.25, 1.2, 1.8
            )
            SimulationScenario.STALE_SCAN -> SimulatedScan(
                scanId, true, 10_000, 2.0, 1.5, 1.2, 1.8
            )
            SimulationScenario.INVALID_SCAN -> SimulatedScan(
                scanId, false, 100, null, null, null, null
            )
            SimulationScenario.NO_SENSOR_DATA,
            SimulationScenario.CONVERSATION_ONLY -> null
        }

        return RobotContext(
            scenarioLabel = scenario.label,
            moving = false,
            lastAction = "STOP",
            scan = scan
        )
    }
}
