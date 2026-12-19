package com.imu.pullup.feedback

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.imu.pullup.core.AlertType
import java.util.Locale

/**
 * Voice feedback (the phone sits beside the user; no vibration). Thread-safe; no method throws.
 * If no Chinese TTS voice exists, [voiceAvailable] becomes false and a short beep replaces speech.
 */
class Feedback(context: Context) : CueSink {
    private val appContext: Context = context.applicationContext ?: context
    private val lock = Any()
    private val clock: () -> Long = { SystemClock.elapsedRealtime() }
    private val speechLimiter = CueLimiter(clock)
    private val fatigueCue = FatigueCue()

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var released = false
    private val pending = ArrayList<PendingCue>()
    private val activeUtterances = HashSet<String>()
    private var utteranceCounter = 0L

    /** Optimistic (true) while the engine is still initialising; false once init failed or no Chinese voice. */
    @Volatile
    private var voiceAvail = true
    val voiceAvailable: Boolean get() = voiceAvail

    @Volatile var voiceEnabled: Boolean = true
    /** Count reps aloud. On by default: voice is the only per-rep feedback for a solo user. */
    @Volatile var speakRepNumbers: Boolean = true

    private val audioManager: AudioManager? =
        try { appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager } catch (t: Throwable) { null }
    private var focusRequest: AudioFocusRequest? = null
    private val speechAttrs: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    private var tone: ToneGenerator? = null

    init {
        // Hold the lock so the init callback (possibly on another thread) sees the assigned field.
        synchronized(lock) {
            try {
                tts = TextToSpeech(appContext) { status -> onTtsInit(status) }
            } catch (t: Throwable) {
                voiceAvail = false
            }
        }
    }

    // ---------------------------------------------------------------- public API

    override fun alert(type: AlertType) = safe {
        speakLimited(AlertText.spoken(type), "alert:$type", CuePriority.NORMAL)
    }

    override fun repCounted(index: Int) = safe {
        if (speakRepNumbers) speakLimited(index.toString(), "rep", CuePriority.LOW, keyGapMs = 0L)
    }

    override fun fatigueHigh(index0to100: Int) = safe {
        val level = fatigueCue.update(index0to100) ?: return@safe
        when (level) {
            FatigueCue.Level.HIGH -> {
                speakLimited(CueText.FATIGUE_HIGH, "fatigue_high", CuePriority.SAFETY)
            }
            FatigueCue.Level.VERY_HIGH -> {
                speakLimited(CueText.FATIGUE_VERY_HIGH, "fatigue_very_high", CuePriority.SAFETY)
            }
        }
    }

    /** Call at the start of every set so the fatigue cues can fire again. */
    override fun resetSet() = safe { fatigueCue.reset() }

    override fun calibrationDone() = safe {
        speakLimited(CueText.CALIBRATION_DONE, "calib_ok", CuePriority.NORMAL)
    }

    override fun calibrationFailed() = safe {
        speakLimited(CueText.CALIBRATION_FAILED, "calib_fail", CuePriority.NORMAL)
    }

    override fun sensorLost() = safe {
        speakLimited(CueText.SENSOR_LOST, "sensor_lost", CuePriority.SAFETY)
    }

    override fun sensorBack() = safe {
        speakLimited(CueText.SENSOR_BACK, "sensor_back", CuePriority.NORMAL)
    }

    override fun cameraLost() = safe {
        speakLimited(CueText.CAMERA_LOST, "camera_lost", CuePriority.NORMAL)
    }

    /** Generic cue; rate limited like any other normal cue. */
    override fun speak(text: String) = safe { speakLimited(text, "text:$text", CuePriority.NORMAL) }

    fun release() = safe {
        synchronized(lock) {
            if (released) return@safe
            released = true
            pending.clear()
            activeUtterances.clear()
            try { tts?.stop() } catch (t: Throwable) { }
            try { tts?.shutdown() } catch (t: Throwable) { }
            tts = null
            abandonFocus()
            try { tone?.release() } catch (t: Throwable) { }
            tone = null
        }
    }

    // ---------------------------------------------------------------- speech

