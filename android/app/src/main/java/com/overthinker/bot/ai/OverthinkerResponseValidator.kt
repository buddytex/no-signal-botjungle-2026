package com.overthinker.bot.ai

import com.google.gson.Gson
import com.google.gson.JsonNull
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.overthinker.bot.behaviour.FoodTopic

object OverthinkerResponseValidator {
    private val requiredFields = setOf(
        "scan_id", "emotion", "thoughts", "reason", "outcome", "decision",
        "commitment", "confidence", "blocked_by", "speech", "inner_monologue"
    )
    private val emotions = setOf(
        "IDLE", "CURIOUS", "THINKING", "ANXIOUS", "CONFIDENT",
        "CONFUSED", "REGRETTING", "EXCITED", "SLEEPING"
    )
    private val outcomes = setOf("PROCEED", "HESITATE", "RECONSIDER", "REFUSE", "CONVERSE")
    private val decisions = setOf("STOP", "FORWARD", "BACKWARD", "LEFT", "RIGHT", "DO_NOTHING")
    private val commitments = setOf("SHORT", "NORMAL", "LONG")
    private val blockedReasons = setOf("OBSTACLE", "STALE_SCAN", "UNSUPPORTED_ACTION", "UNSAFE_REQUEST")
    private val directionalActions = setOf("FORWARD", "BACKWARD", "LEFT", "RIGHT")

    fun parseAndValidate(
        json: String,
        expectedScanId: String,
        allowedActions: Set<String>,
        scanUsable: Boolean,
        expectedFood: FoodTopic? = null
    ): OverthinkerResponse {
        val root = try {
            JsonParser.parseString(json)
        } catch (_: RuntimeException) {
            fail("Gemini returned malformed JSON.")
        }
        if (!root.isJsonObject) fail("Gemini response must be a JSON object.")

        val objectValue = root.asJsonObject
        val fields = if (expectedFood == null) requiredFields else
            requiredFields - FoodPerformanceContract.derivedFields + "performance"
        if (objectValue.keySet() != fields) {
            fail("Gemini response is missing required fields or contains unsupported fields.")
        }
        if (expectedFood != null) {
            val food = FoodPerformanceContract.parse(objectValue.get("performance"), expectedFood)
            objectValue.addProperty("reason", food.conclusion)
            objectValue.addProperty("speech", food.beats[food.beats.lastIndex - 1].text)
            objectValue.addProperty("inner_monologue", food.beats.last().text)
        }
        validateJsonTypes(objectValue)
        val response = try {
            Gson().fromJson(objectValue, OverthinkerResponse::class.java)
        } catch (_: RuntimeException) {
            fail("Gemini response could not be decoded.")
        } ?: fail("Gemini returned an empty response.")

        validate(response, expectedScanId, allowedActions, scanUsable)
        if (expectedFood != null && (response.outcome != "CONVERSE" ||
                response.decision != "DO_NOTHING" || response.blockedBy != null ||
                response.thoughts.size != 4 || response.thoughts.any { it.length > 180 })
        ) fail("Food performance must be consistent stationary dialogue.")
        return response
    }

    fun validate(
        response: OverthinkerResponse,
        expectedScanId: String,
        allowedActions: Set<String>,
        scanUsable: Boolean
    ) {
        if (response.emotion !in emotions) fail("Unknown emotion.")
        if (response.outcome !in outcomes) fail("Unknown outcome.")
        if (response.decision !in decisions) fail("Unknown decision.")
        if (response.commitment !in commitments) fail("Unknown commitment.")
        if (response.blockedBy != null && response.blockedBy !in blockedReasons) {
            fail("Unknown blocking reason.")
        }
        if (!response.confidence.isFinite() || response.confidence !in 0.0..1.0) {
            fail("Confidence is outside 0..1.")
        }
        if (response.thoughts.size !in 2..4 || response.thoughts.any(String::isBlank)) {
            fail("Expected two to four non-empty considerations.")
        }
        if (wordCount(response.speech) > 45) fail("Speech exceeds 45 words.")
        if (wordCount(response.innerMonologue) > 25) {
            fail("Inner monologue exceeds 25 words.")
        }
        if (response.scanId != expectedScanId) fail("Response refers to a different scan.")

        if (response.decision != "DO_NOTHING" && response.decision !in allowedActions) {
            fail("Gemini proposed an action not authorised by the Android supervisor.")
        }
        if (response.decision in directionalActions && !scanUsable) {
            fail("Directional proposals are forbidden without a fresh, valid scan.")
        }
        if (response.outcome == "CONVERSE" && response.decision != "DO_NOTHING") {
            fail("A conversational response cannot propose an action.")
        }
        if (response.outcome == "HESITATE" && response.decision !in setOf("DO_NOTHING", "STOP")) {
            fail("A hesitation cannot propose directional movement.")
        }
        if (response.outcome == "REFUSE" && response.decision !in setOf("DO_NOTHING", "STOP")) {
            fail("A refusal cannot propose directional movement.")
        }
    }

    private fun validateJsonTypes(json: JsonObject) {
        listOf("scan_id", "emotion", "reason", "outcome", "decision", "commitment", "speech", "inner_monologue")
            .forEach { field ->
                if (!json.get(field).isJsonPrimitive || !json.getAsJsonPrimitive(field).isString) {
                    fail("Gemini response field '$field' must be a string.")
                }
            }
        val thoughts = json.get("thoughts")
        if (!thoughts.isJsonArray || thoughts.asJsonArray.any { !it.isJsonPrimitive || !it.asJsonPrimitive.isString }) {
            fail("Gemini response field 'thoughts' must be an array of strings.")
        }
        val confidence = json.get("confidence")
        if (!confidence.isJsonPrimitive || !confidence.asJsonPrimitive.isNumber) {
            fail("Gemini response field 'confidence' must be a number.")
        }
        val blockedBy = json.get("blocked_by")
        if (blockedBy !is JsonNull && (!blockedBy.isJsonPrimitive || !blockedBy.asJsonPrimitive.isString)) {
            fail("Gemini response field 'blocked_by' must be a string or null.")
        }
    }

    private fun wordCount(value: String): Int =
        value.trim().split(Regex("\\s+")).count { it.isNotEmpty() }

    private fun fail(message: String): Nothing = throw InvalidOverthinkerResponse(message)
}
