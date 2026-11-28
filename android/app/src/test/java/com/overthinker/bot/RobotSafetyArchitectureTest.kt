package com.overthinker.bot

import com.overthinker.bot.ai.InvalidOverthinkerResponse
import com.overthinker.bot.ai.OverthinkerResponse
import com.overthinker.bot.ai.OverthinkerResponseValidator
import com.overthinker.bot.core.ArmingPrerequisites
import com.overthinker.bot.core.ClearanceConfiguration
import com.overthinker.bot.core.CommandValidation
import com.overthinker.bot.core.DataSource
import com.overthinker.bot.core.DirectionalSectorStatus
import com.overthinker.bot.core.Esp32CommandTransport
import com.overthinker.bot.core.HardwareReadiness
import com.overthinker.bot.core.FaultRecoveryEvidence
import com.overthinker.bot.core.MoodManager
import com.overthinker.bot.core.MovementCommandManager
import com.overthinker.bot.core.RobotContext
import com.overthinker.bot.core.RobotDirection
import com.overthinker.bot.core.RobotGeometry
import com.overthinker.bot.core.RobotOperatingState
import com.overthinker.bot.core.RobotSafetyGate
import com.overthinker.bot.core.RobotScan
import com.overthinker.bot.core.RobotSector
import com.overthinker.bot.core.RobotStateManager
import com.overthinker.bot.core.RobotStopController
import com.overthinker.bot.core.SafetyConfiguration
import com.overthinker.bot.core.SafetyEventLogger
import com.overthinker.bot.core.SafetyResult
import com.overthinker.bot.core.SafetyVerdict
import com.overthinker.bot.core.SimulationManager
import com.overthinker.bot.core.SimulationScenario
import com.overthinker.bot.core.StateTransitionResult
import com.overthinker.bot.core.UnverifiedEsp32Transport
import com.overthinker.bot.hardware.lidar.LidarDirection
import com.overthinker.bot.hardware.lidar.LidarPoint
import com.overthinker.bot.hardware.lidar.LidarScan
import com.overthinker.bot.hardware.lidar.LidarSectorClassifier
import com.overthinker.bot.hardware.lidar.LidarSectorConfiguration
import com.overthinker.bot.hardware.lidar.SectorStatus
import com.overthinker.bot.hardware.lidar.SectorWindow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RobotSafetyArchitectureTest {
    @Test
    fun applicationStateStartsDisarmedAndRestartNeverRestoresArmed() {
        assertEquals(RobotOperatingState.DISARMED, RobotStateManager().state.value)
        assertEquals(RobotOperatingState.DISARMED, RobotStateManager().state.value)
    }

    @Test
    fun armingRequiresExplicitRealHardwareAndConfigurationReadiness() {
        val state = RobotStateManager()
        val simulationPrerequisites = validPrerequisites().copy(dataSource = DataSource.SIMULATION)
        assertTrue(state.arm(simulationPrerequisites) is StateTransitionResult.Rejected)
        assertEquals(RobotOperatingState.DISARMED, state.state.value)

        assertTrue(state.arm(validPrerequisites()) is StateTransitionResult.Accepted)
        assertEquals(RobotOperatingState.ARMED, state.state.value)
    }

    @Test
    fun estopRequiresAuthorisedResetAndFaultRecoveryReturnsDisarmed() {
        val state = RobotStateManager()
        state.arm(validPrerequisites())
        assertTrue(state.latchEmergencyStop() is StateTransitionResult.Accepted)
        assertTrue(state.disarm() is StateTransitionResult.Rejected)
        assertTrue(state.resetEmergencyStop(operatorAuthorized = false) is StateTransitionResult.Rejected)
        assertEquals(RobotOperatingState.ESTOP_LATCHED, state.state.value)
        state.resetEmergencyStop(operatorAuthorized = true)
        assertEquals(RobotOperatingState.DISARMED, state.state.value)

        state.enterFault()
        assertTrue(state.disarm() is StateTransitionResult.Rejected)
        assertTrue(
            state.recoverFault(
                FaultRecoveryEvidence(false, false, false, false)
            ) is StateTransitionResult.Rejected
        )
        assertEquals(RobotOperatingState.FAULT, state.state.value)
        state.recoverFault(FaultRecoveryEvidence(true, true, true, true))
        assertEquals(RobotOperatingState.DISARMED, state.state.value)
    }

    @Test
    fun invalidSleepAndWakeTransitionsAreRejected() {
        val state = RobotStateManager()
        assertTrue(state.wake() is StateTransitionResult.Rejected)
        state.arm(validPrerequisites())
        state.sleep()
        assertEquals(RobotOperatingState.SLEEPING, state.state.value)
        assertTrue(state.arm(validPrerequisites()) is StateTransitionResult.Rejected)
        assertTrue(state.disarm() is StateTransitionResult.Rejected)
        state.wake()
        assertEquals(RobotOperatingState.DISARMED, state.state.value)
    }

    @Test
    fun simulationDataNeverAuthorizesPhysicalMovement() {
        val state = armedState()
        val context = SimulationManager().createContext(SimulationScenario.CLEAR_PATH, "SIM-1")
        val verdict = gate(state).authorizeAction("FORWARD", "SIM-1", context)
        assertFalse(verdict.approved)
        assertTrue(verdict.reason.contains("Simulation"))
    }

    @Test
    fun missingSensorDataDeniesMovement() {
        val context = RobotContext("NO SENSOR", false, "STOP", null, DataSource.REAL)
        assertFalse(gate(armedState()).authorizeAction("FORWARD", "REAL-1", context).approved)
    }

    @Test
    fun staleScanDeniesMovementUsingMonotonicAge() {
        val clock = longArrayOf(10_000L)
        val context = realContext(now = 10_000L).copy(
            scan = realScan(now = 10_000L, ageMillis = 10L)
        )
        val verdict = gate(armedState(), clock = { clock[0] }, maximumAge = 100L)
            .authorizeAction("FORWARD", "REAL-1", context.copy(
                scan = context.scan!!.copy(capturedAtElapsedRealtimeMs = 9_000L, ageMillis = 0L)
            ))
        assertFalse(verdict.approved)
        assertTrue(verdict.reason.contains("stale"))
    }

    @Test
    fun wrongResponseScanIdIsRejected() {
        val verdict = gate(armedState()).validateResponse(
            response(decision = "FORWARD", scanId = "WRONG"),
            expectedScanIdAtRequest = "REAL-1",
            latestContext = realContext(),
            currentAllowedActions = setOf("FORWARD")
        )
        assertFalse(verdict.approved)
        assertTrue(verdict.reason.contains("scan ID"))
    }

    @Test
    fun currentScanIdChangeRejectsOldProposal() {
        val verdict = gate(armedState()).authorizeAction(
            "FORWARD",
            "REAL-1",
            realContext(scanId = "REAL-2")
        )
        assertFalse(verdict.approved)
        assertTrue(verdict.reason.contains("changed"))
    }

    @Test
    fun blockedAndUnknownSectorsCannotBeTraversed() {
        val blocked = realContext(sectorStatus = DirectionalSectorStatus.BLOCKED)
        val unknown = realContext(sectorStatus = DirectionalSectorStatus.UNKNOWN)
        assertFalse(gate(armedState()).authorizeAction("FORWARD", "REAL-1", blocked).approved)
        assertFalse(gate(armedState()).authorizeAction("FORWARD", "REAL-1", unknown).approved)
    }

    @Test
    fun rotationRequiresClearanceAcrossTheEntireSweptFootprint() {
        val context = realContext()
        val scan = context.scan!!
        val frontBlockedScan = scan.copy(
            sectors = scan.sectors + (
                RobotDirection.FRONT to scan.sectors.getValue(RobotDirection.FRONT)
                    .copy(status = DirectionalSectorStatus.BLOCKED)
            )
        )
        val verdict = gate(armedState()).authorizeAction(
            "LEFT",
            "REAL-1",
            context.copy(scan = frontBlockedScan)
        )
        assertFalse(verdict.approved)
        assertTrue(verdict.reason.contains("FRONT"))
    }

    @Test
    fun missingClearanceCalibrationAndEsp32ReadinessDenyMovement() {
        val state = armedState()
        val context = realContext()
        val noThreshold = gate(state, maximumAge = null)
            .authorizeAction("FORWARD", "REAL-1", context)
        assertFalse(noThreshold.approved)
        val noHardware = gate(
            state,
            readiness = HardwareReadiness(false, false, false, false)
        ).authorizeAction("FORWARD", "REAL-1", context)
        assertFalse(noHardware.approved)
    }

    @Test
    fun movementRemainsDisabledUntilPhysicalProtocolIsExplicitlyEnabled() {
        val verdict = gate(armedState(), physicalEnabled = false)
            .authorizeAction("FORWARD", "REAL-1", realContext())
        assertFalse(verdict.approved)
        assertTrue(verdict.reason.contains("disabled"))
    }

    @Test
    fun conversationHesitateAndRefuseResponsesCannotAuthorizeMovement() {
        val gate = gate(armedState())
        listOf(
            response("FORWARD", outcome = "CONVERSE"),
            response("FORWARD", outcome = "HESITATE"),
            response("FORWARD", outcome = "REFUSE")
        ).forEach { response ->
            assertFalse(
                gate.validateResponse(response, "REAL-1", realContext(), setOf("FORWARD")).approved
            )
        }
    }

    @Test
    fun invalidJsonNeverCreatesAValidActionProposal() {
        try {
            OverthinkerResponseValidator.parseAndValidate(
                """{"decision":"FORWARD"}""",
                "REAL-1",
                setOf("FORWARD"),
                scanUsable = true
            )
            throw AssertionError("Invalid response should fail schema validation.")
        } catch (_: InvalidOverthinkerResponse) {
            assertTrue(true)
        }
    }

    @Test
    fun newCommandReplacesOldSequenceAndExpiredCommandsAreRejected() {
        var now = 1_000L
        val manager = MovementCommandManager(100L, monotonicClock = { now })
        val first = manager.replace(response("FORWARD"), SafetyVerdict(true, "clear"))
        val second = manager.replace(response("LEFT"), SafetyVerdict(true, "clear"))
        assertTrue(manager.claim(first.sequence) is SafetyResult.Rejected)
        assertTrue(manager.claim(second.sequence) is SafetyResult.Approved)

        val expiring = manager.replace(response("RIGHT"), SafetyVerdict(true, "clear"))
        now += 101
        val expired = manager.claim(expiring.sequence)
        assertTrue(expired is SafetyResult.Rejected)
        assertTrue((expired as SafetyResult.Rejected).reason.contains("expired"))
    }

    @Test
    fun duplicateMovementProposalIsRejectedWithoutRenewingItsPermit() {
        var now = 1_000L
        val manager = MovementCommandManager(100L, monotonicClock = { now })
        val first = manager.replace(response("FORWARD"), SafetyVerdict(true, "clear"))
        now += 10L
        val duplicate = manager.replace(response("FORWARD"), SafetyVerdict(true, "clear"))

        assertEquals(CommandValidation.APPROVED, first.validation)
        assertEquals(CommandValidation.REJECTED, duplicate.validation)
        assertEquals(null, manager.pendingCommand())
        assertTrue(manager.claim(duplicate.sequence) is SafetyResult.Rejected)
    }

    @Test
    fun commandMustBeClaimedSentAndAcknowledgedInOrder() {
        val logger = SafetyEventLogger()
        val manager = MovementCommandManager(eventLogger = logger)
        val proposal = manager.replace(response("FORWARD"), SafetyVerdict(true, "clear"))
        val request = manager.createEsp32Request(proposal.sequence)

        assertTrue(request is SafetyResult.Approved)
        assertEquals(CommandValidation.CLAIMED, manager.pendingCommand()?.validation)
        assertTrue(manager.markSent(proposal.sequence) is SafetyResult.Approved)
        assertEquals(CommandValidation.SENT, manager.pendingCommand()?.validation)
        assertTrue(manager.recordAcknowledgement(proposal.sequence) is SafetyResult.Approved)
        assertEquals(null, manager.pendingCommand())
        assertTrue(logger.latestEvents.value.any { it.type.name == "ESP32_COMMAND_SENT" })
        assertTrue(logger.latestEvents.value.any { it.type.name == "ESP32_ACKNOWLEDGED" })
    }

    @Test
    fun immediateStopInvalidatesPendingCommandsAndLatchesEmergencyStopWithoutGemini() {
        val state = armedState()
        val manager = MovementCommandManager()
        val proposal = manager.replace(response("FORWARD"), SafetyVerdict(true, "validated"))
        val transport = CountingStopTransport()
        val controller = RobotStopController(
            stateManager = state,
            commandManager = manager,
            transport = transport,
            eventLogger = SafetyEventLogger()
        )

        controller.stop(emergency = true, scanId = "REAL-1", source = DataSource.REAL)
        assertEquals(1, transport.stopCount)
        assertEquals(RobotOperatingState.ESTOP_LATCHED, state.state.value)
        assertTrue(manager.claim(proposal.sequence) is SafetyResult.Rejected)
    }

    @Test
    fun localStopStillWorksWhenEsp32TransportIsUnavailable() {
        val state = RobotStateManager()
        val manager = MovementCommandManager()
        val result = RobotStopController(
            stateManager = state,
            commandManager = manager,
            transport = UnverifiedEsp32Transport,
            eventLogger = SafetyEventLogger()
        ).stop(emergency = true, scanId = null, source = null)

        assertEquals(RobotOperatingState.ESTOP_LATCHED, result.operatingState)
        assertTrue(result.transportResult is SafetyResult.Rejected)
    }

    @Test
    fun lidarZeroReturnsAndUnknownCalibrationNeverBecomeClear() {
        val classifier = LidarSectorClassifier(
            sectorConfiguration(minimumPointCount = 1, clearance = 0.1),
            monotonicClock = { 100L }
        )
        val empty = classifier.classify(
            LidarScan(
                emptyList(),
                timestampElapsedRealtimeMillis = 100L,
                source = DataSource.REAL,
                complete = true
            )
        )
        assertTrue(empty.sectors.values.all { it.status == SectorStatus.UNKNOWN })

        val missingCalibration = LidarSectorClassifier(
            sectorConfiguration().copy(windows = emptyMap()),
            monotonicClock = { 100L }
        ).classify(
            LidarScan(
                listOf(LidarPoint(0f, 2000f)),
                timestampElapsedRealtimeMillis = 100L,
                source = DataSource.REAL,
                complete = true
            )
        )
        assertEquals(SectorStatus.UNKNOWN, missingCalibration.sectors.getValue(LidarDirection.FRONT).status)
    }

    @Test
    fun lidarClassifiesClearBlockedAndStaleSectorsConservatively() {
        val classifier = LidarSectorClassifier(
            sectorConfiguration(minimumPointCount = 1, clearance = 0.5),
            monotonicClock = { 100L }
        )
        val clear = classifier.classify(
            LidarScan(
                listOf(LidarPoint(0f, 2000f)),
                timestampElapsedRealtimeMillis = 100L,
                source = DataSource.REAL,
                complete = true
            )
        )
        assertEquals(SectorStatus.CLEAR, clear.sectors.getValue(LidarDirection.FRONT).status)

        val blocked = classifier.classify(
            LidarScan(
                listOf(LidarPoint(0f, 200f)),
                timestampElapsedRealtimeMillis = 100L,
                source = DataSource.REAL,
                complete = true
            )
        )
        assertEquals(SectorStatus.BLOCKED, blocked.sectors.getValue(LidarDirection.FRONT).status)

        val stale = LidarSectorClassifier(
            sectorConfiguration(minimumPointCount = 1, clearance = 0.5, maxAge = 10L),
            monotonicClock = { 200L }
        ).classify(
            LidarScan(
                listOf(LidarPoint(0f, 2000f)),
                timestampElapsedRealtimeMillis = 100L,
                source = DataSource.REAL,
                complete = true
            )
        )
        assertEquals(SectorStatus.UNKNOWN, stale.sectors.getValue(LidarDirection.FRONT).status)
    }

    @Test
    fun simulationLidarPointsCannotProduceRealClearSector() {
        val classifier = LidarSectorClassifier(
            sectorConfiguration(minimumPointCount = 1, clearance = 0.5),
            monotonicClock = { 100L }
        )
        val result = classifier.classify(
            LidarScan(
                points = listOf(LidarPoint(0f, 2000f)),
                timestampElapsedRealtimeMillis = 100L,
                source = DataSource.SIMULATION,
                complete = true
            )
        )
        assertEquals(SectorStatus.UNKNOWN, result.sectors.getValue(LidarDirection.FRONT).status)
    }

    @Test
    fun missingLidarSourceCannotProduceRealClearSector() {
        val result = LidarSectorClassifier(
            sectorConfiguration(minimumPointCount = 1, clearance = 0.5),
            monotonicClock = { 100L }
        ).classify(
            LidarScan(
                points = listOf(LidarPoint(0f, 2000f)),
                timestampElapsedRealtimeMillis = 100L,
                complete = true
            )
        )
        assertTrue(result.sectors.values.all { it.status == SectorStatus.UNKNOWN })
        assertEquals(null, result.source)
    }

    @Test
    fun moodContinuityPreventsAiSleepAndUnfoundedRegret() {
        val mood = MoodManager()
        assertEquals("CONFUSED", mood.resolve("REGRETTING", "DO_NOTHING"))
        assertEquals("IDLE", mood.resolve("SLEEPING", "DO_NOTHING"))
        assertEquals("ANXIOUS", mood.resolve("ANXIOUS", "DO_NOTHING"))
        assertEquals("ANXIOUS", mood.resolve("THINKING", "DO_NOTHING"))
    }

    private fun gate(
        state: RobotStateManager,
        clock: () -> Long = { 10_000L },
        maximumAge: Long? = 1_000L,
        readiness: HardwareReadiness = HardwareReadiness(true, true, true, true),
        physicalEnabled: Boolean = true
    ) = RobotSafetyGate(
        stateManager = state,
        configuration = SafetyConfiguration(
            maximumScanAgeMillis = maximumAge,
            clearances = ClearanceConfiguration(
                forwardMeters = 1.0,
                backwardMeters = 1.0,
                leftMeters = 1.0,
                rightMeters = 1.0,
                stoppingMarginMeters = 0.2
            ),
            geometry = RobotGeometry(0.4, 0.6, 0.0, 0.0, 0.0),
            turnClearanceMeters = 0.2
        ),
        hardwareReadiness = { readiness },
        monotonicClock = clock,
        physicalMovementEnabled = physicalEnabled
    )

    private fun validPrerequisites() = ArmingPrerequisites(
        operatorConfirmed = true,
        dataSource = DataSource.REAL,
        realScanValidAndFresh = true,
        esp32ConnectedAndReady = true,
        emergencyStopReleased = true,
        geometryAndCalibrationConfigured = true,
        firmwareSafetyProtocolVerified = true
    )

    private fun armedState() = RobotStateManager().apply { arm(validPrerequisites()) }

    private fun realContext(
        now: Long = 10_000L,
        scanId: String = "REAL-1",
        sectorStatus: DirectionalSectorStatus = DirectionalSectorStatus.CLEAR
    ) = RobotContext(
        scenarioLabel = "REAL TEST FIXTURE",
        moving = false,
        lastAction = "STOP",
        scan = realScan(now, scanId, sectorStatus),
        source = DataSource.REAL
    )

    private fun realScan(
        now: Long,
        scanId: String = "REAL-1",
        sectorStatus: DirectionalSectorStatus = DirectionalSectorStatus.CLEAR,
        ageMillis: Long = 0L
    ) = RobotScan(
        scanId = scanId,
        valid = true,
        ageMillis = ageMillis,
        frontMeters = 5.0,
        rearMeters = 5.0,
        leftMeters = 5.0,
        rightMeters = 5.0,
        source = DataSource.REAL,
        capturedAtElapsedRealtimeMs = now - ageMillis,
        sectors = RobotDirection.entries.associateWith {
            RobotSector(
                minimumDistanceMeters = 5.0,
                pointCount = 8,
                expectedPointCount = 16,
                timestampElapsedRealtimeMs = now - ageMillis,
                source = DataSource.REAL,
                status = sectorStatus
            )
        }
    )

    private fun response(
        decision: String,
        outcome: String = "PROCEED",
        scanId: String = "REAL-1"
    ) = OverthinkerResponse(
        scanId = scanId,
        emotion = "THINKING",
        thoughts = listOf("One", "Two"),
        reason = "Test proposal",
        outcome = outcome,
        decision = decision,
        commitment = "SHORT",
        confidence = 0.8,
        blockedBy = null,
        speech = "I am considering.",
        innerMonologue = "This is a test."
    )

    private fun sectorConfiguration(
        minimumPointCount: Int? = null,
        clearance: Double? = null,
        maxAge: Long? = 1_000L
    ) = LidarSectorConfiguration(
        windows = mapOf(
            LidarDirection.FRONT to SectorWindow(0f, 10f),
            LidarDirection.REAR to SectorWindow(180f, 10f),
            LidarDirection.LEFT to SectorWindow(90f, 10f),
            LidarDirection.RIGHT to SectorWindow(270f, 10f)
        ),
        minimumPointCount = minimumPointCount,
        maximumScanAgeMillis = maxAge,
        clearanceMeters = LidarDirection.entries.associateWith { clearance },
        expectedPointsPer360Scan = 18
    )

    private class CountingStopTransport : Esp32CommandTransport {
        var stopCount = 0
        override fun sendStop(): SafetyResult<Unit> {
            stopCount += 1
            return SafetyResult.Approved(Unit)
        }

        override fun sendMove(request: com.overthinker.bot.core.Esp32MoveRequest) =
            SafetyResult.Rejected("Not used in test.")
    }
}
