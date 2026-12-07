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
        "beginner, first-year university Japanese (Genki I, lessons 1–12; JLPT N5). They know です/ます " +
            "sentences in present and past, basic particles, い/な adjectives, て-form (requests, ている, " +
            "permission), short forms, 〜たい, 〜たり, comparisons and 〜んです, but may be early in the book. " +
            "Speak in short です/ます sentences with Genki I vocabulary. Start with the simplest patterns and " +
            "use later ones only once the learner shows they know them. Avoid keigo, passive, causative, " +
            "conditionals and long compound sentences."
    ),
    ELEMENTARY(
        "Elementary",
        "elementary, second-year level (Genki II, lessons 13–23; JLPT N4). They know everything in Genki I " +
            "plus potential form, 〜ば and 〜たら, 〜そうです, 〜てしまう, 〜ようにする, giving and receiving " +
            "verbs, and basic passive, causative and honorific forms. Speak in short, clear sentences with " +
            "everyday vocabulary; occasionally join two clauses with から, けど or て."
    ),
    INTERMEDIATE(
        "Intermediate",
        "intermediate (JLPT N3). Speak natural everyday Japanese with varied grammar and some casual " +
            "expressions, still clear and only a sentence or two at a time."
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
    val kana: String = "",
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
