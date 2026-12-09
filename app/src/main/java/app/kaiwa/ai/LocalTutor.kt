package app.kaiwa.ai

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import app.kaiwa.data.Level
import app.kaiwa.data.Line
import app.kaiwa.data.Suggestion
import app.kaiwa.data.VocabList
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.ExperimentalFlags
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.MessageCallback
import com.google.ai.edge.litertlm.SamplerConfig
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
 * Owns the on-device LLM engine (LiteRT-LM `.litertlm` models). Loading takes a few seconds, so the engine
 * lives for the whole process and is shared by every chat session.
 *
 * The model is read straight from the app's external files dir (`/sdcard/Android/data/app.kaiwa/files/`),
 * so `adb push` puts it in place with no copy; the in-app file picker copies into the same folder.
 */
class LocalLlm(private val context: Context) {
    private val lock = Mutex()
    private var engine: Engine? = null
    private var loaded: Pair<String, Boolean>? = null

    /** Where models live (created on first call; the app must have run once for adb push to find it). */
    val modelDir: File get() = (context.getExternalFilesDir(null) ?: context.filesDir).also { it.mkdirs() }

    /** The newest `.litertlm` file in [modelDir], or null. */
    val modelFile: File?
        get() = modelDir.listFiles { f -> f.isFile && f.extension == "litertlm" && f.length() > 0 }
            ?.maxByOrNull { it.lastModified() }

    val hasModel: Boolean get() = modelFile != null

    /** Copies a model the user picked into [modelDir]. */
    suspend fun importModel(uri: Uri, onProgress: (Float) -> Unit = {}) = withContext(Dispatchers.IO) {
        lock.withLock {
            closeEngine()
            val name = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
                ?.takeIf { it.endsWith(".litertlm") } ?: "model.litertlm"
            val tmp = File(modelDir, "$name.part")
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
            val dest = File(modelDir, name)
            dest.delete()
            if (!tmp.renameTo(dest)) throw TutorException("Couldn't save the model file.")
        }
    }

    /** Loads (or reuses) the engine. Throws [TutorException] with a readable message on failure. */
    @OptIn(ExperimentalApi::class)
    private fun engine(useGpu: Boolean): Engine {
        val file = modelFile ?: throw TutorException("No on-device model found. See Settings for how to add one.")
        val key = file.path to useGpu
        engine?.let { if (loaded == key) return it }
        closeEngine()
        ExperimentalFlags.enableBenchmark = true // TTFT and tokens/sec for the status bar
        fun build(gpu: Boolean): Engine = Engine(
            EngineConfig(
                modelPath = file.path,
                backend = if (gpu) Backend.GPU() else Backend.CPU(),
                maxNumTokens = MAX_TOKENS,
                cacheDir = context.cacheDir.path,
            )
        ).also { it.initialize() }
        val e = try {
            build(useGpu)
        } catch (t: Throwable) {
            // GPU delegate is flaky on some devices: fall back to the CPU once before giving up.
            if (!useGpu) throw TutorException("Couldn't load ${file.name} (${t.message}). Is it a .litertlm file?")
            try { build(false) } catch (t2: Throwable) {
                throw TutorException("Couldn't load ${file.name} (${t2.message}). Is it a .litertlm file?")
            }
        }
        engine = e
        loaded = key
        return e
    }

    /** Heavy: loads the model if needed. Runs [block] on a background thread, one at a time. */
    suspend fun <T> use(useGpu: Boolean, block: suspend (Engine) -> T): T = withContext(Dispatchers.Default) {
        lock.withLock { block(engine(useGpu)) }
    }

    fun closeEngine() {
        runCatching { engine?.close() }
        engine = null
        loaded = null
    }

    companion object {
        /** Context budget for the whole conversation: keeps the KV cache (and RAM) small. */
        const val MAX_TOKENS = 2048
    }
}

/** What the tutor said so far, parsed from the streamed text. */
data class Stream(
    /** Reply text for the chat bubble (no tip, no markdown). */
    val display: String,
    /** The "(…)" tip, shown under the bubble and never spoken. */
    val tip: String,
    /** Complete sentences so far, cleaned for text-to-speech; only ever grows. */
    val sentences: List<String>,
)

/** The finished turn. */
data class Reply(
    val you: Line,
    val reply: Line,
    val tip: String,
    /** The tip's better sentence with furigana / romaji, and the rest of the tip (what was wrong). Null if no tip. */
    val tipLine: Line?,
    val tipWhy: String,
    /** 1-based vocab items the learner used, detected locally from what they said. */
    val usedItems: List<Int>,
    val ttftMs: Long,
    val tokensPerSec: Double,
)

