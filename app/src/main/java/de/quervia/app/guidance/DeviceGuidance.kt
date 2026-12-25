package de.quervia.app.guidance

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import android.util.Log
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

/**
 * Speaks with a German voice that is installed on the device and never with one that needs the network, ducks other audio
 * while speaking, and vibrates. Without such a voice it only vibrates and says why.
 */
internal class DeviceGuidance(context: Context) : Guidance {
    private val context = context.applicationContext
    private val audio = this.context.getSystemService(AudioManager::class.java)
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK).setAudioAttributes(attributes).build()
    private var speech: TextToSpeech? = null

    @Volatile private var ready = false
    private val utterance = AtomicLong(0L)

    /** The utterance being said and when it began; the engine tells of its end on another thread. */
    @Volatile private var current: Pair<String, Long>? = null

    override val speaking get() = current?.let { (_, since) -> SystemClock.elapsedRealtime() - since < LONGEST_MS } == true

    @Volatile override var problem: String? = null
        private set

    override fun start() {
        if (speech != null) return
        speech = TextToSpeech(context) { status ->
            val tts = speech ?: return@TextToSpeech
            val voice = if (status == TextToSpeech.SUCCESS) offlineGerman(tts) else null
            if (voice == null) {
                problem = NO_VOICE
                return@TextToSpeech
            }
            tts.voice = voice
            tts.setAudioAttributes(attributes)
            tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) = Unit
                override fun onDone(utteranceId: String?) {
                    audio.abandonAudioFocusRequest(focus)
                    // Last: whoever waits for the end asks for the focus again.
                    over(utteranceId)
                }

                override fun onStop(utteranceId: String?, interrupted: Boolean) = over(utteranceId)

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    failed()
                }
                override fun onError(utteranceId: String?, errorCode: Int) {
                    failed()
                }
            })
            ready = true
        }
    }

    private fun offlineGerman(tts: TextToSpeech): Voice? = runCatching {
        tts.voices.orEmpty().filter { voice ->
            voice.locale.language == Locale.GERMAN.language &&
                !voice.isNetworkConnectionRequired &&
                TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in voice.features
        }.maxByOrNull { (if (it.locale.country == "DE") GERMANY_FIRST else 0) + it.quality }
    }.getOrNull()

    override fun announce(announcement: Announcement, speak: Boolean) {
        announcement.haptic?.let(::vibrate)
        val tts = speech
        if (!speak || !ready || tts == null) return
        // Android 17 refuses the focus and silences the speech of an app in the background without a foreground service.
        if (audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) Log.w(TAG, "Audio focus refused for an announcement")
        val id = "u-${utterance.incrementAndGet()}"
        current = id to SystemClock.elapsedRealtime()
        if (tts.speak(announcement.text, TextToSpeech.QUEUE_FLUSH, OFFLINE_ONLY, id) != TextToSpeech.SUCCESS) current = null
    }

    /** The end of [id] may be told only after the next one has begun. */
    private fun over(id: String?) {
        if (current?.first == id) current = null
    }

    /** An offline voice whose data is missing cannot speak; it must not fall back to the engine's server voice. */
    private fun failed() {
        audio.abandonAudioFocusRequest(focus)
        ready = false
        current = null
        problem = NO_VOICE
    }

    private fun vibrate(haptic: Haptic) {
        val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(VibratorManager::class.java)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Vibrator::class.java)
        }
        vibrator?.takeIf { it.hasVibrator() }?.vibrate(VibrationEffect.createWaveform(haptic.pattern, -1))
    }

    override fun stop() {
        speech?.stop()
        speech?.shutdown()
        speech = null
        ready = false
        current = null
        audio.abandonAudioFocusRequest(focus)
    }

    private companion object {
        const val TAG = "DeviceGuidance"

        /** Longer than any announcement takes: an engine that never tells of the end must not silence the guidance. */
        const val LONGEST_MS = 12_000L

        /** Larger than any voice quality, so a voice from Germany wins over a better one from Austria or Switzerland. */
        const val GERMANY_FIRST = 1000

        // Google's engine switches a "local" voice to its server voice when the voice data is missing, unless told not to.
        @Suppress("DEPRECATION")
        val OFFLINE_ONLY = Bundle().apply {
            putString(TextToSpeech.Engine.KEY_FEATURE_EMBEDDED_SYNTHESIS, "true")
            putString(TextToSpeech.Engine.KEY_FEATURE_NETWORK_SYNTHESIS, "false")
        }
        const val NO_VOICE = "Keine deutsche Offline-Stimme installiert – Ansagen sind aus, Vibration bleibt. " +
            "Stimme in den Android-Einstellungen unter „Sprachausgabe“ herunterladen."
    }
}
