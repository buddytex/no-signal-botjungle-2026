package com.overthinker.bot.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.ArrayDeque

enum class SafetyEventType {
    APP_STARTUP,
    STATE_TRANSITION,
    DATA_SOURCE_CHANGED,
    LIDAR_CONNECTED,
    LIDAR_DISCONNECTED,
    ESP32_CONNECTED,
    ESP32_DISCONNECTED,
    INVALID_SCAN,
    STALE_SCAN,
    GEMINI_REQUEST_STARTED,
    GEMINI_RESPONSE_RECEIVED,
    GEMINI_REQUEST_FAILED,
    RESPONSE_VALIDATED,
    RESPONSE_REJECTED,
    ACTION_PROPOSED,
    SAFETY_APPROVED,
    SAFETY_REJECTED,
    ESP32_COMMAND_SENT,
    ESP32_ACKNOWLEDGED,
    COMMAND_TIMEOUT,
    COMMAND_INVALIDATED,
    STOP_REQUESTED,
    EMERGENCY_STOP,
    FAULT_RECOVERY
}

data class SafetyEvent(
    val monotonicTimestampMillis: Long,
    val type: SafetyEventType,
    val detail: String,
    val scanId: String? = null,
    val source: DataSource? = null,
    val commandSequence: Long? = null,
    val validationReason: String? = null
)

class SafetyEventLogger(
    private val maximumEvents: Int = DEFAULT_MAXIMUM_EVENTS,
    private val monotonicClock: () -> Long = { System.nanoTime() / NANOS_PER_MILLISECOND }
) {
    init {
        require(maximumEvents > 0)
    }

    private val events = ArrayDeque<SafetyEvent>()
    private val _latestEvents = MutableStateFlow<List<SafetyEvent>>(emptyList())
    val latestEvents: StateFlow<List<SafetyEvent>> = _latestEvents.asStateFlow()

    @Synchronized
    fun record(
        type: SafetyEventType,
        detail: String,
        scanId: String? = null,
        source: DataSource? = null,
        commandSequence: Long? = null,
        validationReason: String? = null
    ) {
        events.addLast(
            SafetyEvent(
                monotonicTimestampMillis = monotonicClock(),
                type = type,
                detail = detail.replace(Regex("\\s+"), " ").take(MAX_DETAIL_LENGTH),
                scanId = scanId,
                source = source,
                commandSequence = commandSequence,
                validationReason = validationReason
            )
        )
        while (events.size > maximumEvents) events.removeFirst()
        _latestEvents.value = events.toList().asReversed()
    }

    fun exportText(): String = latestEvents.value.asReversed().joinToString(
        separator = "\n",
        postfix = if (latestEvents.value.isEmpty()) "" else "\n"
    ) { event ->
        listOfNotNull(
            "t=${event.monotonicTimestampMillis}",
            event.type.name,
            "source=${event.source?.name ?: "UNKNOWN"}",
            event.scanId?.let { "scan=$it" },
            event.commandSequence?.let { "seq=$it" },
            "detail=${event.detail}",
            event.validationReason?.let { "reason=$it" }
        ).joinToString(" ")
    }

    companion object {
        const val DEFAULT_MAXIMUM_EVENTS = 200
        private const val MAX_DETAIL_LENGTH = 240
        private const val NANOS_PER_MILLISECOND = 1_000_000L
    }
}
