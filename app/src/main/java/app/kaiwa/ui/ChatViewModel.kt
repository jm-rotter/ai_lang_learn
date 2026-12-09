package app.kaiwa.ui

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.kaiwa.App
import app.kaiwa.ai.TutorException
import app.kaiwa.ai.Grammar
import app.kaiwa.ai.LocalTutorSession
import app.kaiwa.ai.Reading
import app.kaiwa.ai.Reply
import app.kaiwa.ai.Stream
import android.app.ActivityManager
import android.os.Process
import android.os.SystemClock
import app.kaiwa.data.Line
import app.kaiwa.data.Suggestion
import app.kaiwa.data.VocabList
import app.kaiwa.speech.Listener
import app.kaiwa.speech.Speaker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface ChatItem {
    val id: Long

    /** [explanation] / [suggestions] are fetched on demand from the model; [busy] while one is loading. */
    data class Tutor(
        override val id: Long,
        val line: Line,
        val suggestions: List<Suggestion> = emptyList(),
        /** Grammar explanation, generated in the background right after the reply; partial text while [explaining]. */
        val explanation: String? = null,
        val explaining: Boolean = false,
        /** The translation finished (the grammar notes are there from the start). */
        val explainDone: Boolean = false,
        /** "Stuck? Ideas" is loading. */
        val ideasBusy: Boolean = false,
        /** The "(…)" correction, never spoken; [tipLine] is its better sentence (with furigana), [tipWhy] what was wrong. */
        val tip: String = "",
        val tipLine: Line? = null,
        val tipWhy: String = "",
    ) : ChatItem

    /** [raw] is what the recognizer heard; [line] adds kana/romaji. */
    data class Learner(
        override val id: Long,
        val raw: String,
        val line: Line? = null,
    ) : ChatItem
}

enum class Phase { IDLE, LISTENING, THINKING, SPEAKING }

data class ChatState(
    val title: String = "",
    val items: List<ChatItem> = emptyList(),
    val phase: Phase = Phase.IDLE,
    val partial: String = "",
    val level: Float = 0f,
    val error: String? = null,
    /** Text whose send failed and can be retried; "" means the opening turn. */
    val retryText: String? = null,
    val englishMic: Boolean = false,
    val vocab: VocabList? = null,
    val usedItems: Set<Int> = emptySet(),
    /** Live performance metrics for the status bar (null / 0 = not measured yet). */
    val asrMs: Long? = null,
    val ttftMs: Long? = null,
    val tokensPerSec: Double = 0.0,
    val ramMb: Long = 0,
)

class ChatViewModel(app: Application) : AndroidViewModel(app) {
    private val store = (app as App).store
    private val listener = Listener(app)
    private val speaker = Speaker(app)
    private var session: LocalTutorSession? = null
    private var nextId = 0L
    private var requestJob: Job? = null
    /** The short post-TTS pause before auto-listen; cancelled by any user action. */
    private var autoListenJob: Job? = null
    /** Set when the user stops audio (or leaves the screen) mid-request: don't open the mic after that reply. */
    private var suppressAutoListen = false
    /** Screen is in keyboard mode: replies are spoken but the mic doesn't auto-open. */
    private var typing = false
    /** App is in the background: don't speak or listen. */
    private var paused = false

    private val _state = MutableStateFlow(ChatState())
    val state: StateFlow<ChatState> = _state

    /** When the recognizer reported end of speech (for the ASR-time metric). */
    private var endOfSpeechAt = 0L

    init {
        // Process memory (PSS, includes the mapped model) for the status bar.
        val am = app.getSystemService(ActivityManager::class.java)
        viewModelScope.launch {
            while (true) {
                val mb = runCatching { am.getProcessMemoryInfo(intArrayOf(Process.myPid()))[0].totalPss / 1024L }.getOrDefault(0L)
                if (mb != _state.value.ramMb) _state.update { it.copy(ramMb = mb) }
                delay(1500)
            }
        }
    }

    val settings get() = store.settings.value

    /** Called once per screen; [listId] null = free conversation. */
    fun begin(listId: String?) {
        if (session != null) return
        val s = store.settings.value
        val vocab = listId?.let { store.list(it) }
        speaker.rate = s.speechRate
        session = LocalTutorSession((getApplication<Application>() as App).llm, s.level, vocab, s.useGpu)
        // Load the kana/romaji dictionary now so the first reply doesn't wait for it.
        viewModelScope.launch(Dispatchers.Default) { Reading.warmUp() }
        _state.value = ChatState(title = vocab?.title ?: "Free talk", vocab = vocab)
        request("")
    }

