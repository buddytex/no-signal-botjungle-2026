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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import android.widget.Toast
import com.overthinker.bot.hardware.sensors.ImuManager
import com.overthinker.bot.hardware.sensors.PhoneBatteryMonitor
import com.overthinker.bot.core.RobotOperatingState
import com.overthinker.bot.speech.SpeechManager
import com.overthinker.bot.ui.Ink
import com.overthinker.bot.ui.OverthinkerScreen

class OverthinkerActivity : ComponentActivity() {
    private lateinit var overthinkerViewModel: OverthinkerViewModel
    private lateinit var speechManager: SpeechManager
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
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                overthinkerViewModel.state.collect { state ->
                    val responseId = state.latestResponseId ?: return@collect
                    if (overthinkerViewModel.consumeResponseForSpeech(responseId) && state.speechEnabled) {
                        speechManager.speakResponse(
                            responseId = responseId,
                            speech = state.latestSpeech.orEmpty(),
                            emotion = state.latestSpeechEmotion ?: state.emotion,
                            innerMonologue = state.latestSpeechMonologue
                        )
                    }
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
                    onSubmit = { message ->
                        speechManager.stop()
                        viewModel.submit(message)
                    },
                    onRetry = {
                        speechManager.stop()
                        viewModel.retry()
                    },
                    onModeSelected = viewModel::setMode,
                    onScenarioSelected = viewModel::setScenario,
                    onSpeechEnabledChanged = { enabled ->
                        viewModel.setSpeechEnabled(enabled)
                        if (!enabled) speechManager.stop()
                    },
                    onSpeechPitchChanged = speechManager::setPitch,
                    onSpeechRateChanged = speechManager::setSpeechRate,
                    onSpeechVoiceSelected = speechManager::selectVoice,
                    onTestBothVoices = speechManager::testBothVoices,
                    onTestVoice = speechManager::testVoice,
                    onRestoreSpeechDefaults = speechManager::restoreDefaults,
                    onIdlePersonalityChanged = viewModel::setIdlePersonalityEnabled,
                    onBatteryWarningThresholdChanged = phoneBatteryMonitor::setWarningThreshold,
                    onTheaterSpeech = { caption ->
                        val current = viewModel.state.value
                        if (current.speechEnabled && !current.loading &&
                            current.diagnostics.operatingState != RobotOperatingState.ESTOP_LATCHED &&
                            current.diagnostics.operatingState != RobotOperatingState.FAULT &&
                            lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
                        ) {
                            speechManager.trySpeakTheatrical(caption)
                        }
                    },
                    onCancelTheaterSpeech = speechManager::cancelTheatrical,
                    onFaceVisibilityChanged = ::updateFaceWindow,
                    onExportDiagnostics = {
                        diagnosticsExportLauncher.launch("overthinker-diagnostics.txt")
                    }
                )
            }
        }
    }

    private fun updateFaceWindow(faceVisible: Boolean) {
        val immersive = faceVisible && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        if (immersive) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (immersive) hide(WindowInsetsCompat.Type.systemBars())
            else show(WindowInsetsCompat.Type.systemBars())
        }
    }

    override fun onPause() {
        speechManager.cancelTheatrical()
        updateFaceWindow(false)
        super.onPause()
    }

    override fun onStart() {
        super.onStart()
        overthinkerViewModel.setAppVisible(true)
        phoneBatteryMonitor.start()
        imuManager.start()
    }

    override fun onStop() {
        overthinkerViewModel.setAppVisible(false)
        speechManager.stop()
        imuManager.stop()
        phoneBatteryMonitor.stop()
        super.onStop()
    }

    override fun onDestroy() {
        speechManager.close()
        super.onDestroy()
    }
}
