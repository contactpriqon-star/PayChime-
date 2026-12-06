package com.example.soundbox

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import com.example.data.model.SoundboxSettings
import com.example.data.model.VoiceLanguage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

enum class TtsEngineState(val label: String) {
    INITIALIZING("INITIALIZING"),
    READY("TTS READY"),
    SPEAKING("ANNOUNCING"),
    UNAVAILABLE("UNAVAILABLE"),
}

data class TtsStatusSnapshot(
    val state: TtsEngineState = TtsEngineState.INITIALIZING,
    val activeLocale: String = "en-IN",
    val lastAnnouncement: String = "",
    val queuedCount: Int = 0,
)

private data class QueuedVoiceUtterance(
    val message: String,
    val settings: SoundboxSettings,
    val flushExisting: Boolean = false,
)

/**
 * Dedicated Android TextToSpeech service for real-time audible UPI payment confirmations.
 * Handles engine lifecycle, FIFO cold-start queueing, non-interrupting QUEUE_ADD dispatch
 * for back-to-back payments, transient ducking AudioFocus, and UtteranceProgressListener state.
 */
class PaymentAnnouncementTtsService(context: Context) {
    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    private val queueLock = Any()
    private val pendingBeforeReady = ArrayDeque<QueuedVoiceUtterance>()
    private val inFlightCount = AtomicInteger(0)

    @Volatile
    private var tts: TextToSpeech? = null

    @Volatile
    private var isReady = false

    private var activeFocusRequest: AudioFocusRequest? = null

    private val _status = MutableStateFlow(TtsStatusSnapshot())
    val status: StateFlow<TtsStatusSnapshot> = _status.asStateFlow()

    private val speechAttributes: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    init {
        initializeEngine()
    }

