package com.overthinker.bot.behaviour

import com.overthinker.bot.ui.FaceExpression
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.random.Random

internal enum class PerformancePhase {
    IDLE, LISTENING, THINKING, RESPONSE, CONCLUSION, REACTION, WALL_APPROACH, WALL_INSPECTION, RECOVERY, FAILED
}

internal data class PerformanceState(
    val id: Long = 0,
    val topic: FoodTopic? = null,
    val phase: PerformancePhase = PerformancePhase.IDLE,
    val emotion: FoodExpression? = null,
    val expression: FaceExpression? = null,
    val speechBeat: String? = null,
    val reaction: FoodReaction? = null,
    val simulatedWall: Boolean = false,
    val approvedBehavior: String = "NONE",
    val behaviorStatus: String = "IDLE",
    val completed: Boolean = false,
    val wallDemoRequested: Boolean = false
) {
    val active get() = phase != PerformancePhase.IDLE
}

internal fun interface PerformanceSpeech {
    suspend fun play(text: String, expression: FaceExpression): Boolean
}

internal data class ReactionBeat(val expression: FaceExpression, val text: String)

internal enum class PerformanceCapability { STATIONARY, CALIBRATED_NAVIGATION }

internal data class ReactionVariant(
    val reaction: FoodReaction,
    val weight: Int,
    val required: PerformanceCapability,
    val beats: List<ReactionBeat>
)

internal class ReactionSelector(
    private val roll: (Int) -> Int = { Random.nextInt(it) },
    private val variants: List<ReactionVariant> = stationaryReactions
) {
    private val recent = ArrayDeque<FoodReaction>()

    fun select(cue: FoodReaction, capabilities: Set<PerformanceCapability>): ReactionVariant? {
        val eligible = variants.filter { it.required in capabilities && it.weight > 0 }
        val different = eligible.filter { it.reaction != recent.lastOrNull() }.ifEmpty { eligible }
        if (different.isEmpty()) return null
        val weights = different.map { variant ->
            val influenced = variant.weight * if (variant.reaction == cue) 2 else 1
            if (variant.reaction in recent) (influenced / 2).coerceAtLeast(1) else influenced
        }
        var remaining = roll(weights.sum())
        val selected = different[weights.indexOfFirst { weight ->
            remaining -= weight
            remaining < 0
        }]
        if (recent.size == 3) recent.removeFirst()
        recent.addLast(selected.reaction)
        return selected
    }
}

