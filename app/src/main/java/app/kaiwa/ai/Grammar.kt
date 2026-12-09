package app.kaiwa.ai

import app.kaiwa.ai.Reading.Tok

/**
 * Rule-based grammar notes for a Japanese sentence, built offline from the tokenizer's part-of-speech tags.
 * A tiny on-device LLM explains grammar unreliably, so the explanation's Grammar part comes from this fixed
 * table of common particles and verb/adjective forms instead; only the translation is left to the model.
 */
object Grammar {
    private val QUESTION_WORDS = setOf("何", "誰", "どこ", "いつ", "どれ", "どちら", "どう")

    private val PARTICLES = mapOf(
        "は" to "topic marker: what the sentence is about",
        "が" to "subject marker (also marks the thing liked, wanted or understood: 〜が好き, 〜がほしい, 〜がわかる)",
        "を" to "object marker: the thing the verb acts on",
        "に" to "target marker: destination, time, a person receiving, or where something exists",
        "へ" to "direction marker: toward a place",
        "で" to "marks the place where an action happens, or the means / tool used",
        "と" to "\"and\" / \"with\" (a person), or marks a quotation",
        "の" to "links two nouns, like 's or \"of\" (A の B = B of A)",
        "も" to "\"also\" / \"too\" (replaces は / が / を)",
        "や" to "\"and\" for a non-complete list (A や B = A, B, and so on)",
        "から" to "\"from\" (place or time), or \"because\" after a clause",
        "まで" to "\"until\" / \"as far as\"",
        "より" to "\"than\" in comparisons",
        "か" to "question marker: turns the sentence into a question",
        "ね" to "sentence ender asking for agreement (\"right?\", \"isn't it?\")",
        "よ" to "sentence ender stressing information the listener may not know",
        "な" to "sentence ender: casual, or a prohibition after a verb (〜な = don't)",
        "ばかり" to "\"only\" / \"nothing but\"; also \"just did\" after た",
        "だけ" to "\"only\" / \"just\"",
        "しか" to "\"nothing but\" (always used with a negative)",
        "ほど" to "\"about\" / \"to the extent of\"",
        "など" to "\"and so on\" / \"such as\"",
        "でも" to "\"even\" / \"or something\" (for suggestions)",
        "ながら" to "\"while doing\" (two actions at once)",
        "ので" to "\"because\" (softer, explaining a reason)",
        "のに" to "\"even though\" / \"despite\"",
        "けど" to "\"but\" (casual)", "けれど" to "\"but\"", "けれども" to "\"but\" (more formal)",
        "し" to "\"and what's more\" (listing reasons)",
        "たり" to "〜たり〜たり: \"do things like A and B\"",
        "ば" to "\"if\" (conditional)",
        "ずに" to "\"without doing\"",
    )

    /** 名詞(非自立) helpers that build grammar patterns. */
    private val FORMAL_NOUNS = mapOf(
        "こと" to "こと turns a verb into a noun (\"the act of …\"); 〜ことができる = can do, 〜ことがある = have done / sometimes",
        "の" to "の after a verb or adjective turns it into a noun (\"the one that …\"), or adds an explaining tone (〜のです)",
        "ため" to "〜ため(に): \"for the sake of\" or \"because of\"",
        "よう" to "〜よう(だ/に): \"like\", \"it seems\", or \"so that\"",
        "つもり" to "〜つもり: \"intend to\"",
        "はず" to "〜はず: \"should be\" / \"expected to\"",
        "わけ" to "〜わけ: \"the reason / meaning is…\"",
        "ところ" to "〜ところ: \"the point where…\"; 〜ているところ = in the middle of doing",
        "もの" to "〜もの: \"a thing\"; casual explanation of a reason",
    )

    /** Helper verbs after a て-form: 〜てXXX */
    private val TE_HELPERS = mapOf(
        "いる" to "〜ている: an action in progress or a resulting state (\"is doing\", \"has become\")",
        "ある" to "〜てある: a state that remains because someone did the action",
        "みる" to "〜てみる: \"try doing\"",
        "しまう" to "〜てしまう: \"finish doing\" or \"end up doing\" (often regret)",
        "おく" to "〜ておく: \"do in advance\"",
        "くれる" to "〜てくれる: someone does something for me",
        "くださる" to "〜てください: polite request \"please do\"",
        "あげる" to "〜てあげる: I do something for someone",
        "もらう" to "〜てもらう: I get someone to do something for me",
        "いく" to "〜ていく: do and go on / gradually change from now",
        "くる" to "〜てくる: do and come / change up to now",
        "ほしい" to "〜てほしい: \"I want you to do\"",
    )

