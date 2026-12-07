package app.kaiwa.ui

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.kaiwa.App
import app.kaiwa.ai.TutorException
import app.kaiwa.ai.LocalTutorSession
import app.kaiwa.ai.Reading
import app.kaiwa.data.Feedback
import app.kaiwa.data.Line
import app.kaiwa.data.Suggestion
import app.kaiwa.data.TutorTurn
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

sealed interface ChatItem {
    val id: Long

    /** [explanation] / [suggestions] are fetched on demand from the model; [busy] while one is loading. */
    data class Tutor(
        override val id: Long,
        val line: Line,
        val suggestions: List<Suggestion> = emptyList(),
        val explanation: String? = null,
        val busy: Boolean = false,
    ) : ChatItem

    /** [raw] is what the recognizer heard; [line]/[feedback] arrive once the tutor has analysed it. */
    data class Learner(
        override val id: Long,
        val raw: String,
        val line: Line? = null,
        val feedback: Feedback? = null,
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
            override fun onFinal(text: String) {
                _state.update { it.copy(partial = "") }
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
        val item = ChatItem.Learner(nextId++, t)
        _state.update { it.copy(items = it.items + item, partial = "") }
        request(if (viaEnglishMic) "$ENGLISH_MIC_TAG $t" else t, item.id)
    }

    fun retry() {
        val text = _state.value.retryText ?: return
        if (_state.value.phase == Phase.THINKING) return
        autoListenJob?.cancel()
        listener.cancel()
        speaker.stop()
        val pendingId = _state.value.items.lastOrNull { it is ChatItem.Learner && it.line == null }?.id
        request(text, pendingId)
    }

    private fun request(text: String, learnerItemId: Long? = null) {
        val s = session ?: return
        if (requestJob?.isActive == true) return
        suppressAutoListen = false
        _state.update { it.copy(phase = Phase.THINKING, partial = "", error = null, retryText = null) }
        requestJob = viewModelScope.launch {
            // The reply bubble appears (and is spoken) as soon as its text is complete, while the
            // correction and translation are still being generated.
            var tutorId: Long? = null
            val onReply = { line: Line ->
                viewModelScope.launch(Dispatchers.Main) {
                    if (tutorId == null) {
                        val id = nextId++
                        tutorId = id
                        _state.update { it.copy(items = it.items + ChatItem.Tutor(id, line)) }
                        if (paused) _state.update { it.copy(phase = Phase.IDLE) } else speakThenListen(line.kanji)
                    }
                }
                Unit
            }
            try {
                val turn = if (text.isEmpty()) s.start(onReply) else s.send(text, onReply)
                applyTurn(turn, learnerItemId, tutorId)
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

    private fun applyTurn(turn: TutorTurn, learnerItemId: Long?, earlyTutorId: Long?) {
        // The streamed reply may not have been posted yet if the model skipped ahead: add it now.
        val tutorId = earlyTutorId ?: nextId++
        _state.update { st ->
            val base = st.items.map {
                if (it is ChatItem.Learner && it.id == learnerItemId) it.copy(line = turn.you, feedback = turn.feedback)
                else if (it is ChatItem.Tutor && it.id == tutorId) it.copy(line = turn.reply)
                else it
            }
            val items = if (earlyTutorId == null) base + ChatItem.Tutor(tutorId, turn.reply) else base
            val count = st.vocab?.items?.size ?: 0
            st.copy(
                items = items,
                usedItems = st.usedItems + turn.target_items_used.map { it - 1 }.filter { it in 0 until count },
            )
        }
        if (earlyTutorId != null) return // already speaking / spoken
        if (paused) { _state.update { it.copy(phase = Phase.IDLE) }; return }
        speakThenListen(turn.reply.kanji)
    }

    // ---- on-demand help ----

    /** "Explain": meaning, key words and grammar of a tutor message, in English. */
    fun explain(itemId: Long) {
        val s = session ?: return
        val item = _state.value.items.firstOrNull { it.id == itemId } as? ChatItem.Tutor ?: return
        if (item.busy || item.explanation != null) return
        patchTutor(itemId) { it.copy(busy = true) }
        viewModelScope.launch {
            try {
                val text = s.explain()
                patchTutor(itemId) { it.copy(explanation = text, busy = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                patchTutor(itemId) { it.copy(busy = false) }
                _state.update { it.copy(error = e.message ?: "Couldn't explain that.") }
            }
        }
    }

    /** "Stuck? Show ideas": two example answers to the tutor's last question. */
    fun ideas(itemId: Long) {
        val s = session ?: return
        val item = _state.value.items.firstOrNull { it.id == itemId } as? ChatItem.Tutor ?: return
        if (item.busy || item.suggestions.isNotEmpty()) return
        patchTutor(itemId) { it.copy(busy = true) }
        viewModelScope.launch {
            try {
                val list = s.ideas()
                patchTutor(itemId) { it.copy(suggestions = list, busy = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                patchTutor(itemId) { it.copy(busy = false) }
                _state.update { it.copy(error = e.message ?: "Couldn't get ideas.") }
            }
        }
    }

    private fun patchTutor(id: Long, f: (ChatItem.Tutor) -> ChatItem.Tutor) = _state.update { st ->
        st.copy(items = st.items.map { if (it is ChatItem.Tutor && it.id == id) f(it) else it })
    }

    private fun speakThenListen(text: String) {
        if (text.isBlank()) { _state.update { it.copy(phase = Phase.IDLE) }; return }
        _state.update { it.copy(phase = Phase.SPEAKING) }
        speaker.rate = store.settings.value.speechRate
        // Speaker only fires done for this exact utterance (not if a replay or stop() superseded it).
        speaker.speak(text) {
            viewModelScope.launch(Dispatchers.Main) {
                if (_state.value.phase != Phase.SPEAKING) return@launch
                // Still generating the correction / translation? Don't open the mic until it's in.
                val job = requestJob
                if (job?.isActive == true) {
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