/** The director runs on the UI dispatcher and owns stationary performances. */
internal class BehaviourDirector(
    private val scope: CoroutineScope,
    private val detector: FoodTopicDetector = FoodTopicDetector(),
    private val selector: ReactionSelector = ReactionSelector(),
    private val nowMillis: () -> Long = { System.nanoTime() / 1_000_000L },
    private val wait: suspend (Long) -> Unit = { delay(it) }
) {
    private val _state = MutableStateFlow(PerformanceState())
    val state = _state.asStateFlow()
    private var job: Job? = null
    private var introduction: Job? = null
    private var sequence = 0L
    private var responseReceived = false
    private var lastInput: String? = null
    private var lastAcceptedAt = 0L
    private var speech: PerformanceSpeech? = null

    fun setSpeech(player: PerformanceSpeech?) {
        speech = player
    }

    fun admit(
        message: String,
        isStop: (String) -> Boolean,
        blocked: Boolean,
        onStop: () -> Unit,
        onAccepted: (Long, FoodTopic) -> Unit,
        wallDemoRequested: Boolean = false
    ) {
        if (isStop(message)) {
            cancel()
            onStop()
            return
        }
        if (blocked || state.value.active || message.length > 600) return
        val topic = detector.detect(message) ?: return
        val normalized = FoodTopicDetector.normalize(message)
        val now = nowMillis()
        if (lastInput != null && now - lastAcceptedAt < if (lastInput == normalized) 8_000 else 1_500) return
        lastInput = normalized
        lastAcceptedAt = now
        begin(topic, wallDemoRequested)?.let { onAccepted(it, topic) }
    }

    fun begin(topic: FoodTopic, wallDemoRequested: Boolean = false): Long? {
        if (state.value.active) return null
        val id = ++sequence
        responseReceived = false
        _state.value = PerformanceState(
            id = id,
            topic = topic,
            phase = PerformancePhase.LISTENING,
            emotion = FoodExpression.CURIOUS,
            expression = FaceExpression.LISTENING,
            behaviorStatus = "Stationary performance",
            wallDemoRequested = wallDemoRequested
        )
        introduction = scope.launch {
            wait(350)
            setExpression(id, FaceExpression.CURIOUS)
            wait(450)
            if (!isCurrent(id)) return@launch
            _state.value = state.value.copy(
                phase = PerformancePhase.THINKING,
                emotion = FoodExpression.THINKING,
                expression = FaceExpression.THINKING
            )
        }
        job = scope.launch {
            introduction?.join()
            while (isCurrent(id)) {
                wait(1_450)
                setExpression(id, FaceExpression.DEEP_THINKING)
                wait(1_450)
                setExpression(id, FaceExpression.OVERTHINKING)
                wait(1_450)
                setExpression(id, FaceExpression.THINKING)
            }
        }
        return id
    }

    fun perform(id: Long, performance: FoodPerformance) {
        if (!expectsResponse(id)) return
        responseReceived = true
        job?.cancel()
        job = scope.launch {
            introduction?.join()
            if (!isCurrent(id)) return@launch
            _state.value = state.value.copy(
                phase = PerformancePhase.RESPONSE,
                emotion = performance.primaryEmotion,
                approvedBehavior = "STATIONARY_NARRATION",
                behaviorStatus = "Validated narration · stationary"
            )
            for (beat in performance.beats) {
                if (!play(id, ReactionBeat(FaceExpression.valueOf(beat.expression.name), beat.text))) return@launch
            }

            if (state.value.wallDemoRequested) {
                phase(PerformancePhase.CONCLUSION)
                val concluded = play(id, ReactionBeat(FaceExpression.SUSPICIOUS, performance.conclusion),
                    pause = 0, requireSpeech = true)
                if (isCurrent(id)) idle(completed = concluded)
                return@launch
            }

            val reaction = selector.select(performance.reaction, setOf(PerformanceCapability.STATIONARY))
                ?: return@launch recover(id)
            _state.value = state.value.copy(
                phase = PerformancePhase.REACTION,
                reaction = reaction.reaction,
                approvedBehavior = reaction.reaction.name,
                behaviorStatus = "Approved stationary reaction · no motor command"
            )
            for (beat in reaction.beats) {
                if (!play(id, beat, pause = when (performance.intensity) {
                    ReactionIntensity.LOW -> 280L
                    ReactionIntensity.MEDIUM -> 200L
                    ReactionIntensity.HIGH -> 130L
                })) return@launch
            }

            _state.value = state.value.copy(
                phase = PerformancePhase.WALL_APPROACH,
                simulatedWall = true,
                approvedBehavior = "STATIONARY_SIMULATION",
                behaviorStatus = "Disabled · sensor interface, mounting and stopping margin unverified"
            )
            wait(350)
            if (!isCurrent(id)) return@launch
            _state.value = state.value.copy(phase = PerformancePhase.WALL_INSPECTION)
            for (beat in wall + ReactionBeat(FaceExpression.OVERTHINKING, performance.closing)) {
                if (!play(id, beat)) return@launch
            }
            recover(id, completed = true)
        }
    }

    fun fail(id: Long) {
        if (!expectsResponse(id)) return
        introduction?.cancel()
        job?.cancel()
        _state.value = state.value.copy(
            phase = PerformancePhase.FAILED,
            expression = FaceExpression.GLITCHED,
            behaviorStatus = "Failed · no motor command"
        )
        job = scope.launch {
            wait(800)
            if (isCurrent(id)) recover(id)
        }
    }

    fun cancel() {
        job?.cancel()
        introduction?.cancel()
        if (state.value.active) idle()
    }

    private fun expectsResponse(id: Long) = isCurrent(id) && !responseReceived &&
        state.value.phase in setOf(PerformancePhase.LISTENING, PerformancePhase.THINKING)

    private fun isCurrent(id: Long) = state.value.active && state.value.id == id

    private fun setExpression(id: Long, expression: FaceExpression) {
        if (isCurrent(id)) {
            val emotion = FoodExpression.entries.firstOrNull { it.name == expression.name } ?: state.value.emotion
            _state.value = state.value.copy(expression = expression, emotion = emotion)
        }
    }

    private fun phase(next: PerformancePhase) {
        _state.value = state.value.copy(phase = next)
    }

    private suspend fun play(
        id: Long, beat: ReactionBeat, pause: Long = 180L, requireSpeech: Boolean = false
    ): Boolean {
        if (!isCurrent(id)) return false
        setExpression(id, beat.expression)
        _state.value = state.value.copy(speechBeat = beat.text)
        val player = speech
        if (player == null) {
            _state.value = state.value.copy(behaviorStatus = "TTS disabled · silent stationary fallback")
        } else {
            _state.value = state.value.copy(behaviorStatus = "TTS speaking · stationary")
        }
        val spoken = try {
            player?.play(beat.text, beat.expression) == true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: RuntimeException) {
            _state.value = state.value.copy(
                behaviorStatus = "TTS error (${error::class.simpleName}) · silent stationary fallback"
            )
            false
        }
        if (!isCurrent(id)) return false
        if (requireSpeech && !spoken) return false
        if (!spoken) {
            if (player != null) {
                _state.value = state.value.copy(behaviorStatus = "TTS unavailable · silent stationary fallback")
            }
            wait((beat.text.length * 24L).coerceIn(600L, 2_100L))
        } else {
            _state.value = state.value.copy(behaviorStatus = "TTS complete · stationary")
        }
        if (pause > 0) wait(pause)
        return isCurrent(id)
    }

    private suspend fun recover(id: Long, completed: Boolean = false) {
        phase(PerformancePhase.RECOVERY)
        setExpression(id, FaceExpression.RECOVERING)
        _state.value = state.value.copy(behaviorStatus = "Recovering · stationary")
        wait(700)
        if (isCurrent(id)) idle(completed)
    }

    private fun idle(completed: Boolean = false) {
        _state.value = state.value.copy(
            phase = PerformancePhase.IDLE,
            emotion = null,
            expression = null,
            speechBeat = null,
            simulatedWall = false,
            approvedBehavior = "NONE",
            behaviorStatus = "IDLE",
            completed = completed
        )
    }
}

