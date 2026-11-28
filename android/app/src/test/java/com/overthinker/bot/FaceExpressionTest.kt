package com.overthinker.bot

import com.overthinker.bot.ui.FaceExpression
import com.overthinker.bot.ui.faceMouthOpening
import com.overthinker.bot.ui.shiverMouthPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FaceExpressionTest {
    @Test
    fun existingRobotEmotionsKeepTheirVisualMapping() {
        listOf(
            "IDLE", "CURIOUS", "THINKING", "ANXIOUS", "CONFIDENT",
            "CONFUSED", "REGRETTING", "EXCITED", "SLEEPING"
        ).forEach { emotion ->
            assertEquals(emotion, FaceExpression.fromEmotion(emotion).name)
        }
        assertEquals(FaceExpression.IDLE, FaceExpression.fromEmotion("UNKNOWN"))
    }

    @Test
    fun sampleMessagesTriggerOnlyTheIntendedLocalExpression() {
        assertEquals(FaceExpression.THINKING, FaceExpression.forMessage("Move forward."))
        assertEquals(FaceExpression.SUSPICIOUS, FaceExpression.forMessage("Are you sure?"))
        assertEquals(FaceExpression.ANNOYED, FaceExpression.forMessage("You are useless."))
        assertEquals(FaceExpression.PROUD, FaceExpression.forMessage("Good job!"))
        assertEquals(FaceExpression.CURIOUS, FaceExpression.forMessage("What are you doing?"))
        assertNull(FaceExpression.forMessage("Stop"))
        assertNull(FaceExpression.forMessage("The good jobless rate"))
    }

    @Test
    fun everyExpressionHasADifferentEyePose() {
        val poses = FaceExpression.entries.map {
            listOf(it.left, it.right, it.gazeX, it.gazeY, it.tilt, it.pupil)
        }
        assertEquals(46, poses.distinct().size)
    }

    @Test
    fun shiveringMouthKeepsAlternatingPeaksWhileOscillating() {
        val initial = shiverMouthPoint(3, 0f)
        val shifted = shiverMouthPoint(3, .02f)
        assertTrue(initial.x != shifted.x && initial.y != shifted.y)

        repeat(60) { frame ->
            val points = (0..8).map { shiverMouthPoint(it, frame / 60f) }
            assertTrue(points.zipWithNext().all { (left, right) -> left.x < right.x })
            for (index in 1..7) {
                val y = points[index].y
                val before = points[index - 1].y
                val after = points[index + 1].y
                assertTrue(if (index % 2 == 0) y > before && y > after else y < before && y < after)
            }
        }
        val wrapped = shiverMouthPoint(3, 60f)
        assertEquals(initial.x, wrapped.x, .0001f)
        assertEquals(initial.y, wrapped.y, .0001f)
    }

    @Test
    fun mouthShapeIsSelectedOnlyByExpressionAndNotTtsState() {
        val emotionalExpression = FaceExpression.PANIC
        val shiveringExpression = FaceExpression.SHIVERING
        val ttsSpeakingStates = listOf(false, true, false, true)

        assertEquals(1.3f, faceMouthOpening(emotionalExpression), 0f)
        assertEquals(1.3f, faceMouthOpening(emotionalExpression), 0f)
        assertTrue(ttsSpeakingStates.all { faceMouthOpening(shiveringExpression) == .8f })
        assertEquals(FaceExpression.SHIVERING, shiveringExpression)
    }

}
