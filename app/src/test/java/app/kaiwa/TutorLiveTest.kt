package app.kaiwa

import app.kaiwa.ai.TutorSession
import app.kaiwa.data.Level
import app.kaiwa.data.TutorTurn
import app.kaiwa.data.VocabList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Live checks of the tutor prompt against the real Claude API (costs a few cents).
 * Skipped unless ANTHROPIC_API_KEY is set:
 *   ANTHROPIC_API_KEY=sk-ant-... ./gradlew :app:testDebugUnitTest --tests '*TutorLiveTest*' -i
 */
class TutorLiveTest {
    private val key = System.getenv("ANTHROPIC_API_KEY").orEmpty()
    private val model = System.getenv("KAIWA_MODEL") ?: "claude-opus-5-5"
    private val kanji = Regex("[\\u4E00-\\u9FFF]")

    private fun dump(label: String, t: TutorTurn) = println(
        "\n== $label\nYOU: ${t.you}\nFEEDBACK: ${t.feedback}\nREPLY: ${t.reply}\nSUGG: ${t.suggestions}\nUSED: ${t.target_items_used}"
    )

    private fun checkScripts(t: TutorTurn) {
        assertTrue("reply empty", t.reply.kanji.isNotBlank())
        assertTrue("kanji in reply kana: ${t.reply.kana}", !kanji.containsMatchIn(t.reply.kana))
        assertTrue("non-ascii romaji: ${t.reply.romaji}", t.reply.romaji.all { it.code < 128 })
        assertTrue("reply should end with a question/prompt: ${t.reply.kanji}", t.reply.kanji.contains(Regex("[？?か]")))
        assertTrue("need 2 suggestions", t.suggestions.size == 2)
        t.suggestions.forEach { assertTrue("kanji in suggestion kana", !kanji.containsMatchIn(it.kana)) }
    }

    @Test
    fun freeTalkBeginner() = runBlocking {
        assumeTrue(key.isNotBlank())
        val s = TutorSession(key, model, Level.BEGINNER, null)
        val open = s.start(); dump("open", open); checkScripts(open)
        val t1 = s.send("私は学生です。日本語を勉強します"); dump("correct", t1); checkScripts(t1)
        assertTrue("correct sentence flagged", t1.feedback.ok)
        val t2 = s.send("昨日学校を行きました"); dump("particle error", t2); checkScripts(t2)
        assertTrue("を/に error missed", !t2.feedback.ok && t2.feedback.better_japanese.contains("に"))
        val t3 = s.send("[Learner used the English mic] how do I say I like to play tennis"); dump("english help", t3)
        assertTrue("no help given", !t3.feedback.ok && t3.feedback.better_japanese.contains("テニス"))
    }

    @Test
    fun vocabModeTracksItems() = runBlocking {
        assumeTrue(key.isNotBlank())
        val list = VocabList("t", "Lesson 3", listOf("taberu - to eat", "nomu - to drink", "coffee", "毎日 (まいにち) - every day"))
        val s = TutorSession(key, model, Level.BEGINNER, list)
        val open = s.start(); dump("open", open); checkScripts(open)
        assertTrue("app message should report no items", open.target_items_used.isEmpty())
        val t1 = s.send("毎日コーヒーを飲みます"); dump("uses 2,3,4", t1); checkScripts(t1)
        assertTrue("items not tracked: ${t1.target_items_used}", t1.target_items_used.toSet().containsAll(listOf(2, 3, 4)))
    }
}