    // ---- microphone ----

    fun micTapped() {
        when (_state.value.phase) {
            Phase.LISTENING -> listener.finish()
            Phase.THINKING -> Unit
            Phase.SPEAKING -> { speaker.stop(); startListening() }
            Phase.IDLE -> startListening()
        }
    }

    fun toggleMicLanguage() {
        _state.update { it.copy(englishMic = !it.englishMic) }
        // Restart the recognizer in the new language if it's running.
        if (_state.value.phase == Phase.LISTENING) startListening()
    }

    fun setTyping(value: Boolean) {
        typing = value
        if (value) {
            autoListenJob?.cancel()
            if (_state.value.phase == Phase.LISTENING) cancelListening()
        }
    }

    fun onPause() {
        paused = true
        stopAudio()
    }

    fun onResume() {
        paused = false
    }

    private fun hasMicPermission() = ContextCompat.checkSelfPermission(
        getApplication(), Manifest.permission.RECORD_AUDIO,
    ) == PackageManager.PERMISSION_GRANTED

    fun cancelListening() {
        listener.cancel()
        if (_state.value.phase == Phase.LISTENING) _state.update { it.copy(phase = Phase.IDLE, partial = "") }
    }

    fun startListening() {
        autoListenJob?.cancel()
        // Never listen while a request is in flight (e.g. permission granted during the opening turn):
        // a transcript would start a second, concurrent request.
        val job = requestJob
        if (job?.isActive == true) {
            // The tutor is still working on its last answer: open the mic as soon as it's done.
            _state.update { it.copy(phase = Phase.THINKING, partial = "") }
            autoListenJob = viewModelScope.launch {
                job.join()
                if (_state.value.phase == Phase.THINKING && !typing && !paused) startListening()
                else if (_state.value.phase == Phase.THINKING) _state.update { it.copy(phase = Phase.IDLE) }
            }
            return
        }
        if (!listener.available) {
            speaker.stop()
            _state.update { it.copy(phase = Phase.IDLE, error = "No speech recognizer available on this device.") }
            return
        }
        speaker.stop()
        _state.update { it.copy(phase = Phase.LISTENING, partial = "", error = null, level = 0f) }
        val english = _state.value.englishMic
        val lang = if (english) "en-US" else "ja-JP"
        listener.start(lang, object : Listener.Callbacks {
            override fun onPartial(text: String) = _state.update { it.copy(partial = text) }
            override fun onLevel(rms: Float) {
                // Only redraw for noticeable changes.
                if (kotlin.math.abs(rms - _state.value.level) > 0.5f) _state.update { it.copy(level = rms) }
            }
            override fun onEndOfSpeech() { endOfSpeechAt = SystemClock.elapsedRealtime() }
            override fun onFinal(text: String) {
                val asr = if (endOfSpeechAt > 0) SystemClock.elapsedRealtime() - endOfSpeechAt else null
                endOfSpeechAt = 0
                _state.update { it.copy(partial = "", asrMs = asr ?: it.asrMs) }
                sendText(text, viaEnglishMic = english)
            }
            override fun onError(message: String?) = _state.update {
                if (it.phase == Phase.LISTENING) it.copy(phase = Phase.IDLE, partial = "", error = message)
                else it.copy(error = message ?: it.error)
            }
        })
    }

    // ---- conversation ----

    /** [viaEnglishMic]: the learner used the English "how do I say…" mic; we tell the tutor so. */
    fun sendText(text: String, viaEnglishMic: Boolean = false) {
        val t = text.trim()
        if (t.isEmpty() || _state.value.phase == Phase.THINKING) return
        autoListenJob?.cancel()
        listener.cancel()
        speaker.stop()
        val line = if (viaEnglishMic) Line(english = t) else runCatching { Reading.line(t) }.getOrNull()
        val item = ChatItem.Learner(nextId++, t, line)
        _state.update { it.copy(items = it.items + item, partial = "") }
        request(if (viaEnglishMic) "$ENGLISH_MIC_TAG $t" else t)
    }

    fun retry() {
        val text = _state.value.retryText ?: return
        if (_state.value.phase == Phase.THINKING) return
        autoListenJob?.cancel()
        listener.cancel()
        speaker.stop()
        request(text)
    }