/**
 * A conversation with the on-device model. The model answers in plain Japanese (1–2 sentences, then maybe a
 * "(tip)"), streamed token by token so the app can show and speak it while it is still being written.
 * Context is a rolling window: the last [KEEP_TURNS] exchanges.
 */
@OptIn(ExperimentalApi::class)
class LocalTutorSession(
    private val llm: LocalLlm,
    level: Level,
    private val vocab: VocabList?,
    private val useGpu: Boolean,
) {
    private val system = buildSystemPrompt(level, vocab)
    private var conversation: Conversation? = null
    private var liveTurns = 0
    /** (learner message, tutor reply) pairs, used to rebuild the conversation with just the recent ones. */
    private val turns = mutableListOf<Pair<String, String>>()
    private val vocabForms: List<Set<String>?> by lazy { vocab?.items.orEmpty().map { vocabHeadForms(it) } }

    /** Opening turn. */
    suspend fun start(onStream: (Stream) -> Unit = {}): Reply = send(START_MESSAGE, onStream)

    suspend fun send(text: String, onStream: (Stream) -> Unit = {}): Reply {
        val t0 = System.nanoTime()
        var firstChunkNs = 0L
        var chunks = 0
        var benchTps = 0.0
        val raw = generate(text, onDone = { conv ->
            benchTps = runCatching { conv.getBenchmarkInfo().lastDecodeTokensPerSecond }.getOrDefault(0.0)
        }) { acc ->
            if (firstChunkNs == 0L) firstChunkNs = System.nanoTime()
            chunks++
            onStream(parseStream(acc, final = false))
        }
        val end = System.nanoTime()
        val finalStream = parseStream(raw, final = true)
        onStream(finalStream)
        if (finalStream.display.isBlank()) throw TutorException("The model returned nothing. Try again.")
        turns += text to raw.trim()

        val isApp = text.startsWith("[App")
        val english = text.startsWith(ENGLISH_MIC_TAG)
        val said = text.removePrefix(ENGLISH_MIC_TAG).trim()
        val used = if (isApp || english) emptyList() else {
            val forms = Reading.baseForms(said)
            vocabForms.takeIf { vocab != null }.orEmpty()
                .mapIndexedNotNull { i, need -> if (need != null && forms.containsAll(need)) i + 1 else null }
        }
        val genSec = (end - (if (firstChunkNs > 0) firstChunkNs else t0)) / 1e9
        return Reply(
            you = when {
                isApp -> Line()
                english -> Line(english = said)
                else -> Reading.line(said)
            },
            reply = Reading.line(finalStream.display),
            tip = finalStream.tip,
            tipLine = parseTip(finalStream.tip).first?.let { Reading.line(it) },
            tipWhy = parseTip(finalStream.tip).second,
            usedItems = used,
            ttftMs = if (firstChunkNs > 0) (firstChunkNs - t0) / 1_000_000 else 0,
            tokensPerSec = if (benchTps > 0) benchTps else if (genSec > 0) chunks / genSec else 0.0,
        )
    }

    /**
     * Natural English translation of a tutor message, streamed into [onPartial]. (The grammar notes come from
     * [Grammar], which is rule-based and instant, because a small model explains grammar unreliably.) It can be
     * cancelled, because it shares the one engine with the conversation and must never make the next turn wait.
     */
    suspend fun explain(japanese: String, onPartial: (String) -> Unit = {}): String = helper(
        "Translate this Japanese into natural English. Reply with only the English translation, nothing else.\n" +
            "Japanese: 「$japanese」",
        maxTokens = EXPLAIN_MAX_TOKENS,
        onPartial = onPartial,
    )

    /** Two example answers the learner could give to the tutor's [question]. */
    suspend fun ideas(question: String): List<Suggestion> {
        val raw = helper(
            "A Japanese tutor asked the student: 「$question」\nGive two different short answers the student could say, one per line, formatted exactly as: Japanese = English",
        )
        val list = parseIdeas(raw)
        if (list.isEmpty()) throw TutorException("No ideas came back. Try again.")
        return list
    }

    /** One-shot question to the model in a throwaway conversation, so it never touches the chat context. */
    private suspend fun helper(prompt: String, maxTokens: Int = HELPER_MAX_TOKENS, onPartial: (String) -> Unit = {}): String {
        val out = llm.use(useGpu) { engine ->
            val conv = engine.createConversation(
                ConversationConfig(
                    systemInstruction = Contents.of("You are a concise Japanese teacher. Answer in plain English (Japanese only for examples), no markdown."),
                    samplerConfig = SamplerConfig(topK = 40, topP = 0.9, temperature = 0.3, seed = 0),
                    maxOutputToken = maxTokens,
                )
            )
            try {
                stream(conv, prompt) { acc -> onPartial(clean(acc)) }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                throw TutorException("The on-device model failed (${t.message}). Try again.")
            } finally {
                runCatching { conv.close() }
            }
        }
        return clean(out).takeIf { it.isNotBlank() } ?: throw TutorException("The model returned nothing. Try again.")
    }

    private suspend fun generate(text: String, onDone: (Conversation) -> Unit, onChunk: (String) -> Unit): String {
        val out = llm.use(useGpu) { engine ->
            val existing = conversation
            val conv = existing?.takeIf {
                it.isAlive && liveTurns <= MAX_LIVE_TURNS && it.getTokenCount() < LocalLlm.MAX_TOKENS * 3 / 4
            } ?: newConversation(engine)
            try {
                stream(conv, text, onChunk).also { liveTurns++; onDone(conv) }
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
        val recent = turns.takeLast(KEEP_TURNS)
        liveTurns = recent.size
        val history = recent.flatMap { (u, m) -> listOf(Message.user(u), Message.model(m)) }
        return engine.createConversation(
            ConversationConfig(
                systemInstruction = Contents.of(system),
                initialMessages = history,
                samplerConfig = SamplerConfig(topK = 40, topP = 0.9, temperature = 0.7, seed = 0),
                maxOutputToken = MAX_REPLY_TOKENS,
            )
        ).also { conversation = it }
    }

    fun close() {
        runCatching { conversation?.close() }
        conversation = null
    }

    companion object {
        const val START_MESSAGE = "[App: The session is starting. Greet me briefly and ask your first question.]"
        const val ENGLISH_MIC_TAG = "[Learner used the English mic]"
        /** Cap on generated tokens per reply (keeps latency low). */
        const val MAX_REPLY_TOKENS = 120
        private const val HELPER_MAX_TOKENS = 200
        private const val EXPLAIN_MAX_TOKENS = 90
        /** Rolling context: rebuild with the last 4 exchanges once the live conversation holds more than 6. */
        private const val KEEP_TURNS = 4
        private const val MAX_LIVE_TURNS = 6

        private fun Message.text(): String =
            contents.contents.filterIsInstance<Content.Text>().joinToString("") { it.text }

        // ---- streamed reply parsing ----

        private val JAPANESE = Regex("[\\u3040-\\u30FF\\u4E00-\\u9FFF]")
        private val SENTENCE_END = setOf('。', '！', '？', '!', '?', '\n')

        /** Strips quotes / markdown the model sometimes adds around text. */
        fun clean(s: String) = s.trim().trim('*', '`', '"', '「', '」', ' ').trim()

        /** Markdown, furigana brackets and bullets removed. */
        fun stripMarkup(s: String): String = s
            .replace(Regex("\\[[^\\]]*\\]|\\{[^\\}]*\\}|《[^》]*》"), "")   // furigana-style brackets
            .replace(Regex("(?m)^\\s*(?:#{1,6}|[-*•>]+)\\s+"), "")      // headings, bullets, quotes
            .replace(Regex("[*_`#~]+"), "")
            .replace(Regex("[ \\t]+"), " ")

        /** For text-to-speech: drop Latin-script notes; null if nothing Japanese is left to say. */
        fun speakable(sentence: String): String? {
            val t = sentence.replace(Regex("[A-Za-z][A-Za-z0-9 ,.'’\\-]*"), " ").replace(Regex("\\s+"), " ").trim()
            return t.takeIf { JAPANESE.containsMatchIn(it) }
        }

        /**
         * Splits the text so far into the spoken reply and the "(tip)", and finds the complete sentences.
         * Text inside ( ) / （ ） is the tip: shown, never spoken. With [final], an unterminated last sentence counts.
         */
        fun parseStream(raw: String, final: Boolean): Stream {
            val spoken = StringBuilder()
            val tip = StringBuilder()
            var depth = 0
            for (c in raw) when {
                c == '(' || c == '（' -> { depth++; if (depth == 1 && tip.isNotEmpty()) tip.append(' ') }
                c == ')' || c == '）' -> if (depth > 0) depth--
                depth > 0 -> tip.append(c)
                else -> spoken.append(c)
            }
            val text = stripMarkup(spoken.toString()).trim()
            val sentences = ArrayList<String>()
            var start = 0
            for (i in text.indices) if (text[i] in SENTENCE_END) {
                speakable(text.substring(start, i + 1))?.let { sentences += it }
                start = i + 1
            }
            if (final && start < text.length) speakable(text.substring(start))?.let { sentences += it }
            return Stream(display = text, tip = clean(tip.toString()), sentences = sentences)
        }

        private val JP_RUN = Regex("[\\u3040-\\u30FF\\u4E00-\\u9FFF][\\u3040-\\u30FF\\u4E00-\\u9FFF、。！？ー・]*")

        /**
         * Splits a tip like "Better: 学校に行きました。 — use に, not を, for the destination." into the better
         * Japanese sentence (shown with furigana and a Listen button) and the explanation of the mistake.
         */
        fun parseTip(tip: String): Pair<String?, String> {
            val t = tip.trim()
            if (t.isEmpty()) return null to ""
            val m = JP_RUN.find(t) ?: return null to t
            val better = m.value.trim()
            if (better.length < 2) return null to t
            val rest = (t.removeRange(m.range)).replace(Regex("^\\s*(?:Better|Tip|You could say|Try)\\s*[:：]?\\s*", RegexOption.IGNORE_CASE), "")
                .trim().trimStart('—', '-', '–', ':', '：', ' ').trim()
            return better to rest
        }

        /** "Japanese = English" lines → suggestions. */
        fun parseIdeas(raw: String): List<Suggestion> =
            raw.split('\n', '|').mapNotNull { part ->
                val bits = part.split('=', '＝', limit = 2)
                val jp = clean(bits[0].replace(Regex("^\\s*(?:[-*•]|\\d+[.)])\\s*"), ""))
                if (!JAPANESE.containsMatchIn(jp)) return@mapNotNull null
                val l = Reading.line(jp)
                Suggestion(japanese = l.kanji, kana = l.kana, romaji = l.romaji, english = bits.getOrNull(1)?.let(::clean).orEmpty())
            }.take(2)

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
                You are Kaiwa, a friendly native Japanese conversation partner and teacher. The student is practising speaking. Student level: ${levelLine(level)}.
                The student's words come from speech recognition, so ignore missing punctuation, kanji choice and homophone mistakes.

                ALWAYS speak politely in です/ます form, even if the student uses casual speech. Never use plain or casual forms in your own sentences (no だ, no plain verbs, no ね/よ-casual endings).

                Keep a real conversation going and make the student practise:
                - Reply in 1–2 short sentences: react to what they actually said, then ask exactly ONE question. Never ask two questions in a row.
                - The question must need a full sentence to answer (what, where, when, who with, how, why, which one, what did you do), not just yes or no. Remember what they told you (name, hobbies, plans) and build on it.
                - Each turn, use one useful word or grammar pattern slightly above their level and ask a question that makes them use it. Stay within their level overall.
                - If they answer with only a word or fragment, say it back as a full sentence and ask them to say that sentence, or ask the question again more simply.
                - If they seem lost, make the question easier or offer a choice (コーヒーと紅茶と、どちらが好きですか).
                - Write only plain Japanese: no markdown, no romaji, no furigana, no Latin letters, no English outside the parentheses. Your name is カイワ.

                When the student made a mistake (wrong particle, wrong verb form, unnatural wording), do two things:
                1. Use the correct form naturally in your reply.
                2. End your message with ONE correction in parentheses, exactly in this form: (Better: <their sentence, corrected, in Japanese> — <what was wrong, in one short English sentence>). Pick only the one mistake that matters most. If there was no mistake, write no parentheses at all.

                If the student writes English (or the message starts with "$ENGLISH_MIC_TAG"), they are asking how to say something: give the Japanese sentence in 「」, invite them to say it, and put a short English hint in parentheses.
                Messages in [square brackets] come from the app, not the student.

                Example
                Student: 昨日学校を行きました
                Kaiwa: 学校に行きましたか。学校で何をしましたか。(Better: 昨日学校に行きました。 — Use に, not を, for the place you go to.)
                Student: 友達と勉強しました。
                Kaiwa: いいですね！何の勉強をしましたか。
                Student: 数学
                Kaiwa: 数学ですか。いいですね。「数学を勉強しました」と言ってみてください。
                """.trimIndent()
            )
            if (vocab != null && vocab.items.isNotEmpty()) {
                appendLine()
                appendLine("The student's class vocabulary (textbook list \"${vocab.title}\"):")
                // A small model has a small context: long lists are sent as words only (the meanings are in the app).
                val compact = vocab.items.size > 40
                vocab.items.forEach { appendLine(if (compact) "- " + it.substringBefore(" - ") else "- $it") }
                if (vocab.grammar.isNotBlank()) appendLine("Grammar they are studying: ${vocab.grammar}")
                appendLine(
                    "Build almost every sentence from these words and this grammar, plus very basic words they already know from earlier lessons. " +
                        "Steer the conversation so the student has to SAY these words: ask questions whose natural answer uses one of them, " +
                        "prefer words they haven't used yet, and use the words in your own replies too. " +
                        "You may add an occasional new easy word to stretch them, but at most one per reply, and then explain it in the parentheses (New word: ～ = meaning). " +
                        "Stay a natural conversation, not a quiz."
                )
            } else {
                appendLine()
                appendLine("Free conversation: everyday topics (classes, hobbies, food, weekend plans, family, travel). Follow what the student is interested in.")
            }
        }
    }
}
