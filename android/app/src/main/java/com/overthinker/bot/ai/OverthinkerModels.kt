package com.overthinker.bot.ai

import com.google.gson.annotations.SerializedName
import com.overthinker.bot.behaviour.FoodPerformance

data class GeminiTurn(
    val role: String,
    val text: String
)

data class InteractionRequest(
    val history: List<GeminiTurn>
)

data class OverthinkerResponse(
    @SerializedName("scan_id") val scanId: String,
    val emotion: String,
    val thoughts: List<String>,
    val reason: String,
    val outcome: String,
    val decision: String,
    val commitment: String,
    val confidence: Double,
    @SerializedName("blocked_by") val blockedBy: String?,
    val speech: String,
    @SerializedName("inner_monologue") val innerMonologue: String,
    val performance: FoodPerformance? = null
)

class InvalidOverthinkerResponse(message: String) : Exception(message)

data class RepeatState(
    val repeatCount: Int,
    val previousCommand: String?
)
