package com.overthinker.bot.ai

import android.util.Log
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.overthinker.bot.BuildConfig
import com.overthinker.bot.behaviour.FoodTopic
import com.overthinker.bot.core.RobotContext
import com.overthinker.bot.core.SupervisorDecision
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class GeminiApiException(message: String) : Exception(message)

class GeminiApiClient(
    private val apiKey: String = BuildConfig.GEMINI_API_KEY,
    private val model: String = MODEL_ID,
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .callTimeout(60, TimeUnit.SECONDS)
        .build(),
    private val waitBeforeRetry: suspend (Long) -> Unit = { delay(it) },
    private val jitterMillis: (Long) -> Long = { maximum ->
        if (maximum == 0L) 0L else Random.nextLong(maximum + 1)
    },
    private val logHttpFailure: (Int, String) -> Unit = { status, details ->
        Log.w(LOG_TAG, "Gemini HTTP $status: $details")
    }
) {
    suspend fun generate(
        requestHistory: List<GeminiTurn>,
        expectedScanId: String,
        supervisor: SupervisorDecision,
        context: RobotContext,
        expectedFood: FoodTopic? = null
    ): OverthinkerResponse = withContext(Dispatchers.IO) {
        if (apiKey.isBlank()) {
            throw GeminiApiException(
                "Gemini API key is missing. Add GEMINI_API_KEY to the project's local.properties."
            )
        }
        if (requestHistory.isEmpty() || requestHistory.last().role != ConversationManager.USER_ROLE) {
            throw GeminiApiException("There is no current user message to send.")
        }

        val requestJson = JsonObject().apply {
            addProperty("model", model)
            addProperty("store", false)
            addProperty(
                "system_instruction",
                if (expectedFood == null) OverthinkerSystemPrompt.text
                else OverthinkerSystemPrompt.text + "\n\n" + FoodPerformanceContract.instruction
            )
            add("input", interactionHistory(requestHistory))
            add("generation_config", JsonObject().apply {
                addProperty("temperature", 0.8)
                addProperty("max_output_tokens", if (expectedFood == null) 500 else 950)
                addProperty("thinking_level", THINKING_LEVEL)
            })
            add("response_format", JsonObject().apply {
                addProperty("type", "text")
                addProperty("mime_type", "application/json")
                add("schema", responseSchema(expectedFood))
            })
        }

        val request = Request.Builder()
            .url(INTERACTIONS_ENDPOINT)
            .addHeader("x-goog-api-key", apiKey)
            .addHeader("Content-Type", "application/json")
            .post(requestJson.toString().toRequestBody(JSON_MEDIA_TYPE))
            .build()

        val responseText = executeWithRetries(request, redactResponseBody = expectedFood != null)

        val root = try {
            JsonParser.parseString(responseText)
        } catch (_: RuntimeException) {
            throw GeminiApiException("Gemini returned an unreadable Interactions API response.")
        }
        if (!root.isJsonObject) {
            throw GeminiApiException("Gemini returned an unexpected Interactions API response.")
        }
        val outputText = extractOutputText(root.asJsonObject)
            ?: throw GeminiApiException("Gemini returned no text output.")

        val scanUsable = context.scan?.let { it.valid && !it.stale } == true
        OverthinkerResponseValidator.parseAndValidate(
            json = outputText,
            expectedScanId = expectedScanId,
            allowedActions = supervisor.allowedActions,
            scanUsable = scanUsable,
            expectedFood = expectedFood
        )
    }

    private suspend fun executeWithRetries(request: Request, redactResponseBody: Boolean): String {
        var retries = 0
        while (true) {
            val result = httpClient.newCall(request).await().use { response ->
                val body = response.body?.string().orEmpty()
                if (response.isSuccessful) {
                    return body
                }

                val safeBody = if (redactResponseBody) "" else body
                val details = safeErrorDetails(response.code, safeBody)
                logHttpFailure(response.code, details)
                if (!isRetryableStatus(response.code) || retries >= MAX_RETRIES) {
                    if (response.code == HTTP_SERVICE_UNAVAILABLE) {
                        throw GeminiApiException(SERVICE_UNAVAILABLE_MESSAGE)
                    }
                    throw apiError(response.code, safeBody)
                }

                val baseDelay = RETRY_DELAYS_MILLIS[retries]
                val maximumJitter = baseDelay / 4
                val jitter = jitterMillis(maximumJitter).coerceIn(0L, maximumJitter)
                baseDelay + jitter
            }

            retries += 1
            waitBeforeRetry(result)
        }
    }

    private fun safeErrorDetails(statusCode: Int, responseBody: String): String {
        val errorObject = runCatching {
            val parsed = JsonParser.parseString(responseBody)
            val root = when {
                parsed.isJsonObject -> parsed.asJsonObject
                parsed.isJsonArray -> parsed.asJsonArray.firstOrNull()
                    ?.takeIf { it.isJsonObject }?.asJsonObject
                else -> null
            }
            root?.get("error")?.takeIf { it.isJsonObject }?.asJsonObject ?: root
        }.getOrNull()
        val status = textValue(errorObject?.get("status"))
        val message = textValue(errorObject?.get("message"))
            ?.replace(apiKey, "[redacted]")
            ?.replace(Regex("\\s+"), " ")
            ?.take(MAX_LOG_DETAIL_LENGTH)
        return listOfNotNull(status, message?.takeIf(String::isNotBlank))
            .joinToString(": ")
            .ifBlank { "No safe error details provided (HTTP $statusCode)." }
    }

    private fun isRetryableStatus(statusCode: Int): Boolean =
        statusCode == HTTP_REQUEST_TIMEOUT ||
            statusCode == HTTP_TOO_MANY_REQUESTS ||
            statusCode in 500..599

    private fun interactionHistory(history: List<GeminiTurn>): JsonArray =
        JsonArray().apply {
            history.forEach { turn ->
                add(JsonObject().apply {
                    addProperty(
                        "type",
                        if (turn.role == ConversationManager.USER_ROLE) "user_input" else "model_output"
                    )
                    add("content", JsonArray().apply {
                        add(JsonObject().apply {
                            addProperty("type", "text")
                            addProperty("text", turn.text)
                        })
                    })
                })
            }
        }

    private fun extractOutputText(root: JsonObject): String? {
        val interaction = root.get("interaction")
            ?.takeIf { it.isJsonObject }
            ?.asJsonObject
            ?: root
        textValue(interaction.get("output_text"))
            ?.takeIf { it.isNotBlank() }
            ?.let { return it }

        interaction.get("outputs")?.takeIf { it.isJsonArray }?.asJsonArray?.let { outputs ->
            val text = outputs.mapNotNull { item ->
                item.takeIf { it.isJsonObject }?.asJsonObject
                    ?.takeIf { it.get("type")?.asString == "text" }
                    ?.let { textValue(it.get("text")) }
            }.joinToString("")
            if (text.isNotBlank()) return text
        }

        interaction.get("steps")?.takeIf { it.isJsonArray }?.asJsonArray?.lastOrNull { step ->
            step.isJsonObject && step.asJsonObject.get("type")?.asString == "model_output"
        }?.asJsonObject?.get("content")?.takeIf { it.isJsonArray }?.asJsonArray?.let { content ->
            val text = content.mapNotNull { item ->
                item.takeIf { it.isJsonObject }?.asJsonObject
                    ?.takeIf { it.get("type")?.asString == "text" }
                    ?.let { textValue(it.get("text")) }
            }.joinToString("")
            if (text.isNotBlank()) return text
        }
        return null
    }

    private fun textValue(value: JsonElement?): String? =
        value?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString

    private fun responseSchema(food: FoodTopic?): JsonObject = JsonObject().apply {
        addProperty("type", "object")
        add("properties", JsonObject().apply {
            add("scan_id", stringProperty())
            add("emotion", enumProperty(listOf(
                "IDLE", "CURIOUS", "THINKING", "ANXIOUS", "CONFIDENT",
                "CONFUSED", "REGRETTING", "EXCITED", "SLEEPING"
            )))
            add("thoughts", JsonObject().apply {
                addProperty("type", "array")
                add("items", stringProperty())
            })
            add("reason", stringProperty())
            add("outcome", enumProperty(listOf("PROCEED", "HESITATE", "RECONSIDER", "REFUSE", "CONVERSE")))
            add("decision", enumProperty(listOf("STOP", "FORWARD", "BACKWARD", "LEFT", "RIGHT", "DO_NOTHING")))
            add("commitment", enumProperty(listOf("SHORT", "NORMAL", "LONG")))
            add("confidence", JsonObject().apply { addProperty("type", "number") })
            add("blocked_by", JsonObject().apply {
                addProperty("type", "string")
                addProperty("nullable", true)
                add("enum", JsonArray().apply {
                    listOf("OBSTACLE", "STALE_SCAN", "UNSUPPORTED_ACTION", "UNSAFE_REQUEST")
                        .forEach(::add)
                })
            })
            add("speech", stringProperty())
            add("inner_monologue", stringProperty())
        })
        add("required", JsonArray().apply {
            listOf(
                "scan_id", "emotion", "thoughts", "reason", "outcome", "decision",
                "commitment", "confidence", "blocked_by", "speech", "inner_monologue"
            ).forEach(::add)
        })
        add("propertyOrdering", JsonArray().apply {
            listOf(
                "scan_id", "emotion", "thoughts", "reason", "outcome", "decision",
                "commitment", "confidence", "blocked_by", "speech", "inner_monologue"
            ).forEach(::add)
        })
        if (food != null) {
            val properties = getAsJsonObject("properties")
            FoodPerformanceContract.derivedFields.forEach { properties.remove(it) }
            properties.add("outcome", enumProperty(listOf("CONVERSE")))
            properties.add("decision", enumProperty(listOf("DO_NOTHING")))
            properties.add("blocked_by", JsonObject().apply { addProperty("type", "null") })
            properties.add("performance", FoodPerformanceContract.schema(food))
            add("required", JsonArray().apply { properties.keySet().forEach(::add) })
            remove("propertyOrdering")
        }

    }

    private fun stringProperty() = JsonObject().apply { addProperty("type", "string") }

    private fun enumProperty(values: List<String>) = JsonObject().apply {
        addProperty("type", "string")
        add("enum", JsonArray().apply { values.forEach(::add) })
    }

    private fun apiError(statusCode: Int, responseBody: String): GeminiApiException = when (statusCode) {
        400 -> {
            val errorObject = runCatching {
                val parsed = JsonParser.parseString(responseBody)
                val root = when {
                    parsed.isJsonObject -> parsed.asJsonObject
                    parsed.isJsonArray -> parsed.asJsonArray.firstOrNull()
                        ?.takeIf { it.isJsonObject }?.asJsonObject
                    else -> null
                }
                root?.get("error")?.takeIf { it.isJsonObject }?.asJsonObject ?: root
            }.getOrNull()
            val detail = textValue(errorObject?.get("message"))
                ?.replace(apiKey, "[redacted]")
                ?.replace(Regex("\\s+"), " ")
                ?.take(300)
                ?.takeIf { it.isNotBlank() }
            val isInvalidKey = errorObject?.get("status")?.let(::textValue) == "INVALID_ARGUMENT" &&
                detail?.contains("API key", ignoreCase = true) == true
            if (isInvalidKey) {
                GeminiApiException(
                    "Gemini API key is invalid. Replace GEMINI_API_KEY with an active key from Google AI Studio."
                )
            } else {
                GeminiApiException(detail ?: "Gemini rejected the request. Check the model and request format.")
            }
        }
        401 -> GeminiApiException("Gemini API key was rejected. Verify the key in local.properties.")
        403 -> GeminiApiException("Gemini API access is forbidden for this key or Google project.")
        404 -> GeminiApiException(
            "The requested Gemini model or Interactions API endpoint is unavailable; no fallback model was used."
        )
        429 -> GeminiApiException("Gemini rate limit reached. Wait briefly, then retry.")
        in 500..599 -> GeminiApiException("Gemini is temporarily unavailable (HTTP $statusCode).")
        else -> GeminiApiException("Gemini request failed (HTTP $statusCode).")
    }

    private suspend fun Call.await(): Response = suspendCancellableCoroutine { continuation ->
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) {
                    continuation.resumeWithException(
                        IOException("Gemini network request failed or timed out.", e)
                    )
                }
            }

            override fun onResponse(call: Call, response: Response) {
                if (continuation.isActive) continuation.resume(response) else response.close()
            }
        })
        continuation.invokeOnCancellation { cancel() }
    }

    companion object {
        const val MODEL_ID = "gemini-3.5-flash-lite"
        const val INTERACTIONS_ENDPOINT = "https://generativelanguage.googleapis.com/v1beta/interactions"
        const val SERVICE_UNAVAILABLE_MESSAGE =
            "Well, I was ready to think. Unfortunately, the other brain is currently unavailable."
        private const val LOG_TAG = "GeminiApiClient"
        private const val THINKING_LEVEL = "minimal"
        private const val HTTP_SERVICE_UNAVAILABLE = 503
        private const val HTTP_REQUEST_TIMEOUT = 408
        private const val HTTP_TOO_MANY_REQUESTS = 429
        private const val MAX_RETRIES = 3
        private const val MAX_LOG_DETAIL_LENGTH = 180
        private val RETRY_DELAYS_MILLIS = longArrayOf(2_000, 5_000, 10_000)
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
