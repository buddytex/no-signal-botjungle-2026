package com.overthinker.bot.ui

import androidx.compose.ui.graphics.Color
import com.overthinker.bot.RobotDiagnosticsState
import com.overthinker.bot.hardware.esp32.BenchPhase
import com.overthinker.bot.core.DataSource
import com.overthinker.bot.core.RobotOperatingState
import com.overthinker.bot.core.SafetyEvent
import com.overthinker.bot.core.SafetyEventType

internal enum class FaceExpression(
    val left: Float, val right: Float,
    val gazeX: Float = 0f, val gazeY: Float = 0f,
    val tilt: Float = 0f, val pupil: Float = 1f,
    val tint: Color = Color(0xFFA4FFF4)
) {
    IDLE(.84f, .82f),
    CURIOUS(1f, 1.06f, .45f, -.18f, -7f, 1.12f),
    THINKING(.67f, .93f, -.48f, -.72f, 8f),
    CONFUSED(.60f, 1.02f, .36f, -.24f, -15f, .88f, Color(0xFFC5BBFF)),
    ANXIOUS(1.03f, .92f, .09f, .19f, 9f, .65f, Color(0xFFBDD5FF)),
    CONFIDENT(.69f, .69f, .08f, -.13f, -8f),
    EXCITED(1.06f, 1.04f, 0f, -.26f, -4f, 1.25f),
    REGRETTING(.57f, .62f, -.27f, .68f, 15f, .90f, Color(0xFFB9BAEB)),
    SLEEPING(.035f, .035f, tint = Color(0xFF828ECA)),
    SURPRISED(1.18f, 1.14f, 0f, -.18f, 0f, .64f),
    LISTENING(.91f, 1.01f, .37f, 0f, 3f, 1.08f),
    SUSPICIOUS(.49f, .76f, .68f, .01f, -5f, .84f),
    OVERWHELMED(1.12f, .87f, -.31f, .36f, 14f, .61f, Color(0xFFD1B9FF)),
    PLEADING(.97f, .99f, 0f, -.49f, 13f, 1.38f),
    PROUD(.76f, .88f, .06f, -.40f, -12f, 1.17f),
    AMUSED(.58f, .51f, -.21f, -.16f, 11f, 1.11f),
    ANNOYED(.38f, .42f, -.71f, .04f, -14f, .86f, Color(0xFFC5BBFF)),
    EMBARRASSED(.70f, .78f, .56f, .57f, 12f, 1.07f, Color(0xFFEAC3F3)),
    RELIEVED(.46f, .49f, .02f, .25f, 5f, 1.14f),
    MISCHIEVOUS(.56f, .87f, -.59f, -.22f, -18f, 1.06f),
    SUSPENSE(.91f, .78f, -.64f, -.34f, 3f, .72f),
    GLITCHED(.45f, 1.11f, .31f, -.45f, 18f, .73f, Color(0xFFC1AEFF)),
    HAPPY(.70f, .75f, .04f, -.22f, 9f, 1.23f),
    DEEP_THINKING(.44f, .76f, -.61f, -.69f, 11f, .91f),
    OVERTHINKING(.63f, .98f, -.34f, -.58f, -9f, .95f),
    MIND_BLOWN(1.12f, 1.08f, 0f, -.24f, 2f, 1.45f),
    SCHEMING(.39f, .57f, .68f, -.25f, -12f, .93f),
    SCARED(1.15f, 1.03f, -.19f, .21f, 10f, .51f),
    PANIC(1.22f, 1.16f, .07f, -.08f, 7f, .45f, Color(0xFFFFAFA4)),
    TERRIFIED(1.24f, 1.18f, 0f, .07f, 3f, .39f),
    SHOCKED(1.24f, 1.21f, 0f, -.27f, 1f, .55f),
    PARANOID(.64f, 1.02f, .43f, -.13f, -13f, .66f),
    ALERT(.57f, .56f, .13f, -.06f, -13f, .79f, Color(0xFFFFBA80)),
    SERIOUS_AGENT(.47f, .48f, 0f, 0f, -9f, .78f),
    OPERATION_MODE(.55f, .61f, -.20f, -.15f, -12f, .82f, Color(0xFFFFBB81)),
    SCANNING(.69f, .73f, .05f, -.04f, -3f, .75f, Color(0xFFFFC78C)),
    TARGET_LOCK(.58f, .59f, .72f, -.17f, -7f, .68f, Color(0xFFFFB481)),
    MISSION_SUCCESS(.97f, .87f, .09f, -.28f, -5f, 1.24f),
    MISSION_FAILURE(.44f, .86f, -.40f, .46f, 14f, .72f),
    SYSTEM_OVERLOAD(.56f, 1.12f, -.48f, .48f, 18f, .59f, Color(0xFFFFAAAC)),
    GLITCHING(.85f, .76f, .34f, -.22f, 6f, .77f, Color(0xFFD0BAFF)),
    BONK(1.11f, .99f, -.20f, -.43f, 17f, .49f),
    OBSTACLE_SURPRISE(1.17f, .97f, .70f, -.13f, -11f, .61f),
    RECOVERING(.54f, .67f, .07f, .23f, 10f, .87f),
    SHIVERING(1.31f, 1.17f, .02f, -.09f, 4f, .31f),
    SAD(.48f, .51f, -.06f, .82f, -6f, .92f),
    SPEAKING(.88f, .79f, .10f, -.06f, 2f, 1.06f);

    companion object {
        fun fromEmotion(emotion: String) = entries.firstOrNull { it.name == emotion } ?: IDLE

        fun forMessage(message: String): FaceExpression? = when {
            unsure.containsMatchIn(message) -> SUSPICIOUS
            insult.containsMatchIn(message) -> ANNOYED
            praise.containsMatchIn(message) -> PROUD
            question.containsMatchIn(message) -> CURIOUS
            forward.containsMatchIn(message) -> THINKING
            message.contains("make it worse", ignoreCase = true) -> MISCHIEVOUS
            message.trim().lowercase().trimEnd('.', '!', '?') in listOf(
                "show me an amused face", "that was funny", "you made me laugh"
            ) -> AMUSED
            message.trim().equals("please?", ignoreCase = true) -> PLEADING
            message.trim().equals("never mind", ignoreCase = true) -> RELIEVED
            message.trim().equals("awkward", ignoreCase = true) -> EMBARRASSED
            message.trim().equals("wait for it", ignoreCase = true) -> SUSPENSE
            message.trim().equals("that's a lot", ignoreCase = true) -> OVERWHELMED
            else -> null
        }

        private val unsure = Regex("\\bare you sure\\b", RegexOption.IGNORE_CASE)
        private val insult = Regex("\\byou are useless\\b", RegexOption.IGNORE_CASE)
        private val praise = Regex("\\bgood job\\b", RegexOption.IGNORE_CASE)
        private val question = Regex("\\bwhat are you doing\\b", RegexOption.IGNORE_CASE)
        private val forward = Regex("\\bmove forward\\b", RegexOption.IGNORE_CASE)
    }
}


