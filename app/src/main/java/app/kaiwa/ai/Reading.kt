package app.kaiwa.ai

import app.kaiwa.data.Line
import app.kaiwa.data.RubySeg
import com.atilika.kuromoji.ipadic.Token
import com.atilika.kuromoji.ipadic.Tokenizer

/**
 * Offline kana / romaji for Japanese text, using the kuromoji dictionary tokenizer. A small on-device
 * LLM is unreliable at writing readings, so the model only writes kanji-kana text and this class
 * derives the other scripts, following one consistent convention
 * (spaces between phrases, Hepburn without macrons, particles は→wa, へ→e, を→o).
 */
object Reading {
    private val tokenizer by lazy { Tokenizer() }

    /** Loads the dictionary (a second or two). Call off the main thread ahead of time. */
    fun warmUp() { tokenizer }

    /** [japanese] as a [Line] with kana and romaji filled in (english left blank). */
    fun line(japanese: String, english: String = ""): Line {
        val text = japanese.trim()
        if (text.isEmpty()) return Line(english = english)
        val (kana, romaji) = convert(text)
        return Line(kanji = text, kana = kana, romaji = romaji, english = english, ruby = rubySegments(text))
    }

    private class Seg(
        val kana: String,
        val romaji: String,
        /** Joins to the previous segment in kana (no space). */
        val attachKana: Boolean,
        /** Joins to the previous segment in romaji; "-" means hyphenated. */
        val attachRomaji: Attach,
    )

    private enum class Attach { NONE, JOIN, HYPHEN }

    fun convert(text: String): Pair<String, String> {
        val segs = segments(text)
        val kana = StringBuilder()
        val romaji = StringBuilder()
        segs.forEachIndexed { i, s ->
            if (i > 0 && !s.attachKana && !isOpenPunct(kana.lastOrNull())) kana.append(' ')
            kana.append(s.kana)
            if (i > 0) when (s.attachRomaji) {
                Attach.NONE -> if (romaji.isNotEmpty() && !isOpenPunct(romaji.last())) romaji.append(' ')
                Attach.HYPHEN -> romaji.append('-')
                Attach.JOIN -> {}
            }
            romaji.append(s.romaji)
        }
        return kana.toString().trim() to tidyRomaji(romaji.toString())
    }

    private fun isOpenPunct(c: Char?) = c == '「' || c == '（' || c == '(' || c == '"'

    private fun tidyRomaji(s: String): String =
        s.replace(Regex(" +([.,?!])"), "$1").replace(Regex("\\s+"), " ").trim()

    private fun segments(text: String): List<Seg> {
        val out = ArrayList<Seg>()
        var prev: Token? = null
        for (t in tokenizer.tokenize(text)) {
            val pos1 = t.partOfSpeechLevel1
            val pos2 = t.partOfSpeechLevel2
            val surface = t.surface
            val reading = t.reading?.takeIf { it != "*" } ?: surface

            if (pos1 == "記号") {
                val (k, r) = punct(surface)
                out += Seg(k, r, attachKana = true, attachRomaji = Attach.JOIN)
                prev = t
                continue
            }
            if (pos1 == "助詞" && surface in PARTICLE_ROMAJI) {
                out += Seg(surface, PARTICLE_ROMAJI.getValue(surface), attachKana = true, attachRomaji = Attach.NONE)
                prev = t
                continue
            }

            val hira = toHiragana(reading)
            val romaji = hiraganaToRomaji(hira)
            // Loanwords (all-katakana surface) stay in katakana in the kana line.
            val shownKana = if (surface.all { it in 'ァ'..'ヶ' || it == 'ー' }) reading else hira
            val prevSurface = prev?.surface
            val glue = when {
                out.isEmpty() -> Attach.NONE
                // て/で/ば/ながら/たり stay on their verb: tabete, tabeta.
                pos1 == "助詞" && pos2 == "接続助詞" -> Attach.JOIN
                pos1 == "助動詞" -> if (surface in SEPARATE_AUX) Attach.NONE else Attach.JOIN
                pos1 == "助詞" -> Attach.NONE
                pos1 == "動詞" && pos2 == "非自立" -> if (prevSurface == "て" || prevSurface == "で") Attach.NONE else Attach.JOIN
                pos1 == "名詞" && pos2 == "接尾" -> if (surface in HYPHEN_SUFFIX) Attach.HYPHEN else Attach.JOIN
                pos1 == "名詞" && pos2 == "非自立" -> Attach.JOIN
                pos1 == "形容詞" && pos2 == "非自立" -> Attach.JOIN
                else -> Attach.NONE
            }
            // Kana keeps particles and endings attached, as in a children's book: わたしは だいがくせいです。
            val attachKana = glue != Attach.NONE || pos1 == "助詞" || pos1 == "助動詞"
            out += Seg(shownKana, romaji, attachKana, glue)
            prev = t
        }
        return out
    }

