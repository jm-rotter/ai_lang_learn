package app.kaiwa.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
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
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import app.kaiwa.App
import app.kaiwa.ai.TutorException
import kotlinx.coroutines.launch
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
    val context = LocalContext.current
    val needsKey = !(context.applicationContext as App).llm.hasModel

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Kaiwa 会話", fontWeight = FontWeight.Bold) },
                actions = { IconButton(onClick = onSettings) { Icon(Icons.Default.Settings, "Settings") } },
            )
        },
    ) { pad ->
        LazyColumn(
            Modifier.fillMaxSize().padding(pad),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (needsKey) item {
                Card(
                    Modifier.fillMaxWidth().clickable(onClick = onSettings),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    ),
                ) {
                    Column(Modifier.padding(16.dp)) {
                        Text("Add the on-device model", fontWeight = FontWeight.Bold)
                        Text("Tap here to open Settings and pick the model file. One-time setup.")
                    }
                }
            }

            // ---- Mode 1: free talk
            item { ModeHeader("Free talk", "自由に話す") }
            item {
                Card(
                    onClick = onFreeTalk,
                    enabled = !needsKey,
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                    ),
                ) {
                    Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Mic, null, Modifier.size(36.dp))
                        Column(Modifier.padding(start = 16.dp).weight(1f)) {
                            Text("Start talking", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                            Text("Open conversation at your level (${settings.level.label}).")
                        }
                    }
                }
            }

            // ---- Mode 2: vocab practice
            item {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 12.dp)) {
                    Box(Modifier.weight(1f)) { ModeHeader("Vocab practice", "単語の練習") }
                    TextButton(onClick = onNewList) {
                        Icon(Icons.Default.Add, null); Text("New list")
                    }
                }
                Text(
                    "Paste what you learned in class. The tutor steers the conversation so you have to use it.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (lists.isEmpty()) item {
                Text(
                    "No lists yet. Tap “New list” to add one.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 8.dp),
                )
            }
            items(lists, key = { it.id }) { list ->
                Card(onClick = { onPractice(list.id) }, enabled = !needsKey, modifier = Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(start = 16.dp, top = 12.dp, bottom = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.PlayArrow, null, tint = MaterialTheme.colorScheme.primary)
                        Column(Modifier.weight(1f).padding(start = 12.dp)) {
                            Text(list.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                            Text(
                                "${list.items.size} words" + if (list.grammar.isNotBlank()) " · grammar" else "",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        IconButton(onClick = { onEdit(list.id) }) { Icon(Icons.Default.Edit, "Edit ${list.title}") }
                    }
                }
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}

@Composable
private fun ModeHeader(title: String, jp: String) {
    Row(verticalAlignment = Alignment.Bottom) {
        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Text(
            "  $jp", style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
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
            Modifier.fillMaxSize().padding(pad).consumeWindowInsets(pad).imePadding()
                .verticalScroll(rememberScrollState()).padding(16.dp),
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

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Settings") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back")
                    }
                },
            )
        },
    ) { pad ->
        Column(
            Modifier.fillMaxSize().padding(pad).consumeWindowInsets(pad).imePadding()
                .verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Section("On-device tutor model")
            run {
                val llm = (LocalContext.current.applicationContext as App).llm
                val scope = rememberCoroutineScope()
                var hasModel by remember { mutableStateOf(llm.hasModel) }
                var progress by remember { mutableStateOf<Float?>(null) }
                var modelError by remember { mutableStateOf<String?>(null) }
                val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
                    if (uri == null) return@rememberLauncherForActivityResult
                    modelError = null
                    progress = 0f
                    scope.launch {
                        try {
                            llm.importModel(uri) { p -> progress = p }
                        } catch (e: TutorException) {
                            modelError = e.message
                        } catch (e: Exception) {
                            modelError = "Couldn't copy the model: ${e.message}"
                        }
                        progress = null
                        hasModel = llm.hasModel
                    }
                }
                Text(
                    llm.modelFile?.let { "Model: ${it.name} (${it.length() / (1024 * 1024)} MB)" }
                        ?: "No model yet. Easiest: run setup_model.sh on your computer (see the README), or " +
                        "download a .litertlm file onto the phone and pick it below.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    "Models are read from ${llm.modelDir.path}/ , so `adb push file.litertlm` there works with no copy.",
                    style = MaterialTheme.typography.bodySmall,
                )
                progress?.let { LinearProgressIndicator(progress = { it }, modifier = Modifier.fillMaxWidth()) }
                modelError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                OutlinedButton(onClick = { picker.launch(arrayOf("*/*")) }, enabled = progress == null) {
                    Text(if (hasModel) "Replace model file…" else "Choose model file…")
                }
                Toggle("Use GPU (experimental)", "Can be faster; falls back to CPU if it fails", s.useGpu) { v ->
                    store.updateSettings { it.copy(useGpu = v) }
                }
            }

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
            Toggle("Furigana", "Small hiragana above kanji", s.showKana) { v -> store.updateSettings { it.copy(showKana = v) } }
            Toggle("Romaji", null, s.showRomaji) { v -> store.updateSettings { it.copy(showRomaji = v) } }
            Toggle("English translation", "Off = tap a bubble to reveal", s.showEnglish) { v ->
                store.updateSettings { it.copy(showEnglish = v) }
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