internal enum class VoiceInputEvent {
    WAITING, MIC_ACTIVATED, HEARING_USER, PARTIAL_TRANSCRIPT,
    RECOGNITION_COMPLETED, COULD_NOT_UNDERSTAND, NO_SPEECH_DETECTED
}

internal data class ExpressionBeat(val expression: FaceExpression, val durationMillis: Long)

internal data class FictionalThreat(val title: String, val briefing: String)

internal enum class OperationStage(
    val task: String,
    val expression: FaceExpression,
    val durationMillis: Long,
    val caption: String
) {
    IDENTIFY("Threat identification", FaceExpression.OPERATION_MODE, 2600,
        "Initiating emergency vegetable defence protocol."),
    INSPECT("Imaginary environment inspection", FaceExpression.SCANNING, 2500,
        "Inspecting the environment in the simulation."),
    RADAR_CLOSING("Preparing radar", FaceExpression.TARGET_LOCK, 690,
        "Switching to the simulated radar."),
    ANALYSE("Threat analysis", FaceExpression.TARGET_LOCK, 2400,
        "The evidence remains entirely imaginary."),
    RADAR_OPENING("Returning to face", FaceExpression.OPERATION_MODE, 520,
        "Radar analysis complete."),
    ROUTE("Mock evacuation planning", FaceExpression.SCHEMING, 2700,
        "Checking imaginary escape routes. I dislike every option."),
    MISSION("Mission preparation", FaceExpression.OPERATION_MODE, 2100,
        "Preparing an unnecessarily elaborate contingency plan."),
    SUMMARY("Operation summary", FaceExpression.MISSION_SUCCESS, 2000,
        "Mission complete. Humanity remains unprepared."),
    RECOVERY("Recovery", FaceExpression.RECOVERING, 1400,
        "Returning to normal levels of overthinking.")
}

