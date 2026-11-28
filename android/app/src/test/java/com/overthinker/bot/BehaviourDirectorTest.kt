package com.overthinker.bot

import com.overthinker.bot.behaviour.BehaviourDirector
import com.overthinker.bot.behaviour.FoodExpression
import com.overthinker.bot.behaviour.FoodNarrationBeat
import com.overthinker.bot.behaviour.FoodPerformance
import com.overthinker.bot.behaviour.FoodReaction
import com.overthinker.bot.behaviour.FoodTopic
import com.overthinker.bot.behaviour.FoodCategory
import com.overthinker.bot.behaviour.PerformancePhase
import com.overthinker.bot.behaviour.PerformanceSpeech
import com.overthinker.bot.behaviour.ReactionIntensity
import com.overthinker.bot.ui.FaceExpression
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BehaviourDirectorTest {
    @Test
    fun selectedExpressionAndSpeechBeatRemainOwnedByPerformanceDuringTts() = runBlocking {
        val scope = CoroutineScope(Dispatchers.Unconfined + Job())
        val enteredSpeech = CompletableDeferred<Unit>()
        val finishSpeech = CompletableDeferred<Boolean>()
        val director = BehaviourDirector(
            scope = scope,
            wait = { duration ->
                if (duration != 350L && duration != 450L) delay(duration)
            }
        )
        director.setSpeech(PerformanceSpeech { _, _ ->
            enteredSpeech.complete(Unit)
            finishSpeech.await()
        })
        try {
            val id = checkNotNull(director.begin(FoodTopic("apple", FoodCategory.FRUIT)))
            director.perform(id, performance())
            enteredSpeech.await()
            assertEquals(PerformancePhase.RESPONSE, director.state.value.phase)
            assertEquals(FaceExpression.PANIC, director.state.value.expression)
            assertEquals("This is an alarming apple.", director.state.value.speechBeat)

            finishSpeech.complete(true)
            withTimeoutForDirector { director.state.value.expression == FaceExpression.CONFUSED }
            assertEquals(PerformancePhase.RESPONSE, director.state.value.phase)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun cancellationStopsActiveAndQueuedBeatsAndIgnoresLateSpeechCompletion() = runBlocking {
        val scope = CoroutineScope(Dispatchers.Unconfined + Job())
        val enteredSpeech = CompletableDeferred<Unit>()
        val lateCompletion = CompletableDeferred<Boolean>()
        val director = BehaviourDirector(
            scope = scope,
            wait = { duration ->
                if (duration != 350L && duration != 450L) delay(duration)
            }
        )
        director.setSpeech(PerformanceSpeech { _, _ ->
            enteredSpeech.complete(Unit)
            withContext(NonCancellable) { lateCompletion.await() }
        })
        try {
            val id = checkNotNull(director.begin(FoodTopic("apple", FoodCategory.FRUIT)))
            director.perform(id, performance())
            enteredSpeech.await()
            director.cancel()
            assertEquals(PerformancePhase.IDLE, director.state.value.phase)

            lateCompletion.complete(true)
            yield()
            assertEquals(PerformancePhase.IDLE, director.state.value.phase)
            assertEquals("IDLE", director.state.value.behaviorStatus)
            assertFalse(director.state.value.active)
        } finally {
            scope.cancel()
        }
    }

    private fun performance() = FoodPerformance(
        topic = FoodTopic("apple", FoodCategory.FRUIT),
        premise = "An alarming apple.",
        conclusion = "The apple has a suspicious agenda.",
        beats = listOf(
            FoodNarrationBeat(FoodExpression.PANIC, "This is an alarming apple."),
            FoodNarrationBeat(FoodExpression.CONFUSED, "It may be an ordinary apple.")
        ),
        primaryEmotion = FoodExpression.PANIC,
        reaction = FoodReaction.PANIC,
        intensity = ReactionIntensity.LOW,
        closing = "I remain suspicious."
    )

    private suspend fun withTimeoutForDirector(condition: () -> Boolean) {
        repeat(100) {
            if (condition()) return
            yield()
            delay(10)
        }
        assertTrue("Director did not advance to the next beat", condition())
    }
}
