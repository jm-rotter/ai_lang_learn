package app.kaiwa

import app.kaiwa.ai.Grammar
import app.kaiwa.ai.LocalTutorSession
import app.kaiwa.ai.Reading
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalTutorTest {
    private fun conv(s: String) = Reading.convert(s)

    @Test fun kanaAndRomaji() {
        assertEquals("わたしは だいがくせいです。" to "watashi wa daigakusei desu.", conv("私は大学生です。"))
        assertEquals("がっこうに いきました。" to "gakkou ni ikimashita.", conv("学校に行きました。"))
        assertEquals("コーヒーを のみます。" to "koohii o nomimasu.", conv("コーヒーを飲みます。"))
        assertEquals("とうきょうへ いきますか。".replace("か。", "か？") to "toukyou e ikimasu ka?", conv("東京へ行きますか？"))
    }

    @Test fun teFormAndSuffix() {
        assertEquals("tabete imasu.", conv("食べています。").second)
        assertEquals("tanaka-san wa gakusei desu.", conv("田中さんは学生です。").second)
        assertEquals("kon'ya wa isogashii desu.", conv("今夜は忙しいです。").second)
    }

    @Test fun romajiTable() {
        assertEquals("matcha", Reading.hiraganaToRomaji("まっちゃ"))
        assertEquals("zasshi", Reading.hiraganaToRomaji("ざっし"))
        assertEquals("kin'en", Reading.hiraganaToRomaji("きんえん"))
        assertEquals("raamen", Reading.hiraganaToRomaji("らーめん"))
        assertEquals("shashin", Reading.hiraganaToRomaji("しゃしん"))
    }

    private val P = LocalTutorSession.Companion

    private fun ruby(s: String) = Reading.rubySegments(s).joinToString("|") { if (it.ruby.isEmpty()) it.text else "${it.text}(${it.ruby})" }

    @Test fun furiganaAboveKanjiOnly() {
        assertEquals("私(わたし)|は|学生(がくせい)|です|。", ruby("私は学生です。"))
        assertEquals("食(た)|べ|まし|た", ruby("食べました")) // okurigana stays plain
        assertTrue(ruby("お金がありません").startsWith("お|金(かね)|が"))
        assertEquals("こんにちは|、|元気(げんき)|です|か|？", ruby("こんにちは、元気ですか？"))
        assertEquals("コーヒー|を|飲(の)|み|ます", ruby("コーヒーを飲みます"))
        // kana-only text has no readings at all
        assertTrue(Reading.rubySegments("ありがとうございます").all { it.ruby.isEmpty() })
        // the segments always reassemble the original text
        val t = "昨日、友達と東京へ行きました。"
        assertEquals(t, Reading.rubySegments(t).joinToString("") { it.text })
    }

    @Test fun streamingSentencesAreReleasedAsTheyComplete() {
        // mid-sentence: nothing to speak yet
        var st = P.parseStream("学校に行きま", final = false)
        assertEquals(emptyList<String>(), st.sentences)
        assertEquals("学校に行きま", st.display)
        // first sentence complete, second still arriving
        st = P.parseStream("学校に行きましたか。学校で何を", final = false)
        assertEquals(listOf("学校に行きましたか。"), st.sentences)
        // the final flush adds an unterminated last sentence
        st = P.parseStream("いいですね。何が好きですか", final = true)
        assertEquals(listOf("いいですね。", "何が好きですか"), st.sentences)
        // sentences only ever grow as text streams in
        val full = "そうですか！何を食べましたか？(Tip: 食べました is the past form.)"
        var prev = 0
        for (i in 1..full.length) {
            val n = P.parseStream(full.substring(0, i), false).sentences.size
            assertTrue(n >= prev); prev = n
        }
    }

    @Test fun tipIsShownButNeverSpoken() {
        val st = P.parseStream("学校に行きましたか。(Tip: 学校に行きました — use に.)", final = true)
        assertEquals("学校に行きましたか。", st.display)
        assertEquals(listOf("学校に行きましたか。"), st.sentences)
        assertTrue(st.tip.startsWith("Tip: 学校に行きました"))
        // an unfinished parenthesis (reply cut off by the token cap) is still a tip, not speech
        val cut = P.parseStream("いいですね。(Tip: 友達と", final = true)
        assertEquals(listOf("いいですね。"), cut.sentences)
        assertEquals("Tip: 友達と", cut.tip)
        // full-width parentheses
        assertEquals("tip", P.parseStream("はい。（tip）", true).tip)
    }

    @Test fun markupAndEnglishAreStrippedBeforeTts() {
        val st = P.parseStream("**いいですね！** 漢字[かんじ]を勉強しましたか？\nTranslation: Nice! Did you study kanji?", final = true)
        assertEquals(listOf("いいですね！", "漢字を勉強しましたか？"), st.sentences)
        assertEquals("いいですね！ 漢字を勉強しましたか？\nTranslation: Nice! Did you study kanji?", st.display)
        assertEquals(null, P.speakable("Translation: Nice!"))
        assertEquals("です。", P.speakable("OK です。"))
        assertEquals("- bullet", "- bullet") // sanity
        assertEquals("見出し", P.stripMarkup("## 見出し").trim())
    }

    @Test fun parseIdeasLines() {
        val l = P.parseIdeas("1. 日本語を勉強しています。= I'm studying Japanese.\n- 経済を勉強しています。 = I'm studying economics.")
        assertEquals(2, l.size)
        assertEquals("日本語を勉強しています。", l[0].japanese)
        assertEquals("I'm studying Japanese.", l[0].english)
        assertTrue(l[1].romaji.startsWith("keizai o benkyou shi"))
    }

    @Test fun vocabMatching() {
        val items = listOf("食べる (たべる) - to eat", "コーヒー - coffee", "おいしい", "to like")
        val forms = items.map { P.vocabHeadForms(it) }
        assertEquals(null, forms[3]) // English-only item is skipped
        val said = Reading.baseForms("毎朝コーヒーを飲んで、パンを食べました")
        val used = forms.mapIndexedNotNull { i, need -> if (need != null && said.containsAll(need)) i + 1 else null }
        assertEquals(listOf(1, 2), used)
    }

    private fun notes(s: String) = Grammar.notes(s).joinToString("\n")

    @Test fun grammarNotesFromTags() {
        val a = notes("私は学生です。")
        assertTrue(a, a.contains("私 は — topic marker") && a.contains("です — polite"))
        val b = notes("昨日、学校に行きました。")
        assertTrue(b, b.contains("学校 に — target marker") && b.contains("ました = polite past"))
        assertTrue(notes("コーヒーを飲みたいですか？").let { it.contains("を — object marker") && it.contains("〜たい") && it.contains("question marker") })
        assertTrue(notes("今、日本語を勉強しています。").contains("〜ている: an action in progress"))
        assertTrue(notes("ゆっくり話してください。").contains("please do"))
        assertTrue(notes("友達と映画を見て、ご飯を食べました。").contains("と — \"and\" / \"with\""))
        assertTrue(notes("田中さんは先生じゃありません。").let { it.contains("さん") && it.contains("polite negative of です") })
    }

    @Test fun grammarNotesAvoidFalsePositives() {
        val n = notes("日本語を話すことができます。")
        assertTrue(n, n.contains("ことができる — \"can do"))
        assertTrue(n, !n.contains("こと が — subject marker"))
        val q = notes("何かお手伝いできることがありますか？")
        assertTrue(q, q.contains("何か — question word"))
        assertTrue(q, !q.contains("何 か — question marker"))
        assertEquals(emptyList<String>(), Grammar.notes("こんにちは。"))
        // never more than the cap, however long the sentence
        val long = "私は学生です。".repeat(10) + "友達と映画を見て、ご飯を食べました。"
        assertTrue(Grammar.notes(long, max = 8).size <= 8)
    }

    @Test fun tipSplitsIntoBetterSentenceAndReason() {
        val (better, why) = P.parseTip("Better: 昨日学校に行きました。 — Use に, not を, for the place you go to.")
        assertEquals("昨日学校に行きました。", better)
        assertEquals("Use に, not を, for the place you go to.", why)
        // streamed through the real parser: the tip is shown but not spoken
        val st = P.parseStream("学校に行きましたか。(Better: 昨日学校に行きました。 — Use に.)", true)
        assertEquals(listOf("学校に行きましたか。"), st.sentences)
        assertEquals("昨日学校に行きました。", P.parseTip(st.tip).first)
        // no Japanese in the tip, or no tip at all
        assertEquals(null to "Use the past tense.", P.parseTip("Use the past tense."))
        assertEquals(null to "", P.parseTip(""))
    }

    @Test fun promptDemandsPoliteForcedPractice() {
        val p = P.buildSystemPrompt(app.kaiwa.data.Level.BEGINNER, null)
        assertTrue(p.contains("です/ます"))
        assertTrue(p.contains("exactly ONE question"))
        assertTrue(p.contains("(Better:"))
        val v = P.buildSystemPrompt(app.kaiwa.data.Level.BEGINNER, app.kaiwa.data.VocabList("x", "Daichi 1 — Lesson 4", listOf("パン - bread"), "を (object)"))
        assertTrue(v.contains("- パン - bread") && v.contains("Grammar they are studying: を"))
    }
}
