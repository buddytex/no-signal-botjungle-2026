package com.overthinker.bot.speech

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import android.util.Log
import androidx.annotation.MainThread
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

enum class SpeechStatus { INITIALIZING, READY, UNAVAILABLE, CLOSED }

data class SpeechVoiceOption(
    val id: String,
    val label: String
)

data class SpeechSettingsState(
    val pitch: Float = 1.20f,
    val speechRate: Float = 0.92f,
    val voices: List<SpeechVoiceOption> = emptyList(),
    val selectedVoiceId: String? = null,
    val isSpeaking: Boolean = false,
    val isPlaybackBusy: Boolean = false,
    val currentWordRange: IntRange? = null
)

@MainThread
class SpeechManager(context: Context) : TextToSpeech.OnInitListener {
    private val appContext = context.applicationContext
    private val preferences = appContext.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
    private val _status = MutableStateFlow(SpeechStatus.INITIALIZING)
    val status: StateFlow<SpeechStatus> = _status.asStateFlow()
    private val _settings = MutableStateFlow(
        SpeechSettingsState(
            pitch = preferences.getFloat(PREF_PITCH, DEFAULT_PITCH),
            speechRate = preferences.getFloat(PREF_RATE, DEFAULT_RATE),
            selectedVoiceId = preferences.getString(PREF_VOICE, null)
        )
    )
    val settings: StateFlow<SpeechSettingsState> = _settings.asStateFlow()

    private var preferredGoogleEngine = findGoogleEngine(appContext) != null
    private var fallbackAttempted = false
    private val mainHandler = Handler(Looper.getMainLooper())
    private var queuedSpeech: PendingSpeech? = null
    private var lastResponseId: Long? = null
    private var defaultVoiceId: String? = null
    private val pauseToken = Any()
    private val sequencer = ResponseSpeechSequencer(
        speak = { text, utteranceId, flush ->
            val queueMode = if (flush) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
            engine?.speak(text, queueMode, null, utteranceId) == TextToSpeech.SUCCESS
        },
        stopPlayback = {
            engine?.stop()
            updateTalking(false, null)
        },
        schedule = { delayMillis, action ->
            mainHandler.postAtTime(action, pauseToken, SystemClock.uptimeMillis() + delayMillis)
        },
        cancelScheduled = {
            mainHandler.removeCallbacksAndMessages(pauseToken)
        },
        log = { Log.d(TTS_TAG, it) },
        onBusyChanged = { busy -> _settings.value = _settings.value.copy(isPlaybackBusy = busy) }
    )
    private var engine: TextToSpeech? = createEngine()

    override fun onInit(initStatus: Int) {
        mainHandler.post { finishInitialization(initStatus) }
    }

    private fun finishInitialization(initStatus: Int) {
        if (_status.value == SpeechStatus.CLOSED) return
        if (initStatus != TextToSpeech.SUCCESS) {
            Log.w(TTS_TAG, "Initialization failed code=$initStatus")
            if (preferredGoogleEngine && !fallbackAttempted) {
                fallbackAttempted = true
                preferredGoogleEngine = false
                engine?.shutdown()
                engine = TextToSpeech(appContext, this)
            } else {
                _status.value = SpeechStatus.UNAVAILABLE
                queuedSpeech = null
            }
            return
        }

        val tts = engine ?: run {
            _status.value = SpeechStatus.UNAVAILABLE
            return
        }
        val listenerResult = tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) = dispatch(utteranceId) {
                if (sequencer.onUtteranceStart(it)) updateTalking(true, null)
            }

            override fun onDone(utteranceId: String?) = dispatch(utteranceId) {
                if (sequencer.onUtteranceDone(it)) updateTalking(false, null)
            }

            override fun onError(utteranceId: String?) = dispatch(utteranceId) {
                sequencer.onUtteranceError(it, null)
            }

            override fun onError(utteranceId: String?, errorCode: Int) = dispatch(utteranceId) {
                sequencer.onUtteranceError(it, errorCode)
            }

            override fun onStop(utteranceId: String?, interrupted: Boolean) = dispatch(utteranceId) {
                sequencer.onUtteranceError(it, TextToSpeech.STOPPED)
            }

