package com.overthinker.bot

import com.overthinker.bot.ui.FaceExpression
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
        assertEquals(45, poses.distinct().size)
    }
}
