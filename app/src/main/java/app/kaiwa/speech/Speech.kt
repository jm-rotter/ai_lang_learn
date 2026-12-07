package app.kaiwa.speech

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

/**
 * Wraps Android's SpeechRecognizer. Must be created and used on the main thread.
 * Pixel devices ship Google's recognizer, with on-device Japanese once the language pack is installed.
 *
 * Each [start] creates a fresh recognizer; callbacks from a previous (cancelled/destroyed) one are ignored,
 * and at most one of onFinal/onError is delivered per session (some engines send onError after onResults).
 */
class Listener(private val context: Context) {
    interface Callbacks {
        fun onPartial(text: String)
        fun onFinal(text: String)
        fun onError(message: String?) // null = nothing heard, not a real error
        fun onLevel(rms: Float)
    }

    private val main = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var retry: Runnable? = null
    var isListening = false
        private set

    val available: Boolean get() = SpeechRecognizer.isRecognitionAvailable(context)

    fun start(languageTag: String, cb: Callbacks) {
        stopInternal()
        isListening = true
        launch(languageTag, cb, attempt = 0, onDevice = true)
    }

    private val onDeviceAvailable: Boolean
        get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && SpeechRecognizer.isOnDeviceRecognitionAvailable(context)

    /**
     * [onDevice]: use Android's fully on-device recognizer when the phone has one (API 33+). If its language
     * pack isn't installed we retry once with the normal recognizer, asking it to stay offline when it can.
     */
    private fun launch(languageTag: String, cb: Callbacks, attempt: Int, onDevice: Boolean) {
        val useOnDevice = onDevice && onDeviceAvailable
        val r = if (useOnDevice && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
            SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        else SpeechRecognizer.createSpeechRecognizer(context)
        recognizer = r
        var ready = false
        var finished = false

        /** Ends this session once; returns false if it's stale or already ended. */
        fun end(): Boolean {
            if (recognizer !== r || finished) return false
            finished = true
            isListening = false
            return true
        }

        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) { ready = true }
            override fun onBeginningOfSpeech() { ready = true }
            override fun onRmsChanged(rmsdB: Float) { if (recognizer === r && !finished) cb.onLevel(rmsdB) }
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onEvent(eventType: Int, params: Bundle?) {}

            override fun onPartialResults(partialResults: Bundle?) {
                if (recognizer !== r || finished) return
                partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()?.let { if (it.isNotBlank()) cb.onPartial(it) }
            }

            override fun onResults(results: Bundle?) {
                if (!end()) return
                val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                if (text.isNullOrBlank()) cb.onError(null) else cb.onFinal(text)
            }

            override fun onError(error: Int) {
                if (recognizer !== r || finished) return
                if (useOnDevice && !ready &&
                    (error == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED || error == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE)
                ) {
                    finished = true
                    recognizer = null
                    r.destroy()
                    main.post { launch(languageTag, cb, attempt = 0, onDevice = false) }
                    return
                }
                // Restarting right after the previous recognizer was destroyed (e.g. auto-listen after TTS)
                // can fail with BUSY/CLIENT while the service is still unbinding: retry with a fresh one.
                if (!ready && attempt < 2 &&
                    (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY || error == SpeechRecognizer.ERROR_CLIENT)
                ) {
                    finished = true
                    recognizer = null
                    r.destroy()
                    val again = Runnable { retry = null; launch(languageTag, cb, attempt + 1, onDevice) }
                    retry = again
                    main.postDelayed(again, 300)
                    return
                }
                end()
                cb.onError(
                    when (error) {
                        // CLIENT typically follows stopListening() when nothing usable was heard.
                        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> null
                        SpeechRecognizer.ERROR_CLIENT -> if (ready) null else "Recognizer busy — tap the mic again."
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission is needed."
                        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                            "Speech recognition needs a connection (or download the offline Japanese pack)."
                        SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE ->
                            "Japanese speech recognition isn't installed. Add Japanese in Settings › System › Languages › Speech."
                        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Recognizer busy — tap the mic again."
                        else -> "Speech recognition error ($error)."
                    }
                )
            }
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, languageTag)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, languageTag)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            // Learners pause mid-sentence; ask for a longer silence window (not all engines honor it).
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 2500L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 2000L)
        }
        r.startListening(intent)
    }

    /** Stop and deliver whatever was heard so far as the final result. */
    fun finish() {
        recognizer?.stopListening()
    }

    fun cancel() = stopInternal()

    private fun stopInternal() {
        isListening = false
        retry?.let { main.removeCallbacks(it) }
        retry = null
        val r = recognizer
        recognizer = null // mark stale first so anything it still delivers is ignored
        r?.let { it.cancel(); it.destroy() }
    }

    fun release() = stopInternal()
}

