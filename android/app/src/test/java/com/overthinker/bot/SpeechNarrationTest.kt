package com.overthinker.bot

import com.overthinker.bot.ai.OverthinkerResponseValidator
import com.overthinker.bot.speech.PlaybackState
import com.overthinker.bot.speech.ResponseSpeechSequencer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechNarrationTest {
    @Test
    fun mainFlushesFirstAndMonologueAddsOnlyAfterMainDoneAndPause() {
        val playback = FakePlayback()
        playback.sequencer.speakResponse(1, "Main reply.", "Inner thought.")
        val main = playback.utterances.single()
        assertEquals("Main reply.", main.text)
        assertTrue(main.flush)
        assertTrue(playback.sequencer.onUtteranceStart(main.id))
        assertNull(playback.scheduled)
        assertFalse(playback.sequencer.onUtteranceDone("unrelated"))
        assertEquals(1, playback.utterances.size)

        assertTrue(playback.sequencer.onUtteranceDone(main.id))
        assertFalse(playback.sequencer.onUtteranceDone(main.id))
        assertEquals(PlaybackState.PAUSING, playback.sequencer.state)
        assertEquals(500L, playback.delay)
        assertEquals(1, playback.utterances.size)
        playback.runScheduled()

        val monologue = playback.utterances.last()
        assertEquals("Inner thought.", monologue.text)
        assertFalse(monologue.flush)
        assertNotEquals(main.id, monologue.id)
        assertTrue(playback.sequencer.onUtteranceStart(monologue.id))
        assertTrue(playback.sequencer.onUtteranceDone(monologue.id))
        assertEquals(PlaybackState.COMPLETED, playback.sequencer.state)
        assertNull(playback.scheduled)
    }

    @Test
    fun blankMonologueIsSkipped() {
        val playback = FakePlayback()
        playback.sequencer.speakResponse(1, "Main.", "  ")
        playback.completeLast()
        assertEquals(PlaybackState.COMPLETED, playback.sequencer.state)
        assertNull(playback.scheduled)
    }

    @Test
    fun absentMonologueIsSkipped() {
        val playback = FakePlayback()
        playback.sequencer.speakResponse(1, "Main.")
        playback.completeLast()
        assertEquals(PlaybackState.COMPLETED, playback.sequencer.state)
        assertNull(playback.scheduled)
    }

    @Test
    fun monologueStillPlaysWhenValidatedMainSpeechIsBlank() {
        val playback = FakePlayback()
        playback.sequencer.speakResponse(1, " ", "Inner thought.")
        assertEquals("Inner thought.", playback.utterances.single().text)
        playback.completeLast()
        assertEquals(PlaybackState.COMPLETED, playback.sequencer.state)
    }

    @Test
    fun validatedResponseKeepsMonologueAndOnlyDialogueIsSubmitted() {
        val response = OverthinkerResponseValidator.parseAndValidate(
            json = """
                {
                  "scan_id":"SIM-1", "emotion":"CURIOUS",
                  "thoughts":["Observation", "Suspicion", "Absurd connection", "Escalation"],
                  "reason":"Big revelation", "outcome":"CONVERSE", "decision":"DO_NOTHING",
                  "commitment":"SHORT", "confidence":0.9, "blocked_by":null,
                  "speech":"Main reply.", "inner_monologue":"Inner thought."
                }
            """.trimIndent(),
            expectedScanId = "SIM-1",
            allowedActions = emptySet(),
            scanUsable = false
        )
        val playback = FakePlayback()
        playback.sequencer.speakResponse(1, response.speech, response.innerMonologue)
        playback.completeLast()
        playback.runScheduled()
        assertEquals(listOf("Main reply.", "Inner thought."), playback.utterances.map { it.text })
    }

    @Test
    fun reemittedResponseDoesNotReplayDuringOrAfterPlayback() {
        val playback = FakePlayback()
        repeat(2) { playback.sequencer.speakResponse(3, "Main.", "Inner.") }
        playback.completeLast()
        playback.runScheduled()
        playback.completeLast()
        playback.sequencer.speakResponse(3, "Main.", "Inner.")
        playback.sequencer.speakResponse(2, "Stale.", "Stale thought.")
        assertEquals(listOf("Main.", "Inner."), playback.utterances.map { it.text })
    }

    @Test
    fun newerResponseCancelsPausedMonologueAndIgnoresLateWork() {
        val playback = FakePlayback()
        playback.sequencer.speakResponse(1, "Old.", "Old thought.")
        val oldId = playback.utterances.single().id
        playback.completeLast()
        val staleAction = checkNotNull(playback.scheduled)
        val previousStops = playback.stops
        playback.sequencer.speakResponse(2, "New.", "New thought.")
        assertEquals(previousStops + 1, playback.stops)
        assertNull(playback.scheduled)
        staleAction()
        assertFalse(playback.sequencer.onUtteranceDone(oldId))
        playback.completeLast()
        playback.runScheduled()
        assertEquals(listOf("Old.", "New.", "New thought."), playback.utterances.map { it.text })
    }

    @Test
    fun callbackErrorClearsPlaybackWithoutRetry() {
        val playback = FakePlayback()
        playback.sequencer.speakResponse(1, "Main.", "Inner.")
        val id = playback.utterances.single().id
        assertTrue(playback.sequencer.onUtteranceError(id, -3))
        assertFalse(playback.sequencer.onUtteranceError(id, -3))
        assertFalse(playback.sequencer.onUtteranceDone(id))
        assertEquals(PlaybackState.ERROR, playback.sequencer.state)
        assertNull(playback.scheduled)
        assertEquals(1, playback.utterances.size)
    }

    @Test
    fun enqueueFailureDoesNotRetry() {
        val playback = FakePlayback()
        playback.acceptUtterances = false
        playback.sequencer.speakResponse(1, "Main.", "Inner.")
        assertEquals(PlaybackState.ERROR, playback.sequencer.state)
        assertNull(playback.scheduled)
        assertEquals(1, playback.utterances.size)
    }

    @Test
    fun lifecycleStopCancelsThePauseWithoutReplayingTheResponse() {
        val playback = FakePlayback()
        playback.sequencer.speakResponse(1, "Main.", "Inner.")
        playback.completeLast()
        val staleAction = checkNotNull(playback.scheduled)
        playback.sequencer.interrupt()
        staleAction()
        playback.sequencer.speakResponse(1, "Main.", "Inner.")
        assertEquals(PlaybackState.IDLE, playback.sequencer.state)
        assertEquals(1, playback.utterances.size)
    }

    private data class Utterance(val text: String, val id: String, val flush: Boolean)

    private class FakePlayback {
        val utterances = mutableListOf<Utterance>()
        var acceptUtterances = true
        var stops = 0
        var delay: Long? = null
        var scheduled: (() -> Unit)? = null
        val sequencer = ResponseSpeechSequencer(
            speak = { text, id, flush ->
                utterances += Utterance(text, id, flush)
                acceptUtterances
            },
            stopPlayback = { stops++ },
            schedule = { milliseconds, action ->
                delay = milliseconds
                scheduled = action
            },
            cancelScheduled = { scheduled = null }
        )

        fun completeLast() {
            assertTrue(sequencer.onUtteranceDone(utterances.last().id))
        }

        fun runScheduled() {
            val action = checkNotNull(scheduled)
            scheduled = null
            action()
        }
    }
}
