package com.overthinker.bot.behaviour

import com.google.gson.annotations.SerializedName

enum class FoodExpression {
    CURIOUS, THINKING, CONFUSED, SUSPICIOUS, ANXIOUS, SHOCKED,
    PANIC, TERRIFIED, PARANOID, CONFIDENT, AMUSED, OVERTHINKING
}

enum class FoodReaction { PANIC, OPERATION, PARANOID_INSPECTION, CONFUSION, RETREAT, FREEZE_AND_INSPECT }

enum class ReactionIntensity { LOW, MEDIUM, HIGH }

data class FoodNarrationBeat(val expression: FoodExpression, val text: String)

data class FoodPerformance(
    val topic: FoodTopic,
    val premise: String,
    val conclusion: String,
    val beats: List<FoodNarrationBeat>,
    @SerializedName("primary_emotion") val primaryEmotion: FoodExpression,
    val reaction: FoodReaction,
    val intensity: ReactionIntensity,
    val closing: String
)
