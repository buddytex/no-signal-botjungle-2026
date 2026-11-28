package com.overthinker.bot.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.overthinker.bot.RobotDiagnosticsState
import com.overthinker.bot.behaviour.PerformanceState
import com.overthinker.bot.core.DataSource
import com.overthinker.bot.hardware.esp32.BenchUiState
import com.overthinker.bot.hardware.sensors.PhoneBatteryState
import java.util.Locale

@Composable
internal fun EngineeringStatusPanel(
    diagnostics: RobotDiagnosticsState,
    emotion: String,
    expression: FaceExpression,
    performance: PerformanceState,
    bench: BenchUiState,
    speechSpeaking: Boolean,
    phoneBattery: PhoneBatteryState,
    idlePersonalityEnabled: Boolean,
    relativeYawDegrees: Float?,
    onIdlePersonalityChanged: (Boolean) -> Unit,
    onBatteryWarningThresholdChanged: (Int) -> Unit,
    onTestBothVoices: () -> Unit,
    onExportDiagnostics: () -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    val accent = if (diagnostics.source == DataSource.SIMULATION) Amber else Cyan
    Column(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(15.dp))
            .background(Panel)
            .border(1.dp, accent.copy(alpha = .32f), RoundedCornerShape(15.dp))
            .padding(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().clickable { expanded = !expanded },
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text("ENGINEERING STATUS", color = White, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                Text(
                    "${diagnostics.operatingState} · ${diagnostics.source} · ${diagnostics.safetyVerdict}",
                    color = accent,
                    fontSize = 8.sp,
                    maxLines = 1
                )
            }
            Text(if (expanded) "−" else "+", color = accent, fontSize = 18.sp)
        }
        if (expanded) {
            Spacer(Modifier.height(9.dp))
            StatusLine("STATE", diagnostics.operatingState.name)
            StatusLine("SOURCE", diagnostics.source.name)
            StatusLine("LIDAR", diagnostics.lidarStatus)
            StatusLine("SCAN AGE", diagnostics.sensorFreshness)
            StatusLine("ESP32", diagnostics.esp32Status)
            StatusLine("SUPERVISOR", diagnostics.safetyVerdict)
            StatusLine("COMMAND", diagnostics.latestCommandStatus)
            StatusLine("EMOTION / EXPRESSION", "$emotion / ${expression.name}")
            StatusLine("PERFORMANCE", "${performance.phase} · ${performance.behaviorStatus}")
            StatusLine("ACTIVE BEHAVIOR", performance.approvedBehavior)
            StatusLine("TTS", if (speechSpeaking) "SPEAKING" else "IDLE")
            val telemetry = bench.telemetry
            StatusLine(
                "ESP32 SAFETY / READINESS",
                telemetry?.let {
                    when {
                        it.active -> "BENCH ACTIVE · ${it.activeCommand}"
                        it.activeCommand != "STOP" && !it.motorNeutral -> "${it.activeCommand} · commanded active"
                        it.ready -> "READY · commanded neutral"
                        else -> "${it.result} · not ready"
                    }
                } ?: "UNAVAILABLE"
            )
            StatusLine(
                "REQUESTED MOTOR COMMAND",
                telemetry?.let {
                    val intensity = it.intensity.takeIf { value -> value in 1..3 }
                        ?.let { value -> listOf("LOW", "MEDIUM", "HIGH")[value - 1] }
                        ?: "—"
                    "${it.activeCommand} · $intensity · " +
                        if (it.motorNeutral) "commanded neutral" else "commanded active"
                } ?: "UNAVAILABLE"
            )
            StatusLine("MOVEMENT FEEDBACK", "NOT MEASURED · NO ENCODERS")
            StatusLine(
                "REAR SENSOR",
                telemetry?.let {
                    val distance = it.rearDistanceCm.takeIf { value -> value >= 0 }
                        ?.let { value -> "$value cm" } ?: "no distance"
                    val age = it.rearSensorAgeMs.takeIf { value -> value >= 0 }
                        ?.let { value -> "$value ms" } ?: "age unavailable"
                    "$distance · ${if (it.rearSensorValid) "valid" else "invalid"} · " +
                        "wall ${it.rearWallDetected} · $age · ${it.rearSensorError}"
                } ?: "UNAVAILABLE"
            )
            StatusLine(
                "WALL APPROACH",
                if (telemetry?.wallApproachEnabled == true) "FIRMWARE ENABLED" else
                    "DISABLED · SENSOR ELECTRICAL / MOUNTING / STOPPING MARGIN UNVERIFIED"
            )
            StatusLine(
                "WATCHDOG",
                telemetry?.let {
                    "${if (it.watchdogArmed) "ARMED" else "INACTIVE"} · " +
                        "${it.watchdogStops} stops · ${it.leaseRemainingMs} ms lease"
                } ?: "UNAVAILABLE"
            )
            StatusLine("LAST STOP", telemetry?.stopResult ?: "UNAVAILABLE")
            StatusLine("IMU RELATIVE YAW", relativeYawDegrees?.let {
                String.format(Locale.ROOT, "%.1f°", it)
            } ?: "UNAVAILABLE")
            StatusLine(
                "PHONE BATTERY",
                phoneBattery.percentage?.let { "$it% · ${if (phoneBattery.charging == true) "CHARGING" else "ON BATTERY"}" }
                    ?: "UNAVAILABLE"
            )
            if (phoneBattery.lowWarning) {
                Text("LOW PHONE BATTERY — NOT ROBOT BATTERY", color = Amber, fontSize = 9.sp)
            }
            Text(
                "LOW PHONE BATTERY WARNING · ${phoneBattery.warningThreshold}%",
                color = Muted,
                fontSize = 8.sp
            )
            Slider(
                value = phoneBattery.warningThreshold.toFloat(),
                onValueChange = { onBatteryWarningThresholdChanged(it.toInt()) },
                valueRange = 5f..50f,
                steps = 44
            )
            FilterChip(
                selected = idlePersonalityEnabled,
                onClick = { onIdlePersonalityChanged(!idlePersonalityEnabled) },
                label = { Text(if (idlePersonalityEnabled) "IDLE PERSONALITY ON" else "IDLE PERSONALITY OFF", fontSize = 8.sp) }
            )

            Text("SAFETY CONSTITUTION", color = Cyan, fontSize = 8.sp, fontWeight = FontWeight.Bold)
            listOf(
                "Simulation data never authorizes physical movement.",
                "Missing, stale, blocked or unknown sensor sectors deny motion.",
                "The Android app is a filter; ESP32 firmware must enforce the final watchdog and TTL.",
                "Gemini responses are proposals only; stop and safety decisions are local."
            ).forEach { rule ->
                Text("• $rule", color = Muted, fontSize = 8.sp, lineHeight = 12.sp)
            }

            Text("RECENT SAFETY EVENTS", color = Cyan, fontSize = 8.sp, fontWeight = FontWeight.Bold)
            diagnostics.events.take(8).forEach { event ->
                Text(
                    "${event.monotonicTimestampMillis} · ${event.type} · ${event.detail}",
                    color = Muted,
                    fontSize = 7.sp,
                    lineHeight = 10.sp
                )
            }
            FilterChip(
                selected = false,
                onClick = onTestBothVoices,
                label = { Text("TEST BOTH VOICES", fontSize = 8.sp) }
            )
            FilterChip(
                selected = false,
                onClick = onExportDiagnostics,
                label = { Text("EXPORT LOCAL DIAGNOSTICS", fontSize = 8.sp) }
            )
        }
    }
}

@Composable
private fun StatusLine(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label, color = Muted, fontSize = 8.sp)
        Text(value, color = White, fontSize = 8.sp, maxLines = 1)
    }
}