    private val KANJI = Regex("[\\u4E00-\\u9FFF\\u3005\\u3006\\u30F6]")

    private fun isKana(c: Char) = c in '\u3041'..'\u3096' || c in '\u30A1'..'\u30FA' || c == 'ー'

    /**
     * Splits [text] into pieces for furigana display: each word containing kanji gets its hiragana reading, trimmed
     * so okurigana stays plain (食べる → [食 with たべ…]: 食+た, べる), and kana-only text carries no reading.
     */
    fun rubySegments(text: String): List<RubySeg> {
        val out = ArrayList<RubySeg>()
        for (t in tokenizer.tokenize(text)) {
            val s = t.surface
            val reading = t.reading?.takeIf { it != "*" }
            if (reading == null || !KANJI.containsMatchIn(s)) { out += RubySeg(s); continue }
            val h = toHiragana(reading)
            var i = 0; var j = 0 // leading kana shared by surface and reading (お金 → お + 金/かね)
            while (i < s.length && j < h.length && isKana(s[i]) && toHiragana(s[i].toString())[0] == h[j]) { i++; j++ }
            var ei = s.length; var ej = h.length // trailing okurigana (食べる → 食 + べる)
            while (ei > i && ej > j && isKana(s[ei - 1]) && toHiragana(s[ei - 1].toString())[0] == h[ej - 1]) { ei--; ej-- }
            if (i > 0) out += RubySeg(s.substring(0, i))
            out += RubySeg(s.substring(i, ei), h.substring(j, ej))
            if (ei < s.length) out += RubySeg(s.substring(ei))
        }
        return out
    }

    /** One morpheme with the tags the grammar notes need. [reading] is hiragana. */
    data class Tok(
        val surface: String,
        val base: String,
        val reading: String,
        val pos1: String,
        val pos2: String,
        val pos3: String,
        val conj: String,
    )

    fun tokens(text: String): List<Tok> = tokenizer.tokenize(text).map {
        Tok(
            surface = it.surface,
            base = it.baseForm?.takeIf { b -> b != "*" } ?: it.surface,
            reading = toHiragana(it.reading?.takeIf { r -> r != "*" } ?: it.surface),
            pos1 = it.partOfSpeechLevel1, pos2 = it.partOfSpeechLevel2, pos3 = it.partOfSpeechLevel3,
            conj = it.conjugationForm ?: "",
        )
    }

    /** Dictionary forms of the content words in [text] (for matching vocab items). */
    fun baseForms(text: String): Set<String> =
        tokenizer.tokenize(text).filter { it.partOfSpeechLevel1 in CONTENT_POS }
            .map { it.baseForm?.takeIf { b -> b != "*" } ?: it.surface }.toSet()

    private val CONTENT_POS = setOf("名詞", "動詞", "形容詞", "副詞", "連体詞", "接続詞", "感動詞")

    private val PARTICLE_ROMAJI = mapOf("は" to "wa", "へ" to "e", "を" to "o")
    private val SEPARATE_AUX = setOf("です", "でしょ", "でし", "だ", "だろ", "だっ", "でした")
    private val HYPHEN_SUFFIX = setOf("さん", "ちゃん", "くん", "君", "様", "さま", "先生")

    private fun punct(s: String): Pair<String, String> = when (s) {
        "。", "．" -> "。" to "."
        "、", "，" -> "、" to ","
        "？", "?" -> "？" to "?"
        "！", "!" -> "！" to "!"
        "「", "『" -> "「" to "\""
        "」", "』" -> "」" to "\""
        "ー" -> "ー" to ""
        "〜", "～" -> s to ""
        else -> s to s.filter { it.code < 128 }
    }

    // ---- kana → romaji ----

    fun toHiragana(s: String): String = buildString {
        for (c in s) append(if (c in 'ァ'..'ヶ') (c - 0x60) else c)
    }

