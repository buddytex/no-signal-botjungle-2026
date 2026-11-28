package com.overthinker.bot.core

data class StopHandlingResult(
    val operatingState: RobotOperatingState,
    val transportResult: SafetyResult<Unit>
)

class RobotStopController(
    private val stateManager: RobotStateManager,
    private val commandManager: MovementCommandManager,
    private val transport: Esp32CommandTransport = UnverifiedEsp32Transport,
    private val eventLogger: SafetyEventLogger
) {
    @Synchronized
    fun stop(emergency: Boolean, scanId: String?, source: DataSource?): StopHandlingResult {
        commandManager.invalidateOutstanding(
            if (emergency) "Invalidated by emergency stop." else "Invalidated by immediate stop."
        )
        if (emergency) {
            stateManager.latchEmergencyStop()
        } else if (stateManager.state.value == RobotOperatingState.ARMED) {
            stateManager.disarm()
        }
        val result = transport.sendStop()
        val detail = when (result) {
            is SafetyResult.Approved -> "STOP transport accepted."
            is SafetyResult.Rejected -> result.reason
        }
        eventLogger.record(
            if (emergency) SafetyEventType.EMERGENCY_STOP else SafetyEventType.STOP_REQUESTED,
            detail,
            scanId = scanId,
            source = source,
            validationReason = if (result is SafetyResult.Rejected) result.reason else null
        )
        return StopHandlingResult(stateManager.state.value, result)
    }
}
