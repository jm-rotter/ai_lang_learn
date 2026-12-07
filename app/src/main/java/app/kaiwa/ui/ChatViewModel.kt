package app.kaiwa.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.kaiwa.App
import app.kaiwa.ai.TutorException
import app.kaiwa.ai.TutorSession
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

    data class Tutor(override val id: Long, val line: Line, val suggestions: List<Suggestion>) : ChatItem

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
    private var session: TutorSession? = null
    private var nextId = 0L
    private var requestJob: Job? = null
    /** The short post-TTS pause before auto-listen; cancelled by any user action. */
    private var autoListenJob: Job? = null
    /** Set when the user stops audio (or leaves the screen) mid-request: don't open the mic after that reply. */
    private var suppressAutoListen = false

    private val _state = MutableStateFlow(ChatState())
    val state: StateFlow<ChatState> = _state

    val settings get() = store.settings.value

    /** Called once per screen; [listId] null = free conversation. */
    fun begin(listId: String?) {
        if (session != null) return
        val s = store.settings.value
        val vocab = listId?.let { store.list(it) }
        speaker.rate = s.speechRate
        session = TutorSession(s.apiKey.trim(), s.model, s.level, vocab)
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

    fun toggleMicLanguage() = _state.update { it.copy(englishMic = !it.englishMic) }

    fun cancelListening() {
        listener.cancel()
        if (_state.value.phase == Phase.LISTENING) _state.update { it.copy(phase = Phase.IDLE, partial = "") }
    }

    fun startListening() {
        autoListenJob?.cancel()
        // Never listen while a request is in flight (e.g. permission granted during the opening turn):
        // a transcript would start a second, concurrent request.
        if (_state.value.phase == Phase.THINKING) return
        if (!listener.available) {
            speaker.stop()
            _state.update { it.copy(phase = Phase.IDLE, error = "No speech recognizer available on this device.") }
            return
        }
        speaker.stop()
        _state.update { it.copy(phase = Phase.LISTENING, partial = "", error = null, level = 0f) }
        val lang = if (_state.value.englishMic) "en-US" else "ja-JP"
        listener.start(lang, object : Listener.Callbacks {
            override fun onPartial(text: String) = _state.update { it.copy(partial = text) }
            override fun onLevel(rms: Float) = _state.update { it.copy(level = rms) }
            override fun onFinal(text: String) {
                _state.update { it.copy(partial = "") }
                sendText(text)
            }
            override fun onError(message: String?) = _state.update {
                if (it.phase == Phase.LISTENING) it.copy(phase = Phase.IDLE, partial = "", error = message)
                else it.copy(error = message ?: it.error)
            }
        })
    }

    // ---- conversation ----

    fun sendText(text: String) {
        val t = text.trim()
        if (t.isEmpty() || _state.value.phase == Phase.THINKING) return
        autoListenJob?.cancel()
        listener.cancel()
        speaker.stop()
        val item = ChatItem.Learner(nextId++, t)
        _state.update { it.copy(items = it.items + item, partial = "") }
        request(t, item.id)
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
            try {
                val turn = if (text.isEmpty()) s.start() else s.send(text)
                applyTurn(turn, learnerItemId)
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

    private fun applyTurn(turn: TutorTurn, learnerItemId: Long?) {
        _state.update { st ->
            val items = st.items.map {
                if (it is ChatItem.Learner && it.id == learnerItemId) it.copy(line = turn.you, feedback = turn.feedback)
                else it
            } + ChatItem.Tutor(nextId++, turn.reply, turn.suggestions)
            val count = st.vocab?.items?.size ?: 0
            st.copy(
                items = items,
                usedItems = st.usedItems + turn.target_items_used.map { it - 1 }.filter { it in 0 until count },
            )
        }
        speakThenListen(turn.reply.kanji)
    }

    private fun speakThenListen(text: String) {
        if (text.isBlank()) { _state.update { it.copy(phase = Phase.IDLE) }; return }
        _state.update { it.copy(phase = Phase.SPEAKING) }
        speaker.rate = store.settings.value.speechRate
        // Speaker only fires done for this exact utterance (not if a replay or stop() superseded it).
        speaker.speak(text) {
            viewModelScope.launch(Dispatchers.Main) {
                if (_state.value.phase != Phase.SPEAKING) return@launch
                if (!store.settings.value.autoListen || suppressAutoListen) {
                    _state.update { it.copy(phase = Phase.IDLE) }
                    return@launch
                }
                // Let the speaker's tail die out so the recognizer doesn't hear the phone itself.
                autoListenJob?.cancel()
                autoListenJob = launch {
                    delay(AUTO_LISTEN_DELAY_MS)
                    if (_state.value.phase == Phase.SPEAKING) startListening()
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
        listener.release()
        speaker.release()
    }

    private companion object {
        const val AUTO_LISTEN_DELAY_MS = 300L
    }
}
