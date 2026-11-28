package com.overthinker.bot.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class RobotOperatingState { DISARMED, ARMED, ESTOP_LATCHED, FAULT, SLEEPING }

data class ArmingPrerequisites(
    val operatorConfirmed: Boolean,
    val dataSource: DataSource?,
    val realScanValidAndFresh: Boolean,
    val esp32ConnectedAndReady: Boolean,
    val emergencyStopReleased: Boolean,
    val geometryAndCalibrationConfigured: Boolean,
    val firmwareSafetyProtocolVerified: Boolean
)

data class FaultRecoveryEvidence(
    val operatorAuthorized: Boolean,
    val faultConditionCleared: Boolean,
    val hardwareSelfTestPassed: Boolean,
    val emergencyStopReleased: Boolean
)

sealed interface StateTransitionResult {
    data class Accepted(val from: RobotOperatingState, val to: RobotOperatingState) :
        StateTransitionResult
    data class Rejected(val reason: String) : StateTransitionResult
}

class RobotStateManager(
    private val eventLogger: SafetyEventLogger? = null
) {
    private val _state = MutableStateFlow(RobotOperatingState.DISARMED)
    val state: StateFlow<RobotOperatingState> = _state.asStateFlow()

    @Synchronized
    fun arm(prerequisites: ArmingPrerequisites): StateTransitionResult {
        if (_state.value != RobotOperatingState.DISARMED) {
            return StateTransitionResult.Rejected("Only DISARMED can be armed.")
        }
        val failure = when {
            !prerequisites.operatorConfirmed -> "Explicit operator confirmation is required."
            prerequisites.dataSource != DataSource.REAL -> "Simulation data cannot arm the robot."
            !prerequisites.realScanValidAndFresh -> "A valid, fresh real scan is required."
            !prerequisites.esp32ConnectedAndReady -> "ESP32 is not connected and ready."
            !prerequisites.emergencyStopReleased -> "Emergency stop is not released."
            !prerequisites.geometryAndCalibrationConfigured ->
                "Robot geometry and sensor calibration are not configured."
            !prerequisites.firmwareSafetyProtocolVerified ->
                "ESP32 safety protocol has not been verified."
            else -> null
        }
        if (failure != null) return StateTransitionResult.Rejected(failure)
        return transition(RobotOperatingState.ARMED)
    }

    @Synchronized
    fun disarm(): StateTransitionResult {
        if (_state.value != RobotOperatingState.ARMED) {
            return StateTransitionResult.Rejected(
                "Only ARMED can be disarmed directly; use the authorised state-specific recovery procedure."
            )
        }
        return transition(RobotOperatingState.DISARMED)
    }

    @Synchronized
    fun latchEmergencyStop(): StateTransitionResult {
        if (_state.value == RobotOperatingState.ESTOP_LATCHED) {
            return StateTransitionResult.Rejected("Emergency stop is already latched.")
        }
        return transition(RobotOperatingState.ESTOP_LATCHED)
    }

    @Synchronized
    fun resetEmergencyStop(operatorAuthorized: Boolean): StateTransitionResult {
        if (!operatorAuthorized) {
            return StateTransitionResult.Rejected("Authorised operator reset is required.")
        }
        if (_state.value != RobotOperatingState.ESTOP_LATCHED) {
            return StateTransitionResult.Rejected("Emergency stop is not latched.")
        }
        return transition(RobotOperatingState.DISARMED)
    }

    @Synchronized
    fun enterFault(): StateTransitionResult {
        if (_state.value == RobotOperatingState.FAULT) {
            return StateTransitionResult.Rejected("Robot is already in FAULT.")
        }
        return transition(RobotOperatingState.FAULT)
    }

    @Synchronized
    fun recoverFault(evidence: FaultRecoveryEvidence): StateTransitionResult {
        if (_state.value != RobotOperatingState.FAULT) {
            return StateTransitionResult.Rejected("Robot is not in FAULT.")
        }
        if (!evidence.operatorAuthorized || !evidence.faultConditionCleared ||
            !evidence.hardwareSelfTestPassed || !evidence.emergencyStopReleased
        ) {
            return StateTransitionResult.Rejected(
                "Authorised recovery, cleared fault, passed self-test and released E-stop are required."
            )
        }
        val result = transition(RobotOperatingState.DISARMED)
        if (result is StateTransitionResult.Accepted) {
            eventLogger?.record(SafetyEventType.FAULT_RECOVERY, "Recovery checks passed; returned DISARMED.")
        }
        return result
    }

    @Synchronized
    fun sleep(): StateTransitionResult = transition(RobotOperatingState.SLEEPING)

    @Synchronized
    fun wake(): StateTransitionResult {
        if (_state.value != RobotOperatingState.SLEEPING) {
            return StateTransitionResult.Rejected("Robot is not sleeping.")
        }
        return transition(RobotOperatingState.DISARMED)
    }

    @Synchronized
    private fun transition(target: RobotOperatingState): StateTransitionResult {
        val current = _state.value
        if (target !in TRANSITIONS.getValue(current)) {
            return StateTransitionResult.Rejected("Invalid state transition: $current to $target.")
        }
        _state.value = target
        eventLogger?.record(
            SafetyEventType.STATE_TRANSITION,
            "$current -> $target"
        )
        return StateTransitionResult.Accepted(current, target)
    }

    companion object {
        val TRANSITIONS: Map<RobotOperatingState, Set<RobotOperatingState>> = mapOf(
            RobotOperatingState.DISARMED to setOf(
                RobotOperatingState.ARMED,
                RobotOperatingState.FAULT,
                RobotOperatingState.ESTOP_LATCHED
            ),
            RobotOperatingState.ARMED to setOf(
                RobotOperatingState.DISARMED,
                RobotOperatingState.ESTOP_LATCHED,
                RobotOperatingState.FAULT,
                RobotOperatingState.SLEEPING
            ),
            RobotOperatingState.ESTOP_LATCHED to setOf(RobotOperatingState.DISARMED),
            RobotOperatingState.FAULT to setOf(
                RobotOperatingState.DISARMED,
                RobotOperatingState.ESTOP_LATCHED
            ),
            RobotOperatingState.SLEEPING to setOf(
                RobotOperatingState.DISARMED,
                RobotOperatingState.ESTOP_LATCHED
            )
        )
    }
}