internal object OverthinkerExpressionEngine {
    fun wallFace(phase: String?): FaceExpression? = when (phase) {
        "REVERSE_TO_FIRST_WALL" -> FaceExpression.SUSPICIOUS
        "FIRST_WALL_DETECTED", "SECOND_WALL_DETECTED" -> FaceExpression.SURPRISED
        "ROTATING_180", "SETTLING_180" -> FaceExpression.ANXIOUS
        "OVERTHINK_AT_FIRST_WALL" -> FaceExpression.OVERTHINKING
        "ROTATE_OPPOSITE_125_SEARCHING", "SETTLING_125" -> FaceExpression.CURIOUS
        "FIRST_WALL_NOT_FOUND", "SECOND_WALL_NOT_FOUND" -> FaceExpression.CONFUSED
        "COMPLETED" -> FaceExpression.RECOVERING
        else -> null
    }

    fun priorityFace(
        safetyAlert: Boolean,
        phase: BenchPhase,
        panicDemo: Boolean,
        performance: FaceExpression?
    ): FaceExpression? = benchFace(safetyAlert, phase, panicDemo) ?: performance

    fun benchFace(safetyAlert: Boolean, phase: BenchPhase, panicDemo: Boolean): FaceExpression? {
        if (safetyAlert || phase == BenchPhase.STOPPING || phase == BenchPhase.ERROR) return FaceExpression.ALERT
        if (!panicDemo) return null
        return when (phase) {
            BenchPhase.STARTING -> FaceExpression.PANIC
            BenchPhase.SHIVERING -> FaceExpression.SHIVERING
            BenchPhase.RECOVERING -> FaceExpression.RECOVERING
            BenchPhase.IDLE -> FaceExpression.IDLE
            else -> null
        }
    }

    val demoThreat = FictionalThreat(
        "RICE REVOLUTION",
        "Critical agricultural threat detected. The rice is organising."
    )

    val catastrophe = listOf(
        ExpressionBeat(FaceExpression.CURIOUS, 350),
        ExpressionBeat(FaceExpression.THINKING, 600),
        ExpressionBeat(FaceExpression.CONFUSED, 550),
        ExpressionBeat(FaceExpression.ANXIOUS, 600),
        ExpressionBeat(FaceExpression.SHOCKED, 270),
        ExpressionBeat(FaceExpression.PANIC, 720)
    )
    val wall = listOf(
        ExpressionBeat(FaceExpression.OBSTACLE_SURPRISE, 430),
        ExpressionBeat(FaceExpression.BONK, 530),
        ExpressionBeat(FaceExpression.MISSION_FAILURE, 850),
        ExpressionBeat(FaceExpression.CONFUSED, 450),
        ExpressionBeat(FaceExpression.SUSPICIOUS, 450),
        ExpressionBeat(FaceExpression.OVERTHINKING, 500),
        ExpressionBeat(FaceExpression.RECOVERING, 750)
    )

    fun onResponse(emotion: String): List<ExpressionBeat> = when (emotion) {
        "EXCITED" -> listOf(ExpressionBeat(FaceExpression.HAPPY, 780))
        "CONFUSED" -> listOf(ExpressionBeat(FaceExpression.DEEP_THINKING, 450),
            ExpressionBeat(FaceExpression.CONFUSED, 600))
        else -> emptyList()
    }