    private fun request(text: String) {
        val s = session ?: return
        if (requestJob?.isActive == true) return
        suppressAutoListen = false
        cancelExplanations() // the one model engine must be free for this turn
        _state.update { it.copy(phase = Phase.THINKING, partial = "", error = null, retryText = null) }
        requestJob = viewModelScope.launch {
            // The reply streams in: the bubble grows token by token, and each complete sentence is queued
            // for speech right away, so you hear the start of the answer while the rest is still written.
            var tutorId: Long? = null
            var queued = 0
            val onStream = { st: Stream ->
                // Furigana is computed here (a few ms, off the main thread) so it appears as the text streams in.
                val line = if (st.display.isBlank()) Line() else runCatching { Reading.line(st.display) }.getOrElse { Line(kanji = st.display) }
                viewModelScope.launch(Dispatchers.Main) {
                    if (st.display.isBlank()) return@launch
                    val id = tutorId
                    if (id == null) {
                        val newId = nextId++
                        tutorId = newId
                        _state.update {
                            it.copy(
                                items = it.items + ChatItem.Tutor(newId, line, tip = st.tip),
                                phase = if (paused) Phase.IDLE else Phase.SPEAKING,
                            )
                        }
                        if (!paused) {
                            speaker.rate = store.settings.value.speechRate
                            speaker.begin(onSpeechDone)
                        }
                    } else {
                        patchTutor(id) { it.copy(line = line, tip = st.tip) }
                    }
                    if (!paused) while (queued < st.sentences.size) speaker.add(st.sentences[queued++])
                }
                Unit
            }
            try {
                val reply = if (text.isEmpty()) s.start(onStream) else s.send(text, onStream)
                applyReply(reply, tutorId)
            } catch (e: CancellationException) {
                throw e // ViewModel cleared: don't touch state
            } catch (e: TutorException) {
                _state.update { it.copy(phase = Phase.IDLE, error = e.message, retryText = text) }
            } catch (e: Exception) {
                _state.update {
                    it.copy(phase = Phase.IDLE, error = "Something went wrong: ${e.message}", retryText = text)
                }
            }
        }
    }

    /** The reply is complete: add kana/romaji, the tip and metrics, and let the speaker finish its queue. */
    private fun applyReply(reply: Reply, tutorId: Long?) {
        _state.update { st ->
            val count = st.vocab?.items?.size ?: 0
            st.copy(
                items = st.items.map {
                    if (it is ChatItem.Tutor && it.id == tutorId) it.copy(line = reply.reply, tip = reply.tip, tipLine = reply.tipLine, tipWhy = reply.tipWhy) else it
                },
                usedItems = st.usedItems + reply.usedItems.map { it - 1 }.filter { it in 0 until count },
                ttftMs = reply.ttftMs,
                tokensPerSec = reply.tokensPerSec,
            )
        }
        if (tutorId != null) startExplain(tutorId, userInitiated = false) // ready by the time you want it
        if (tutorId == null || paused) { _state.update { it.copy(phase = Phase.IDLE) }; return }
        speaker.end()
    }

    // ---- on-demand help ----

    private val explainJobs = HashMap<Long, Job>()

    /**
     * Generates the grammar explanation for a tutor message in the background. Called automatically after every reply
     * (so it is ready when you tap it) and by the Explain button for older messages. It streams into the item, and is
     * cancelled when you speak again, because the model can only do one thing at a time.
     */
    fun startExplain(itemId: Long, userInitiated: Boolean = true) {
        val s = session ?: return
        val item = _state.value.items.firstOrNull { it.id == itemId } as? ChatItem.Tutor ?: return
        if (item.explaining || item.explainDone || item.line.kanji.isBlank()) return
        explainJobs[itemId] = viewModelScope.launch {
            // Grammar notes come from the tokenizer (instant and reliable); the model only translates.
            val grammar = withContext(Dispatchers.Default) { runCatching { Grammar.notes(item.line.kanji) }.getOrDefault(emptyList()) }
            fun compose(meaning: String?) = buildString {
                append("Meaning: ").append(meaning?.takeIf { it.isNotBlank() } ?: "…")
                if (grammar.isNotEmpty()) append("\n\nGrammar:\n").append(grammar.joinToString("\n"))
            }
            patchTutor(itemId) { it.copy(explaining = true, explanation = compose(item.explanation?.removePrefix("Meaning: ")?.substringBefore("\n\n")?.takeIf { m -> m != "…" })) }
            try {
                val text = s.explain(item.line.kanji) { partial ->
                    viewModelScope.launch(Dispatchers.Main) { patchTutor(itemId) { if (it.explaining) it.copy(explanation = compose(partial)) else it } }
                }
                patchTutor(itemId) { it.copy(explanation = compose(text), explaining = false, explainDone = true) }
            } catch (e: CancellationException) {
                // Interrupted by a new turn: the grammar notes stay; tapping Explain finishes the translation.
                patchTutor(itemId) { it.copy(explanation = compose(null), explaining = false) }
                throw e
            } catch (e: Exception) {
                patchTutor(itemId) { it.copy(explanation = compose(null), explaining = false) }
                if (userInitiated) _state.update { it.copy(error = e.message ?: "Couldn't explain that.") }
            } finally {
                explainJobs.remove(itemId)
            }
        }
    }