    private fun initializeEngine() {
        try {
            tts = TextToSpeech(appContext) { initStatus ->
                if (initStatus == TextToSpeech.SUCCESS) {
                    isReady = true
                    tts?.setAudioAttributes(speechAttributes)
                    tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) {
                            _status.update { it.copy(state = TtsEngineState.SPEAKING) }
                        }

                        override fun onDone(utteranceId: String?) {
                            onUtteranceFinished()
                        }

                        @Deprecated("Deprecated in Java")
                        override fun onError(utteranceId: String?) {
                            onUtteranceFinished()
                        }

                        override fun onError(utteranceId: String?, errorCode: Int) {
                            Log.w(TAG, "TTS utterance error code=$errorCode id=$utteranceId")
                            onUtteranceFinished()
                        }
                    })
                    _status.update { it.copy(state = TtsEngineState.READY) }
                    drainColdStartQueue()
                } else {
                    isReady = false
                    _status.update { it.copy(state = TtsEngineState.UNAVAILABLE, queuedCount = 0) }
                    Log.w(TAG, "Android TextToSpeech initialization returned status=$initStatus")
                }
            }
        } catch (e: Exception) {
            isReady = false
            _status.update { it.copy(state = TtsEngineState.UNAVAILABLE, queuedCount = 0) }
            Log.w(TAG, "Unable to create Android TextToSpeech engine: ${e.message}")
        }
    }

    /**
     * Announces a confirmed UPI payment in real time, queueing consecutively if another
     * payment confirmation is currently being spoken.
     */
    fun announcePaymentConfirmation(
        amountPaise: Long,
        payerName: String,
        upiApp: String,
        settings: SoundboxSettings,
    ) {
        if (!settings.voiceEnabled) return
        val spokenMessage = buildPaymentConfirmationText(
            amountPaise = amountPaise,
            payerName = payerName,
            upiApp = upiApp,
            language = settings.voiceLanguage,
        )
        enqueueOrSpeak(QueuedVoiceUtterance(spokenMessage, settings, flushExisting = false))
    }

    /**
     * Speaks a sample ₹450 confirmation immediately so merchants can test voice language & speed.
     */
    fun previewVoiceAnnouncement(settings: SoundboxSettings) {
        val sampleText = buildPaymentConfirmationText(
            amountPaise = 45000L,
            payerName = "Ananya",
            upiApp = "Google Pay",
            language = settings.voiceLanguage,
        )
        enqueueOrSpeak(QueuedVoiceUtterance(sampleText, settings, flushExisting = true))
    }

    fun speakConfirmationText(message: String, settings: SoundboxSettings, flushExisting: Boolean = false) {
        if (message.isBlank()) return
        enqueueOrSpeak(QueuedVoiceUtterance(message, settings, flushExisting = flushExisting))
    }

    fun stopSpeaking() {
        synchronized(queueLock) {
            pendingBeforeReady.clear()
        }
        inFlightCount.set(0)
        try {
            tts?.stop()
        } catch (_: Exception) {
        }
        abandonTransientAudioFocus()
        if (isReady) {
            _status.update { it.copy(state = TtsEngineState.READY, queuedCount = 0) }
        }
    }

    fun buildPaymentConfirmationText(
        amountPaise: Long,
        payerName: String,
        upiApp: String,
        language: VoiceLanguage,
    ): String {
        val rupeesWhole = amountPaise / 100L
        val paiseRem = amountPaise % 100L
        val spokenAmount = if (paiseRem == 0L) {
            "$rupeesWhole"
        } else {
            "$rupeesWhole.${paiseRem.toString().padStart(2, '0')}"
        }
        val cleanPayer = payerName.trim().ifBlank { "customer" }
        val cleanApp = upiApp.trim().ifBlank { "UPI" }

        return when (language) {
            VoiceLanguage.ENGLISH_IN ->
                "Payment confirmed. Received $spokenAmount ${language.rupeesWord} ${language.fromWord} $cleanPayer on $cleanApp."
            else ->
                "${language.receivedPrefix} $spokenAmount ${language.rupeesWord}, $cleanPayer ${language.fromWord}."
        }
    }

    private fun enqueueOrSpeak(utterance: QueuedVoiceUtterance) {
        val engine = tts
        if (!isReady || engine == null) {
            synchronized(queueLock) {
                if (utterance.flushExisting) {
                    pendingBeforeReady.clear()
                }
                if (pendingBeforeReady.size >= MAX_QUEUED_UTTERANCES) {
                    pendingBeforeReady.removeFirst()
                }
                pendingBeforeReady.addLast(utterance)
                val qSize = pendingBeforeReady.size
                _status.update { it.copy(queuedCount = qSize) }
            }
            return
        }
        dispatchToEngine(engine, utterance)
    }

    private fun drainColdStartQueue() {
        val engine = tts ?: return
        val items = mutableListOf<QueuedVoiceUtterance>()
        synchronized(queueLock) {
            while (pendingBeforeReady.isNotEmpty()) {
                items.add(pendingBeforeReady.removeFirst())
            }
        }
        items.forEach { dispatchToEngine(engine, it) }
    }

    private fun dispatchToEngine(engine: TextToSpeech, utterance: QueuedVoiceUtterance) {
        try {
            requestTransientAudioFocus()

            val targetLocale = Locale.forLanguageTag(utterance.settings.voiceLanguage.localeTag)
            val availability = engine.isLanguageAvailable(targetLocale)
            val appliedLocaleTag = if (availability >= TextToSpeech.LANG_AVAILABLE) {
                engine.language = targetLocale
                utterance.settings.voiceLanguage.localeTag
            } else {
                engine.language = Locale("en", "IN")
                "en-IN"
            }

            engine.setSpeechRate(utterance.settings.speechRate.coerceIn(0.6f, 1.5f))
            engine.setPitch(1.02f)

            val queueMode = if (utterance.flushExisting) {
                inFlightCount.set(1)
                TextToSpeech.QUEUE_FLUSH
            } else {
                inFlightCount.incrementAndGet()
                TextToSpeech.QUEUE_ADD
            }

            val utteranceId = "paychime_tts_${System.currentTimeMillis()}_${inFlightCount.get()}"
            _status.update {
                it.copy(
                    state = TtsEngineState.SPEAKING,
                    activeLocale = appliedLocaleTag,
                    lastAnnouncement = utterance.message,
                    queuedCount = inFlightCount.get().coerceAtLeast(0),
                )
            }

            val speakCode = engine.speak(utterance.message, queueMode, null, utteranceId)
            if (speakCode == TextToSpeech.ERROR) {
                onUtteranceFinished()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed speaking payment confirmation: ${e.message}")
            onUtteranceFinished()
        }
    }

    private fun onUtteranceFinished() {
        val remaining = inFlightCount.decrementAndGet().coerceAtLeast(0)
        if (remaining == 0) {
            inFlightCount.set(0)
            abandonTransientAudioFocus()
            _status.update {
                it.copy(
                    state = if (isReady) TtsEngineState.READY else TtsEngineState.UNAVAILABLE,
                    queuedCount = 0,
                )
            }
        } else {
            _status.update { it.copy(queuedCount = remaining) }
        }
    }

    private fun requestTransientAudioFocus() {
        val am = audioManager ?: return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                    .setAudioAttributes(speechAttributes)
                    .setWillPauseWhenDucked(false)
                    .build()
                activeFocusRequest = request
                am.requestAudioFocus(request)
            } else {
                @Suppress("DEPRECATION")
                am.requestAudioFocus(
                    null,
                    AudioManager.STREAM_MUSIC,
                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK,
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "Unable to request transient audio focus: ${e.message}")
        }
    }

    private fun abandonTransientAudioFocus() {
        val am = audioManager ?: return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                activeFocusRequest?.let { am.abandonAudioFocusRequest(it) }
                activeFocusRequest = null
            } else {
                @Suppress("DEPRECATION")
                am.abandonAudioFocus(null)
            }
        } catch (_: Exception) {
        }
    }

    fun release() {
        stopSpeaking()
        try {
            tts?.shutdown()
        } catch (_: Exception) {
        }
        tts = null
        isReady = false
    }

    companion object {
        private const val TAG = "PaymentTtsService"
        private const val MAX_QUEUED_UTTERANCES = 12
    }
}
