package com.overthinker.bot.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.overthinker.bot.OverthinkerUiState
import com.overthinker.bot.GeminiConnectionStatus
import com.overthinker.bot.core.PersonalityMode
import com.overthinker.bot.core.SimulationScenario
import com.overthinker.bot.speech.SpeechSettingsState
import com.overthinker.bot.speech.SpeechStatus
import com.overthinker.bot.hardware.sensors.PhoneBatteryState

@Composable
fun OverthinkerScreen(
    state: OverthinkerUiState,
    speechStatus: SpeechStatus,
    speechSettings: SpeechSettingsState,
    phoneBattery: PhoneBatteryState,
    onSubmit: (String) -> Unit,
    onRetry: () -> Unit,
    onModeSelected: (PersonalityMode) -> Unit,
    onScenarioSelected: (SimulationScenario) -> Unit,
    onSpeechEnabledChanged: (Boolean) -> Unit,
    onSpeechPitchChanged: (Float) -> Unit,
    onSpeechRateChanged: (Float) -> Unit,
    onSpeechVoiceSelected: (String) -> Unit,
    onTestVoice: () -> Unit,
    onRestoreSpeechDefaults: () -> Unit,
    onIdlePersonalityChanged: (Boolean) -> Unit,
    onBatteryWarningThresholdChanged: (Int) -> Unit,
    onTestBothVoices: () -> Unit,
    onExportDiagnostics: () -> Unit
) {
    var input by rememberSaveable { mutableStateOf("") }
    val dashboardScroll = rememberScrollState()

    LaunchedEffect(state.messages.size, state.loading) {
        dashboardScroll.animateScrollTo(dashboardScroll.maxValue)
    }

    Surface(modifier = Modifier.fillMaxSize(), color = Ink) {
        Column(
            modifier = Modifier.fillMaxSize()
                .padding(top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding())
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 16.dp)
        ) {
            OverthinkerHeader(state.geminiStatus)
            Column(
                modifier = Modifier.weight(1f).verticalScroll(dashboardScroll)
                    .padding(bottom = 10.dp)
            ) {
                Spacer(Modifier.height(6.dp))
                RobotFace(state.emotion, state.loading, talking = speechSettings.isSpeaking)
                Spacer(Modifier.height(13.dp))
                StatusStrip(state.emotion, state.decision, state.confidence)
                Spacer(Modifier.height(10.dp))
                EngineeringStatusPanel(
                    diagnostics = state.diagnostics,
                    phoneBattery = phoneBattery,
                    idlePersonalityEnabled = state.idlePersonalityEnabled,
                    relativeYawDegrees = state.diagnostics.relativeYawDegrees,
                    onIdlePersonalityChanged = onIdlePersonalityChanged,
                    onBatteryWarningThresholdChanged = onBatteryWarningThresholdChanged,
                    onTestBothVoices = onTestBothVoices,
                    onExportDiagnostics = onExportDiagnostics
                )
                Spacer(Modifier.height(13.dp))
                InnerMonologuePanel(state.innerMonologue)
                Spacer(Modifier.height(15.dp))
                SimulationPanel(state.selectedScenario, onScenarioSelected)
                Spacer(Modifier.height(14.dp))
                PersonalitySelector(state.selectedMode, onModeSelected)
                Spacer(Modifier.height(14.dp))
                SpeechSettingsPanel(
                    enabled = state.speechEnabled,
                    status = speechStatus,
                    settings = speechSettings,
                    onEnabledChanged = onSpeechEnabledChanged,
                    onPitchChanged = onSpeechPitchChanged,
                    onRateChanged = onSpeechRateChanged,
                    onVoiceSelected = onSpeechVoiceSelected,
                    onTestVoice = onTestVoice,
                    onRestoreDefaults = onRestoreSpeechDefaults
                )
                Spacer(Modifier.height(14.dp))
                QuickCommands { command ->
                    if (command == "Stop") {
                        onSubmit(command)
                    } else {
                        input = command
                    }
                }
                Spacer(Modifier.height(17.dp))
                ConversationPanel(state.messages, state.loading, onRetry)
                Spacer(Modifier.height(5.dp))
            }
            MessageComposer(
                value = input,
                onValueChange = { input = it },
                enabled = !state.loading,
                onSend = {
                    if (input.isNotBlank() && !state.loading) {
                        onSubmit(input)
                        input = ""
                    }
                }
            )
            Spacer(Modifier.height(7.dp))
            Text(
                "SIMULATION MODE — NO HARDWARE CONNECTED",
                color = Amber.copy(alpha = .92f),
                fontSize = 8.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = .6.sp,
                modifier = Modifier.align(Alignment.CenterHorizontally).padding(bottom = 6.dp)
            )
        }
    }
}

@Composable
private fun MessageComposer(
    value: String,
    onValueChange: (String) -> Unit,
    enabled: Boolean,
    onSend: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
            .background(PanelRaised)
            .border(1.dp, Line, RoundedCornerShape(18.dp))
            .padding(start = 14.dp, end = 7.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier.weight(1f).padding(vertical = 8.dp),
            textStyle = TextStyle(color = White, fontSize = 14.sp, lineHeight = 19.sp),
            maxLines = 4,
            enabled = enabled,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { onSend() }),
            decorationBox = { innerTextField ->
                Box {
                    if (value.isEmpty()) {
                        Text("Give me something to overthink…", color = Muted, fontSize = 13.sp)
                    }
                    innerTextField()
                }
            }
        )
        Spacer(Modifier.width(8.dp))
        Box(
            modifier = Modifier.size(42.dp).clip(CircleShape)
                .background(if (enabled) Cyan else Muted)
                .clickable(enabled = enabled, onClick = onSend),
            contentAlignment = Alignment.Center
        ) {
            Text(if (enabled) "↑" else "…", color = Ink, fontSize = 24.sp, fontWeight = FontWeight.Bold)
        }
    }
}
