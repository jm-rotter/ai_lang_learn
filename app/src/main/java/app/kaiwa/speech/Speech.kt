package app.kaiwa.speech

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale

/**
 * Wraps Android's SpeechRecognizer. Must be created and used on the main thread.
 * Pixel devices ship Google's recognizer, with on-device Japanese once the language pack is installed.
 */
class Listener(private val context: Context) {
    interface Callbacks {
        fun onPartial(text: String)
        fun onFinal(text: String)
        fun onError(message: String?) // null = nothing heard, not a real error
        fun onLevel(rms: Float)
    }

    private var recognizer: SpeechRecognizer? = null
    var isListening = false
        private set

    val available: Boolean get() = SpeechRecognizer.isRecognitionAvailable(context)

    fun start(languageTag: String, cb: Callbacks) {
        stopInternal()
        val r = SpeechRecognizer.createSpeechRecognizer(context)
        recognizer = r
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) = cb.onLevel(rmsdB)
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onEvent(eventType: Int, params: Bundle?) {}

            override fun onPartialResults(partialResults: Bundle?) {
                partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()?.let { if (it.isNotBlank()) cb.onPartial(it) }
            }

            override fun onResults(results: Bundle?) {
                isListening = false
                val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                if (text.isNullOrBlank()) cb.onError(null) else cb.onFinal(text)
            }

            override fun onError(error: Int) {
                isListening = false
                cb.onError(
                    when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> null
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
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            // Learners pause mid-sentence; ask for a longer silence window (not all engines honor it).
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 2500L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 2000L)
        }
        isListening = true
        r.startListening(intent)
    }

    /** Stop and deliver whatever was heard so far as the final result. */
    fun finish() {
        recognizer?.stopListening()
    }

    fun cancel() = stopInternal()

    private fun stopInternal() {
        isListening = false
        recognizer?.let { it.cancel(); it.destroy() }
        recognizer = null
    }

    fun release() = stopInternal()
}

/** Japanese text-to-speech via the system TTS engine (Google TTS on Pixel). */
class Speaker(context: Context) {
    private var ready = false
    private var initDone = false
    private var pending: Pair<String, () -> Unit>? = null
    private var onDone: (() -> Unit)? = null
    var rate: Float = 0.85f

    private val tts: TextToSpeech = TextToSpeech(context.applicationContext) { status ->
        if (status == TextToSpeech.SUCCESS) {
            val r = tts.setLanguage(Locale.JAPAN)
            ready = r != TextToSpeech.LANG_MISSING_DATA && r != TextToSpeech.LANG_NOT_SUPPORTED
            pending?.let { (t, d) -> pending = null; speak(t, d) }
        } else {
            pending?.let { (_, d) -> pending = null; d() }
        }
        initDone = true
    }.also { t ->
        t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) { onDone?.invoke() }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) { onDone?.invoke() }
            override fun onError(utteranceId: String?, errorCode: Int) { onDone?.invoke() }
        })
    }

    val isReady: Boolean get() = ready

    /** Speaks [text]; [done] fires (on a background thread) when finished or interrupted. */
    fun speak(text: String, done: () -> Unit = {}) {
        if (!ready) {
            if (initDone) done() else pending = text to done // engine failed: don't stall the loop
            return
        }
        onDone = done
        tts.setSpeechRate(rate)
        tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "u" + System.nanoTime())
    }

    fun stop() {
        onDone = null
        tts.stop()
    }

    fun release() {
        tts.stop()
        tts.shutdown()
    }
}
