package com.overthinker.bot

import com.google.gson.JsonParser
import com.overthinker.bot.ai.GeminiApiClient
import com.overthinker.bot.ai.GeminiApiException
import com.overthinker.bot.ai.OverthinkerSystemPrompt
import com.overthinker.bot.ai.GeminiTurn
import com.overthinker.bot.core.SimulationManager
import com.overthinker.bot.core.SimulationScenario
import com.overthinker.bot.core.SupervisorDecision
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class GeminiApiRetryTest {
    private val secret = "test-secret-api-key"

    @Test
    fun retries503ThreeTimesWithCappedBackoffAndJitterThenSucceeds() = runBlocking {
        val attempts = AtomicInteger()
        val delays = mutableListOf<Long>()
        val logs = mutableListOf<Pair<Int, String>>()
        val client = clientFor(
            attempts = attempts,
            statuses = listOf(503, 503, 503, 200),
            delays = delays,
            logs = logs
        )

        val result = client.generate(
            requestHistory = listOf(GeminiTurn("user", "Are you conscious?")),
            expectedScanId = "SIM-1",
            supervisor = SupervisorDecision(setOf("STOP"), emptySet(), null),
            context = SimulationManager().createContext(SimulationScenario.CLEAR_PATH, "SIM-1")
        )

        assertEquals("CONVERSE", result.outcome)
        assertEquals("Consciousness is a complicated question.", result.innerMonologue)
        assertEquals(4, attempts.get())
        assertEquals(listOf(2_100L, 5_100L, 10_100L), delays)
        assertEquals(listOf(503, 503, 503), logs.map { it.first })
        assertTrue(logs.all { it.second.contains("UNAVAILABLE") })
        assertTrue(logs.none { it.second.contains(secret) })
    }

    @Test
    fun returnsFriendlyMessageAfterThree503Retries() = runBlocking {
        val attempts = AtomicInteger()
        val delays = mutableListOf<Long>()
        val logs = mutableListOf<Pair<Int, String>>()
        val client = clientFor(
            attempts = attempts,
            statuses = listOf(503, 503, 503, 503),
            delays = delays,
            logs = logs
        )

        val error = try {
            client.generate(
                requestHistory = listOf(GeminiTurn("user", "Are you conscious?")),
                expectedScanId = "SIM-1",
                supervisor = SupervisorDecision(setOf("STOP"), emptySet(), null),
                context = SimulationManager().createContext(SimulationScenario.CLEAR_PATH, "SIM-1")
            )
            throw AssertionError("Expected Gemini to remain unavailable.")
        } catch (expected: GeminiApiException) {
            expected
        }

        assertEquals(GeminiApiClient.SERVICE_UNAVAILABLE_MESSAGE, error.message)
        assertEquals(4, attempts.get())
        assertEquals(listOf(2_100L, 5_100L, 10_100L), delays)
        assertEquals(4, logs.size)
    }

    @Test
    fun doesNotRetryAuthenticationErrorsAndDoesNotLogApiKey() = runBlocking {
        listOf(401, 403).forEach { status ->
            val attempts = AtomicInteger()
            val delays = mutableListOf<Long>()
            val logs = mutableListOf<Pair<Int, String>>()
            val client = clientFor(
                attempts = attempts,
                statuses = listOf(status, 200),
                delays = delays,
                logs = logs,
                errorMessage = "Rejected $secret"
            )

            try {
                client.generate(
                    requestHistory = listOf(GeminiTurn("user", "Are you conscious?")),
                    expectedScanId = "SIM-1",
                    supervisor = SupervisorDecision(setOf("STOP"), emptySet(), null),
                    context = SimulationManager().createContext(SimulationScenario.CLEAR_PATH, "SIM-1")
                )
                throw AssertionError("Expected authentication failure.")
            } catch (expected: GeminiApiException) {
                assertTrue(expected.message?.contains(secret) == false)
            }

            assertEquals(1, attempts.get())
            assertTrue(delays.isEmpty())
            assertEquals(status, logs.single().first)
            assertFalse(logs.single().second.contains(secret))
        }
    }

    @Test
    fun retriesOtherTemporaryStatusesWithinTheSameBoundedBackoff() = runBlocking {
        val attempts = AtomicInteger()
        val delays = mutableListOf<Long>()
        val logs = mutableListOf<Pair<Int, String>>()
        val client = clientFor(
            attempts = attempts,
            statuses = listOf(429, 502, 504, 200),
            delays = delays,
            logs = logs
        )

        client.generate(
            requestHistory = listOf(GeminiTurn("user", "Are you conscious?")),
            expectedScanId = "SIM-1",
            supervisor = SupervisorDecision(setOf("STOP"), emptySet(), null),
            context = SimulationManager().createContext(SimulationScenario.CLEAR_PATH, "SIM-1")
        )

        assertEquals(4, attempts.get())
        assertEquals(listOf(2_100L, 5_100L, 10_100L), delays)
        assertEquals(listOf(429, 502, 504), logs.map { it.first })
    }

    @Test
    fun sendsModelMinimalThinkingStoreFalseAndStructuredOutputInDocumentedRequestShape() = runBlocking {
        val attempts = AtomicInteger()
        val requestBodies = mutableListOf<String>()
        val client = clientFor(
            attempts = attempts,
            statuses = listOf(200),
            delays = mutableListOf(),
            logs = mutableListOf(),
            requestBodies = requestBodies
        )

        client.generate(
            requestHistory = listOf(GeminiTurn("user", "Are you conscious?")),
            expectedScanId = "SIM-1",
            supervisor = SupervisorDecision(setOf("STOP"), emptySet(), null),
            context = SimulationManager().createContext(SimulationScenario.CLEAR_PATH, "SIM-1")
        )

        val request = JsonParser.parseString(requestBodies.single()).asJsonObject
        assertEquals("gemini-3.5-flash-lite", GeminiApiClient.MODEL_ID)
        assertEquals(GeminiApiClient.MODEL_ID, request.get("model").asString)
        assertEquals(false, request.get("store").asBoolean)
        assertEquals(OverthinkerSystemPrompt.text, request.get("system_instruction").asString)
        assertEquals("user_input", request.getAsJsonArray("input").first().asJsonObject.get("type").asString)
        assertFalse(request.has("thinking_level"))
        assertEquals(
            "minimal",
            request.getAsJsonObject("generation_config").get("thinking_level").asString
        )
        val format = request.getAsJsonObject("response_format")
        assertEquals("text", format.get("type").asString)
        assertEquals("application/json", format.get("mime_type").asString)
        val schema = format.getAsJsonObject("schema")
        assertEquals("object", schema.get("type").asString)
        assertEquals(
            listOf(
                "scan_id", "emotion", "thoughts", "reason", "outcome", "decision",
                "commitment", "confidence", "blocked_by", "speech", "inner_monologue"
            ),
            schema.getAsJsonArray("required").map { it.asString }
        )
        assertEquals(
            listOf(
                "scan_id", "emotion", "thoughts", "reason", "outcome", "decision",
                "commitment", "confidence", "blocked_by", "speech", "inner_monologue"
            ),
            schema.getAsJsonArray("propertyOrdering").map { it.asString }
        )
        assertEquals(
            setOf(
                "scan_id", "emotion", "thoughts", "reason", "outcome", "decision",
                "commitment", "confidence", "blocked_by", "speech", "inner_monologue"
            ),
            schema.getAsJsonObject("properties").keySet()
        )
        val properties = schema.getAsJsonObject("properties")
        assertEquals(
            listOf("IDLE", "CURIOUS", "THINKING", "ANXIOUS", "CONFIDENT", "CONFUSED", "REGRETTING", "EXCITED", "SLEEPING"),
            properties.getAsJsonObject("emotion").getAsJsonArray("enum").map { it.asString }
        )
        assertEquals(
            listOf("PROCEED", "HESITATE", "RECONSIDER", "REFUSE", "CONVERSE"),
            properties.getAsJsonObject("outcome").getAsJsonArray("enum").map { it.asString }
        )
        assertEquals(
            listOf("STOP", "FORWARD", "BACKWARD", "LEFT", "RIGHT", "DO_NOTHING"),
            properties.getAsJsonObject("decision").getAsJsonArray("enum").map { it.asString }
        )
        assertEquals(
            listOf("SHORT", "NORMAL", "LONG"),
            properties.getAsJsonObject("commitment").getAsJsonArray("enum").map { it.asString }
        )
        assertEquals("array", properties.getAsJsonObject("thoughts").get("type").asString)
        assertEquals("string", properties.getAsJsonObject("thoughts").getAsJsonObject("items").get("type").asString)
        assertEquals("number", properties.getAsJsonObject("confidence").get("type").asString)
        val blockedBy = schema.getAsJsonObject("properties").getAsJsonObject("blocked_by")
        assertEquals("string", blockedBy.get("type").asString)
        assertEquals(true, blockedBy.get("nullable").asBoolean)
        assertEquals(
            listOf("OBSTACLE", "STALE_SCAN", "UNSUPPORTED_ACTION", "UNSAFE_REQUEST"),
            blockedBy.getAsJsonArray("enum").map { it.asString }
        )
        assertFalse(blockedBy.has("type") && blockedBy.get("type").isJsonArray)
        assertFalse(schema.has("additionalProperties"))
    }

    private fun clientFor(
        attempts: AtomicInteger,
        statuses: List<Int>,
        delays: MutableList<Long>,
        logs: MutableList<Pair<Int, String>>,
        errorMessage: String = "Temporarily unavailable",
        requestBodies: MutableList<String>? = null
    ): GeminiApiClient {
        val httpClient = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val requestBuffer = Buffer()
                chain.request().body?.writeTo(requestBuffer)
                requestBodies?.add(requestBuffer.readUtf8())
                val index = attempts.getAndIncrement()
                val status = statuses.getOrElse(index) { 200 }
                val body = if (status == 200) {
                    successfulResponse()
                } else {
                    """{"error":{"code":$status,"status":"UNAVAILABLE","message":"$errorMessage"}}"""
                }
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(status)
                    .message(if (status == 200) "OK" else "Unavailable")
                    .body(body.toResponseBody("application/json".toMediaTypeOrNull()))
                    .build()
            }
            .build()

        return GeminiApiClient(
            apiKey = secret,
            httpClient = httpClient,
            waitBeforeRetry = { delayMillis -> delays += delayMillis },
            jitterMillis = { maximum -> minOf(100L, maximum) },
            logHttpFailure = { status, details -> logs += status to details }
        )
    }

    private fun successfulResponse(): String = """
        {
          "id":"interaction-test",
          "object":"interaction",
          "status":"completed",
          "steps":[
            {
              "type":"model_output",
              "content":[
                {
                  "type":"text",
                  "text":"{\"scan_id\":\"SIM-1\",\"emotion\":\"CURIOUS\",\"thoughts\":[\"Consideration one\",\"Consideration two\"],\"reason\":\"This is a conversation.\",\"outcome\":\"CONVERSE\",\"decision\":\"DO_NOTHING\",\"commitment\":\"SHORT\",\"confidence\":0.9,\"blocked_by\":null,\"speech\":\"I am considering that.\",\"inner_monologue\":\"Consciousness is a complicated question.\"}"
                }
              ]
            }
          ]
        }
    """.trimIndent()
}
