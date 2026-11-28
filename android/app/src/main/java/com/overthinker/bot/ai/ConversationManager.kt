package com.overthinker.bot.ai

import com.google.gson.Gson
import com.google.gson.JsonNull
import java.util.Locale

class ConversationManager(
    private val maximumExchanges: Int = 8
) {
    private val gson = Gson()
    private val turns = mutableListOf<GeminiTurn>()
    private var pendingRequest: InteractionRequest? = null

    val history: List<GeminiTurn>
        get() = turns.toList()

    fun begin(input: String): InteractionRequest {
        require(input.isNotBlank()) { "Conversation input cannot be blank." }
        pendingRequest?.let { pending ->
            if (pending.history.lastOrNull()?.text == input) return pending
            if (turns.lastOrNull()?.role == USER_ROLE) turns.removeAt(turns.lastIndex)
        }

        while (turns.size >= maximumExchanges * 2) {
            repeat(minOf(2, turns.size)) { turns.removeAt(0) }
        }
        turns += GeminiTurn(USER_ROLE, input)
        return InteractionRequest(turns.toList()).also { request ->
            pendingRequest = request
        }
    }

    fun retry(): InteractionRequest? = pendingRequest

    fun cancelPending() {
        if (pendingRequest != null && turns.lastOrNull()?.role == USER_ROLE) {
            turns.removeAt(turns.lastIndex)
        }
        pendingRequest = null
    }

    fun complete(response: OverthinkerResponse) {
        check(pendingRequest != null) { "There is no pending Gemini turn to complete." }
        val text = if (response.performance == null) {
            gson.toJson(response)
        } else {
            gson.toJsonTree(response).asJsonObject.apply {
                FoodPerformanceContract.derivedFields.forEach { remove(it) }
                add("blocked_by", JsonNull.INSTANCE)
            }.toString()
        }
        turns += GeminiTurn(MODEL_ROLE, text)
        pendingRequest = null
    }

    fun clear() {
        turns.clear()
        pendingRequest = null
    }

    companion object {
        const val USER_ROLE = "user"
        const val MODEL_ROLE = "model"
    }
}

class CommandRepeatTracker {
    private var previousNormalized: String? = null
    private var previousRaw: String? = null
    private var repeatCount = 0

    fun record(command: String): RepeatState {
        val normalized = command.lowercase(Locale.ROOT)
            .replace(Regex("[^\\p{L}\\p{N}\\s]"), " ")
            .trim()
            .replace(Regex("\\s+"), " ")
        val previous = previousRaw
        if (normalized.isNotEmpty() && normalized == previousNormalized) {
            repeatCount += 1
        } else {
            repeatCount = 0
        }
        previousNormalized = normalized
        previousRaw = command.trim()
        return RepeatState(repeatCount, previous)
    }
}