    private fun cancelExplanations() {
        explainJobs.values.toList().forEach { it.cancel() }
    }

    /** "Stuck? Ideas": two example answers to the tutor's message. */
    fun ideas(itemId: Long) {
        val s = session ?: return
        val item = _state.value.items.firstOrNull { it.id == itemId } as? ChatItem.Tutor ?: return
        if (item.ideasBusy || item.suggestions.isNotEmpty()) return
        patchTutor(itemId) { it.copy(ideasBusy = true) }
        viewModelScope.launch {
            try {
                val list = s.ideas(item.line.kanji)
                patchTutor(itemId) { it.copy(suggestions = list, ideasBusy = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                patchTutor(itemId) { it.copy(ideasBusy = false) }
                _state.update { it.copy(error = e.message ?: "Couldn't get ideas.") }
            }
        }
    }

    private fun patchTutor(id: Long, f: (ChatItem.Tutor) -> ChatItem.Tutor) = _state.update { st ->
        st.copy(items = st.items.map { if (it is ChatItem.Tutor && it.id == id) f(it) else it })
    }

    /** Called (on any thread) when the whole reply has been spoken; opens the mic if auto-listen is on. */
    private val onSpeechDone: () -> Unit = {
        viewModelScope.launch(Dispatchers.Main) {
            if (_state.value.phase != Phase.SPEAKING) return@launch
            val job = requestJob
            if (job?.isActive == true) {
                // Speech caught up with generation: wait for the rest before opening the mic.
                _state.update { it.copy(phase = Phase.THINKING) }
                job.join()
                if (_state.value.phase != Phase.THINKING) return@launch
                _state.update { it.copy(phase = Phase.SPEAKING) }
            }
            if (!store.settings.value.autoListen || suppressAutoListen || typing || paused || !hasMicPermission()) {
                _state.update { it.copy(phase = Phase.IDLE) }
                return@launch
            }
            // Let the speaker's tail die out so the recognizer doesn't hear the phone itself.
            autoListenJob?.cancel()
            autoListenJob = launch {
                delay(AUTO_LISTEN_DELAY_MS)
                if (_state.value.phase == Phase.SPEAKING && !typing && !paused) startListening()
            }
        }
    }

    /** Replay any Japanese text (bubble tap, correction, suggestion). Doesn't trigger auto-listen. */
    fun play(text: String) {
        if (text.isBlank()) return
        autoListenJob?.cancel()
        speaker.rate = store.settings.value.speechRate
        if (_state.value.phase == Phase.THINKING) { speaker.speak(text); return }
        listener.cancel()
        _state.update { it.copy(phase = Phase.SPEAKING, partial = "") }
        speaker.speak(text) {
            viewModelScope.launch(Dispatchers.Main) {
                if (_state.value.phase == Phase.SPEAKING) _state.update { it.copy(phase = Phase.IDLE) }
            }
        }
    }

    fun stopAudio() {
        autoListenJob?.cancel()
        speaker.stop()
        listener.cancel()
        if (_state.value.phase == Phase.THINKING) suppressAutoListen = true
        else _state.update { it.copy(phase = Phase.IDLE, partial = "") }
    }

    fun dismissError() = _state.update { it.copy(error = null) }

    override fun onCleared() {
        autoListenJob?.cancel()
        session?.close()
        listener.release()
        speaker.release()
    }

    private companion object {
        const val AUTO_LISTEN_DELAY_MS = 300L
        const val ENGLISH_MIC_TAG = "[Learner used the English mic]"
    }
}
