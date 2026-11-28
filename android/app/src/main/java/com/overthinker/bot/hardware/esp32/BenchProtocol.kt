package com.overthinker.bot.hardware.esp32

import com.google.gson.annotations.SerializedName
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

enum class ShiverPattern { LATERAL, ROTATIONAL }

enum class BenchAction {
    PANIC_SHIVER, FORWARD, BACKWARD, STRAFE_LEFT, STRAFE_RIGHT,
    ROTATE_CLOCKWISE, ROTATE_ANTICLOCKWISE, HEARTBEAT, CANCEL, STOP
}

data class BenchParameters(
    val pattern: ShiverPattern = ShiverPattern.LATERAL,
    val intensity: Int = 1,
    val pulseMs: Int = 140,
    val neutralMs: Int = 40,
    val durationMs: Int = 240
) {
    fun valid(shiver: Boolean): Boolean = intensity in 1..3 && if (shiver) {
        pulseMs in 120..160 && pulseMs % 20 == 0 &&
            neutralMs in 20..40 && neutralMs % 20 == 0
    } else durationMs in 120..600
}

internal const val BENCH_LEASE_MS = 350
internal const val SHIVER_LEASE_MS = 750

internal class BenchTarget(val url: HttpUrl, val token: String, val deviceId: String?) {
    companion object {
        fun create(address: String, token: String, deviceId: String? = null): BenchTarget? {
            val trimmed = address.trim()
            if (!trimmed.matches(Regex("[A-Za-z0-9.-]+(?::[0-9]{1,5})?")) ||
                !token.matches(Regex("[!-~]{16,127}"))
            ) return null
            return "http://$trimmed/".toHttpUrlOrNull()?.let { BenchTarget(it, token, deviceId) }
        }
    }
}

internal data class BenchRequest(
    @SerializedName("request_id") val requestId: String,
    val action: BenchAction,
    val boot: Long? = null,
    val sequence: Long? = null,
    @SerializedName("expires_at_ms") val expiresAtMs: Long? = null,
    @SerializedName("lease_ms") val leaseMs: Int? = null,
    val pattern: ShiverPattern? = null,
    val intensity: Int? = null,
    @SerializedName("pulse_ms") val pulseMs: Int? = null,
    @SerializedName("neutral_ms") val neutralMs: Int? = null,
    @SerializedName("duration_ms") val durationMs: Int? = null,
    val heartbeat: Long? = null,
    val version: Int = 1
) {
    companion object {
        fun start(id: String, action: BenchAction, status: BenchTelemetry, p: BenchParameters) =
            BenchRequest(
                id, action, status.boot, status.sequence, status.uptimeMs + 700,
                if (action == BenchAction.PANIC_SHIVER) SHIVER_LEASE_MS else BENCH_LEASE_MS,
                p.pattern, p.intensity, p.pulseMs, p.neutralMs,
                if (action == BenchAction.PANIC_SHIVER) null else p.durationMs
            )
    }
}

data class BenchTelemetry(
    val version: Int,
    val firmware: String,
    @SerializedName("request_id") val requestId: String,
    val accepted: Boolean,
    val reason: String,
    val ready: Boolean,
    val boot: Long,
    val sequence: Long,
    @SerializedName("uptime_ms") val uptimeMs: Long,
    val rssi: Int,
    @SerializedName("free_heap") val freeHeap: Int,
    val active: Boolean,
    @SerializedName("active_command") val activeCommand: String,
    val pattern: String,
    val cycles: Int,
    @SerializedName("completed_cycles") val completedCycles: Long,
    @SerializedName("motor_neutral") val motorNeutral: Boolean,
    @SerializedName("watchdog_stops") val watchdogStops: Long,
    @SerializedName("lease_remaining_ms") val leaseRemainingMs: Int,
    @SerializedName("last_request_id") val lastRequestId: String,
    val result: String,
    @SerializedName("stop_result") val stopResult: String,
    @SerializedName("device_id") val deviceId: String = "",
    @SerializedName("duration_ms") val durationMs: Int = 0,
    @SerializedName("elapsed_ms") val elapsedMs: Long = 0,
    val intensity: Int = 0,
    @SerializedName("rear_distance_cm") val rearDistanceCm: Int = -1,
    @SerializedName("rear_sensor_valid") val rearSensorValid: Boolean = false,
    @SerializedName("rear_wall_detected") val rearWallDetected: Boolean = false,
    @SerializedName("rear_sensor_age_ms") val rearSensorAgeMs: Long = -1,
    @SerializedName("rear_sensor_error") val rearSensorError: String = "UNAVAILABLE",
    @SerializedName("rear_wall_threshold_cm") val rearWallThresholdCm: Int = 35,
    @SerializedName("wall_approach_enabled") val wallApproachEnabled: Boolean = false,
    @SerializedName("watchdog_armed") val watchdogArmed: Boolean = false
)