            override fun onRangeStart(utteranceId: String?, start: Int, end: Int, frame: Int) =
                dispatch(utteranceId) {
                    if (sequencer.isCurrentUtterance(it)) updateTalking(true, start until end)
                }
        })
        if (listenerResult != TextToSpeech.SUCCESS) {
            Log.w(TTS_TAG, "Listener registration failed code=$listenerResult")
            _status.value = SpeechStatus.UNAVAILABLE
            queuedSpeech = null
            return
        }
        val languageResult = tts.setLanguage(Locale.US)
        if (languageResult == TextToSpeech.LANG_MISSING_DATA ||
            languageResult == TextToSpeech.LANG_NOT_SUPPORTED
        ) {
            Log.w(TTS_TAG, "English language setup failed code=$languageResult")
            _status.value = SpeechStatus.UNAVAILABLE
            queuedSpeech = null
            return
        }

        val availableVoices = tts.voices.orEmpty()
            .filter { it.locale.language == Locale.ENGLISH.language }
            .sortedWith(compareBy<Voice>({ it.locale.country != Locale.US.country }, { it.name }))
        val currentVoice = tts.voice?.takeIf { it.locale.language == Locale.ENGLISH.language }
        defaultVoiceId = currentVoice?.name ?: availableVoices.firstOrNull()?.name
        val savedVoice = _settings.value.selectedVoiceId
            ?.let { id -> availableVoices.firstOrNull { it.name == id } }
        val selectedVoice = savedVoice ?: currentVoice ?: availableVoices.firstOrNull()
        if (selectedVoice != null) tts.voice = selectedVoice
        _settings.value = _settings.value.copy(
            voices = availableVoices.map { it.toOption() },
            selectedVoiceId = selectedVoice?.name
        )
        preferences.edit().putString(PREF_VOICE, selectedVoice?.name).apply()
        _status.value = SpeechStatus.READY
        applyBaseSettings()
        queuedSpeech?.let(::startSpeech)
        queuedSpeech = null
    }

    fun speakResponse(
        responseId: Long,
        speech: String,
        emotion: String,
        innerMonologue: String? = null
    ) {
        if (lastResponseId?.let { responseId <= it } == true) return
        lastResponseId = responseId
        val narration = PendingSpeech(
            responseId = responseId,
            speech = speech,
            emotion = emotion,
            innerMonologue = innerMonologue
        )
        replaceSpeech(narration)
    }

    internal suspend fun playCue(text: String, emotion: String): Boolean {
        if (_status.value != SpeechStatus.READY) return false
        var activeCue: PlaybackCue? = null
        return try {
            withTimeoutOrNull(15_000L) {
                suspendCancellableCoroutine { continuation ->
                    val callbacks = PlaybackCue { if (continuation.isActive) continuation.resume(it) }
                    activeCue = callbacks
                    applyEmotionSettings(emotion)
                    sequencer.speakCue(text, callbacks)
                }
            } ?: false
        } finally {
            activeCue?.let(sequencer::cancelCue)
        }
    }

    fun speakText(text: String, emotion: String) {
        replaceSpeech(PendingSpeech(null, text, emotion, null))
    }

    fun trySpeakTheatrical(text: String): Boolean {
        if (_status.value != SpeechStatus.READY || sequencer.isPlaybackBusy || text.isBlank()) return false
        applyEmotionSettings("CONFIDENT")
        return sequencer.trySpeakTheatrical(text)
    }

    fun cancelTheatrical() = sequencer.cancelTheatrical()

    fun setPitch(pitch: Float) {
        val value = pitch.coerceIn(MIN_PITCH, MAX_PITCH)
        _settings.value = _settings.value.copy(pitch = value)
        preferences.edit().putFloat(PREF_PITCH, value).apply()
        applyBaseSettings()
    }

    fun setSpeechRate(rate: Float) {
        val value = rate.coerceIn(MIN_RATE, MAX_RATE)
        _settings.value = _settings.value.copy(speechRate = value)
        preferences.edit().putFloat(PREF_RATE, value).apply()
        applyBaseSettings()
    }

    fun selectVoice(voiceId: String) {
        val voice = engine?.voices.orEmpty().firstOrNull {
            it.name == voiceId && it.locale.language == Locale.ENGLISH.language
        } ?: return
        if (runCatching { engine?.voice = voice }.isSuccess) {
            _settings.value = _settings.value.copy(selectedVoiceId = voice.name)
            preferences.edit().putString(PREF_VOICE, voice.name).apply()
        }
    }

    fun restoreDefaults() {
        defaultVoiceId?.let(::selectVoice)
        _settings.value = _settings.value.copy(pitch = DEFAULT_PITCH, speechRate = DEFAULT_RATE)
        preferences.edit()
            .putFloat(PREF_PITCH, DEFAULT_PITCH)
            .putFloat(PREF_RATE, DEFAULT_RATE)
            .apply()
        applyBaseSettings()
    }

    fun testVoice() {
        speakText(
            "Hello! I am OVERTHINKER. I am excited to meet you, although I have several questions about the meeting.",
            "CURIOUS"
        )
    }

    fun testBothVoices() {
        replaceSpeech(
            PendingSpeech(
                responseId = null,
                speech = "Hello. I have completed my analysis.",
                emotion = "",
                innerMonologue = "Wait. Did I actually understand what I just said?"
            )
        )
    }

    fun stop() {
        interruptCurrentNarration()
    }

    fun close() {
        interruptCurrentNarration()
        engine?.shutdown()
        engine = null
        _status.value = SpeechStatus.CLOSED
    }

    private fun createEngine(): TextToSpeech =
        findGoogleEngine(appContext)?.let { TextToSpeech(appContext, this, it) }
            ?: TextToSpeech(appContext, this)

    private fun applyBaseSettings() {
        if (_status.value != SpeechStatus.READY) return
        engine?.setPitch(_settings.value.pitch)
        engine?.setSpeechRate(_settings.value.speechRate)
    }

    private fun updateTalking(isSpeaking: Boolean, wordRange: IntRange?) {
        _settings.value = _settings.value.copy(
            isSpeaking = isSpeaking,
            currentWordRange = wordRange
        )
    }

    private fun replaceSpeech(speech: PendingSpeech) {
        if (_status.value == SpeechStatus.INITIALIZING) {
            queuedSpeech = speech
        } else if (_status.value == SpeechStatus.READY) {
            startSpeech(speech)
        }
    }

    private fun startSpeech(speech: PendingSpeech) {
        if (_status.value != SpeechStatus.READY) return
        applyEmotionSettings(speech.emotion)
        sequencer.speakResponse(speech.responseId, speech.speech, speech.innerMonologue)
    }

    private fun applyEmotionSettings(emotion: String) {
        val profile = emotionProfile(emotion)
        val settings = _settings.value
        val pitch = (settings.pitch + profile.pitchOffset).coerceIn(MIN_PITCH, MAX_PITCH)
        val rate = (settings.speechRate + profile.rateOffset).coerceIn(MIN_RATE, MAX_RATE)
        engine?.setPitch(pitch)
        engine?.setSpeechRate(rate)
    }

    private fun dispatch(id: String?, action: (String) -> Unit) {
        if (id == null) return
        mainHandler.post {
            if (_status.value == SpeechStatus.READY) action(id)
        }
    }

    private fun interruptCurrentNarration() {
        queuedSpeech = null
        sequencer.interrupt()
    }

    private data class PendingSpeech(
        val responseId: Long?,
        val speech: String,
        val emotion: String,
        val innerMonologue: String?
    )

    private fun emotionProfile(emotion: String): VoiceProfile =
        when (emotion.uppercase(Locale.ROOT)) {
            "IDLE" -> VoiceProfile(-0.05f, 0.00f)
            "CURIOUS" -> VoiceProfile(0.08f, 0.06f)
            "THINKING" -> VoiceProfile(-0.04f, -0.04f)
            "ANXIOUS" -> VoiceProfile(0.04f, 0.10f)
            "CONFIDENT" -> VoiceProfile(-0.02f, 0.04f)
            "CONFUSED" -> VoiceProfile(0.05f, -0.02f)
            "REGRETTING" -> VoiceProfile(-0.08f, -0.07f)
            "EXCITED" -> VoiceProfile(0.12f, 0.12f)
            else -> VoiceProfile(0.00f, 0.00f)
        }

    private fun Voice.toOption() = SpeechVoiceOption(
        id = name,
        label = "${locale.toLanguageTag()} · $name"
    )

    private data class VoiceProfile(val pitchOffset: Float, val rateOffset: Float)

    companion object {
        const val DEFAULT_PITCH = 1.20f
        const val DEFAULT_RATE = 0.92f
        const val MIN_PITCH = 0.8f
        const val MAX_PITCH = 1.6f
        const val MIN_RATE = 0.7f
        const val MAX_RATE = 1.2f

        private const val TTS_TAG = "OVERTHINKER_TTS"
        private const val GOOGLE_TTS_PACKAGE = "com.google.android.tts"
        private const val PREFERENCES_NAME = "overthinker_speech"
        private const val PREF_PITCH = "pitch"
        private const val PREF_RATE = "speech_rate"
        private const val PREF_VOICE = "voice"

        private fun findGoogleEngine(context: Context): String? {
            val intent = Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE)
            return context.packageManager.queryIntentServices(intent, 0)
                .firstOrNull { it.serviceInfo.packageName == GOOGLE_TTS_PACKAGE }
                ?.serviceInfo?.packageName
        }
    }
}
