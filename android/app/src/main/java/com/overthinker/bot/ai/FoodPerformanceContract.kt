package com.overthinker.bot.ai

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.overthinker.bot.behaviour.FoodExpression
import com.overthinker.bot.behaviour.FoodNarrationBeat
import com.overthinker.bot.behaviour.FoodPerformance
import com.overthinker.bot.behaviour.FoodReaction
import com.overthinker.bot.behaviour.FoodTopic
import com.overthinker.bot.behaviour.ReactionIntensity

internal object FoodPerformanceContract {
    val derivedFields = setOf("reason", "speech", "inner_monologue")
    private val fields = setOf("topic", "premise", "conclusion", "beats", "primary_emotion", "reaction", "intensity", "closing")
    private val topicFields = setOf("name", "category")
    private val beatFields = setOf("expression", "text")
    private val expressions = FoodExpression.entries.map { it.name }

    fun parse(value: JsonElement?, expected: FoodTopic): FoodPerformance {
        val food = exactObject(value, fields)
        val topic = exactObject(food.get("topic"), topicFields)
        if (topic.line("name", 60) != expected.name || topic.line("category", 20) != expected.category.name) {
            invalid("Food performance topic did not match the locally recognized food.")
        }
        val beats = food.get("beats").takeIf { it.isJsonArray }?.asJsonArray
            ?: invalid("Food narration beats must be an array.")
        if (beats.size() !in 2..5) invalid("Food narration requires two to five beats.")
        val narration = beats.map { value ->
            val beat = exactObject(value, beatFields)
            FoodNarrationBeat(beat.choice("expression"), beat.line("text", 155, 22))
        }
        if (narration.map { it.text.lowercase().trimEnd('.', '!', '?') }.toSet().size != narration.size) {
            invalid("Food narration repeats a beat.")
        }
        val closing = food.line("closing", 120, 16)
        if (narration.any { it.text.trimEnd('.', '!', '?').equals(closing.trimEnd('.', '!', '?'), ignoreCase = true) }) {
            invalid("Food performance closing repeats a narration beat.")
        }
        return FoodPerformance(
            expected, food.line("premise", 180), food.line("conclusion", 200), narration,
            food.choice("primary_emotion"), food.choice("reaction"), food.choice("intensity"), closing
        )
    }

    fun schema(topic: FoodTopic): JsonObject = record(
        "topic" to record("name" to string(listOf(topic.name)), "category" to string(listOf(topic.category.name))),
        "premise" to string(),
        "conclusion" to string(),
        "beats" to JsonObject().apply {
            addProperty("type", "array")
            add("items", record("expression" to string(), "text" to string()))
        },
        "primary_emotion" to string(expressions),
        "reaction" to string(FoodReaction.entries.map { it.name }),
        "intensity" to string(ReactionIntensity.entries.map { it.name }),
        "closing" to string()
    )

    val instruction = """
        FINAL OUTPUT CONTRACT FOR FOOD PERFORMANCE
        Use the supplied JSON schema in place of the earlier output contract.
        Echo scan_id. Set outcome to CONVERSE, decision to DO_NOTHING, and blocked_by to null.
        The server schema supplies the exact topic.name and topic.category to echo.
        Give four short display-only thoughts. The fictional performance.conclusion is the fifth stage.
        Write a short absurd premise and a context-specific fictional conclusion. Use simple, natural English.
        Write 2 to 5 different short narration beats of at most 22 words each.
        The penultimate beat is the main spoken punchline. The last is a brief inner-monologue aside.
        Any earlier beats build to the punchline. Do not read the displayed thoughts.
        Beat expression names must be one of: ${expressions.joinToString()}.
        Write a fresh closing line of at most 16 words for an explicitly imaginary wall scene.
        Return audience-facing fiction. Reaction and intensity are theatrical cues. Never include hardware instructions or sensor claims.
    """.trimIndent()

    private fun exactObject(value: JsonElement?, keys: Set<String>): JsonObject =
        value?.takeIf { it.isJsonObject }?.asJsonObject?.takeIf { it.keySet() == keys }
            ?: invalid("Food performance contains missing or unsupported fields.")

    private inline fun <reified T : Enum<T>> JsonObject.choice(key: String): T =
        enumValues<T>().firstOrNull { it.name == line(key, 28) }
            ?: invalid("Food performance contains an unknown $key.")

    private fun JsonObject.line(key: String, max: Int, words: Int = max): String {
        val value = get(key).takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
            ?: invalid("Food performance $key must be text.")
        if (value.isBlank() || value != value.trim() || value.length > max ||
            value.any(Char::isISOControl) || value.split(Regex("\\s+")).size > words
        ) invalid("Food performance $key is empty, malformed or too long.")
        return value
    }

    private fun record(vararg entries: Pair<String, JsonObject>) = JsonObject().apply {
        addProperty("type", "object")
        add("properties", JsonObject().apply { entries.forEach { (name, schema) -> add(name, schema) } })
        add("required", JsonArray().apply { entries.forEach { (name, _) -> add(name) } })
    }

    private fun string(values: List<String> = emptyList()) = JsonObject().apply {
        addProperty("type", "string")
        if (values.isNotEmpty()) add("enum", JsonArray().apply { values.forEach(::add) })
    }

    private fun invalid(message: String): Nothing = throw InvalidOverthinkerResponse(message)
}
