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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import com.overthinker.bot.speech.SpeechSettingsState
import com.overthinker.bot.speech.SpeechStatus
import java.util.Locale

@Composable
fun SpeechSettingsPanel(
    enabled: Boolean,
    status: SpeechStatus,
    settings: SpeechSettingsState,
    onEnabledChanged: (Boolean) -> Unit,
    onPitchChanged: (Float) -> Unit,
    onRateChanged: (Float) -> Unit,
    onVoiceSelected: (String) -> Unit,
    onTestVoice: () -> Unit,
    onRestoreDefaults: () -> Unit
) {
    var voiceMenuExpanded by remember { mutableStateOf(false) }
    val selectedVoice = settings.voices.firstOrNull { it.id == settings.selectedVoiceId }

    Column(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(17.dp))
            .background(Panel)
            .border(1.dp, Line, RoundedCornerShape(17.dp))
            .padding(14.dp)
    ) {
        SectionLabel("SPEECH SETTINGS", "ANDROID TEXT-TO-SPEECH")
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                when (status) {
                    SpeechStatus.INITIALIZING -> "VOICE INITIALIZING"
                    SpeechStatus.READY -> "VOICE OUTPUT"
                    SpeechStatus.UNAVAILABLE -> "VOICE UNAVAILABLE"
                    SpeechStatus.CLOSED -> "VOICE CLOSED"
                },
                color = if (status == SpeechStatus.UNAVAILABLE) Amber else Muted,
                fontSize = 9.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = .5.sp
            )
            FilterChip(
                selected = enabled,
                onClick = { onEnabledChanged(!enabled) },
                enabled = status == SpeechStatus.READY,
                label = { Text(if (enabled) "SPEECH ON" else "SPEECH OFF", fontSize = 9.sp) }
            )
        }

        SpeechSlider(
            title = "PITCH",
            value = settings.pitch,
            valueLabel = String.format(Locale.ROOT, "%.2f", settings.pitch),
            valueRange = 0.8f..1.6f,
            onValueChanged = onPitchChanged
        )
        SpeechSlider(
            title = "SPEECH SPEED",
            value = settings.speechRate,
            valueLabel = String.format(Locale.ROOT, "%.2f", settings.speechRate),
            valueRange = 0.7f..1.2f,
            onValueChanged = onRateChanged
        )

        Text("ENGLISH VOICE", color = Muted, fontSize = 8.sp, letterSpacing = .8.sp)
        Spacer(Modifier.height(5.dp))
        Column {
            Text(
                selectedVoice?.label ?: when {
                    status == SpeechStatus.INITIALIZING -> "Loading installed voices…"
                    settings.voices.isEmpty() -> "No English voices available"
                    else -> "Select a voice"
                },
                color = White,
                fontSize = 11.sp,
                modifier = Modifier.fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(PanelRaised)
                    .clickable(enabled = settings.voices.isNotEmpty()) {
                        voiceMenuExpanded = true
                    }
                    .padding(horizontal = 11.dp, vertical = 10.dp)
            )
            DropdownMenu(
                expanded = voiceMenuExpanded,
                onDismissRequest = { voiceMenuExpanded = false },
                modifier = Modifier.heightIn(max = 300.dp)
            ) {
                settings.voices.forEach { voice ->
                    DropdownMenuItem(
                        text = { Text(voice.label, fontSize = 12.sp) },
                        onClick = {
                            onVoiceSelected(voice.id)
                            voiceMenuExpanded = false
                        }
                    )
                }
            }
        }

        Spacer(Modifier.height(7.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = false,
                onClick = onTestVoice,
                enabled = status == SpeechStatus.READY,
                label = { Text("TEST VOICE", fontSize = 9.sp) }
            )
            FilterChip(
                selected = false,
                onClick = onRestoreDefaults,
                enabled = status == SpeechStatus.READY,
                label = { Text("RESTORE DEFAULT", fontSize = 9.sp) }
            )
        }
    }
}

@Composable
private fun SpeechSlider(
    title: String,
    value: Float,
    valueLabel: String,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChanged: (Float) -> Unit
) {
    Column {
        Spacer(Modifier.height(5.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(title, color = Muted, fontSize = 8.sp, letterSpacing = .8.sp)
            Text(valueLabel, color = Cyan, fontSize = 9.sp, fontWeight = FontWeight.Bold)
        }
        Slider(
            value = value,
            onValueChange = onValueChanged,
            valueRange = valueRange
        )
    }
}