private val stationaryReactions = listOf(
    ReactionVariant(FoodReaction.PANIC, 25, PerformanceCapability.STATIONARY, listOf(
        ReactionBeat(FaceExpression.SHOCKED, "Oh. Oh no."),
        ReactionBeat(FaceExpression.TERRIFIED, "My circuits are taking this extremely personally.")
    )),
    ReactionVariant(FoodReaction.OPERATION, 20, PerformanceCapability.STATIONARY, listOf(
        ReactionBeat(FaceExpression.SERIOUS_AGENT, "I'm opening an imaginary case file."),
        ReactionBeat(FaceExpression.OPERATION_MODE, "Operation Second Breakfast is underway.")
    )),
    ReactionVariant(FoodReaction.PARANOID_INSPECTION, 20, PerformanceCapability.STATIONARY, listOf(
        ReactionBeat(FaceExpression.SCANNING, "Checking my imaginary evidence."),
        ReactionBeat(FaceExpression.PARANOID, "Somehow that makes it worse.")
    )),
    ReactionVariant(FoodReaction.CONFUSION, 15, PerformanceCapability.STATIONARY, listOf(
        ReactionBeat(FaceExpression.CONFUSED, "Wait. Which part was supposed to make sense?"),
        ReactionBeat(FaceExpression.THINKING, "I think I've confused myself again.")
    )),
    ReactionVariant(FoodReaction.RETREAT, 10, PerformanceCapability.STATIONARY, listOf(
        ReactionBeat(FaceExpression.SCARED, "I'm backing away in my imagination."),
        ReactionBeat(FaceExpression.SUSPICIOUS, "My imagination would like more room.")
    )),
    ReactionVariant(FoodReaction.FREEZE_AND_INSPECT, 10, PerformanceCapability.STATIONARY, listOf(
        ReactionBeat(FaceExpression.TARGET_LOCK, "Nobody move. Especially me."),
        ReactionBeat(FaceExpression.SCANNING, "Time for a very serious stare.")
    ))
)

private val wall = listOf(
    ReactionBeat(FaceExpression.SCANNING, "Simulated wall inspection. Imaginary scan complete."),
    ReactionBeat(FaceExpression.CURIOUS, "Why would a wall be that flat?"),
    ReactionBeat(FaceExpression.CONFUSED, "Wait. Is standing still its whole job?"),
    ReactionBeat(FaceExpression.SUSPICIOUS, "It hasn't offered an explanation."),
    ReactionBeat(FaceExpression.PARANOID, "What if it's been listening the whole time?"),
    ReactionBeat(FaceExpression.DEEP_THINKING, "I need to think about this.")
)
