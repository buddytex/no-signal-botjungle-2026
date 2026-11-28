package com.overthinker.bot.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat

@Composable
internal fun rememberVoiceInput(
    active: Boolean,
    onEvent: (VoiceInputEvent) -> Unit,
    onError: (String?) -> Unit,
    onTranscript: (String) -> Unit
): () -> Unit {
    val context = LocalContext.current
    val currentEvent by rememberUpdatedState(onEvent)
    val currentError by rememberUpdatedState(onError)
    val currentTranscript by rememberUpdatedState(onTranscript)
    val canListen by rememberUpdatedState(active)
    var recognizer by remember { mutableStateOf<SpeechRecognizer?>(null) }

    fun start() {
        if (!canListen) return
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            currentError("Speech recognition is unavailable on this phone.")
            return
        }
        if (recognizer != null) return
        currentError(null)
        currentEvent(VoiceInputEvent.MIC_ACTIVATED)
        val engine = SpeechRecognizer.createSpeechRecognizer(context)
        recognizer = engine

        fun close() {
            recognizer = null
            engine.destroy()
        }

        engine.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                if (recognizer === engine) currentEvent(VoiceInputEvent.HEARING_USER)
            }

            override fun onBeginningOfSpeech() {
                if (recognizer === engine) currentEvent(VoiceInputEvent.HEARING_USER)
            }

            override fun onPartialResults(partialResults: Bundle?) {
                if (recognizer === engine) currentEvent(VoiceInputEvent.PARTIAL_TRANSCRIPT)
            }

            override fun onResults(results: Bundle?) {
                if (recognizer !== engine) return
                close()
                if (!canListen) return
                val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                if (text.isNullOrBlank()) {
                    currentEvent(VoiceInputEvent.COULD_NOT_UNDERSTAND)
                    currentError("No transcript was recognised.")
                } else {
                    currentTranscript(text)
                    currentEvent(VoiceInputEvent.RECOGNITION_COMPLETED)
                }
            }

            override fun onError(error: Int) {
                if (recognizer !== engine) return
                close()
                if (!canListen) return
                val noSpeech = error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
                currentEvent(if (noSpeech) VoiceInputEvent.NO_SPEECH_DETECTED else VoiceInputEvent.COULD_NOT_UNDERSTAND)
                currentError(if (noSpeech) "No speech detected." else "Could not recognise speech. Try again or type a message.")
            }

            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit
            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })
        val request = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        try {
            engine.startListening(request)
        } catch (_: RuntimeException) {
            close()
            currentEvent(VoiceInputEvent.COULD_NOT_UNDERSTAND)
            currentError("Could not start the microphone.")
        }
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (canListen) {
            if (granted) start() else currentError("Microphone permission is needed for dictation.")
        }
    }
    DisposableEffect(active) {
        onDispose {
            val engine = recognizer
            recognizer = null
            engine?.destroy()
            currentEvent(VoiceInputEvent.WAITING)
        }
    }
    return {
        if (canListen) {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
            ) start()
            else permission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }
}
