package com.example.soundbox

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.speech.tts.TextToSpeech
import android.util.Log
import com.example.data.model.ChimePreset
import com.example.data.model.SoundboxSettings
import com.example.data.model.VoiceLanguage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

class SoundboxAudioEngine(context: Context) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Volatile
    private var tts: TextToSpeech? = null

    @Volatile
    private var ttsReady = false

    @Volatile
    private var pendingAnnouncement: Pair<String, SoundboxSettings>? = null

    private var activeMediaPlayer: MediaPlayer? = null

    init {
        initTts()
    }

    private fun initTts() {
        try {
            tts = TextToSpeech(appContext) { status ->
                ttsReady = status == TextToSpeech.SUCCESS
                if (ttsReady) {
                    tts?.setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    val queued = pendingAnnouncement
                    if (queued != null) {
                        pendingAnnouncement = null
                        dispatchSpeech(queued.first, queued.second)
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "TTS initialization failed: ${e.message}")
        }
    }

    fun announcePayment(
        amountPaise: Long,
        payerName: String,
        upiApp: String,
        settings: SoundboxSettings,
    ) {
        scope.launch {
            if (settings.boostVolume) {
                boostMusicStreamIfMuted()
            }
            if (settings.vibrateOnPayment) {
                triggerHapticPulse()
            }

            playChime(settings.chimePreset, settings.customAudioUri)

            if (settings.voiceEnabled) {
                delay(520L)
                speakAnnouncement(amountPaise, payerName, upiApp, settings)
            }
        }
    }

    fun previewChime(preset: ChimePreset, customUri: String = "") {
        scope.launch {
            playChime(preset, customUri)
        }
    }

    private fun playChime(preset: ChimePreset, customUri: String) {
        if (preset == ChimePreset.CUSTOM_AUDIO && customUri.isNotBlank()) {
            val playedCustom = playCustomAudioUri(customUri)
            if (playedCustom) return
        }

        val notes: List<Pair<Double, Int>> = when (preset) {
            ChimePreset.TEMPLE_BELL -> listOf(528.0 to 180, 792.0 to 320)
            ChimePreset.CASH_REGISTER -> listOf(1318.5 to 110, 2093.0 to 260)
            ChimePreset.FINTECH_PING -> listOf(659.25 to 110, 880.0 to 120, 1318.5 to 260)
            ChimePreset.SOFT_LOUNGE -> listOf(440.0 to 150, 554.37 to 150, 659.25 to 260)
            ChimePreset.CUSTOM_AUDIO -> listOf(659.25 to 120, 987.77 to 260)
        }
        playSynthesizedChime(notes)
    }

    private fun playCustomAudioUri(uriString: String): Boolean {
        return try {
            activeMediaPlayer?.release()
            val player = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_NOTIFICATION_EVENT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                setDataSource(appContext, Uri.parse(uriString))
                prepare()
                setOnCompletionListener { mp ->
                    mp.release()
                    if (activeMediaPlayer === mp) activeMediaPlayer = null
                }
                start()
            }
            activeMediaPlayer = player
            true
        } catch (e: Exception) {
            Log.w(TAG, "Custom audio playback fallback to synthesized chime: ${e.message}")
            false
        }
    }

    private fun playSynthesizedChime(notes: List<Pair<Double, Int>>) {
        val sampleRate = 22050
        val totalSamples = notes.sumOf { (_, ms) -> (sampleRate * ms) / 1000 }
        if (totalSamples <= 0) return

        val pcm = ShortArray(totalSamples)
        var cursor = 0
        for ((freq, durationMs) in notes) {
            val count = (sampleRate * durationMs) / 1000
            for (i in 0 until count) {
                val t = i.toDouble() / sampleRate.toDouble()
                val attack = (i.toDouble() / (sampleRate * 0.012)).coerceIn(0.0, 1.0)
                val decay = exp(-6.5 * t)
                val fundamental = sin(2.0 * PI * freq * t)
                val harmonic = 0.35 * sin(2.0 * PI * (freq * 2.0) * t)
                val sample = ((fundamental + harmonic) * attack * decay * 0.65 * Short.MAX_VALUE)
                    .toInt()
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                if (cursor < pcm.size) {
                    pcm[cursor++] = sample.toShort()
                }
            }
        }

        try {
            val minBuffer = AudioTrack.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(pcm.size * 2)

            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_NOTIFICATION_EVENT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(minBuffer)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()

            track.write(pcm, 0, pcm.size)
            track.play()
            val totalDurationMs = notes.sumOf { it.second }.toLong()
            Thread.sleep(totalDurationMs + 80L)
            track.stop()
            track.release()
        } catch (e: Exception) {
            Log.w(TAG, "AudioTrack chime error: ${e.message}")
        }
    }

    private fun speakAnnouncement(
        amountPaise: Long,
        payerName: String,
        upiApp: String,
        settings: SoundboxSettings,
    ) {
        val lang: VoiceLanguage = settings.voiceLanguage
        val rupeesWhole = amountPaise / 100L
        val paiseRem = amountPaise % 100L
        val spokenAmount = if (paiseRem == 0L) "$rupeesWhole" else "$rupeesWhole.${paiseRem.toString().padStart(2, '0')}"

        val cleanPayer = payerName.ifBlank { "customer" }
        val message = when (lang) {
            VoiceLanguage.ENGLISH_IN ->
                "Received $spokenAmount ${lang.rupeesWord} ${lang.fromWord} $cleanPayer on $upiApp."
            else ->
                "${lang.receivedPrefix} $spokenAmount ${lang.rupeesWord}, $cleanPayer ${lang.fromWord}."
        }

        if (!ttsReady || tts == null) {
            pendingAnnouncement = message to settings
            return
        }
        dispatchSpeech(message, settings)
    }

    private fun dispatchSpeech(message: String, settings: SoundboxSettings) {
        val engine = tts ?: return
        val locale = Locale.forLanguageTag(settings.voiceLanguage.localeTag)
        val availability = engine.isLanguageAvailable(locale)
        if (availability >= TextToSpeech.LANG_AVAILABLE) {
            engine.language = locale
        } else {
            engine.language = Locale("en", "IN")
        }
        engine.setSpeechRate(settings.speechRate.coerceIn(0.6f, 1.5f))
        engine.setPitch(1.02f)
        engine.speak(message, TextToSpeech.QUEUE_FLUSH, null, "paychime_${System.currentTimeMillis()}")
    }

    private fun boostMusicStreamIfMuted() {
        try {
            val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            val currentVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
            val targetVol = (maxVol * 0.78f).toInt().coerceAtLeast(1)
            if (currentVol < targetVol) {
                audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, targetVol, 0)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Unable to adjust audio stream volume: ${e.message}")
        }
    }

    private fun triggerHapticPulse() {
        try {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = appContext.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                vm?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                appContext.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            } ?: return

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator.vibrate(
                    VibrationEffect.createWaveform(longArrayOf(0L, 90L, 70L, 140L), -1)
                )
            } else {
                @Suppress("DEPRECATION")
                vibrator.vibrate(longArrayOf(0L, 90L, 70L, 140L), -1)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Vibration unavailable: ${e.message}")
        }
    }

    fun release() {
        activeMediaPlayer?.release()
        activeMediaPlayer = null
        tts?.stop()
        tts?.shutdown()
        tts = null
    }

    companion object {
        private const val TAG = "SoundboxAudioEngine"
    }
}
