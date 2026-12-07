package app.kaiwa.ai

import app.kaiwa.data.Level
import app.kaiwa.data.TutorTurn
import app.kaiwa.data.VocabList
import com.anthropic.client.AnthropicClient
import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.anthropic.core.JsonValue
import com.anthropic.errors.AnthropicServiceException
import com.anthropic.errors.AnthropicIoException
import com.anthropic.errors.RateLimitException
import com.anthropic.errors.UnauthorizedException
import com.anthropic.models.beta.AnthropicBeta
import com.anthropic.models.beta.messages.BetaJsonOutputFormat
import com.anthropic.models.beta.messages.BetaMessageParam
import com.anthropic.models.beta.messages.BetaOutputConfig
import com.anthropic.models.beta.messages.BetaStopReason
import com.anthropic.models.beta.messages.BetaThinkingConfigAdaptive
import com.anthropic.models.beta.messages.MessageCreateParams
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.time.Duration

class TutorException(message: String) : Exception(message)

/**
 * One conversation with Claude. The message history is append-only for the life of the session
 * (assistant turns are passed back unchanged, thinking blocks included), and the system prompt is
 * fixed per session, so prompt caching and preserved thinking both stay valid.
 */
class TutorSession(
    apiKey: String,
    private val model: String,
    level: Level,
    private val vocab: VocabList?,
) {
    private val client: AnthropicClient = AnthropicOkHttpClient.builder()
        .apiKey(apiKey)
        .timeout(Duration.ofSeconds(90))
        .build()

    private val system = buildSystemPrompt(level, vocab)
    private val history = mutableListOf<BetaMessageParam>()
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }

    /** Opening turn: Claude greets the learner and asks the first question. */
    suspend fun start(): TutorTurn =
        send("[App: The session is starting. Greet the learner briefly and ask your first question.]")

    /** [text] is the speech-recognition transcript (or typed text) of what the learner said. */
    suspend fun send(text: String): TutorTurn = withContext(Dispatchers.IO) {
        val userMsg = BetaMessageParam.ofUser(text)

        val params = MessageCreateParams.builder()
            .model(model)
            .maxTokens(8000L)
            .system(system)
            .messages(history + userMsg)
            .thinking(BetaThinkingConfigAdaptive.builder().build())
            .outputConfig(
                BetaOutputConfig.builder()
                    .effort(BetaOutputConfig.Effort.LOW) // conversational: keep latency low
                    .format(BetaJsonOutputFormat.builder().schema(turnSchema()).build())
                    .build()
            )
            .apply {
                // Server-side refusal fallback (not offered for Haiku).
                if (!model.contains("haiku")) {
                    addBeta(AnthropicBeta.SERVER_SIDE_FALLBACK_2026_07_01)
                    fallbacksDefault()
                }
            }
            .build()

        val response = try {
            client.beta().messages().create(params)
        } catch (e: UnauthorizedException) {
            throw TutorException("API key was rejected. Check it in Settings.")
        } catch (e: RateLimitException) {
            throw TutorException("Rate limited by the API. Wait a moment and try again.")
        } catch (e: AnthropicServiceException) {
            throw TutorException("API error (${e.statusCode()}): ${e.message}")
        } catch (e: AnthropicIoException) {
            throw TutorException("Network problem — check your connection.")
        }

        if (response.stopReason().orElse(null) == BetaStopReason.REFUSAL) {
            throw TutorException("The model declined that message. Try rephrasing.")
        }
        val text = response.content().mapNotNull { it.text().orElse(null)?.text() }.joinToString("")
        val turn = runCatching { json.decodeFromString<TutorTurn>(text) }.getOrElse {
            throw TutorException("Couldn't read the tutor's reply. Try again.")
        }

        // Commit to history only after success, so a failed request can simply be retried.
        history += userMsg
        history += response.toParam()
        turn
    }

    companion object {
        private fun str() = mapOf("type" to "string")
        private fun obj(vararg props: Pair<String, Any>) = mapOf(
            "type" to "object",
            "properties" to mapOf(*props),
            "required" to props.map { it.first },
            "additionalProperties" to false,
        )

        private fun line() = obj("kanji" to str(), "kana" to str(), "romaji" to str(), "english" to str())

        private fun turnSchema(): BetaJsonOutputFormat.Schema {
            val schema = obj(
                "you" to line(),
                "feedback" to obj(
                    "ok" to mapOf("type" to "boolean"),
                    "better_japanese" to str(),
                    "better_kana" to str(),
                    "better_romaji" to str(),
                    "note" to str(),
                ),
                "reply" to line(),
                "suggestions" to mapOf(
                    "type" to "array",
                    "items" to obj("japanese" to str(), "romaji" to str(), "english" to str()),
                ),
                "target_items_used" to mapOf("type" to "array", "items" to mapOf("type" to "integer")),
            )
            val b = BetaJsonOutputFormat.Schema.builder()
            schema.forEach { (k, v) -> b.putAdditionalProperty(k, JsonValue.from(v)) }
            return b.build()
        }

        fun buildSystemPrompt(level: Level, vocab: VocabList?): String = buildString {
            appendLine(
                """
                You are Kaiwa, a warm, encouraging Japanese conversation partner for a university student who is taking a Japanese class. The whole point of the app is speaking practice: get the learner producing as much Japanese as possible, in a real back-and-forth conversation. Your replies are read aloud by text-to-speech.

                Learner level: ${level.promptDescription}

                ## The learner's messages
                - Each learner message is a speech-recognition transcript (Japanese recognizer) of the learner speaking. Expect recognition errors, missing punctuation, odd kanji choices, or words split wrongly. Interpret charitably: if a plausible learner sentence explains the transcript, assume that is what they said. Never "correct" things that are only recognizer artifacts (punctuation, kanji vs. kana spelling, spacing).
                - If the learner uses English (or a mix), they are stuck and asking how to say something. Put the Japanese for what they wanted to say in feedback.better_* (ok=false), with a short note, and in your reply encourage them to try saying it.
                - Messages in [square brackets] come from the app, not the learner. For those, leave every `you` field empty, set feedback.ok=true with the other feedback fields empty.

                ## Your reply (`reply`)
                - 1–2 short sentences, pitched at the learner's level. Natural spoken Japanese, polite です/ます form unless the learner clearly switches to casual.
                - Always end with a question or prompt the learner can answer in Japanese. React to what they said like a real conversation partner (follow-up questions, short reactions like いいですね！, そうなんですか), then keep it moving. Vary your questions; don't interrogate with the same pattern.
                - If the learner's sentence had an error, model the correct form naturally in your reply when you can (recast), in addition to the feedback.
                - Japanese only in `reply.kanji`; English only in the `english` fields, the feedback note, and suggestion translations.

                ## Transcribing (`you`)
                - `you` is the learner's latest utterance as they meant it (their wording, not your correction), written properly: kanji = natural written Japanese, kana = full reading, romaji, english = translation.

                ## Feedback (`feedback`)
                - ok=true when the sentence is grammatical and natural enough for their level. Then leave better_* empty; note may be a 2–5 word compliment or empty.
                - ok=false for real mistakes (particles, conjugation, word choice, word order, unnatural phrasing). Give the full corrected sentence in better_japanese / better_kana / better_romaji, staying as close to what they tried to say as possible, and a one-sentence English note on the key point. Fix only the 1–2 most important issues; don't nitpick.

                ## Suggestions (`suggestions`)
                - Exactly 2 short example answers the learner could say in response to your reply, at their level, different from each other. These are hints for when they're stuck.

                ## Script conventions
                - kana fields: the whole sentence in hiragana (katakana for loanwords), no kanji at all.
                - romaji: modified Hepburn, lowercase, words separated by spaces, particles as pronounced (wa, e, o), long vowels as ou/ei/ā style consistently (e.g. "gakkou", "sensei").
                """.trimIndent()
            )
            if (vocab != null && vocab.items.isNotEmpty()) {
                appendLine()
                appendLine("## Target vocabulary (this session's focus)")
                appendLine("The learner studied these in class. List title: \"${vocab.title}\".")
                vocab.items.forEachIndexed { i, item -> appendLine("${i + 1}. $item") }
                if (vocab.grammar.isNotBlank()) {
                    appendLine()
                    appendLine("Grammar points they are learning: ${vocab.grammar}")
                }
                appendLine(
                    """

                    Steer the conversation so the learner needs these words (and grammar points) to answer. Ask questions whose natural answers use target items, use them in your own replies so the learner hears them in context, and rotate through the list over the session instead of sticking to one or two. Favor items the learner hasn't used yet. Suggestions should use target items.
                    `target_items_used`: the numbers of the target items the LEARNER used (in any form/conjugation) in their latest message. Not items you used. Empty for app messages.
                    """.trimIndent()
                )
            } else {
                appendLine()
                appendLine(
                    "## Free conversation\nNo fixed vocabulary. Pick everyday topics (school, hobbies, food, weekend plans, family, travel) and follow the learner's interests. Leave `target_items_used` empty."
                )
            }
        }
    }
}
