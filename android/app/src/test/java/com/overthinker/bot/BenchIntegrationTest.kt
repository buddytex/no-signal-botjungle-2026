package com.overthinker.bot

import com.google.gson.Gson
import com.overthinker.bot.hardware.esp32.BenchPairing
import com.overthinker.bot.hardware.esp32.BenchPairingStore
import com.overthinker.bot.hardware.esp32.BenchAuthenticationException
import com.overthinker.bot.ui.FaceExpression
import com.overthinker.bot.ui.OverthinkerExpressionEngine
import com.google.gson.JsonParser
import com.overthinker.bot.hardware.esp32.BenchAction
import com.overthinker.bot.hardware.esp32.BenchParameters
import com.overthinker.bot.hardware.esp32.BenchPhase
import com.overthinker.bot.hardware.esp32.BenchRequest
import com.overthinker.bot.hardware.esp32.BenchTarget
import com.overthinker.bot.hardware.esp32.BenchTelemetry
import com.overthinker.bot.hardware.esp32.BenchTransport
import com.overthinker.bot.hardware.esp32.Esp32HttpClient
import com.overthinker.bot.hardware.esp32.PanicDemoController
import com.overthinker.bot.hardware.sensors.WallHeading
import com.overthinker.bot.hardware.sensors.projectedChassisHeading
import com.overthinker.bot.speech.SpeechSettingsState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test

class BenchIntegrationTest {
    @Test
    fun requestSerializesProtocolLimitsAndExpiry() {
        val request = BenchRequest.start("demo-1", BenchAction.PANIC_SHIVER, status, BenchParameters())
        val json = JsonParser.parseString(Gson().toJson(request)).asJsonObject
        assertEquals("PANIC_SHIVER", json["action"].asString)
        assertEquals("demo-1", json["request_id"].asString)
        assertEquals(1, json["version"].asInt)
        assertEquals(750, json["lease_ms"].asInt)
        assertEquals(1700, json["expires_at_ms"].asInt)
        assertFalse(json.has("duration_ms"))
        assertFalse(json.has("cycles"))
        assertFalse(BenchParameters(pulseMs = 180).valid(true))
        assertFalse(json.has("pwm"))
        assertFalse(BenchParameters(neutralMs = 0).valid(true))
        assertNull(BenchTarget.create("http://192.168.0.1/unsafe", token))
        assertThrows(IOException::class.java) { Esp32HttpClient().decode("{\"version\":1}") }
    }

    @Test
    fun telemetryAddsRearSensorFieldsWithoutBreakingProtocolV1Readers() {
        val legacy = JsonParser.parseString(Gson().toJson(status)).asJsonObject.apply {
            remove("rear_distance_cm")
            remove("rear_sensor_valid")
            remove("rear_wall_detected")
            remove("rear_sensor_age_ms")
            remove("rear_sensor_error")
            remove("rear_wall_threshold_cm")
            remove("wall_approach_enabled")
            remove("watchdog_armed")
        }
        val decoded = Esp32HttpClient().decode(legacy.toString())
        assertEquals(-1, decoded.rearDistanceCm)
        assertFalse(decoded.rearSensorValid)
        assertFalse(decoded.rearWallDetected)
        assertEquals("UNAVAILABLE", decoded.rearSensorError)
        assertFalse(decoded.wallApproachEnabled)
        assertFalse(decoded.watchdogArmed)

        legacy.addProperty("rear_sensor_valid", "invalid")
        assertThrows(IOException::class.java) { Esp32HttpClient().decode(legacy.toString()) }

        val current = status.copy(
            rearDistanceCm = 42,
            rearSensorValid = true,
            rearWallDetected = false,
            rearSensorAgeMs = 120,
            rearSensorError = "OK",
            rearWallThresholdCm = 35,
            watchdogArmed = true
        )
        val currentDecoded = Esp32HttpClient().decode(Gson().toJson(current))
        assertEquals(42, currentDecoded.rearDistanceCm)
        assertTrue(currentDecoded.rearSensorValid)
        assertEquals(120, currentDecoded.rearSensorAgeMs)
        assertEquals("OK", currentDecoded.rearSensorError)
        assertTrue(currentDecoded.watchdogArmed)
    }

