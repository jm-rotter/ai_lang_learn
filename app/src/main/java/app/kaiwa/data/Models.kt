package app.kaiwa.data

import kotlinx.serialization.Serializable

@Serializable
data class VocabList(
    val id: String,
    val title: String,
    /** One vocab item per line, free-form, e.g. "食べる (たべる) - to eat". */
    val items: List<String>,
    /** Optional grammar points from class, e.g. "〜たい, 〜ましょう". */
    val grammar: String = "",
)

enum class Level(val label: String, val promptDescription: String) {
    BEGINNER(
        "Beginner",
        "absolute beginner (first semester, Genki I lessons 1-6 level). Use very short, simple sentences, " +
            "basic です/ます forms, common vocabulary only, and mostly hiragana-friendly words."
    ),
    ELEMENTARY(
        "Elementary",
        "elementary (roughly Genki I–II / JLPT N5–N4). Use short sentences with te-form, past tense, " +
            "〜たい, 〜ている, simple connectors; everyday vocabulary."
    ),
    INTERMEDIATE(
        "Intermediate",
        "intermediate (JLPT N3-ish). Natural everyday Japanese with varied grammar, still clear and not too long."
    ),
}

@Serializable
data class Settings(
    val apiKey: String = "",
    val model: String = DEFAULT_MODEL,
    val level: Level = Level.BEGINNER,
    val speechRate: Float = 0.85f,
    val autoListen: Boolean = true,
    val showRomaji: Boolean = true,
    val showKana: Boolean = true,
    val showEnglish: Boolean = false,
) {
    companion object {
        const val DEFAULT_MODEL = "claude-opus-5-5"
        val MODELS = listOf(
            "claude-opus-5-5" to "Claude Opus 5.5 (best)",
            "claude-sonnet-5-5" to "Claude Sonnet 5.5 (faster, cheaper)",
            "claude-haiku-5-5" to "Claude Haiku 5.5 (fastest, cheapest)",
        )
    }
}

/** A sentence shown in four scripts. */
@Serializable
data class Line(
    val kanji: String = "",
    val kana: String = "",
    val romaji: String = "",
    val english: String = "",
)

@Serializable
data class Feedback(
    val ok: Boolean = true,
    val better_japanese: String = "",
    val better_kana: String = "",
    val better_romaji: String = "",
    val note: String = "",
)

@Serializable
data class Suggestion(
    val japanese: String = "",
    val romaji: String = "",
    val english: String = "",
)

/** The structured result Claude returns each turn. */
@Serializable
data class TutorTurn(
    val you: Line = Line(),
    val feedback: Feedback = Feedback(),
    val reply: Line = Line(),
    val suggestions: List<Suggestion> = emptyList(),
    val target_items_used: List<Int> = emptyList(),
)