    private fun speakLimited(text: String, key: String, priority: CuePriority, keyGapMs: Long? = null) {
        if (!voiceEnabled) return
        synchronized(lock) {
            if (released) return
            val ok = if (keyGapMs == null) speechLimiter.tryAcquire(key, priority)
            else speechLimiter.tryAcquire(key, priority, keyGapMs)
            if (!ok) return
            if (!voiceAvail) {
                beep() // no speech engine: every cue, including rep counts, becomes a short beep
                return
            }
            val flush = priority == CuePriority.SAFETY
            if (!ttsReady) {
                pending.add(PendingCue(text, clock(), flush))
                while (pending.size > MAX_PENDING) pending.removeAt(0)
                return
            }
            doSpeak(text, flush)
        }
    }

    /** Caller holds [lock]. */
    private fun doSpeak(text: String, flush: Boolean) {
        val engine = tts ?: return
        try {
            val id = "u${++utteranceCounter}"
            requestFocus()
            activeUtterances.add(id)
            val mode = if (flush) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
            val rc = engine.speak(text, mode, null, id)
            if (rc != TextToSpeech.SUCCESS) {
                activeUtterances.remove(id)
                if (activeUtterances.isEmpty()) abandonFocus()
            }
        } catch (t: Throwable) {
            // Never propagate.
        }
    }

    private fun onTtsInit(status: Int) {
        try {
            synchronized(lock) {
                if (released) return
                val engine = tts
                if (status != TextToSpeech.SUCCESS || engine == null) {
                    failVoice()
                    return
                }
                if (!trySetLanguage(engine, Locale.SIMPLIFIED_CHINESE) && !trySetLanguage(engine, Locale.CHINESE)) {
                    failVoice()
                    return
                }
                try { engine.setAudioAttributes(speechAttrs) } catch (t: Throwable) { }
                engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {}
                    override fun onDone(utteranceId: String?) = utteranceEnded(utteranceId)

                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) = utteranceEnded(utteranceId)
                    override fun onError(utteranceId: String?, errorCode: Int) = utteranceEnded(utteranceId)
                    override fun onStop(utteranceId: String?, interrupted: Boolean) = utteranceEnded(utteranceId)
                })
                ttsReady = true
                val fresh = dropStale(pending.toList(), clock())
                pending.clear()
                for (cue in fresh) doSpeak(cue.text, cue.flush)
            }
        } catch (t: Throwable) {
            synchronized(lock) { failVoice() }
        }
    }

    /** Caller holds [lock]. */
    private fun failVoice() {
        voiceAvail = false
        ttsReady = false
        pending.clear()
    }

    private fun trySetLanguage(engine: TextToSpeech, locale: Locale): Boolean = try {
        // LANG_AVAILABLE (0), LANG_COUNTRY_AVAILABLE (1), LANG_COUNTRY_VAR_AVAILABLE (2) are usable; negatives are not.
        engine.setLanguage(locale) >= TextToSpeech.LANG_AVAILABLE
    } catch (t: Throwable) {
        false
    }

    private fun utteranceEnded(id: String?) {
        try {
            synchronized(lock) {
                if (id != null) activeUtterances.remove(id)
                if (activeUtterances.isEmpty()) abandonFocus()
            }
        } catch (t: Throwable) {
        }
    }

    // ---------------------------------------------------------------- audio focus / beep

    /** Caller holds [lock]. */
    private fun requestFocus() {
        val am = audioManager ?: return
        if (focusRequest != null) return
        try {
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(speechAttrs)
                .setOnAudioFocusChangeListener { }
                .build()
            am.requestAudioFocus(req)
            focusRequest = req
        } catch (t: Throwable) {
        }
    }

    /** Caller holds [lock]. */
    private fun abandonFocus() {
        val req = focusRequest ?: return
        focusRequest = null
        try { audioManager?.abandonAudioFocusRequest(req) } catch (t: Throwable) { }
    }

    /** Caller holds [lock]. Fallback sound when no voice exists. */
    private fun beep() {
        try {
            val t = tone ?: ToneGenerator(AudioManager.STREAM_NOTIFICATION, 80).also { tone = it }
            t.startTone(ToneGenerator.TONE_PROP_BEEP, 150)
        } catch (t: Throwable) {
        }
    }

    private inline fun safe(block: () -> Unit) {
        try {
            block()
        } catch (t: Throwable) {
            // Feedback must never crash the session.
        }
    }

    private companion object {
        const val MAX_PENDING = 5
    }
}
