package com.overthinker.bot.hardware.esp32

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import com.overthinker.bot.hardware.sensors.WallHeading
import java.io.IOException
import java.util.UUID

enum class BenchPhase { IDLE, STARTING, SHIVERING, WALL_RUNNING, RECOVERING, STOPPING, ERROR }

data class BenchUiState(
    val address: String = "",
    val connected: Boolean = false,
    val telemetry: BenchTelemetry? = null,
    val phase: BenchPhase = BenchPhase.IDLE,
    val message: String = "",
    val acknowledgementMs: Long? = null,
    val lastStop: String = "",
    val deviceId: String? = null,
    val autoConnect: Boolean = false,
    val authenticationFailed: Boolean = false,
    val lastConnectionMillis: Long? = null,
    val panicDemo: Boolean = false
) {
    val running get() = phase == BenchPhase.STARTING || phase == BenchPhase.SHIVERING ||
        phase == BenchPhase.WALL_RUNNING
}

internal class PanicDemoController(
    private val scope: CoroutineScope,
    private val transport: BenchTransport,
    initialAddress: String,
    private val rememberAddress: (String) -> Unit,
    private val recordStop: (Boolean, String) -> Unit,
    private val pairingStore: BenchPairingStore? = null,
    private val readWallHeading: () -> WallHeading? = { null }
) {
    private val _state = MutableStateFlow(BenchUiState(address = initialAddress))
    val state = _state.asStateFlow()
    private val storageMutex = Mutex()
    private var pairing: BenchPairing? = null
    private var restoreJob: Job? = null
    private var target: BenchTarget? = null
    private var foreground = false
    private var poll: Job? = null
    private var movement: Job? = null
    private var stop: Job? = null
    private val moving get() = _state.value.running

    fun connect(address: String, token: String) {
        if (moving || stop?.isActive == true) return
        restoreJob?.cancel()
        val saved = pairing
        val credential = token.ifBlank { saved?.token.orEmpty() }
        val configured = BenchTarget.create(address, credential, saved?.deviceId)
        if (configured == null) {
            _state.value = _state.value.copy(message = "Enter a host or IP address and a valid robot control token.")
            return
        }
        target = configured
        _state.value = BenchUiState(address = address.trim(), message = "Testing connection…",
            deviceId = saved?.deviceId, autoConnect = saved != null)
        restartPolling()
    }

    fun restore() {
        if (pairingStore == null) return
        restoreJob = scope.launch {
            try {
                val saved = storageMutex.withLock { withContext(Dispatchers.IO) { pairingStore.load() } } ?: return@launch
                val device = BenchTarget.create(saved.address, saved.token, saved.deviceId)
                    ?: throw IOException("Invalid saved pairing")
                if (!saved.deviceId.matches(Regex("[0-9a-f]{12}"))) throw IOException("Invalid saved identity")
                pairing = saved
                target = device
                _state.value = _state.value.copy(address = saved.address, deviceId = saved.deviceId,
                    autoConnect = true, message = "Automatically connecting…")
                restartPolling()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _state.value = _state.value.copy(message = "Secure pairing unavailable. Forget the device and pair again.")
            }
        }
    }

    fun forgetDevice() {
        if (moving || stop?.isActive == true) return
        restoreJob?.cancel()
        poll?.cancel()
        target = null
        pairing = null
        _state.value = BenchUiState(address = _state.value.address, message = "Device forgotten")
        scope.launch {
            try {
                storageMutex.withLock { withContext(Dispatchers.IO) { pairingStore?.forget() } }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                _state.value = _state.value.copy(message = "Secure pairing could not be fully cleared.")
            }
        }
    }

    fun networkChanged() {
        if (!moving && stop?.isActive != true && !_state.value.authenticationFailed) restartPolling()
    }

    fun setForeground(visible: Boolean) {
        foreground = visible
        if (visible) restartPolling()
        else {
            poll?.cancel()
            if (moving) requestStop()
        }
    }

    private fun restartPolling() {
        poll?.cancel()
        if (target == null || !foreground || _state.value.authenticationFailed) return
        poll = scope.launch {
            var backoff = 500L
            while (isActive) {
                var interval = 1500L
                if (!moving && stop?.isActive != true) {
                    val device = target ?: break
                    try {
                        val telemetry = transport.status(device)
                        if (target !== device) continue
                        ensureActive()
                        if (telemetry.deviceId.isBlank() ||
                            (device.deviceId != null && device.deviceId != telemetry.deviceId)) {
                            throw BenchAuthenticationException()
                        }
                        val previous = pairing
                        val address = _state.value.address
                        if (previous == null || previous.address != address || previous.token != device.token) {
                            val verified = BenchPairing(address, telemetry.deviceId, device.token)
                            if (pairingStore != null) {
                                storageMutex.withLock {
                                    withContext(Dispatchers.IO) { pairingStore.save(verified) }
                                }
                            }
                            pairing = verified
                            target = BenchTarget.create(address, device.token, telemetry.deviceId)
                            rememberAddress(address)
                        }
                        val current = _state.value
                        _state.value = current.copy(connected = true, telemetry = telemetry, autoConnect = pairing != null,
                            deviceId = telemetry.deviceId,
                            lastConnectionMillis = if (!current.connected) System.currentTimeMillis() else current.lastConnectionMillis,
                            message = if (!current.connected) "ESP32 authenticated" else current.message)
                        backoff = 500
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: BenchAuthenticationException) {
                        _state.value = _state.value.copy(connected = false, telemetry = null, authenticationFailed = true,
                            message = "ESP32 authentication failed. Check the address or replace the token.")
                        break
                    } catch (_: IOException) {
                        _state.value = _state.value.copy(connected = false, telemetry = null, message = "ESP32 disconnected")
                        interval = backoff
                        backoff = (backoff * 2).coerceAtMost(8000)
                    } catch (_: Exception) {
                        _state.value = _state.value.copy(connected = false, telemetry = null,
                            message = "Secure pairing could not be saved. Forget the device and try again.")
                        break
                    }
                }
                delay(interval)
            }
        }
    }

    fun start(action: BenchAction, parameters: BenchParameters, operatorConfirmed: Boolean): Boolean {
        val device = target ?: return false
        val current = _state.value
        if (!foreground || !operatorConfirmed || !current.connected || current.telemetry?.ready != true ||
            moving || stop?.isActive == true || !parameters.valid(action == BenchAction.PANIC_SHIVER) ||
            action in setOf(BenchAction.HEARTBEAT, BenchAction.STOP, BenchAction.CANCEL)
        ) return false
        val wall = action == BenchAction.WALL_DEMO
        if (wall && (!current.telemetry.wallDemoReady || readWallHeading() == null)) {
            val detail = if (readWallHeading() == null) "Fresh mounted-phone heading required."
                else current.telemetry.wallReadyReason ?: "Update ESP32 wall-sequence firmware."
            _state.value = current.copy(message = detail)
            return false
        }

        movement?.cancel()
        poll?.cancel()
        _state.value = current.copy(phase = BenchPhase.STARTING, message = "Requesting bench demo…",
            acknowledgementMs = null, panicDemo = action == BenchAction.PANIC_SHIVER)
        movement = scope.launch {
            val id = UUID.randomUUID().toString()
            var mayHaveStarted = false
            try {
                val status = transport.status(device)
                if (status.deviceId != device.deviceId) throw BenchAuthenticationException()
                if (!status.ready || (wall && !status.wallDemoReady)) {
                    _state.value = _state.value.copy(phase = BenchPhase.ERROR, panicDemo = false,
                        telemetry = status, message = "ESP32 is not ready · ${status.wallReadyReason ?: status.reason}")
                    return@launch
                }
                val heading = if (wall) readWallHeading() else null
                if (wall && heading == null) {
                    _state.value = _state.value.copy(phase = BenchPhase.ERROR,
                        message = "Mounted-phone heading unavailable.")
                    return@launch
                }
                val command = BenchRequest.start(id, action, status, parameters).withHeading(heading)
                val requestTime = System.nanoTime()
                mayHaveStarted = true
                var reply = transport.command(device, command)
                if (!reply.accepted) {
                    mayHaveStarted = false
                    _state.value = _state.value.copy(phase = BenchPhase.ERROR, panicDemo = false,
                        telemetry = reply, message = "ESP32 rejected the demo · ${reply.reason}")
                    return@launch
                }
                if (reply.lastRequestId != id || reply.boot != status.boot || reply.deviceId != device.deviceId) throw IOException("Wrong command state")
                val phase = if (action == BenchAction.WALL_DEMO) BenchPhase.WALL_RUNNING else BenchPhase.SHIVERING
                _state.value = _state.value.copy(phase = phase, message = "Bench demo accepted",
                    telemetry = reply, acknowledgementMs = (System.nanoTime() - requestTime) / 1_000_000)
                val renewalInterval = if (action == BenchAction.PANIC_SHIVER) 150L else 100L
                var heartbeat = 0L
                while (reply.active) {
                    val renewStart = System.nanoTime()
                    val renewal = BenchRequest(
                        id, BenchAction.HEARTBEAT, status.boot, status.sequence, heartbeat = ++heartbeat
                    ).withHeading(if (wall) readWallHeading() else null)
                    reply = transport.command(device, renewal)
                    if (reply.lastRequestId != id || reply.boot != status.boot || reply.deviceId != device.deviceId ||
                        (!reply.accepted && reply.active)) throw IOException("ESP32 lost command state")
                    if (heartbeat % 2L == 0L || !reply.active) {
                        _state.value = _state.value.copy(telemetry = reply)
                    }
                    if (reply.active) {
                        val elapsed = (System.nanoTime() - renewStart) / 1_000_000
                        delay((renewalInterval - elapsed).coerceAtLeast(0))
                    }
                }
                if (wall && reply.motorNeutral && (reply.result.startsWith("WALL_") ||
                    reply.result == "WATCHDOG")) {
                    _state.value = _state.value.copy(phase = BenchPhase.ERROR,
                        message = "${reply.result.replace('_', ' ')} · PWM neutral", telemetry = reply)
                    return@launch
                }
                val completed = reply.result == "COMPLETED" || wall &&
                    reply.result in setOf("FIRST_WALL_NOT_FOUND", "SECOND_WALL_NOT_FOUND")
                if (action == BenchAction.PANIC_SHIVER || !reply.motorNeutral || !completed) throw IOException("Demo was interrupted")
                _state.value = _state.value.copy(phase = BenchPhase.RECOVERING,
                    message = "${reply.result.replace('_', ' ')} · PWM neutral",
                    telemetry = reply)
                delay(900)
                _state.value = _state.value.copy(phase = BenchPhase.IDLE)
                delay(500)
                _state.value = _state.value.copy(panicDemo = false)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: IOException) {
                _state.value = _state.value.copy(connected = false, telemetry = null, phase = BenchPhase.ERROR, panicDemo = false,
                    message = "Demo interrupted. Physical stop is unconfirmed.")
                if (mayHaveStarted) requestStop(cancelMovement = false)
            } finally {
                restartPolling()
            }
        }
        return true
    }

    fun cancelIfMoving() {
        if (moving) requestStop()
    }

    fun requestStop(): Boolean = requestStop(cancelMovement = true)

    private fun requestStop(cancelMovement: Boolean): Boolean {
        val device = target?.takeIf { it.deviceId != null } ?: return false
        val recover = moving && _state.value.panicDemo && cancelMovement
        if (cancelMovement) movement?.cancel()
        if (stop?.isActive == true) return true
        _state.value = _state.value.copy(phase = BenchPhase.STOPPING, lastStop = "Awaiting ESP32 STOP")
        stop = scope.launch {
            var confirmed = false
            val detail = try {
                val reply = transport.command(device, BenchRequest(UUID.randomUUID().toString(), BenchAction.STOP))
                if (reply.deviceId != device.deviceId || !reply.accepted || !reply.motorNeutral || reply.active || reply.stopResult != "NEUTRAL") {
                    throw IOException("STOP was not confirmed")
                }
                _state.value = _state.value.copy(connected = true, telemetry = reply, phase = if (recover) BenchPhase.RECOVERING else BenchPhase.IDLE, panicDemo = recover,
                    message = "ESP32 acknowledged STOP · PWM neutral")
                confirmed = true
                "ESP32 acknowledged neutral PWM."
            } catch (_: IOException) {
                _state.value = _state.value.copy(connected = false, telemetry = null, phase = BenchPhase.ERROR, panicDemo = false,
                    message = "Physical stop could not be confirmed.")
                "Physical stop could not be confirmed."
            }
            _state.value = _state.value.copy(lastStop = detail)
            recordStop(confirmed, detail)
            if (confirmed && recover) {
                delay(900)
                _state.value = _state.value.copy(phase = BenchPhase.IDLE)
                delay(500)
                _state.value = _state.value.copy(panicDemo = false)
            }
        }
        return true
    }

    companion object {
        fun isPanicIntent(message: String): Boolean =
            message.trim().trimEnd('.', '?', '!').lowercase() in setOf(
                "activate panic mode", "enter panic mode", "why are you panicking"
            )
    }
}