/**
 * Japanese text-to-speech via the system TTS engine (Google TTS on Pixel).
 *
 * Only the most recent [speak] call's `done` ever fires, and at most once: a newer speak() or stop()
 * supersedes it. Progress callbacks arrive on a binder thread and are matched by utterance ID, so a
 * stale utterance finishing (or being flushed) can't trigger the current one's `done`.
 */
class Speaker(context: Context) {
    @Volatile private var ready = false
    @Volatile private var initDone = false
    private val lock = Any()
    private var currentId: String? = null
    private var currentDone: (() -> Unit)? = null
    private var pendingText: String? = null
    @Volatile var rate: Float = 0.85f

    private val tts: TextToSpeech = TextToSpeech(context.applicationContext) { status ->
        if (status == TextToSpeech.SUCCESS) {
            val r = tts.setLanguage(Locale.JAPAN)
            ready = r != TextToSpeech.LANG_MISSING_DATA && r != TextToSpeech.LANG_NOT_SUPPORTED
            if (ready) {
                // Prefer a Japanese voice that works without a connection (needs the voice data installed).
                runCatching {
                    tts.voices.orEmpty()
                        .filter { it.locale.language == "ja" && !it.isNetworkConnectionRequired && "notInstalled" !in it.features }
                        .maxByOrNull { it.quality }
                        ?.let { tts.voice = it }
                }
            }
        }
        val (id, text) = synchronized(lock) {
            initDone = true
            (currentId to pendingText).also { pendingText = null }
        }
        if (id != null && text != null) {
            if (ready) utter(id, text) else finish(id) // engine failed: don't stall the loop
        }
    }.also { t ->
        t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) = finish(utteranceId)
            override fun onStop(utteranceId: String?, interrupted: Boolean) = finish(utteranceId)
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) = finish(utteranceId)
            override fun onError(utteranceId: String?, errorCode: Int) = finish(utteranceId)
        })
    }

    val isReady: Boolean get() = ready

    /** Speaks [text]; [done] fires (on any thread) when it finishes or fails, unless superseded by speak()/stop(). */
    fun speak(text: String, done: () -> Unit = {}) {
        val id = "u" + System.nanoTime()
        val deferred = synchronized(lock) {
            currentId = id
            currentDone = done
            pendingText = if (initDone) null else text
            !initDone
        }
        if (deferred) return
        if (ready) utter(id, text) else finish(id)
    }

    private fun utter(id: String, text: String) {
        tts.setSpeechRate(rate)
        if (tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, id) != TextToSpeech.SUCCESS) finish(id)
    }

    private fun finish(utteranceId: String?) {
        val d = synchronized(lock) {
            if (utteranceId == null || utteranceId != currentId) return
            currentId = null
            currentDone.also { currentDone = null }
        }
        d?.invoke()
    }

    /** Stops speech; the current `done` will not fire. */
    fun stop() {
        synchronized(lock) { currentId = null; currentDone = null; pendingText = null }
        if (initDone) tts.stop()
    }

    fun release() {
        stop()
        tts.shutdown()
    }
}
