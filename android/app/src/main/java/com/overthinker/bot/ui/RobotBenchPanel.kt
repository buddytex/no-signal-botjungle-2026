package com.overthinker.bot.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import com.overthinker.bot.hardware.esp32.BenchAction
import com.overthinker.bot.hardware.esp32.BenchParameters
import com.overthinker.bot.hardware.esp32.BenchPhase
import com.overthinker.bot.hardware.esp32.BenchUiState
import com.overthinker.bot.hardware.esp32.ShiverPattern

@Composable
internal fun RobotBenchPanel(state: BenchUiState, onConnect: (String, String) -> Unit, onForget: () -> Unit) {
    var address by remember(state.address) { mutableStateOf(state.address) }
    var token by remember { mutableStateOf("") }
    var replaceToken by remember { mutableStateOf(false) }
    val needsToken = !state.autoConnect || replaceToken
    val busy = state.running || state.phase == BenchPhase.STOPPING
    Column {
        SectionLabel("ESP32 BENCH CONTROLLER", when {
            state.authenticationFailed -> "AUTHENTICATION FAILED"
            state.connected -> "CONNECTED"
            else -> "DISCONNECTED"
        })
        OutlinedTextField(address, { address = it }, label = { Text("ESP32 host or IP address") },
            singleLine = true, enabled = !busy, modifier = Modifier.fillMaxWidth())
        if (needsToken) OutlinedTextField(token, { token = it }, label = { Text("Robot control token") },
            singleLine = true, enabled = !busy, visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth())
        TextButton(
            onClick = {
                onConnect(address, token)
                token = ""
                replaceToken = false
            },
            enabled = !busy && address.isNotBlank() && (!needsToken || token.isNotBlank())
        ) { Text(if (needsToken) "Pair device" else "Reconnect") }
        if (state.autoConnect && !needsToken) {
            TextButton(onClick = { replaceToken = true }, enabled = !busy) { Text("Replace token") }
        }
        TextButton(onClick = {
            token = ""
            replaceToken = false
            onForget()
        }, enabled = !busy) { Text("Forget device") }
        state.deviceId?.let { Text("Paired device $it · Auto-connect enabled") }
        state.lastConnectionMillis?.let {
            Text("Last connected " + java.text.DateFormat.getDateTimeInstance().format(java.util.Date(it)))
        }
        state.telemetry?.let { telemetry ->
            Text("${state.address} · ${telemetry.firmware} · ${telemetry.rssi} dBm")
            Text("Uptime ${telemetry.uptimeMs / 1000}s · Free heap ${telemetry.freeHeap} bytes")
            if (telemetry.durationMs > 0 || telemetry.pattern != "NONE") {
                val duration = telemetry.durationMs.takeIf { it > 0 }?.let { " / $it" }.orEmpty()
                Text("${telemetry.elapsedMs}$duration ms · " +
                    (listOf("—", "LOW", "MEDIUM", "HIGH").getOrNull(telemetry.intensity) ?: "—"))
            }
            Text("${telemetry.activeCommand} · ${telemetry.pattern} · ${telemetry.completedCycles} cycles")
            Text("${if (telemetry.motorNeutral) "PWM neutral" else "PWM active"} · Lease ${telemetry.leaseRemainingMs} ms · Watchdog stops ${telemetry.watchdogStops}")
            val rearReading = if (telemetry.rearSensorValid) "${telemetry.rearLatestCm.takeIf { it > 0 } ?: telemetry.rearDistanceCm} cm"
                else telemetry.rearSensorError.replace('_', ' ')
            Text("Rear sonar · $rearReading · ${telemetry.rearClearance ?: "UNKNOWN"}")
            if (telemetry.wallSequenceVersion == 1) {
                Text("Sample age ${telemetry.rearSampleAgeMs} ms · " +
                    (if (telemetry.rearSensorValid) "valid distance" else "distance unavailable"))
                Text("Wall readiness · ${telemetry.wallReadyReason ?: "UNKNOWN"}")
            }
            telemetry.autoPhase?.takeUnless { it == "IDLE" }?.let {
                Text("Wall demo · ${it.replace('_', ' ')} · PWM direction ${telemetry.wallDirection ?: "NONE"}")
                val first = if (telemetry.firstWallFound) "${telemetry.firstWallCm} cm" else "pending / absent"
                val second = if (telemetry.secondWallFound) "${telemetry.secondWallCm} cm" else "pending / absent"
                Text("First wall $first · Second wall $second")
                if (telemetry.rotationTargetDegrees > 0) {
                    Text("Turn ${telemetry.rotationDirection} · Target ${telemetry.rotationTargetDegrees}° · " +
                        "Phone IMU ${telemetry.rotationProgressMilliDegrees / 1000f}° · ${telemetry.rotationStatus}")
                }
                Text("Stop reason ${telemetry.wallStopReason} · Safety ${telemetry.wallSafety}")
            }
            Text("Request ${telemetry.lastRequestId.ifEmpty { "—" }} · ${telemetry.result}")
        }
        state.acknowledgementMs?.let { Text("Command acknowledgement ${it} ms") }
        if (state.message.isNotBlank()) Text(state.message)
        if (state.lastStop.isNotBlank()) Text(state.lastStop)
    }
}

@Composable
internal fun ConfirmBenchDemo(
    action: BenchAction,
    ready: Boolean,
    onDismiss: () -> Unit,
    onStart: (BenchParameters) -> Unit
) {
    var pattern by remember { mutableStateOf(ShiverPattern.LATERAL) }
    var intensity by remember { mutableStateOf(1) }
    var pulse by remember { mutableStateOf("140") }
    var neutral by remember { mutableStateOf("40") }
    val shiver = action == BenchAction.PANIC_SHIVER
    val wall = action == BenchAction.WALL_DEMO
    val parameters = BenchParameters(pattern, intensity, pulse.toIntOrNull() ?: 0, neutral.toIntOrNull() ?: 0)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (shiver) "Authorize panic demo" else "Authorize ${action.name.lowercase().replace('_', ' ')}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (wall) {
                    Text("Arm one food-triggered wall demo. Confirm lifted-wheel checks, the mounted phone's heading, clear swept space, and access to the motor-power cutoff. Motion starts when the conclusion finishes speaking.")
                    if (!ready) Text("Requires commissioned wall-sequence firmware and operational rear ranging.")
                } else {
                    Text("Lift all four wheels and keep the independent motor-power cutoff within reach.")
                    if (!ready) Text("Connect to a ready ESP32 in Diagnostics.")
                }
                if (shiver) {
                    Row {
                        ShiverPattern.entries.forEach {
                            FilterChip(pattern == it, { pattern = it }, label = { Text(it.name) })
                        }
                    }
                    Row {
                        (1..3).forEach {
                            FilterChip(intensity == it, { intensity = it }, label = { Text(listOf("LOW", "MEDIUM", "HIGH")[it - 1]) })
                        }
                    }
                    Text("Repeats until stopped or connection is lost")
                    OutlinedTextField(pulse, { pulse = it.take(3) }, label = { Text("Pulse ms (120–160, step 20)") }, singleLine = true)
                    OutlinedTextField(neutral, { neutral = it.take(3) }, label = { Text("Neutral ms (20–40, step 20)") }, singleLine = true)
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = ready && parameters.valid(shiver),
                onClick = { onStart(parameters) }
            ) { Text(if (wall) "Clear arena · ARM" else "Wheels lifted · START") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}
