package com.overthinker.bot.core

class MoodManager {
    private var anxiousTurnsRemaining = 0
    private var confidentTurnsRemaining = 0
    private var previousDecision: String? = null
    private var currentEmotion = "IDLE"

    fun resolve(candidate: String, decision: String): String {
        val resolved = when {
            candidate == "SLEEPING" -> "IDLE"
            candidate == "REGRETTING" && previousDecision == null -> "CONFUSED"
            confidentTurnsRemaining > 0 && candidate in setOf("IDLE", "THINKING", "CURIOUS") -> {
                confidentTurnsRemaining -= 1
                "CONFIDENT"
            }
            anxiousTurnsRemaining > 0 && candidate in setOf("IDLE", "THINKING", "CURIOUS") -> {
                anxiousTurnsRemaining -= 1
                "ANXIOUS"
            }
            else -> candidate
        }
        currentEmotion = resolved
        if (candidate == "ANXIOUS") anxiousTurnsRemaining = MAX_ANXIOUS_CONTINUITY_TURNS
        if (candidate == "CONFIDENT") {
            confidentTurnsRemaining = MAX_CONFIDENT_CONTINUITY_TURNS
            anxiousTurnsRemaining = 0
        }
        if (decision != "DO_NOTHING") previousDecision = decision
        return resolved
    }

    fun reset() {
        anxiousTurnsRemaining = 0
        confidentTurnsRemaining = 0
        previousDecision = null
        currentEmotion = "IDLE"
    }

    fun currentEmotion(fallback: String): String =
        currentEmotion.takeIf { it != "IDLE" } ?: fallback

    companion object {
        private const val MAX_ANXIOUS_CONTINUITY_TURNS = 2
        private const val MAX_CONFIDENT_CONTINUITY_TURNS = 1
    }
}
