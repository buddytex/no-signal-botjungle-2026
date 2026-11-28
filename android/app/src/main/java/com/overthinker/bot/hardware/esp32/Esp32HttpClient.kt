package com.overthinker.bot.hardware.esp32

import com.google.gson.Gson
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Dns
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import java.net.Inet4Address
import java.net.InetAddress
import java.net.Proxy
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

internal class BenchAuthenticationException : IOException("ESP32 authentication failed")

internal fun benchProof(token: String, message: String): String =
    Mac.getInstance("HmacSHA256").apply {
        init(SecretKeySpec(token.toByteArray(), "HmacSHA256"))
    }.doFinal(message.toByteArray()).joinToString("") { "%02x".format(it.toInt() and 0xff) }

internal interface BenchTransport {
    suspend fun status(target: BenchTarget): BenchTelemetry
    suspend fun command(target: BenchTarget, command: BenchRequest): BenchTelemetry
}

internal class Esp32HttpClient : BenchTransport {
    private val gson = Gson()
    private val client = OkHttpClient.Builder()
        .proxy(Proxy.NO_PROXY)
        .dns(object : Dns {
            override fun lookup(hostname: String): List<InetAddress> =
                Dns.SYSTEM.lookup(hostname).filter { it is Inet4Address && it.isSiteLocalAddress }
                    .ifEmpty { throw UnknownHostException("ESP32 must resolve to a private IPv4 address") }
        })
        .followRedirects(false)
        .retryOnConnectionFailure(false)
        .build()
    private val json = "application/json".toMediaType()

    override suspend fun status(target: BenchTarget) = call(target, "api/v1/status", null)

    override suspend fun command(target: BenchTarget, command: BenchRequest): BenchTelemetry =
        call(target, "api/v1/command", command).also {
            if (it.requestId != command.requestId) throw IOException("ESP32 acknowledgement ID mismatch")
        }

    private suspend fun call(target: BenchTarget, path: String, command: BenchRequest?): BenchTelemetry =
        suspendCancellableCoroutine { continuation ->
            val nonce = UUID.randomUUID().toString().replace("-", "")
            val device = target.deviceId ?: "-"
            val body = command?.let(gson::toJson).orEmpty()
            val builder = Request.Builder().url(checkNotNull(target.url.resolve(path)))
                .header("X-Robot-Nonce", nonce)
                .header("X-Robot-Device", device)
                .header("X-Robot-Proof", benchProof(target.token, "req\n$nonce\n/$path\n$device\n$body"))
            if (command != null) builder.post(body.toRequestBody(json))
            val call = client.newCall(builder.build())
            val timeoutMs = when (command?.action) {
                BenchAction.HEARTBEAT -> 450L
                BenchAction.STOP -> 850L
                null -> 700L
                else -> 550L
            }
            call.timeout().timeout(timeoutMs, TimeUnit.MILLISECONDS)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    continuation.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    val result = runCatching {
                        response.use {
                            if (it.code == 401 || it.code == 403) throw BenchAuthenticationException()
                            if (!it.isSuccessful) throw IOException("ESP32 HTTP ${it.code}")
                            val source = it.body?.source() ?: throw IOException("Empty ESP32 response")
                            if (source.request(2049)) throw IOException("Oversized ESP32 response")
                            val payload = source.readUtf8()
                            val expected = benchProof(target.token, "res\n$nonce\n$payload")
                            val supplied = it.header("X-Robot-Proof").orEmpty()
                            if (!MessageDigest.isEqual(expected.toByteArray(), supplied.toByteArray())) {
                                throw BenchAuthenticationException()
                            }
                            decode(payload).also { telemetry ->
                                if (target.deviceId != null && target.deviceId != telemetry.deviceId) {
                                    throw BenchAuthenticationException()
                                }
                            }
                        }
                    }
                    continuation.resumeWith(result)
                }
            })
        }

    internal fun decode(body: String): BenchTelemetry {
        val objectValue = try {
            JsonParser.parseString(body).asJsonObject
        } catch (_: IllegalStateException) {
            throw IOException("Invalid ESP32 response")
        } catch (_: JsonParseException) {
            throw IOException("Invalid ESP32 response")
        }
        for (key in listOf("firmware", "request_id", "reason", "active_command", "pattern",
            "last_request_id", "result", "stop_result", "device_id")) {
            if (objectValue[key]?.takeIf { it.isJsonPrimitive }?.asJsonPrimitive?.isString != true) {
                throw IOException("Missing ESP32 text field")
            }
        }
        for (key in listOf("accepted", "active", "ready", "motor_neutral")) {
            if (objectValue[key]?.takeIf { it.isJsonPrimitive }?.asJsonPrimitive?.isBoolean != true) {
                throw IOException("Missing ESP32 state field")
            }
        }
        for (key in listOf("version", "boot", "sequence", "uptime_ms", "rssi", "free_heap",
            "cycles", "completed_cycles", "watchdog_stops", "lease_remaining_ms", "duration_ms", "elapsed_ms", "intensity")) {
            val value = objectValue[key]?.takeIf { it.isJsonPrimitive }?.asJsonPrimitive
            if (value?.isNumber != true || value.asString.toLongOrNull() == null) {
                throw IOException("Missing ESP32 numeric field")
            }
        }
        fun optionalInteger(key: String, default: Int): Int {
            val value = objectValue[key] ?: return default
            val primitive = value.takeIf { it.isJsonPrimitive }?.asJsonPrimitive
            return primitive?.takeIf { it.isNumber }?.asString?.toIntOrNull()
                ?: throw IOException("Invalid ESP32 optional numeric field")
        }
        fun optionalLong(key: String, default: Long): Long {
            val value = objectValue[key] ?: return default
            val primitive = value.takeIf { it.isJsonPrimitive }?.asJsonPrimitive
            return primitive?.takeIf { it.isNumber }?.asString?.toLongOrNull()
                ?: throw IOException("Invalid ESP32 optional numeric field")
        }
        fun optionalBoolean(key: String, default: Boolean): Boolean {
            val value = objectValue[key] ?: return default
            val primitive = value.takeIf { it.isJsonPrimitive }?.asJsonPrimitive
            return primitive?.takeIf { it.isBoolean }?.asBoolean
                ?: throw IOException("Invalid ESP32 optional state field")
        }
        fun optionalText(key: String, default: String): String {
            val value = objectValue[key] ?: return default
            val primitive = value.takeIf { it.isJsonPrimitive }?.asJsonPrimitive
            return primitive?.takeIf { it.isString }?.asString
                ?: throw IOException("Invalid ESP32 optional text field")
        }
        return gson.fromJson(objectValue, BenchTelemetry::class.java).copy(
            rearDistanceCm = optionalInteger("rear_distance_cm", -1),
            rearSensorValid = optionalBoolean("rear_sensor_valid", false),
            rearWallDetected = optionalBoolean("rear_wall_detected", false),
            rearSensorAgeMs = optionalLong("rear_sensor_age_ms", -1),
            rearSensorError = optionalText("rear_sensor_error", "UNAVAILABLE"),
            rearWallThresholdCm = optionalInteger("rear_wall_threshold_cm", 35),
            wallApproachEnabled = optionalBoolean("wall_approach_enabled", false),
            watchdogArmed = optionalBoolean("watchdog_armed", false)
        ).also {
            if (it.version != 1 || it.firmware.isBlank() || !it.deviceId.matches(Regex("[0-9a-f]{12}"))) throw IOException("Unsupported ESP32 protocol")
        }
    }
}
