package com.overthinker.bot.speech

internal enum class PlaybackState {
    IDLE, SPEAKING_MAIN, PAUSING, SPEAKING_MONOLOGUE, COMPLETED, ERROR
}

internal class PlaybackCue(val onFinished: (Boolean) -> Unit)

/** Called on the same thread for submissions, engine callbacks and scheduled work. */
internal class ResponseSpeechSequencer(
    private val speak: (text: String, utteranceId: String, flush: Boolean) -> Boolean,
    private val stopPlayback: () -> Unit,
    private val schedule: (delayMillis: Long, action: () -> Unit) -> Unit,
    private val cancelScheduled: () -> Unit,
    private val log: (String) -> Unit = {},
    private val onBusyChanged: (Boolean) -> Unit = {}
) {
    var state = PlaybackState.IDLE
        private set
    val isPlaybackBusy: Boolean
        get() = state == PlaybackState.SPEAKING_MAIN ||
            state == PlaybackState.PAUSING || state == PlaybackState.SPEAKING_MONOLOGUE

    private var generation = 0L
    private var lastResponseId: Long? = null
    private var activeResponseId: Long? = null
    private var activeUtteranceId: String? = null
    private var monologue: String? = null
    private var theatrical = false
    private var cue: PlaybackCue? = null

    fun speakResponse(responseId: Long?, speech: String, innerMonologue: String? = null) {
        if (responseId != null) {
            if (lastResponseId?.let { responseId <= it } == true) return
            lastResponseId = responseId
        }
        interrupt()
        activeResponseId = responseId
        val main = speech.trim()
        monologue = innerMonologue?.trim()?.takeIf(String::isNotEmpty)
        report("mainLength=${main.length} monologueLength=${monologue?.length ?: 0}")
        val fallback = monologue
        when {
            main.isNotEmpty() -> submit(main, isMain = true)
            fallback != null -> {
                monologue = null
                submit(fallback, isMain = false)
            }
            else -> transition(PlaybackState.COMPLETED)
        }
    }

    fun onUtteranceStart(id: String): Boolean {
        if (!isCurrentUtterance(id)) return false
        report("started utterance=$id")
        return true
    }

    fun speakCue(text: String, callbacks: PlaybackCue) {
        interrupt()
        cue = callbacks
        submit(text, isMain = true)
    }

    fun cancelCue(callbacks: PlaybackCue) {
        if (cue === callbacks) interrupt()
    }

    fun trySpeakTheatrical(text: String): Boolean {
        if (isPlaybackBusy || text.isBlank()) return false
        generation += 1
        activeResponseId = null
        theatrical = true
        submit(text.trim(), isMain = true)
        return isPlaybackBusy
    }

    fun cancelTheatrical() {
        if (theatrical && isPlaybackBusy) interrupt()
    }

    fun onUtteranceDone(id: String): Boolean {
        if (!isCurrentUtterance(id)) return false
        report("completed utterance=$id")
        activeUtteranceId = null
        val next = monologue
        monologue = null
        if (next == null) {
            theatrical = false
            transition(PlaybackState.COMPLETED)
            finishCue(true)
        } else {
            transition(PlaybackState.PAUSING)
            val currentGeneration = generation
            schedule(500L) {
                if (generation == currentGeneration && state == PlaybackState.PAUSING) {
                    submit(next, isMain = false)
                }
            }
        }
        return true
    }

    fun onUtteranceError(id: String, errorCode: Int?): Boolean {
        if (!isCurrentUtterance(id)) return false
        report("error utterance=$id code=$errorCode")
        clearPlayback(PlaybackState.ERROR)
        return true
    }

    fun isCurrentUtterance(id: String): Boolean = id == activeUtteranceId

    fun interrupt() = clearPlayback(PlaybackState.IDLE)

    private fun clearPlayback(nextState: PlaybackState) {
        generation += 1
        activeUtteranceId = null
        monologue = null
        theatrical = false
        cancelScheduled()
        stopPlayback()
        if (state != nextState) transition(nextState)
        activeResponseId = null
        finishCue(false)
    }

    private fun finishCue(completed: Boolean) {
        val completedCue = cue
        cue = null
        completedCue?.onFinished?.invoke(completed)
    }

    private fun submit(text: String, isMain: Boolean) {
        val phase = if (isMain) "main" else "monologue"
        val id = "overthinker-$generation-$phase"
        activeUtteranceId = id
        transition(if (isMain) PlaybackState.SPEAKING_MAIN else PlaybackState.SPEAKING_MONOLOGUE)
        if (speak(text, id, isMain)) {
            report("queued utterance=$id")
        } else {
            report("enqueue failed utterance=$id")
            clearPlayback(PlaybackState.ERROR)
        }
    }

    private fun transition(nextState: PlaybackState) {
        val wasBusy = isPlaybackBusy
        state = nextState
        if (isPlaybackBusy != wasBusy) onBusyChanged(isPlaybackBusy)
        report("state=$state")
    }

    private fun report(event: String) {
        log("responseId=${activeResponseId ?: "local"} $event")
    }
}
