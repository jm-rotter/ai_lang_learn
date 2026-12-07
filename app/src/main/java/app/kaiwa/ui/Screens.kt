package app.kaiwa.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Chat
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import app.kaiwa.data.Level
import app.kaiwa.data.Settings
import app.kaiwa.data.Store
import app.kaiwa.data.VocabList

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    store: Store,
    onFreeTalk: () -> Unit,
    onPractice: (String) -> Unit,
    onEdit: (String) -> Unit,
    onNewList: () -> Unit,
    onSettings: () -> Unit,
) {
    val lists by store.lists.collectAsState()
    val settings by store.settings.collectAsState()
    val needsKey = settings.apiKey.isBlank()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Kaiwa 会話", fontWeight = FontWeight.Bold) },
                actions = { IconButton(onClick = onSettings) { Icon(Icons.Default.Settings, "Settings") } },
            )
        },
    ) { pad ->
        LazyColumn(
            Modifier.fillMaxSize().padding(pad).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (needsKey) item {
                Card(
                    Modifier.fillMaxWidth().clickable(onClick = onSettings),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                ) {
                    Column(Modifier.padding(16.dp)) {
                        Text("Add your Claude API key", fontWeight = FontWeight.Bold)
                        Text("Tap here to open Settings. The app needs a key to talk.")
                    }
                }
            }
            item {
                Card(
                    Modifier.fillMaxWidth().clickable(enabled = !needsKey, onClick = onFreeTalk),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primary),
                ) {
                    Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Chat, null, tint = MaterialTheme.colorScheme.onPrimary)
                        Column(Modifier.padding(start = 16.dp)) {
                            Text(
                                "Free talk", style = MaterialTheme.typography.titleLarge,
                                color = MaterialTheme.colorScheme.onPrimary, fontWeight = FontWeight.Bold,
                            )
                            Text(
                                "Just speak. Open conversation at your level (${settings.level.label}).",
                                color = MaterialTheme.colorScheme.onPrimary,
                            )
                        }
                    }
                }
            }
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Vocab practice", style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onNewList) {
                        Icon(Icons.Default.Add, null); Text("New list")
                    }
                }
                Text(
                    "Paste what you learned in class. The tutor steers the conversation so you have to use it.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            items(lists, key = { it.id }) { list ->
                Card(Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(start = 16.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(list.title, fontWeight = FontWeight.SemiBold)
                            Text(
                                "${list.items.size} words" + if (list.grammar.isNotBlank()) " · grammar" else "",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        IconButton(onClick = { onEdit(list.id) }) { Icon(Icons.Default.Edit, "Edit") }
                        Button(onClick = { onPractice(list.id) }, enabled = !needsKey, modifier = Modifier.padding(end = 12.dp)) {
                            Icon(Icons.Default.PlayArrow, null); Text("Practice")
                        }
                    }
                }
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditListScreen(store: Store, listId: String?, onDone: () -> Unit) {
    val existing = remember(listId) { listId?.let { store.list(it) } }
    var title by rememberSaveable { mutableStateOf(existing?.title ?: "") }
    var words by rememberSaveable { mutableStateOf(existing?.items?.joinToString("\n") ?: "") }
    var grammar by rememberSaveable { mutableStateOf(existing?.grammar ?: "") }
    var confirmDelete by remember { mutableStateOf(false) }

    fun save() {
        val items = words.lines().map { it.trim() }.filter { it.isNotEmpty() }
        if (items.isEmpty()) return
        store.saveList(
            VocabList(
                id = existing?.id ?: Store.newId(),
                title = title.ifBlank { "Untitled list" },
                items = items,
                grammar = grammar.trim(),
            )
        )
        onDone()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (existing == null) "New vocab list" else "Edit list") },
                navigationIcon = { IconButton(onClick = onDone) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                actions = {
                    if (existing != null) IconButton(onClick = { confirmDelete = true }) { Icon(Icons.Default.Delete, "Delete") }
                    TextButton(onClick = ::save, enabled = words.isNotBlank()) { Text("Save") }
                },
            )
        },
    ) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).padding(16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedTextField(title, { title = it }, label = { Text("Title (e.g. Lesson 6 — Weekend)") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
            OutlinedTextField(
                words, { words = it },
                label = { Text("Vocabulary — one per line") },
                placeholder = { Text("食べる (たべる) - to eat\n映画 (えいが) - movie\nshuumatsu - weekend") },
                modifier = Modifier.fillMaxWidth().heightIn(min = 240.dp),
            )
            Text(
                "Any format works: kanji, kana, romaji or English, with or without meanings. Paste straight from your class notes or Quizlet.",
                style = MaterialTheme.typography.bodySmall,
            )
            OutlinedTextField(
                grammar, { grammar = it },
                label = { Text("Grammar points (optional)") },
                placeholder = { Text("〜てもいいですか, 〜てはいけません") },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
    if (confirmDelete && existing != null) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete \"${existing.title}\"?") },
            confirmButton = { TextButton(onClick = { store.deleteList(existing.id); onDone() }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(store: Store, onBack: () -> Unit) {
    val s by store.settings.collectAsState()
    var key by remember { mutableStateOf(s.apiKey) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                navigationIcon = {
                    IconButton(onClick = { store.updateSettings { it.copy(apiKey = key.trim()) }; onBack() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back")
                    }
                },
            )
        },
    ) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).padding(16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Section("Claude API key")
            OutlinedTextField(
                key, { key = it; store.updateSettings { st -> st.copy(apiKey = it.trim()) } },
                modifier = Modifier.fillMaxWidth(), singleLine = true,
                placeholder = { Text("sk-ant-…") },
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            )
            Text(
                "Create one at console.anthropic.com → API keys. Stored only on this phone.",
                style = MaterialTheme.typography.bodySmall,
            )

            Section("Your level")
            Level.entries.forEach { lv ->
                Row(
                    Modifier.fillMaxWidth().clickable { store.updateSettings { it.copy(level = lv) } },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = s.level == lv, onClick = { store.updateSettings { it.copy(level = lv) } })
                    Text(lv.label)
                }
            }

            Section("Voice")
            Text("Speaking speed: ${"%.2f".format(s.speechRate)}×")
            Slider(
                value = s.speechRate, onValueChange = { v -> store.updateSettings { it.copy(speechRate = v) } },
                valueRange = 0.5f..1.3f,
            )
            Toggle("Auto-listen after the tutor speaks", "Hands-free back-and-forth", s.autoListen) { v ->
                store.updateSettings { it.copy(autoListen = v) }
            }

            Section("Show in chat")
            Toggle("Kana reading", null, s.showKana) { v -> store.updateSettings { it.copy(showKana = v) } }
            Toggle("Romaji", null, s.showRomaji) { v -> store.updateSettings { it.copy(showRomaji = v) } }
            Toggle("English translation", "Off = tap a bubble to reveal", s.showEnglish) { v ->
                store.updateSettings { it.copy(showEnglish = v) }
            }

            Section("Model")
            Settings.MODELS.forEach { (id, label) ->
                FilterChip(
                    selected = s.model == id,
                    onClick = { store.updateSettings { it.copy(model = id) } },
                    label = { Text(label) },
                )
            }
            Spacer(Modifier.height(32.dp))
        }
    }
}

@Composable
private fun Section(text: String) {
    Text(
        text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 16.dp),
    )
}

@Composable
private fun Toggle(title: String, subtitle: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!checked) }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