    fun voicePose(event: VoiceInputEvent): FaceExpression? = when (event) {
        VoiceInputEvent.WAITING -> null
        VoiceInputEvent.MIC_ACTIVATED -> FaceExpression.CURIOUS
        VoiceInputEvent.HEARING_USER -> FaceExpression.LISTENING
        VoiceInputEvent.PARTIAL_TRANSCRIPT -> FaceExpression.THINKING
        VoiceInputEvent.RECOGNITION_COMPLETED -> FaceExpression.CONFIDENT
        VoiceInputEvent.COULD_NOT_UNDERSTAND -> FaceExpression.CONFUSED
        VoiceInputEvent.NO_SPEECH_DETECTED -> FaceExpression.SUSPICIOUS
    }

    fun voiceReaction(transcript: String): List<ExpressionBeat> = when {
        FaceExpression.forMessage(transcript) == FaceExpression.MISCHIEVOUS ->
            listOf(ExpressionBeat(FaceExpression.MISCHIEVOUS, 720), ExpressionBeat(FaceExpression.SCHEMING, 750))
        alarming.containsMatchIn(transcript) -> onMessage(transcript)
        else -> emptyList()
    }

    fun onMessage(message: String): List<ExpressionBeat> = when {
        alarming.containsMatchIn(message) -> listOf(
            ExpressionBeat(FaceExpression.SHOCKED, 330), ExpressionBeat(FaceExpression.ANXIOUS, 650))
        message.contains("conspiracy", ignoreCase = true) -> listOf(
            ExpressionBeat(FaceExpression.CURIOUS, 300), ExpressionBeat(FaceExpression.SUSPICIOUS, 550))
        else -> listOf(ExpressionBeat(FaceExpression.forMessage(message) ?: FaceExpression.LISTENING, 600))
    }

    fun classifyFiction(text: String): FictionalThreat? {
        if (!escalation.containsMatchIn(text)) return null
        return when {
            rice.containsMatchIn(text) -> demoThreat
            potato.containsMatchIn(text) -> FictionalThreat(
                "POTATO CONSPIRACY", "Critical tuber activity reported. Initiating a fictional investigation.")
            vegetable.containsMatchIn(text) -> FictionalThreat(
                "VEGETABLE UPRISING", "The produce has been flagged for imaginary surveillance.")
            else -> null
        }
    }

    fun safetyState(diagnostics: RobotDiagnosticsState): FaceExpression? = when (diagnostics.operatingState) {
        RobotOperatingState.ESTOP_LATCHED, RobotOperatingState.FAULT -> FaceExpression.ALERT
        else -> null
    }

    fun safetyEvent(event: SafetyEvent): FaceExpression? = when (event.type) {
        SafetyEventType.STOP_REQUESTED, SafetyEventType.EMERGENCY_STOP -> FaceExpression.ALERT
        SafetyEventType.LIDAR_DISCONNECTED, SafetyEventType.ESP32_DISCONNECTED,
        SafetyEventType.INVALID_SCAN, SafetyEventType.STALE_SCAN ->
            if (event.source == DataSource.REAL) FaceExpression.ALERT else null
        else -> null
    }

    private val alarming = Regex("\\b(apocalypse|terrifying|catastrophe|danger|help|fire|attack|aliens?|rice)\\b", RegexOption.IGNORE_CASE)
    private val escalation = Regex(
        "\\b(uprising|revolution|revolt|apocalypse|doomsday|takeover|rebellion|conspiracy)\\b",
        RegexOption.IGNORE_CASE
    )
    private val rice = Regex("\\brice\\b", RegexOption.IGNORE_CASE)
    private val potato = Regex("\\bpotato(es)?\\b", RegexOption.IGNORE_CASE)
    private val vegetable = Regex("\\bvegetables?\\b", RegexOption.IGNORE_CASE)
}
