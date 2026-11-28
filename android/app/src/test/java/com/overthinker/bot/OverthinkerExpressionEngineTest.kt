package com.overthinker.bot

import com.overthinker.bot.core.DataSource
import com.overthinker.bot.core.RobotOperatingState
import com.overthinker.bot.core.SafetyEvent
import com.overthinker.bot.core.SafetyEventType
import com.overthinker.bot.ui.FaceExpression
import com.overthinker.bot.ui.OperationStage
import com.overthinker.bot.ui.VoiceInputEvent
import com.overthinker.bot.ui.OverthinkerExpressionEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OverthinkerExpressionEngineTest {
    @Test
    fun fictionalThreatNeedsBothAnAbsurdSubjectAndEscalation() {
        assertNull(OverthinkerExpressionEngine.classifyFiction("I am eating rice."))
        assertNull(OverthinkerExpressionEngine.classifyFiction("A wall was observed."))
        assertNull(OverthinkerExpressionEngine.classifyFiction("The apocalypse is coming."))
        val threat = OverthinkerExpressionEngine.classifyFiction("Rice grains are planning an uprising.")
        assertEquals("RICE REVOLUTION", threat?.title)
    }

    @Test
    fun theatricalTimelinesEscalateAndRecover() {
        assertEquals(FaceExpression.PANIC, OverthinkerExpressionEngine.catastrophe.last().expression)
        assertEquals(FaceExpression.OPERATION_MODE, OperationStage.entries.first().expression)
        assertEquals(FaceExpression.RECOVERING, OperationStage.entries.last().expression)
        assertEquals(
            listOf(OperationStage.RADAR_CLOSING, OperationStage.ANALYSE, OperationStage.RADAR_OPENING),
            OperationStage.entries.subList(OperationStage.RADAR_CLOSING.ordinal, OperationStage.RADAR_OPENING.ordinal + 1)
        )
        assertEquals(FaceExpression.RECOVERING, OverthinkerExpressionEngine.wall.last().expression)
        assertTrue(OverthinkerExpressionEngine.wall.any { it.expression == FaceExpression.BONK })
        assertTrue(OperationStage.entries.all { it.durationMillis > 0 && it.caption.isNotBlank() })
    }

    @Test
    fun emergencyOrRealSensorFailureOverridesTheaterButSimulatedFaultDoesNot() {
        val invalidSimulation = SafetyEvent(1, SafetyEventType.INVALID_SCAN, "", source = DataSource.SIMULATION)
        assertNull(OverthinkerExpressionEngine.safetyEvent(invalidSimulation))
        assertEquals(FaceExpression.ALERT,
            OverthinkerExpressionEngine.safetyEvent(invalidSimulation.copy(source = DataSource.REAL)))
        assertEquals(FaceExpression.ALERT,
            OverthinkerExpressionEngine.safetyEvent(SafetyEvent(2, SafetyEventType.STOP_REQUESTED, "")))
        assertEquals(FaceExpression.ALERT, OverthinkerExpressionEngine.safetyState(
            RobotDiagnosticsState(operatingState = RobotOperatingState.ESTOP_LATCHED)
        ))
        assertNull(OverthinkerExpressionEngine.safetyState(RobotDiagnosticsState()))
    }

    @Test
    fun responseAndLocalVoiceReactionsUseDifferentTimelines() {
        assertEquals(FaceExpression.MISCHIEVOUS,
            OverthinkerExpressionEngine.onMessage("Make it worse").first().expression)
        assertEquals(listOf(FaceExpression.SHOCKED, FaceExpression.ANXIOUS),
            OverthinkerExpressionEngine.onMessage("An apocalypse").map { it.expression })
        assertEquals(FaceExpression.HAPPY, OverthinkerExpressionEngine.onResponse("EXCITED").first().expression)
    }

    @Test
    fun microphoneLifecycleAndTranscriptReactionsStayLocal() {
        val engine = OverthinkerExpressionEngine
        assertNull(engine.voicePose(VoiceInputEvent.WAITING))
        assertEquals(FaceExpression.CURIOUS, engine.voicePose(VoiceInputEvent.MIC_ACTIVATED))
        assertEquals(FaceExpression.LISTENING, engine.voicePose(VoiceInputEvent.HEARING_USER))
        assertEquals(FaceExpression.THINKING, engine.voicePose(VoiceInputEvent.PARTIAL_TRANSCRIPT))
        assertEquals(FaceExpression.CONFIDENT, engine.voicePose(VoiceInputEvent.RECOGNITION_COMPLETED))
        assertEquals(FaceExpression.CONFUSED, engine.voicePose(VoiceInputEvent.COULD_NOT_UNDERSTAND))
        assertEquals(FaceExpression.SUSPICIOUS, engine.voicePose(VoiceInputEvent.NO_SPEECH_DETECTED))
        assertEquals(listOf(FaceExpression.MISCHIEVOUS, FaceExpression.SCHEMING),
            engine.voiceReaction("Make it worse").map { it.expression })
        assertEquals(listOf(FaceExpression.SHOCKED, FaceExpression.ANXIOUS),
            engine.voiceReaction("An apocalypse").map { it.expression })
        assertTrue(engine.voiceReaction("Hello there").isEmpty())
    }
}