    @Test
    fun demoRequiresConfirmationAndUsesOneStartThenLease() = runBlocking {
        val owner = Job()
        val commands = mutableListOf<BenchAction>()
        var remembered = ""
        val transport = fake { request ->
            commands += request.action
            status.copy(
                requestId = request.requestId,
                lastRequestId = request.requestId,
                active = request.action != BenchAction.STOP,
                elapsedMs = if (request.action == BenchAction.HEARTBEAT) 12_000 else 0,
                result = if (request.action == BenchAction.STOP) "STOPPED" else "ACTIVE",
                stopResult = if (request.action == BenchAction.STOP) "NEUTRAL" else "NONE"
            )
        }
        val controller = PanicDemoController(
            CoroutineScope(coroutineContext + owner), transport, "", { remembered = it }, { _, _ -> }
        )
        try {
            controller.setForeground(true)
            controller.connect("192.168.1.2", token)
            withTimeout(2000) { controller.state.first { it.connected } }
            assertEquals("192.168.1.2", remembered)
            assertFalse(controller.start(BenchAction.PANIC_SHIVER, BenchParameters(), false))
            assertTrue(commands.isEmpty())
            assertTrue(controller.start(BenchAction.PANIC_SHIVER, BenchParameters(), true))
            assertEquals(BenchPhase.STARTING, controller.state.value.phase)
            withTimeout(2000) { controller.state.first { (it.telemetry?.elapsedMs ?: 0) >= 12_000 } }
            assertEquals(BenchPhase.SHIVERING, controller.state.value.phase)
            assertFalse(controller.start(BenchAction.PANIC_SHIVER, BenchParameters(), true))
            assertTrue(controller.requestStop())
            withTimeout(2000) { controller.state.first { it.phase == BenchPhase.RECOVERING } }
            assertEquals(1, commands.count { it == BenchAction.PANIC_SHIVER })
            assertTrue(commands.count { it == BenchAction.HEARTBEAT } >= 2)
            assertEquals(BenchAction.STOP, commands.last())
        } finally {
            owner.cancel()
        }
    }

    @Test
    fun wallSequenceUsesOneStartAndRenewalsWithFreshHeading() = runBlocking {
        val owner = Job()
        val commands = mutableListOf<BenchRequest>()
        val ready = status.copy(wallSequenceVersion = 1, wallApproachEnabled = true,
            rearRangeOperational = true, wallReadyReason = "READY", rearSensorValid = false)
        val transport = object : BenchTransport {
            override suspend fun status(target: BenchTarget) = ready
            override suspend fun command(target: BenchTarget, command: BenchRequest): BenchTelemetry {
                commands += command
                val started = command.action == BenchAction.WALL_DEMO
                return ready.copy(
                    requestId = command.requestId, lastRequestId = command.requestId,
                    active = started, autoPhase = if (started) "REVERSE_TO_FIRST_WALL" else "FIRST_WALL_NOT_FOUND",
                    motorNeutral = !started, result = if (started) "ACTIVE" else "FIRST_WALL_NOT_FOUND"
                )
            }
        }
        var heading: WallHeading? = null
        val controller = PanicDemoController(CoroutineScope(coroutineContext + owner), transport,
            "", {}, { _, _ -> }, readWallHeading = { heading })
        try {
            controller.setForeground(true)
            controller.connect("192.168.1.2", token)
            withTimeout(2000) { controller.state.first { it.connected } }
            assertFalse(controller.start(BenchAction.WALL_DEMO, BenchParameters(), true))
            assertTrue(commands.isEmpty())
            heading = WallHeading(350_000, 27)
            assertTrue(controller.start(BenchAction.WALL_DEMO, BenchParameters(), true))
            withTimeout(2000) { controller.state.first { it.phase == BenchPhase.RECOVERING } }
            assertEquals(listOf(BenchAction.WALL_DEMO, BenchAction.HEARTBEAT), commands.map { it.action })
            assertTrue(commands.all { it.yawMilliDegrees == 350_000 && it.yawAgeMs == 27 })
            assertEquals(350, commands.first().leaseMs)
            assertTrue(controller.state.value.telemetry?.motorNeutral == true)
            assertFalse(controller.state.value.telemetry?.firstWallFound ?: true)
        } finally {
            owner.cancel()
        }
    }

