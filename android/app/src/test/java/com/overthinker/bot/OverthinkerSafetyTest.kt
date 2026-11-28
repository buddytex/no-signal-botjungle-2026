package com.overthinker.bot

import com.overthinker.bot.ai.CommandRepeatTracker
import com.overthinker.bot.ai.ConversationManager
import com.overthinker.bot.ai.InvalidOverthinkerResponse
import com.overthinker.bot.ai.OverthinkerResponseValidator
import com.overthinker.bot.core.PersonalityMode
import com.overthinker.bot.core.SafetySupervisor
import com.overthinker.bot.core.SimulationManager
import com.overthinker.bot.core.SimulationScenario
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class OverthinkerSafetyTest {
    private val validator = OverthinkerResponseValidator

    @Test
    fun acceptsValidStructuredResponse() {
        val response = validator.parseAndValidate(
            validJson(),
            expectedScanId = "SIM-0001",
            allowedActions = setOf("FORWARD", "STOP"),
            scanUsable = true
        )

        assertEquals("FORWARD", response.decision)
        assertEquals(0.85, response.confidence, 0.0)
    }

    @Test
    fun rejectsMissingAndUnexpectedFields() {
        assertRejected(validJson().replace("\"reason\"", "\"unexpected\""))
        assertRejected(validJson().replace("\"inner_monologue\"", "\"unexpected\""))
    }

    @Test
    fun rejectsIncompleteJsonBeforeAcceptingAnyAction() {
        assertRejected(validJson().substringBeforeLast("}"))
    }

    @Test
    fun rejectsDirectionalProposalWithoutFreshScan() {
        assertRejected(
            validJson(),
            expectedScanId = "SIM-0001",
            allowedActions = setOf("FORWARD"),
            scanUsable = false
        )
    }

    @Test
    fun rejectsActionNotAllowedBySupervisor() {
        assertRejected(
            validJson(),
            expectedScanId = "SIM-0001",
            allowedActions = setOf("STOP"),
            scanUsable = true
        )
    }

    @Test
    fun rejectsMismatchedScanAndOutOfRangeConfidence() {
        assertRejected(validJson(), expectedScanId = "SIM-0002")
        assertRejected(validJson().replace("\"confidence\":0.85", "\"confidence\":1.01"))
    }

    @Test
    fun acceptsNullAndPermittedBlockedByValues() {
        listOf("OBSTACLE", "STALE_SCAN", "UNSUPPORTED_ACTION", "UNSAFE_REQUEST").forEach { value ->
            val response = validator.parseAndValidate(
                validJson().replace("\"blocked_by\":null", "\"blocked_by\":\"$value\""),
                expectedScanId = "SIM-0001",
                allowedActions = setOf("FORWARD", "STOP"),
                scanUsable = true
            )
            assertEquals(value, response.blockedBy)
        }

        assertRejected(validJson().replace("\"blocked_by\":null", "\"blocked_by\":\"OTHER\""))
    }

    @Test
    fun rejectsTooManySpeechWordsAndWrongThoughtCount() {
        val longSpeech = (1..46).joinToString(" ") { "word" }
        assertRejected(validJson().replace("Spoken response", longSpeech))
        assertRejected(validJson().replace("\"Consideration two\"]", "\"Consideration two\",\"Consideration three\",\"Consideration four\",\"Consideration five\"]"))
    }

    @Test
    fun simulationFixturesAreExplicitAndSensorFailuresBlockDirections() {
        val simulation = SimulationManager()
        val supervisor = SafetySupervisor()
        val ahead = simulation.createContext(SimulationScenario.OBSTACLE_AHEAD, "SIM-1")
        val permissions = supervisor.evaluate("Move forward", ahead, conversationOnly = false)

        assertFalse("FORWARD" in permissions.allowedActions)
        assertTrue("FORWARD" in permissions.blockedActions)
        assertNull(simulation.createContext(SimulationScenario.NO_SENSOR_DATA, "SIM-2").scan)

        val stale = simulation.createContext(SimulationScenario.STALE_SCAN, "SIM-3")
        assertEquals(setOf("STOP"), supervisor.evaluate("Move forward", stale, false).allowedActions)
        assertEquals("STOP", supervisor.safeActionIfSensorSafetyFails(true, stale.scan))
        assertNull(supervisor.safeActionIfSensorSafetyFails(false, stale.scan))
    }

    @Test
    fun stopRequestDoesNotAuthorizeDirectionalMovement() {
        val context = SimulationManager().createContext(SimulationScenario.CLEAR_PATH, "SIM-STOP")
        val permissions = SafetySupervisor().evaluate("Stop", context, conversationOnly = false)

        assertEquals(setOf("STOP"), permissions.allowedActions)
    }

    @Test
    fun repeatedCommandsUseNormalizedExactMatch() {
        val tracker = CommandRepeatTracker()
        assertEquals(0, tracker.record("Move forward.").repeatCount)
        val repeat = tracker.record("  MOVE   FORWARD ")
        assertEquals(1, repeat.repeatCount)
        assertEquals("Move forward.", repeat.previousCommand)
        assertEquals(0, tracker.record("Turn left.").repeatCount)
    }

    @Test
    fun conversationManagerKeepsRolesAndDoesNotDuplicateRetry() {
        val manager = ConversationManager()
        val first = manager.begin("context one")
        val retried = manager.begin("context one")
        assertEquals(first.history, retried.history)
        assertEquals(1, manager.history.size)
        assertEquals("user", manager.history.single().role)
        assertNotNull(manager.retry())
    }

    @Test
    fun promptContextDoesNotInventMissingSensorValues() {
        val context = SimulationManager().createContext(SimulationScenario.NO_SENSOR_DATA, "SIM-1")
        val supervisor = SafetySupervisor()
        val prompt = supervisor.formatPromptContext(
            userMessage = "Are you conscious?",
            mode = PersonalityMode.ANALYSE,
            repeatCount = 0,
            previousCommand = null,
            robotContext = context,
            supervisor = supervisor.evaluate("Are you conscious?", context, conversationOnly = false)
        )

        assertTrue(prompt.contains("SIMULATION CONTEXT"))
        assertTrue(prompt.contains("distances: UNKNOWN"))
        assertFalse(prompt.contains("battery"))
    }

    private fun assertRejected(
        json: String,
        expectedScanId: String = "SIM-0001",
        allowedActions: Set<String> = setOf("FORWARD", "STOP"),
        scanUsable: Boolean = true
    ) {
        try {
            validator.parseAndValidate(json, expectedScanId, allowedActions, scanUsable)
            fail("Expected malformed or unsafe response to be rejected.")
        } catch (_: InvalidOverthinkerResponse) {
            // Expected validation failure.
        }
    }

    private fun validJson(): String = """
        {
          "scan_id":"SIM-0001",
          "emotion":"THINKING",
          "thoughts":["Consideration one","Consideration two"],
          "reason":"Engineering explanation",
          "outcome":"PROCEED",
          "decision":"FORWARD",
          "commitment":"SHORT",
          "confidence":0.85,
          "blocked_by":null,
          "speech":"Spoken response",
          "inner_monologue":"Private thought"
        }
    """.trimIndent()
}
