package com.overthinker.bot

import android.os.Bundle
import android.os.Build
import android.net.ConnectivityManager
import android.net.Network
import android.net.LinkProperties
import android.Manifest
import android.content.pm.PackageManager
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
import com.overthinker.bot.behaviour.PerformanceSpeech
import com.overthinker.bot.hardware.esp32.BenchPhase
import com.overthinker.bot.hardware.esp32.BenchUiState
import com.overthinker.bot.hardware.esp32.Esp32HttpClient
import com.overthinker.bot.hardware.esp32.KeystoreBenchPairingStore
import com.overthinker.bot.hardware.esp32.PanicDemoController
import com.overthinker.bot.hardware.sensors.ImuManager
import com.overthinker.bot.hardware.sensors.PhoneBatteryMonitor
import com.overthinker.bot.core.RobotOperatingState
import com.overthinker.bot.speech.SpeechManager
import com.overthinker.bot.ui.Ink
import com.overthinker.bot.ui.OverthinkerScreen

class OverthinkerActivity : ComponentActivity() {
    private lateinit var overthinkerViewModel: OverthinkerViewModel
    private lateinit var panicDemo: PanicDemoController
    private lateinit var speechManager: SpeechManager
    private lateinit var imuManager: ImuManager
    private lateinit var phoneBatteryMonitor: PhoneBatteryMonitor
    private lateinit var diagnosticsExportLauncher: ActivityResultLauncher<String>
    private val connectivity by lazy { getSystemService(ConnectivityManager::class.java) }
    private val benchNetworkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = refreshBenchNetwork()
        override fun onLost(network: Network) = refreshBenchNetwork()
        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) = refreshBenchNetwork()
    }

    private fun refreshBenchNetwork() {
        lifecycleScope.launch { panicDemo.networkChanged() }
    }

    private var pendingBenchConnection: (() -> Unit)? = null
    private val localNetworkPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val connect = pendingBenchConnection
        pendingBenchConnection = null
        if (granted) {
            panicDemo.setForeground(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
            connect?.invoke()
        }
        else Toast.makeText(this, "Local network access is required to connect to the ESP32.", Toast.LENGTH_SHORT).show()
    }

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
        val benchPreferences = getSharedPreferences("esp32_bench", MODE_PRIVATE)
        panicDemo = PanicDemoController(
            lifecycleScope, Esp32HttpClient(), benchPreferences.getString("address", "").orEmpty(),
            { address ->
                if (benchPreferences.getString("address", "") != address) {
                    benchPreferences.edit().putString("address", address).apply()
                }
            },
            overthinkerViewModel::recordBenchStop, KeystoreBenchPairingStore(applicationContext),
            readWallHeading = imuManager::wallHeading
        )
        panicDemo.restore()
        connectivity.registerDefaultNetworkCallback(benchNetworkCallback)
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
        overthinkerViewModel.setPerformanceSpeech(PerformanceSpeech { text, expression ->
            overthinkerViewModel.state.value.speechEnabled &&
                speechManager.playCue(text, expression.name)
        })
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                var previous = panicDemo.state.value
                panicDemo.state.collect { bench ->
                    val watchdog = bench.telemetry?.watchdogStops ?: 0
                    val previousWatchdog = previous.telemetry?.watchdogStops ?: watchdog
                    if (bench.blocksConversation || (previous.connected && !bench.connected) ||
                        (previous.telemetry?.boot == bench.telemetry?.boot && watchdog > previousWatchdog)
                    ) {
                        if (overthinkerViewModel.performance.value.active) {
                            overthinkerViewModel.cancelPerformance()
                            speechManager.stop()
                        }
                    }
                    previous = bench
                }
            }
        }
        setContent {
            val viewModel: OverthinkerViewModel = viewModel()
            val state by viewModel.state.collectAsStateWithLifecycle()
            val performance by viewModel.performance.collectAsStateWithLifecycle()
            val speechStatus by speechManager.status.collectAsStateWithLifecycle()
            val speechSettings by speechManager.settings.collectAsStateWithLifecycle()
            val bench by panicDemo.state.collectAsStateWithLifecycle()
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
                    performance = performance,
                    speechStatus = speechStatus,
                    speechSettings = speechSettings,
                    phoneBattery = phoneBattery,
                    bench = bench,
                    onConnectBench = ::connectBench,
                    onForgetBench = panicDemo::forgetDevice,
                    onStartBench = { action, parameters ->
                        val operatingState = viewModel.state.value.diagnostics.operatingState
                        operatingState == RobotOperatingState.DISARMED &&
                            !viewModel.performance.value.active &&
                            lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
                            panicDemo.start(action, parameters, operatorConfirmed = true)
                    },
                    onCancelBench = panicDemo::cancelIfMoving,
                    onSubmit = { message, wallDemoRequested ->
                        val accepted = viewModel.submit(message, dispatchHardwareStop = {
                            val requested = panicDemo.requestStop()
                            speechManager.stop()
                            requested
                        }, benchBlocked = panicDemo.state.value.blocksConversation,
                            wallDemoRequested = wallDemoRequested)
                        if (accepted) speechManager.cancelTheatrical()
                        accepted
                    },
                    onRetry = { viewModel.retry(benchBlocked = panicDemo.state.value.blocksConversation) },
                    onModeSelected = viewModel::setMode,
                    onScenarioSelected = viewModel::setScenario,
                    onSpeechEnabledChanged = { enabled ->
                        viewModel.setSpeechEnabled(enabled)
                        if (!enabled) speechManager.stop()
                    },
                    onSpeechPitchChanged = speechManager::setPitch,
                    onSpeechRateChanged = speechManager::setSpeechRate,
                    onSpeechVoiceSelected = speechManager::selectVoice,
                    onTestBothVoices = {
                        if (!viewModel.performance.value.active) speechManager.testBothVoices()
                    },
                    onTestVoice = {
                        if (!viewModel.performance.value.active) speechManager.testVoice()
                    },
                    onRestoreSpeechDefaults = speechManager::restoreDefaults,
                    onIdlePersonalityChanged = viewModel::setIdlePersonalityEnabled,
                    onBatteryWarningThresholdChanged = phoneBatteryMonitor::setWarningThreshold,
                    onTheaterSpeech = { caption ->
                        val current = viewModel.state.value
                        if (current.speechEnabled && !viewModel.performance.value.active &&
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

    private fun canAccessLocalNetwork(): Boolean = Build.VERSION.SDK_INT < 37 ||
        checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED

    private fun connectBench(address: String, token: String) {
        if (!canAccessLocalNetwork()) {
            pendingBenchConnection = { panicDemo.connect(address, token) }
            localNetworkPermission.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
        } else {
            panicDemo.connect(address, token)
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

    override fun onResume() {
        super.onResume()
        panicDemo.setForeground(canAccessLocalNetwork())
    }

    override fun onPause() {
        panicDemo.setForeground(false)
        overthinkerViewModel.cancelPerformance()
        speechManager.stop()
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
        connectivity.unregisterNetworkCallback(benchNetworkCallback)
        overthinkerViewModel.setPerformanceSpeech(null)
        speechManager.close()
        super.onDestroy()
    }
}


internal val BenchUiState.blocksConversation: Boolean
    get() = phase != BenchPhase.IDLE || telemetry?.active == true ||
        telemetry?.motorNeutral == false
