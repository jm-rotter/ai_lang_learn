package app.kaiwa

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

    @Test fun parseCorrection() {
        val raw = "FIX: 昨日学校に行きました。\nWHY: Use に with 行く.\nREPLY: 学校で何をしましたか。\nEN: What did you do at school?"
        val t = LocalTutorSession.parseTurn(raw, "昨日学校を行きました", emptyList())
        assertFalse(t.feedback.ok)
        assertEquals("昨日学校に行きました。", t.feedback.better_japanese)
        assertTrue(t.feedback.better_romaji.startsWith("kinou gakkou ni ikimashita"))
        assertEquals("Use に with 行く.", t.feedback.note)
        assertEquals("学校で何をしましたか。", t.reply.kanji)
        assertEquals("What did you do at school?", t.reply.english)
        assertEquals("昨日学校を行きました", t.you.kanji)
    }

    @Test fun parseOkAndMessyFormat() {
        val t = LocalTutorSession.parseTurn("**FIX:** OK\n**WHY:**\n**REPLY:** 「そうですか！」\nEN: I see!", "私は学生です", emptyList())
        assertTrue(t.feedback.ok)
        assertEquals("そうですか！", t.reply.kanji)
        // plain Japanese with no tags still yields a reply
        val p = LocalTutorSession.parseTurn("いいですね。何が好きですか。", "はい", emptyList())
        assertEquals("いいですね。何が好きですか。", p.reply.kanji)
    }

    @Test fun englishMicAndAppMessages() {
        val raw = "FIX: 水をください。\nWHY: ください = please give me.\nREPLY: 「水をください」と言ってみてください！\nEN: Try saying it!"
        val e = LocalTutorSession.parseTurn(raw, "${LocalTutorSession.ENGLISH_MIC_TAG} how do I ask for water", emptyList())
        assertFalse(e.feedback.ok)
        assertEquals("how do I ask for water", e.you.english)
        assertEquals("", e.you.kanji)
        val a = LocalTutorSession.parseTurn("FIX: OK\nREPLY: こんにちは！お名前は？\nEN: Hi! Your name?", LocalTutorSession.START_MESSAGE, emptyList())
        assertTrue(a.feedback.ok); assertEquals("", a.you.kanji)
    }

    @Test fun vocabMatching() {
        val items = listOf("食べる (たべる) - to eat", "コーヒー - coffee", "おいしい", "to like")
        val forms = items.map { LocalTutorSession.vocabHeadForms(it) }
        assertEquals(null, forms[3]) // English-only item is skipped
        val t = LocalTutorSession.parseTurn("FIX: OK\nREPLY: いいですね。\nEN: Nice.", "毎朝コーヒーを飲んで、パンを食べました", forms)
        assertEquals(listOf(1, 2), t.target_items_used)
    }

    @Test fun earlyReplyStreaming() {
        assertEquals(null, LocalTutorSession.earlyReply("REPLY: 学校に行きま"))
        assertEquals(null, LocalTutorSession.earlyReply("REPLY: 学校に行きましたか。\nFI"))
        assertEquals("学校に行きましたか。", LocalTutorSession.earlyReply("REPLY: 学校に行きましたか。\nFIX: OK"))
        assertEquals("そうですか！", LocalTutorSession.earlyReply("**REPLY:** そうですか！\n**WHY:** x"))
    }

    @Test fun parseIdeas() {
        val l = LocalTutorSession.parseIdeas("IDEAS: 日本語を勉強しています。= I'm studying Japanese. | 経済を勉強しています。= I'm studying economics.")
        assertEquals(2, l.size)
        assertEquals("日本語を勉強しています。", l[0].japanese)
        assertEquals("I'm studying Japanese.", l[0].english)
        assertTrue(l[1].romaji.startsWith("keizai o benkyou shiteimasu") || l[1].romaji.startsWith("keizai o benkyou shite imasu"))
    }

    @Test fun helpFieldIgnoresTurnTags() {
        val f = LocalTutorSession.parseFields("HELP: It means \"What do you do?\". 何 = what.", setOf("HELP"))
        assertTrue(f.getValue("HELP").startsWith("It means"))
    }
}
