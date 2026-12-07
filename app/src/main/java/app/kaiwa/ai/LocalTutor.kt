package app.kaiwa.ai

import android.content.Context
import android.net.Uri
import app.kaiwa.data.Feedback
import app.kaiwa.data.Level
import app.kaiwa.data.Line
import app.kaiwa.data.TutorTurn
import app.kaiwa.data.VocabList
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.MessageCallback
import com.google.ai.edge.litertlm.SamplerConfig
import app.kaiwa.data.Suggestion
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class TutorException(message: String) : Exception(message)

/**
 * Owns the on-device LLM engine (LiteRT-LM, e.g. Gemma 3n E2B). Loading a ~3 GB model takes several
 * seconds, so the engine lives for the whole process and is shared by every chat session.
 */
class LocalLlm(private val context: Context) {
    private val lock = Mutex()
    private var engine: Engine? = null
    private var loaded: Pair<String, Boolean>? = null

    val modelFile: File get() = File(context.filesDir, MODEL_NAME)
    val hasModel: Boolean get() = modelFile.length() > 0

    /** Copies a model the user picked (a .litertlm file) into app storage, where the native engine can open it. */
    suspend fun importModel(uri: Uri, onProgress: (Float) -> Unit = {}) = withContext(Dispatchers.IO) {
        lock.withLock {
            closeEngine()
            val tmp = File(context.filesDir, "$MODEL_NAME.part")
            val total = context.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize } ?: -1L
            context.contentResolver.openInputStream(uri)?.use { input ->
                tmp.outputStream().use { out ->
                    val buf = ByteArray(1 shl 20)
                    var done = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        if (total > 0) onProgress(done.toFloat() / total)
                    }
                }
            } ?: throw TutorException("Couldn't open that file.")
            if (!tmp.renameTo(modelFile)) {
                modelFile.delete()
                if (!tmp.renameTo(modelFile)) throw TutorException("Couldn't save the model file.")
            }
        }
    }

    fun deleteModel() {
        closeEngine()
        modelFile.delete()
    }

    /** Loads (or reuses) the engine. Throws [TutorException] with a readable message on failure. */
    private fun engine(useGpu: Boolean): Engine {
        val key = modelFile.path to useGpu
        engine?.let { if (loaded == key) return it }
        closeEngine()
        if (!hasModel) throw TutorException("No on-device model yet. Pick a model file in Settings.")
        fun build(gpu: Boolean): Engine = Engine(
            EngineConfig(
                modelPath = modelFile.path,
                backend = if (gpu) Backend.GPU() else Backend.CPU(),
                maxNumTokens = MAX_TOKENS,
                cacheDir = context.cacheDir.path,
            )
        ).also { it.initialize() }
        val e = try {
            build(useGpu)
        } catch (t: Throwable) {
            // GPU delegate is flaky on some devices: fall back to the CPU once before giving up.
            if (!useGpu) throw TutorException("Couldn't load the model (${t.message}). Is it a .litertlm file?")
            try { build(false) } catch (t2: Throwable) {
                throw TutorException("Couldn't load the model (${t2.message}). Is it a .litertlm file?")
            }
        }
        engine = e
        loaded = key
        return e
    }

    /** Heavy: loads the model if needed. Run on a background thread. */
    suspend fun <T> use(useGpu: Boolean, block: suspend (Engine) -> T): T = withContext(Dispatchers.Default) {
        lock.withLock { block(engine(useGpu)) }
    }

    fun closeEngine() {
        runCatching { engine?.close() }
        engine = null
        loaded = null
    }

    companion object {
        const val MODEL_NAME = "model.litertlm"
        const val MAX_TOKENS = 4096
    }
}

/**
 * A conversation with the on-device model. The model answers in a tagged format, reply first, so the app can
 * start speaking the reply while the correction and translation are still being generated.
 */