    private val BASE = mapOf(
        "あ" to "a", "い" to "i", "う" to "u", "え" to "e", "お" to "o",
        "か" to "ka", "き" to "ki", "く" to "ku", "け" to "ke", "こ" to "ko",
        "さ" to "sa", "し" to "shi", "す" to "su", "せ" to "se", "そ" to "so",
        "た" to "ta", "ち" to "chi", "つ" to "tsu", "て" to "te", "と" to "to",
        "な" to "na", "に" to "ni", "ぬ" to "nu", "ね" to "ne", "の" to "no",
        "は" to "ha", "ひ" to "hi", "ふ" to "fu", "へ" to "he", "ほ" to "ho",
        "ま" to "ma", "み" to "mi", "む" to "mu", "め" to "me", "も" to "mo",
        "や" to "ya", "ゆ" to "yu", "よ" to "yo",
        "ら" to "ra", "り" to "ri", "る" to "ru", "れ" to "re", "ろ" to "ro",
        "わ" to "wa", "ゐ" to "i", "ゑ" to "e", "を" to "o",
        "が" to "ga", "ぎ" to "gi", "ぐ" to "gu", "げ" to "ge", "ご" to "go",
        "ざ" to "za", "じ" to "ji", "ず" to "zu", "ぜ" to "ze", "ぞ" to "zo",
        "だ" to "da", "ぢ" to "ji", "づ" to "zu", "で" to "de", "ど" to "do",
        "ば" to "ba", "び" to "bi", "ぶ" to "bu", "べ" to "be", "ぼ" to "bo",
        "ぱ" to "pa", "ぴ" to "pi", "ぷ" to "pu", "ぺ" to "pe", "ぽ" to "po",
        "ゔ" to "vu",
        "ぁ" to "a", "ぃ" to "i", "ぅ" to "u", "ぇ" to "e", "ぉ" to "o",
    )

    /** Digraphs: first kana + small ゃゅょ / ぁぃぅぇぉ. */
    private val COMBO = mapOf(
        "きゃ" to "kya", "きゅ" to "kyu", "きょ" to "kyo", "ぎゃ" to "gya", "ぎゅ" to "gyu", "ぎょ" to "gyo",
        "しゃ" to "sha", "しゅ" to "shu", "しょ" to "sho", "じゃ" to "ja", "じゅ" to "ju", "じょ" to "jo",
        "ちゃ" to "cha", "ちゅ" to "chu", "ちょ" to "cho", "ぢゃ" to "ja", "ぢゅ" to "ju", "ぢょ" to "jo",
        "にゃ" to "nya", "にゅ" to "nyu", "にょ" to "nyo", "ひゃ" to "hya", "ひゅ" to "hyu", "ひょ" to "hyo",
        "びゃ" to "bya", "びゅ" to "byu", "びょ" to "byo", "ぴゃ" to "pya", "ぴゅ" to "pyu", "ぴょ" to "pyo",
        "みゃ" to "mya", "みゅ" to "myu", "みょ" to "myo", "りゃ" to "rya", "りゅ" to "ryu", "りょ" to "ryo",
        // loanword sounds
        "しぇ" to "she", "じぇ" to "je", "ちぇ" to "che", "ふぁ" to "fa", "ふぃ" to "fi", "ふぇ" to "fe", "ふぉ" to "fo",
        "てぃ" to "ti", "でぃ" to "di", "とぅ" to "tu", "どぅ" to "du", "うぃ" to "wi", "うぇ" to "we", "うぉ" to "wo",
        "ゔぁ" to "va", "ゔぃ" to "vi", "ゔぇ" to "ve", "ゔぉ" to "vo", "つぁ" to "tsa", "いぇ" to "ye",
        "くぁ" to "kwa", "くぉ" to "kwo",
    )

    private val SMALL_Y = setOf('ゃ', 'ゅ', 'ょ')
    private val VOWELS = "aiueo"

    fun hiraganaToRomaji(hira: String): String {
        val sb = StringBuilder()
        var i = 0
        var doubleNext = false
        while (i < hira.length) {
            val c = hira[i]
            when {
                c == 'っ' -> { doubleNext = true; i++; continue }
                c == 'ー' -> {
                    if (sb.isNotEmpty() && sb.last() in VOWELS) sb.append(sb.last())
                    i++; continue
                }
                c == 'ん' -> {
                    val next = hira.getOrNull(i + 1)
                    val nextRomaji = next?.let { nextSyllable(hira, i + 1) } ?: ""
                    sb.append(if (nextRomaji.isNotEmpty() && (nextRomaji[0] in VOWELS || nextRomaji[0] == 'y')) "n'" else "n")
                    i++; continue
                }
            }
            val two = if (i + 1 < hira.length) COMBO[hira.substring(i, i + 2)] else null
            val (syl, len) = when {
                two != null -> two to 2
                else -> (BASE[c.toString()] ?: c.toString()) to 1
            }
            if (doubleNext) {
                // っち → tch (matcha); otherwise double the consonant.
                sb.append(if (syl.startsWith("ch")) "t" else syl.take(1).takeIf { it[0] !in VOWELS } ?: "")
                doubleNext = false
            }
            sb.append(syl)
            i += len
        }
        return sb.toString()
    }

    private fun nextSyllable(hira: String, i: Int): String {
        if (i >= hira.length) return ""
        val two = if (i + 1 < hira.length) COMBO[hira.substring(i, i + 2)] else null
        return two ?: BASE[hira[i].toString()] ?: hira[i].toString()
    }
}
