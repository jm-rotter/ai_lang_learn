package app.kaiwa.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

/** Tiny persistence layer: settings + vocab lists as JSON in app-private SharedPreferences. */
class Store(context: Context) {
    private val prefs = context.getSharedPreferences("kaiwa", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private val _settings = MutableStateFlow(load("settings") ?: Settings())
    val settings: StateFlow<Settings> = _settings

    private val appContext = context.applicationContext

    private val _lists = MutableStateFlow(seedTextbook(load<List<VocabList>>("lists") ?: sampleLists()))
    val lists: StateFlow<List<VocabList>> = _lists

    /**
     * Adds the textbook lists bundled in assets/daichi (Nihongo Shokyu 1 Daichi, lessons 1–7) once. Lists you edit
     * or delete afterwards stay that way.
     */
    private fun seedTextbook(current: List<VocabList>): List<VocabList> {
        if (prefs.getInt("daichi_seed", 0) >= DAICHI_SEED) return current
        val lessons = (1..7).mapNotNull { n ->
            runCatching {
                val lines = appContext.assets.open("daichi/lesson$n.txt").bufferedReader().readLines()
                VocabList(
                    id = "daichi1-l$n",
                    title = "Daichi 1 — Lesson $n",
                    items = lines.filter { it.isNotBlank() && !it.startsWith("#") },
                    grammar = lines.firstOrNull { it.startsWith("#grammar ") }?.removePrefix("#grammar ").orEmpty(),
                )
            }.getOrNull()
        }
        val merged = lessons + current.filterNot { l -> lessons.any { it.id == l.id } || l.title.startsWith("Sample:") }
        prefs.edit().putString("lists", json.encodeToString(merged)).putInt("daichi_seed", DAICHI_SEED).apply()
        return merged
    }

    fun updateSettings(transform: (Settings) -> Settings) {
        _settings.value = transform(_settings.value)
        prefs.edit().putString("settings", json.encodeToString(_settings.value)).apply()
    }

    fun saveList(list: VocabList) {
        val current = _lists.value
        _lists.value = if (current.any { it.id == list.id }) current.map { if (it.id == list.id) list else it }
        else current + list
        persistLists()
    }

    fun deleteList(id: String) {
        _lists.value = _lists.value.filterNot { it.id == id }
        persistLists()
    }

    fun list(id: String): VocabList? = _lists.value.firstOrNull { it.id == id }

    private fun persistLists() {
        prefs.edit().putString("lists", json.encodeToString(_lists.value)).apply()
    }

    private inline fun <reified T> load(key: String): T? =
        prefs.getString(key, null)?.let { runCatching { json.decodeFromString<T>(it) }.getOrNull() }

    companion object {
        private const val DAICHI_SEED = 1

        fun newId(): String = UUID.randomUUID().toString()

        private fun sampleLists() = listOf(
            VocabList(
                id = newId(),
                title = "Sample: Food & Daily Life",
                items = listOf(
                    "食べる (たべる) - to eat",
                    "飲む (のむ) - to drink",
                    "朝ごはん (あさごはん) - breakfast",
                    "好き (すき) - to like",
                    "毎日 (まいにち) - every day",
                    "コーヒー - coffee",
                    "おいしい - delicious",
                    "よく - often",
                ),
                grammar = "〜ます / 〜ません, 〜が好きです, を (object particle)",
            )
        )
    }
}
