package com.overthinker.bot

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.ViewModelProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import android.widget.Toast
import com.overthinker.bot.hardware.sensors.ImuManager
import com.overthinker.bot.hardware.sensors.PhoneBatteryMonitor
import com.overthinker.bot.speech.SpeechManager
import com.overthinker.bot.ui.Ink
import com.overthinker.bot.ui.OverthinkerScreen

class OverthinkerActivity : ComponentActivity() {
    private lateinit var overthinkerViewModel: OverthinkerViewModel
    private lateinit var speechManager: SpeechManager
    private var theaterSpeech = false
    private lateinit var imuManager: ImuManager
    private lateinit var phoneBatteryMonitor: PhoneBatteryMonitor
    private lateinit var diagnosticsExportLauncher: ActivityResultLauncher<String>

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
        speechManager = SpeechManager(applicationContext)
        imuManager = ImuManager(applicationContext)
        phoneBatteryMonitor = PhoneBatteryMonitor(applicationContext)
        overthinkerViewModel = ViewModelProvider(this)[OverthinkerViewModel::class.java]
        diagnosticsExportLauncher = registerForActivityResult(
            ActivityResultContracts.CreateDocument("text/plain")
        ) { uri ->
            if (uri != null) {
                try {
                    val content = overthinkerViewModel.exportDiagnostics()
                    contentResolver.openOutputStream(uri)?.bufferedWriter()?.use { it.write(content) }
                        ?: error("Unable to open the selected diagnostics file.")
                    Toast.makeText(this, "Diagnostics exported locally.", Toast.LENGTH_SHORT).show()
                } catch (error: Exception) {
                    Toast.makeText(
                        this,
                        "Could not export diagnostics: ${error.localizedMessage ?: "Storage access failed."}",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
        setContent {
            val viewModel: OverthinkerViewModel = viewModel()
            val state by viewModel.state.collectAsStateWithLifecycle()
            val speechStatus by speechManager.status.collectAsStateWithLifecycle()
            val speechSettings by speechManager.settings.collectAsStateWithLifecycle()
            val phoneBattery by phoneBatteryMonitor.state.collectAsStateWithLifecycle()
            val orientation by imuManager.orientation.collectAsStateWithLifecycle()

            LaunchedEffect(orientation.timestampElapsedRealtimeNanos, imuManager.isAvailable) {
                viewModel.updateRelativeYaw(
                    orientation.relativeYaw.takeIf { imuManager.isAvailable }
                )
            }

            LaunchedEffect(state.latestResponseId, state.emotion) {
                if (state.latestResponseId != null && state.speechEnabled) {
                    state.latestSpeech?.let { speech ->
                        theaterSpeech = false
                        speechManager.speakSpeechFieldOnly(speech, state.emotion)
                    }
                }
            }

            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Color(0xFF64F2E2),
                    secondary = Color(0xFFFFC56E),
                    tertiary = Color(0xFF8AFFA9),
                    background = Ink,
                    surface = Color(0xFF111821),
                    onPrimary = Ink,
                    onBackground = Color(0xFFEAF2F5),
                    onSurface = Color(0xFFEAF2F5)
                )
            ) {
                OverthinkerScreen(
                    state = state,
                    speechStatus = speechStatus,
                    speechSettings = speechSettings,
                    phoneBattery = phoneBattery,
                    onSubmit = viewModel::submit,
                    onRetry = viewModel::retry,
                    onModeSelected = viewModel::setMode,
                    onScenarioSelected = viewModel::setScenario,
                    onSpeechEnabledChanged = { enabled ->
                        viewModel.setSpeechEnabled(enabled)
                        if (!enabled) speechManager.stop()
                    },
                    onSpeechPitchChanged = speechManager::setPitch,
                    onSpeechRateChanged = speechManager::setSpeechRate,
                    onSpeechVoiceSelected = speechManager::selectVoice,
                    onTestVoice = {
                        theaterSpeech = false
                        speechManager.testVoice()
                    },
                    onRestoreSpeechDefaults = speechManager::restoreDefaults,
                    onIdlePersonalityChanged = viewModel::setIdlePersonalityEnabled,
                    onBatteryWarningThresholdChanged = phoneBatteryMonitor::setWarningThreshold,
                    onTheaterSpeech = { caption ->
                        if (viewModel.state.value.speechEnabled && !viewModel.state.value.loading &&
                            !speechManager.settings.value.isSpeaking
                        ) {
                            theaterSpeech = true
                            speechManager.speakSpeechFieldOnly(caption, "CONFIDENT")
                        }
                    },
                    onCancelTheaterSpeech = {
                        if (theaterSpeech) speechManager.stop()
                        theaterSpeech = false
                    },
                    onFaceVisibilityChanged = { faceVisible ->
                        if (faceVisible) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                        WindowCompat.getInsetsController(window, window.decorView).apply {
                            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                            if (faceVisible) hide(WindowInsetsCompat.Type.systemBars())
                            else show(WindowInsetsCompat.Type.systemBars())
                        }
                    },
                    onExportDiagnostics = {
                        diagnosticsExportLauncher.launch("overthinker-diagnostics.txt")
                    }
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        overthinkerViewModel.setAppVisible(true)
        phoneBatteryMonitor.start()
        imuManager.start()
    }

    override fun onStop() {
        overthinkerViewModel.setAppVisible(false)
        imuManager.stop()
        phoneBatteryMonitor.stop()
        super.onStop()
    }

    override fun onDestroy() {
        speechManager.close()
        super.onDestroy()
    }
}