    @Test
    fun mountedPhoneHeadingUsesHorizontalProjectionAndWrapsClockwise() {
        assertEquals(0, projectedChassisHeading(0f, 1f))
        assertEquals(90_000, projectedChassisHeading(1f, 0f))
        assertEquals(270_000, projectedChassisHeading(-1f, 0f))
        assertNull(projectedChassisHeading(.05f, .1f))
    }

    @Test
    fun timeoutAttemptsStopAndReportsFailureWhenStopIsUnconfirmed() = runBlocking {
        val owner = Job()
        val commands = mutableListOf<BenchAction>()
        val transport = fake { request ->
            commands += request.action
            throw IOException("test timeout")
        }
        val controller = PanicDemoController(
            CoroutineScope(coroutineContext + owner), transport, "", {}, { _, _ -> }
        )
        try {
            controller.setForeground(true)
            controller.connect("192.168.1.2", token)
            withTimeout(2000) { controller.state.first { it.connected } }
            assertTrue(controller.start(BenchAction.PANIC_SHIVER, BenchParameters(), true))
            withTimeout(2000) { controller.state.first { it.lastStop == "Physical stop could not be confirmed." } }
            assertEquals(listOf(BenchAction.PANIC_SHIVER, BenchAction.STOP), commands)
        } finally {
            owner.cancel()
        }
    }

    @Test
    fun losingForegroundCancelsPendingCommandAndSendsIndependentStop() = runBlocking {
        val owner = Job()
        val commands = mutableListOf<BenchAction>()
        val transport = fake { request ->
            commands += request.action
            if (request.action != BenchAction.STOP) awaitCancellation()
            status.copy(requestId = request.requestId, stopResult = "NEUTRAL")
        }
        val controller = PanicDemoController(
            CoroutineScope(coroutineContext + owner), transport, "", {}, { _, _ -> }
        )
        try {
            controller.setForeground(true)
            controller.connect("192.168.1.2", token)
            withTimeout(2000) { controller.state.first { it.connected } }
            assertTrue(controller.start(BenchAction.PANIC_SHIVER, BenchParameters(), true))
            kotlinx.coroutines.yield()
            controller.setForeground(false)
            withTimeout(2000) { controller.state.first { it.lastStop == "ESP32 acknowledged neutral PWM." } }
            assertEquals(listOf(BenchAction.PANIC_SHIVER, BenchAction.STOP), commands)
            assertFalse(controller.start(BenchAction.PANIC_SHIVER, BenchParameters(), true))
        } finally {
            owner.cancel()
        }
    }