class LocalTutorSession(
    private val llm: LocalLlm,
    level: Level,
    private val vocab: VocabList?,
    private val useGpu: Boolean,
) {
    private val system = buildSystemPrompt(level, vocab)
    private var conversation: Conversation? = null
    /** (learner message, raw model output) pairs, used to rebuild the conversation when the context fills up. */
    private val turns = mutableListOf<Pair<String, String>>()
    private val vocabForms: List<Set<String>?> by lazy { vocab?.items.orEmpty().map { vocabHeadForms(it) } }

    /** Opening turn. [onReply] fires as soon as the reply text is complete, before the rest of the answer. */
    suspend fun start(onReply: (Line) -> Unit = {}): TutorTurn = send(START_MESSAGE, onReply)

    suspend fun send(text: String, onReply: (Line) -> Unit = {}): TutorTurn {
        var early = false
        val raw = generate(text) { acc ->
            if (!early) earlyReply(acc)?.let { early = true; onReply(Reading.line(clean(it))) }
        }
        val turn = parseTurn(raw, text, vocabForms.takeIf { vocab != null }.orEmpty())
        turns += text to raw
        return turn
    }

    /** English explanation of the tutor's last message: meaning, key words, grammar. */
    suspend fun explain(): String {
        val raw = generate(EXPLAIN_MESSAGE)
        return parseFields(raw, HELP_TAGS)["HELP"]?.takeIf { it.isNotBlank() }?.let(::clean)
            ?: clean(raw).takeIf { it.isNotBlank() }
            ?: throw TutorException("No explanation came back. Try again.")
    }

    /** Two example answers to the tutor's last question, for when the learner is stuck. */
    suspend fun ideas(): List<Suggestion> {
        val raw = generate(IDEAS_MESSAGE)
        val list = parseIdeas(raw)
        if (list.isEmpty()) throw TutorException("No ideas came back. Try again.")
        return list
    }

    private suspend fun generate(text: String, onChunk: (String) -> Unit = {}): String {
        val out = llm.use(useGpu) { engine ->
            val conv = conversation?.takeIf { it.isAlive && it.getTokenCount() < MAX_TOKENS * 3 / 4 }
                ?: newConversation(engine)
            try {
                stream(conv, text, onChunk)
            } catch (e: CancellationException) {
                conversation?.close(); conversation = null
                throw e
            } catch (t: Throwable) {
                // A failed generation can leave the conversation half-updated: start fresh next time.
                conversation?.close(); conversation = null
                throw TutorException("The on-device model failed (${t.message}). Try again.")
            }
        }
        if (out.isBlank()) throw TutorException("The model returned nothing. Try again.")
        return out
    }

    /** Streams the model's answer, calling [onChunk] with the text so far; returns the full text. */
    private suspend fun stream(conv: Conversation, text: String, onChunk: (String) -> Unit): String =
        suspendCancellableCoroutine { cont ->
            val acc = StringBuilder()
            cont.invokeOnCancellation { runCatching { conv.cancelProcess() } }
            conv.sendMessageAsync(text, object : MessageCallback {
                override fun onMessage(message: Message) {
                    val piece = message.text()
                    // Chunks are increments; tolerate a runtime that sends the cumulative text instead.
                    if (acc.length >= 8 && piece.startsWith(acc)) acc.setLength(0)
                    acc.append(piece)
                    runCatching { onChunk(acc.toString()) }
                }

                override fun onDone() { if (cont.isActive) cont.resume(acc.toString()) }
                override fun onError(throwable: Throwable) { if (cont.isActive) cont.resumeWithException(throwable) }
            })
        }

    private fun newConversation(engine: Engine): Conversation {
        conversation?.close()
        val history = turns.takeLast(KEEP_TURNS).flatMap { (u, m) -> listOf(Message.user(u), Message.model(m)) }
        return engine.createConversation(
            ConversationConfig(
                systemInstruction = Contents.of(system),
                initialMessages = history,
                samplerConfig = SamplerConfig(topK = 40, topP = 0.9, temperature = 0.6, seed = 0),
            )
        ).also { conversation = it }
    }

    fun close() {
        runCatching { conversation?.close() }
        conversation = null
    }

    companion object {
        const val START_MESSAGE = "[App: The session is starting. Greet me briefly and ask your first question.]"
        const val EXPLAIN_MESSAGE =
            "[App: explain] In English, explain your last REPLY to me: what it means, the key words with their readings, and the grammar it uses. Answer on one line starting with HELP:"
        const val IDEAS_MESSAGE =
            "[App: ideas] I'm stuck. Give two different short answers I could say to your last question, each as Japanese = English, on one line starting with IDEAS: and separated by |"
        const val ENGLISH_MIC_TAG = "[Learner used the English mic]"
        private const val MAX_TOKENS = LocalLlm.MAX_TOKENS
        private const val KEEP_TURNS = 4

        private fun Message.text(): String =
            contents.contents.filterIsInstance<Content.Text>().joinToString("") { it.text }

        // ---- parsing ----

        private val TURN_TAGS = setOf("FIX", "WHY", "REPLY", "EN")
        private val HELP_TAGS = setOf("HELP", "IDEAS")
        private val TAG_LINE = Regex("^\\s*\\**(FIX|WHY|REPLY|EN|HELP|IDEAS)\\**\\s*[:：]\\s*(.*)$", RegexOption.IGNORE_CASE)
        private val EARLY_REPLY = Regex("REPLY\\**\\s*[:：]\\s*(.*?)\\n\\s*\\**(?:FIX|WHY|EN)\\**\\s*[:：]", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))

        /** The REPLY text once it is complete (the next field has started) in a partially streamed answer. */
        fun earlyReply(partial: String): String? =
            EARLY_REPLY.find(partial)?.groupValues?.get(1)?.let(::clean)?.takeIf { it.isNotEmpty() && JAPANESE.containsMatchIn(it) }

        /** "jp = en | jp = en" → suggestions. */
        fun parseIdeas(raw: String): List<Suggestion> {
            val body = parseFields(raw, HELP_TAGS)["IDEAS"] ?: raw
            return body.split('|', '\n').mapNotNull { part ->
                val bits = part.split('=', '＝', limit = 2)
                val jp = clean(bits[0].removePrefix("-").trim())
                if (!JAPANESE.containsMatchIn(jp)) return@mapNotNull null
                val l = Reading.line(jp)
                Suggestion(japanese = l.kanji, kana = l.kana, romaji = l.romaji, english = bits.getOrNull(1)?.let(::clean).orEmpty())
            }.take(2)
        }

        /** Splits the model's output into its tagged fields (a field may continue over several lines). */
        fun parseFields(raw: String, tags: Set<String> = TURN_TAGS): Map<String, String> {
            val fields = LinkedHashMap<String, StringBuilder>()
            var cur: StringBuilder? = null
            for (line in raw.lines()) {
                val m = TAG_LINE.matchEntire(line)?.takeIf { it.groupValues[1].uppercase() in tags }
                if (m != null) {
                    cur = fields.getOrPut(m.groupValues[1].uppercase()) { StringBuilder() }
                    cur.append(m.groupValues[2].trim())
                } else if (cur != null && line.isNotBlank()) {
                    cur.append(' ').append(line.trim())
                }
            }
            return fields.mapValues { it.value.toString().trim() }
        }

        private val JAPANESE = Regex("[\\u3040-\\u30FF\\u4E00-\\u9FFF]")

        /** Strips quotes / markdown the small model sometimes adds around a field. */
        fun clean(s: String) = s.trim().trim('*', '`', '"', '「', '」', ' ').trim()

        private fun isOk(fix: String) =
            fix.isBlank() || clean(fix).trimEnd('.', '。', '!', '！').equals("OK", ignoreCase = true)

        fun parseTurn(raw: String, learnerText: String, vocabForms: List<Set<String>?>): TutorTurn {
            val f = parseFields(raw)
            var reply = clean(f["REPLY"].orEmpty())
            if (reply.isEmpty()) {
                // Model ignored the format. If it wrote plain Japanese, use that as the reply.
                val plain = raw.lines().map { clean(it) }.firstOrNull { JAPANESE.containsMatchIn(it) && TAG_LINE.matchEntire(it) == null }
                if (plain == null) throw TutorException("Couldn't read the tutor's reply. Try again.")
                reply = plain
            }
            val isApp = learnerText.startsWith("[App")
            val english = learnerText.startsWith(ENGLISH_MIC_TAG)
            val said = learnerText.removePrefix(ENGLISH_MIC_TAG).trim()

            val you = when {
                isApp -> Line()
                english -> Line(english = said)
                else -> Reading.line(said)
            }
            val fixText = clean(f["FIX"].orEmpty())
            val feedback = when {
                isApp -> Feedback(ok = true)
                isOk(fixText) && !english -> Feedback(ok = true, note = "")
                !JAPANESE.containsMatchIn(fixText) -> Feedback(ok = true, note = f["WHY"].orEmpty().let(::clean))
                else -> {
                    val better = Reading.line(fixText)
                    Feedback(
                        ok = false,
                        better_japanese = better.kanji, better_kana = better.kana, better_romaji = better.romaji,
                        note = clean(f["WHY"].orEmpty()),
                    )
                }
            }
            val used = if (isApp || english) emptyList() else {
                val forms = Reading.baseForms(said)
                vocabForms.mapIndexedNotNull { i, need -> if (need != null && need.isNotEmpty() && forms.containsAll(need)) i + 1 else null }
            }
            return TutorTurn(
                you = you,
                feedback = feedback,
                reply = Reading.line(reply, english = clean(f["EN"].orEmpty())),
                suggestions = emptyList(),
                target_items_used = used,
            )
        }

        /** Content-word dictionary forms of a vocab item's Japanese headword ("食べる (たべる) - to eat" → {食べる}). */
        fun vocabHeadForms(item: String): Set<String>? {
            val head = item.trim().split(Regex("[\\s(（\\-–—:：/、,]")).firstOrNull().orEmpty()
            if (!JAPANESE.containsMatchIn(head)) return null
            return Reading.baseForms(head).takeIf { it.isNotEmpty() }
        }

        // ---- prompt ----

        private fun levelLine(level: Level) = when (level) {
            Level.BEGINNER -> "beginner (Genki I, JLPT N5): very short polite です/ます sentences, basic vocabulary, no keigo, no passive/causative/conditionals"
            Level.ELEMENTARY -> "elementary (Genki II, JLPT N4): short clear sentences, everyday vocabulary, て-form, たら/ば and potential are OK"
            Level.INTERMEDIATE -> "intermediate (JLPT N3): natural everyday Japanese, one or two sentences"
        }

        fun buildSystemPrompt(level: Level, vocab: VocabList?): String = buildString {
            appendLine(
                """
                You are Kaiwa, a friendly Japanese conversation partner for a student practising speaking. Student level: ${levelLine(level)}.
                The student's words come from speech recognition, so ignore missing punctuation, kanji choice and homophone mistakes. Do correct real grammar mistakes (wrong particle, wrong conjugation, unnatural word choice) but only the one or two that matter most.

                This is a spoken, flowing conversation, so be a real partner: react to what the student actually said, remember what they have told you (name, hobbies, plans) and come back to it, and keep the talk going with questions that take a full sentence to answer.

                Reply to EVERY student message in exactly these four lines and nothing else, in this order:
                REPLY: <your answer in Japanese: react briefly, then ask ONE question. One or two short sentences, polite form. Japanese characters only: no romaji, English, parentheses or emoji.>
                FIX: <the student's sentence corrected, in Japanese; write OK if it was already correct and natural>
                WHY: <one short English sentence explaining the main mistake; empty if FIX is OK>
                EN: <English translation of REPLY>

                When the student made a mistake, use the correct form naturally in REPLY. If the student seems lost, ask again more simply or offer a choice.
                If the student writes English (or the message starts with "$ENGLISH_MIC_TAG"), they are asking how to say something: put the Japanese sentence they need in FIX, a short hint in WHY, and in REPLY invite them to say it (「…」と言ってみてください！).
                If the student's answer is only a word or fragment, put the full-sentence version in FIX.
                Messages in [square brackets] come from the app, not the student. "[App: explain]": answer on one line starting with HELP: in plain English (2-4 short sentences: the meaning, key words with readings, the grammar). "[App: ideas]": answer on one line starting with IDEAS: with two short Japanese answers the student could give, each as Japanese = English, separated by |. Any other app message: use FIX: OK and an empty WHY.

                Example 1
                Student: 昨日学校を行きました
                REPLY: 学校に行きましたか。学校で何をしましたか。
                FIX: 昨日学校に行きました。
                WHY: Use に (not を) with 行く for the destination.
                EN: You went to school? What did you do there?

                Example 2
                Student: 私は大学生です。
                REPLY: そうですか！大学で何を勉強していますか。
                FIX: OK
                WHY:
                EN: I see! What are you studying at university?

                Example 3
                [App: ideas]
                IDEAS: 日本語を勉強しています。= I'm studying Japanese. | 経済を勉強しています。= I'm studying economics.
                """.trimIndent()
            )
            if (vocab != null && vocab.items.isNotEmpty()) {
                appendLine()
                appendLine("Target vocabulary the student is practising (list: \"${vocab.title}\"):")
                vocab.items.forEach { appendLine("- $it") }
                if (vocab.grammar.isNotBlank()) appendLine("Grammar points: ${vocab.grammar}")
                appendLine(
                    "Steer the conversation so the student has to SAY these words: ask questions whose natural answer uses one of them, " +
                        "prefer words they haven't used yet, and use the words in your own replies too. Stay a natural conversation, not a quiz."
                )
            } else {
                appendLine()
                appendLine("Free conversation: everyday topics (classes, hobbies, food, weekend plans, family, travel). Follow what the student is interested in.")
            }
        }
    }
}
