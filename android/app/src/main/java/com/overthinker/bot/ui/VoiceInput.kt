package com.overthinker.bot.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

internal enum class FoodListeningStatus(val label: String) {
    OFF("Listening off"),
    LISTENING("Microphone on · listening locally"),
    PAUSED("Listening paused"),
    SILENCE("No speech heard · waiting"),
    DENIED("Microphone permission needed"),
    UNAVAILABLE("On-device recognition unavailable · type instead"),
    ERROR("Microphone unavailable · retrying")
}

internal class FoodListeningControls(
    val enabled: Boolean,
    val status: FoodListeningStatus,
    val toggle: () -> Unit,
    val stop: () -> Unit
)

@Composable
internal fun rememberFoodListening(
    foreground: Boolean,
    paused: Boolean,
    onTranscript: (String, () -> Unit) -> Unit
): FoodListeningControls {
    val context = LocalContext.current
    val deliver by rememberUpdatedState(onTranscript)
    var enabled by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf(FoodListeningStatus.OFF) }
    var permissionAttempt by remember { mutableIntStateOf(0) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (enabled) {
            status = if (granted) FoodListeningStatus.PAUSED else FoodListeningStatus.DENIED
            permissionAttempt++
        }
    }
    val stop = {
        enabled = false
        status = FoodListeningStatus.OFF
    }
    LaunchedEffect(enabled, foreground, paused, permissionAttempt) {
        if (!enabled || !foreground || paused) {
            status = if (enabled) FoodListeningStatus.PAUSED else FoodListeningStatus.OFF
            return@LaunchedEffect
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            !SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
        ) {
            status = FoodListeningStatus.UNAVAILABLE
            return@LaunchedEffect
        }
        if (!hasMicrophonePermission(context)) {
            status = FoodListeningStatus.DENIED
            return@LaunchedEffect
        }
        var backoff = 600L
        while (true) {
            if (!hasMicrophonePermission(context)) {
                status = FoodListeningStatus.DENIED
                return@LaunchedEffect
            }
            val result = try {
                withTimeoutOrNull(18_000L) {
                    recognizeOnDevice(context) { status = FoodListeningStatus.LISTENING }
                } ?: RecognitionResult(status = FoodListeningStatus.SILENCE)
            } catch (_: SecurityException) {
                RecognitionResult(status = FoodListeningStatus.DENIED)
            } catch (_: IllegalStateException) {
                RecognitionResult(status = FoodListeningStatus.UNAVAILABLE)
            }
            if (result.transcript != null && hasMicrophonePermission(context)) {
                deliver(result.transcript, stop)
                if (!enabled) return@LaunchedEffect
                backoff = 600L
            }
            status = result.status
            if (result.status in setOf(FoodListeningStatus.UNAVAILABLE, FoodListeningStatus.DENIED)) return@LaunchedEffect
            if (result.transcript == null) backoff = (backoff * 2).coerceAtMost(4_800L)
            delay(backoff)
        }
    }
    return FoodListeningControls(
        enabled = enabled,
        status = status,
        toggle = {
            enabled = !enabled
            if (enabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                SpeechRecognizer.isOnDeviceRecognitionAvailable(context) && !hasMicrophonePermission(context)
            ) permission.launch(Manifest.permission.RECORD_AUDIO)
        },
        stop = stop
    )
}

private data class RecognitionResult(
    val transcript: String? = null,
    val status: FoodListeningStatus = FoodListeningStatus.PAUSED
)

private fun hasMicrophonePermission(context: Context) =
    ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

@androidx.annotation.RequiresApi(Build.VERSION_CODES.S)
private suspend fun recognizeOnDevice(context: Context, onListening: () -> Unit): RecognitionResult = coroutineScope {
    val engine = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
    var permissionCheck: kotlinx.coroutines.Job? = null
    try {
        suspendCancellableCoroutine { continuation ->
            fun complete(result: RecognitionResult) {
                if (continuation.isActive) continuation.resume(result)
            }
            engine.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    if (continuation.isActive) onListening()
                }
                override fun onResults(results: Bundle?) {
                    val transcript = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()?.trim()?.takeIf(String::isNotBlank)
                    complete(RecognitionResult(transcript, if (transcript == null) FoodListeningStatus.SILENCE else FoodListeningStatus.PAUSED))
                }
                override fun onError(error: Int) {
                    complete(RecognitionResult(status = when (error) {
                        SpeechRecognizer.ERROR_SPEECH_TIMEOUT, SpeechRecognizer.ERROR_NO_MATCH -> FoodListeningStatus.SILENCE
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> FoodListeningStatus.DENIED
                        SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE,
                        SpeechRecognizer.ERROR_SERVER_DISCONNECTED -> FoodListeningStatus.UNAVAILABLE
                        else -> FoodListeningStatus.ERROR
                    }))
                }
                override fun onBeginningOfSpeech() = Unit
                override fun onPartialResults(partialResults: Bundle?) = Unit
                override fun onRmsChanged(rmsdB: Float) = Unit
                override fun onBufferReceived(buffer: ByteArray?) = Unit
                override fun onEndOfSpeech() = Unit
                override fun onEvent(eventType: Int, params: Bundle?) = Unit
            })
            permissionCheck = launch {
                while (continuation.isActive) {
                    delay(750)
                    if (!hasMicrophonePermission(context)) complete(RecognitionResult(status = FoodListeningStatus.DENIED))
                }
            }
            engine.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
                .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1))
        }
    } finally {
        permissionCheck?.cancel()
        engine.destroy()
    }
}