    @Test
    fun pairingIsRestoredOnControllerRestartAndForgetDisablesReconnect() = runBlocking {
        var saved: BenchPairing? = null
        val store = object : BenchPairingStore {
            override fun load() = saved
            override fun save(pairing: BenchPairing) { saved = pairing }
            override fun forget() { saved = null }
        }
        var receivedId: String? = null
        val transport = object : BenchTransport {
            override suspend fun status(target: BenchTarget): BenchTelemetry {
                receivedId = target.deviceId
                return status
            }
            override suspend fun command(target: BenchTarget, command: BenchRequest): BenchTelemetry =
                error("Pairing must not send movement")
        }
        val first = Job()
        val second = Job()
        try {
            val old = PanicDemoController(CoroutineScope(coroutineContext + first), transport, "", {}, { _, _ -> }, store)
            old.setForeground(true)
            old.connect("192.168.1.2", token)
            withTimeout(2500) { old.state.first { it.connected } }
            assertEquals(status.deviceId, saved?.deviceId)
            first.cancel()
            val restored = PanicDemoController(CoroutineScope(coroutineContext + second), transport, "", {}, { _, _ -> }, store)
            restored.restore()
            restored.setForeground(true)
            withTimeout(2500) { restored.state.first { it.connected && it.autoConnect } }
            assertEquals(status.deviceId, receivedId)
            restored.forgetDevice()
            assertFalse(restored.state.value.connected)
            assertFalse(restored.start(BenchAction.PANIC_SHIVER, BenchParameters(), true))
        } finally {
            first.cancel()
            second.cancel()
        }
    }

    @Test
    fun wrongCredentialStopsRetryAndCannotAuthorizeMotion() = runBlocking {
        val owner = Job()
        val transport = object : BenchTransport {
            override suspend fun status(target: BenchTarget): BenchTelemetry = throw BenchAuthenticationException()
            override suspend fun command(target: BenchTarget, command: BenchRequest): BenchTelemetry =
                error("Failed authentication must not send movement")
        }
        val controller = PanicDemoController(CoroutineScope(coroutineContext + owner), transport, "", {}, { _, _ -> })
        try {
            controller.setForeground(true)
            controller.connect("192.168.1.2", token)
            withTimeout(2000) { controller.state.first { it.authenticationFailed } }
            assertFalse(controller.state.value.connected)
            assertFalse(controller.start(BenchAction.PANIC_SHIVER, BenchParameters(), true))
        } finally {
            owner.cancel()
        }
    }

    @Test
    fun runningPanicUsesDedicatedShiverUntilStopOrSafetyOverride() {
        val engine = OverthinkerExpressionEngine
        assertEquals(FaceExpression.PANIC, engine.benchFace(false, BenchPhase.STARTING, true))
        assertEquals(FaceExpression.SHIVERING, engine.benchFace(false, BenchPhase.SHIVERING, true))
        assertEquals(FaceExpression.ALERT, engine.benchFace(false, BenchPhase.STOPPING, true))
        assertEquals(FaceExpression.RECOVERING, engine.benchFace(false, BenchPhase.RECOVERING, true))
        assertEquals(FaceExpression.IDLE, engine.benchFace(false, BenchPhase.IDLE, true))
        assertNull(engine.benchFace(false, BenchPhase.IDLE, false))
        assertEquals(FaceExpression.ALERT, engine.benchFace(true, BenchPhase.SHIVERING, true))
    }

    @Test
    fun panicKeepsShiveringFaceWhileTtsIsSpeaking() {
        val speech = SpeechSettingsState(isSpeaking = true)
        val face = OverthinkerExpressionEngine.priorityFace(
            safetyAlert = false,
            phase = BenchPhase.SHIVERING,
            panicDemo = true,
            performance = FaceExpression.PANIC
        )
        assertTrue(speech.isSpeaking)
        assertEquals(FaceExpression.SHIVERING, face)
    }

    private fun fake(send: suspend (BenchRequest) -> BenchTelemetry) = object : BenchTransport {
        override suspend fun status(target: BenchTarget) = status
        override suspend fun command(target: BenchTarget, command: BenchRequest) = send(command)
    }

    private companion object {
        const val token = "unit-test-placeholder"
        val status = BenchTelemetry(
            1, "bench-v1", "", true, "STATUS", true, 12, 2, 1000,
            -40, 20000, false, "STOP", "NONE", 0, 0, true, 0, 0, "", "IDLE", "NONE", deviceId = "aabbccddeeff"
        )
    }
}