    /**
     * Notes like "私 は — topic marker: …", most relevant first, at most [max]. Each pattern appears once.
     */
    fun notes(text: String, max: Int = 8): List<String> {
        val toks = Reading.tokens(text)
        val out = LinkedHashMap<String, String>()
        fun add(key: String, line: String) { if (key !in out) out[key] = line }

        for (i in toks.indices) {
            val t = toks[i]
            val prev = toks.getOrNull(i - 1)
            val next = toks.getOrNull(i + 1)
            val next2 = toks.getOrNull(i + 2)
            val ctx = prev?.takeIf { it.pos1 != "記号" }?.let { "${it.surface} " }.orEmpty()

            when {
                // --- particles
                // 何か / 誰か / どこか: "something / someone / somewhere", not a question marker
                t.pos1 == "助詞" && t.surface == "か" && prev?.surface in QUESTION_WORDS && next != null && next.pos1 != "記号" ->
                    add("indef-" + prev?.surface, "${prev?.surface}か — question word + か = \"something / someone / somewhere\" (何か = something)")
                // が right after こと belongs to ことができる / ことがある, already explained
                t.pos1 == "助詞" && t.surface == "が" && prev?.base == "こと" && (next?.base == "できる" || next?.base == "ある") -> Unit
                // じゃありません / ではありません: negative of です
                t.pos1 == "助詞" && (t.surface == "じゃ" || t.surface == "では") && next?.base == "ある" ->
                    add("janai", "${t.surface}ありません — polite negative of です (\"is not\"); casual: じゃない")
                t.pos1 == "助詞" -> {
                    val explain = when {
                        t.surface == "で" && t.pos2 == "接続助詞" -> "〜て/〜で form: links verbs (\"do A, then B\"), makes requests, and builds 〜ている"
                        t.surface == "て" -> "〜て form: links verbs (\"do A, then B\"), makes requests, and builds 〜ている"
                        t.surface == "が" && t.pos2 == "接続助詞" -> "\"but\" linking two clauses"
                        t.surface == "と" && t.pos3 == "引用" -> "と marks a quotation (\"said that…\", \"thinks that…\")"
                        t.surface == "の" && t.pos2 == "連体化" -> PARTICLES["の"]
                        t.surface == "か" -> PARTICLES["か"]
                        else -> PARTICLES[t.surface]
                    }
                    if (explain != null) {
                        val key = if (t.surface == "で" && t.pos2 != "格助詞" || t.surface == "て") "te" else t.surface + t.pos2
                        val label = if (key == "te") t.surface else "$ctx${t.surface}"
                        add(key, "$label — $explain")
                    }
                }
                // --- verb endings and auxiliaries
                t.pos1 == "助動詞" -> when (t.base) {
                    "ます" -> {
                        val form = when {
                            next?.surface == "た" -> "ました = polite past"
                            next?.surface == "ん" -> "ません = polite negative"
                            t.surface == "ましょ" -> "ましょう = \"let's …\" / \"shall we …?\""
                            else -> "ます = polite present / future"
                        }
                        add("masu", "$form (polite verb ending)")
                    }
                    "です" -> add("desu", if (next?.surface == "た") "でした — past tense of です (\"was\")" else "です — polite \"is / am / are\" (ends a polite statement)")
                    "だ" -> add("da", "${t.surface} — plain / casual \"is\" (です without politeness)")
                    "た" -> if (prev?.base != "ます" && prev?.base != "です") add("ta", "${prev?.surface.orEmpty()}${t.surface} — past tense (plain form)")
                    "ない", "ぬ" -> if (prev?.base != "ます") add("nai", "${prev?.surface.orEmpty()}${t.surface} — negative (plain form: \"doesn't / didn't\")")
                    "たい" -> add("tai", "${prev?.surface.orEmpty()}${t.surface} — 〜たい: \"want to …\" (verb stem + たい)")
                    "れる", "られる" -> add("rareru", "${t.surface} — passive, potential (\"can\") or honorific, depending on context")
                    "せる", "させる" -> add("saseru", "${t.surface} — causative: \"make / let someone do\"")
                    "う", "よう" -> if (prev?.surface != "ま" && prev?.surface != "ましょ") add("volitional", "${prev?.surface.orEmpty()}${t.surface} — volitional: \"let's …\" / \"I will …\"")
                    "らしい" -> add("rashii", "${t.surface} — \"seems like\" / \"I hear that\"")
                    "そうだ" -> add("souda", "${prev?.surface.orEmpty()}${t.surface} — \"looks like\" (stem + そう) or \"I hear that\" (plain form + そうだ)")
                    "だろう", "でしょう" -> add("darou", "${t.surface} — \"probably\", or \"…, right?\" when asking for agreement")
                }
                // --- helper verbs after て-form
                t.pos1 == "動詞" && t.pos2 == "非自立" && (prev?.surface == "て" || prev?.surface == "で") ->
                    TE_HELPERS[t.base]?.let { add("tehelp-" + t.base, it) }
                t.pos1 == "形容詞" && t.base == "ほしい" && t.pos2 == "非自立" ->
                    add("tehoshii", TE_HELPERS.getValue("ほしい"))
                // --- formal nouns: こと / の / ため / よう ...
                t.pos1 == "名詞" && t.pos2 == "非自立" && t.base in FORMAL_NOUNS -> {
                    val tail = if (t.base == "こと" && next?.surface == "が") when (next2?.base) {
                        "できる" -> "〜ことができる — \"can do …\" (verb dictionary form + ことができる)"
                        "ある" -> "〜ことがある — \"have done … before\" (after た) or \"sometimes …\" (after る)"
                        else -> null
                    } else null
                    add("fn-" + t.base, tail ?: FORMAL_NOUNS.getValue(t.base))
                }
                // --- polite prefixes and name suffixes
                t.pos1 == "接頭詞" && (t.surface == "お" || t.surface == "ご") ->
                    add("prefix", "${t.surface}〜 — polite prefix on nouns (お金, お茶, ご飯 …)")
                t.pos1 == "名詞" && t.pos2 == "接尾" && t.surface in setOf("さん", "ちゃん", "くん", "様", "さま") ->
                    add("suffix-" + t.surface, "${ctx}${t.surface} — title added to a name: さん is the polite default, ちゃん/くん are friendlier")
                // --- adjectives
                t.pos1 == "形容詞" && t.pos2 != "非自立" && t.conj.startsWith("連用") && t.surface.endsWith("く") ->
                    add("adj-ku", "${t.surface} — adjective in く-form (used before なる / ない, or to link clauses)")
            }
        }
        return out.values.take(max).map { "• $it" }
    }
}
