package app.kaiwa.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AssistChip
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import app.kaiwa.App
import app.kaiwa.data.Feedback
import app.kaiwa.data.Line
import app.kaiwa.data.Settings
import app.kaiwa.data.Suggestion

private val Good = Color(0xFF2E7D32)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ChatScreen(listId: String?, onBack: () -> Unit) {
    val vm: ChatViewModel = viewModel()
    val state by vm.state.collectAsState()
    val context = LocalContext.current
    val settings by (context.applicationContext as App).store.settings.collectAsState()
    val listState = rememberLazyListState()
    var typing by rememberSaveable { mutableStateOf(false) }
    var showVocab by rememberSaveable { mutableStateOf(true) }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) vm.startListening()
    }
    fun hasMic() = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
        PackageManager.PERMISSION_GRANTED

    LaunchedEffect(Unit) { vm.begin(listId) }
    // Ask for the mic up front so auto-listen works after the first reply.
    LaunchedEffect(Unit) { if (!hasMic()) permission.launch(Manifest.permission.RECORD_AUDIO) }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { vm.stopAudio() }
    LaunchedEffect(state.items.size, state.phase) {
        if (state.items.isNotEmpty()) listState.animateScrollToItem(state.items.size)
    }

    fun mic() {
        if (hasMic()) vm.micTapped() else permission.launch(Manifest.permission.RECORD_AUDIO)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(state.title, maxLines = 1) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                actions = {
                    state.vocab?.let { v ->
                        TextButton(onClick = { showVocab = !showVocab }) {
                            Text("${state.usedItems.size}/${v.items.size} used")
                        }
                    }
                },
            )
        },
    ) { pad ->
        Column(Modifier.fillMaxSize().padding(pad).imePadding()) {
            // Vocab tracker
            val vocab = state.vocab
            AnimatedVisibility(vocab != null && showVocab) {
                if (vocab != null) FlowRow(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    vocab.items.forEachIndexed { i, item ->
                        val used = i in state.usedItems
                        Text(
                            (if (used) "✓ " else "") + item.substringBefore(" -").substringBefore(" –").take(18),
                            fontSize = 12.sp,
                            color = if (used) Color.White else MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (used) Good else MaterialTheme.colorScheme.secondaryContainer)
                                .padding(horizontal = 8.dp, vertical = 3.dp),
                        )
                    }
                }
            }

            LazyColumn(
                Modifier.weight(1f).fillMaxWidth(),
                state = listState,
                contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(state.items, key = { it.id }) { item ->
                    when (item) {
                        is ChatItem.Tutor -> TutorBubble(item, settings, isLast = item == state.items.last(), vm)
                        is ChatItem.Learner -> LearnerBubble(item, settings, vm, onTryAgain = { mic() })
                    }
                }
                item {
                    if (state.phase == Phase.THINKING) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(8.dp)) {
                            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                            Text("考え中… thinking", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }

            // Error banner
            state.error?.let { err ->
                Surface(color = MaterialTheme.colorScheme.errorContainer, modifier = Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(err, Modifier.weight(1f), color = MaterialTheme.colorScheme.onErrorContainer, fontSize = 13.sp)
                        if (state.retryText != null) TextButton(onClick = vm::retry) { Text("Retry") }
                        IconButton(onClick = vm::dismissError) { Icon(Icons.Default.Close, "Dismiss") }
                    }
                }
            }

            // Live transcript while listening
            if (state.phase == Phase.LISTENING) {
                Text(
                    state.partial.ifEmpty { if (state.englishMic) "Listening (English)…" else "聞いています… speak Japanese" },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                    textAlign = TextAlign.Center,
                    fontSize = 18.sp,
                    color = if (state.partial.isEmpty()) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.onSurface,
                )
            }

            // Controls
            Surface(tonalElevation = 3.dp, modifier = Modifier.fillMaxWidth()) {
                if (typing) {
                    var text by rememberSaveable { mutableStateOf("") }
                    Row(Modifier.padding(8.dp).navigationBarsPadding(), verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = { typing = false }) { Icon(Icons.Default.Mic, "Use voice") }
                        OutlinedTextField(
                            text, { text = it }, Modifier.weight(1f),
                            placeholder = { Text("日本語で… (or English for help)") }, maxLines = 3,
                        )
                        IconButton(
                            onClick = { vm.sendText(text); text = "" },
                            enabled = text.isNotBlank() && state.phase != Phase.THINKING,
                        ) { Icon(Icons.AutoMirrored.Filled.Send, "Send") }
                    }
                } else {
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 12.dp).navigationBarsPadding(),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextButton(onClick = vm::toggleMicLanguage) {
                            Text(if (state.englishMic) "EN\nhelp" else "日本語", textAlign = TextAlign.Center, fontWeight = FontWeight.Bold)
                        }
                        MicButton(state.phase, state.level, onClick = ::mic)
                        IconButton(onClick = { vm.stopAudio(); typing = true }) { Icon(Icons.Default.Keyboard, "Type instead") }
                    }
                }
            }
        }
    }
}

@Composable
private fun MicButton(phase: Phase, level: Float, onClick: () -> Unit) {
    val pulse by animateFloatAsState(
        if (phase == Phase.LISTENING) 1f + (level.coerceIn(0f, 10f) / 40f) else 1f, label = "pulse",
    )
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        FilledIconButton(
            onClick = onClick,
            enabled = phase != Phase.THINKING,
            modifier = Modifier.size(76.dp).scale(pulse),
            colors = IconButtonDefaults.filledIconButtonColors(
                containerColor = if (phase == Phase.LISTENING) Color(0xFFD32F2F) else MaterialTheme.colorScheme.primary,
            ),
        ) {
            Icon(
                when (phase) {
                    Phase.LISTENING -> Icons.Default.Stop
                    Phase.SPEAKING -> Icons.AutoMirrored.Filled.VolumeUp
                    else -> Icons.Default.Mic
                },
                null, Modifier.size(36.dp),
            )
        }
        Text(
            when (phase) {
                Phase.IDLE -> "Tap to speak"
                Phase.LISTENING -> "Tap when done"
                Phase.THINKING -> "…"
                Phase.SPEAKING -> "Tap to interrupt"
            },
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}

@Composable
private fun Scripts(line: Line, settings: Settings, revealEnglish: Boolean, bigColor: Color) {
    Text(line.kanji, fontSize = 20.sp, color = bigColor, lineHeight = 28.sp)
    if (settings.showKana && line.kana.isNotBlank() && line.kana != line.kanji) {
        Text(line.kana, fontSize = 14.sp, color = bigColor.copy(alpha = 0.8f))
    }
    if (settings.showRomaji && line.romaji.isNotBlank()) {
        Text(line.romaji, fontSize = 13.sp, color = bigColor.copy(alpha = 0.7f), fontWeight = FontWeight.Light)
    }
    if ((settings.showEnglish || revealEnglish) && line.english.isNotBlank()) {
        Text(line.english, fontSize = 13.sp, color = bigColor.copy(alpha = 0.7f), modifier = Modifier.padding(top = 2.dp))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TutorBubble(item: ChatItem.Tutor, settings: Settings, isLast: Boolean, vm: ChatViewModel) {
    var reveal by remember { mutableStateOf(false) }
    var hints by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        Surface(
            shape = RoundedCornerShape(4.dp, 18.dp, 18.dp, 18.dp),
            color = MaterialTheme.colorScheme.secondaryContainer,
            modifier = Modifier.widthIn(max = 330.dp).clickable { reveal = !reveal },
        ) {
            Row(Modifier.padding(12.dp)) {
                Column(Modifier.weight(1f, fill = false)) {
                    Scripts(item.line, settings, reveal, MaterialTheme.colorScheme.onSecondaryContainer)
                }
                IconButton(onClick = { vm.play(item.line.kanji) }, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.AutoMirrored.Filled.VolumeUp, "Play", Modifier.size(20.dp))
                }
            }
        }
        if (isLast && item.suggestions.isNotEmpty()) {
            if (!hints) {
                TextButton(onClick = { hints = true }) {
                    Icon(Icons.Default.Lightbulb, null, Modifier.size(16.dp)); Text(" Stuck? Show ideas")
                }
            } else {
                Column(Modifier.padding(top = 6.dp, start = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    item.suggestions.forEach { s -> SuggestionRow(s, vm) }
                }
            }
        }
    }
}

@Composable
private fun SuggestionRow(s: Suggestion, vm: ChatViewModel) {
    AssistChip(
        onClick = { vm.play(s.japanese) },
        label = {
            Column(Modifier.padding(vertical = 4.dp)) {
                Text(s.japanese, fontSize = 15.sp)
                Text("${s.romaji} — ${s.english}", fontSize = 11.sp, color = MaterialTheme.colorScheme.outline)
            }
        },
        leadingIcon = { Icon(Icons.AutoMirrored.Filled.VolumeUp, null, Modifier.size(16.dp)) },
    )
}

@Composable
private fun LearnerBubble(item: ChatItem.Learner, settings: Settings, vm: ChatViewModel, onTryAgain: () -> Unit) {
    var reveal by remember { mutableStateOf(false) }
    val fb = item.feedback
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
        Surface(
            shape = RoundedCornerShape(18.dp, 4.dp, 18.dp, 18.dp),
            color = MaterialTheme.colorScheme.primaryContainer,
            modifier = Modifier.widthIn(max = 330.dp).clickable { reveal = !reveal },
        ) {
            Column(Modifier.padding(12.dp)) {
                val line = item.line
                if (line == null || line.kanji.isBlank()) {
                    Text(item.raw, fontSize = 20.sp, color = MaterialTheme.colorScheme.onPrimaryContainer)
                    if (line == null) LinearProgressIndicator(Modifier.width(60.dp).padding(top = 4.dp))
                } else {
                    Scripts(line, settings, reveal, MaterialTheme.colorScheme.onPrimaryContainer)
                }
            }
        }
        if (fb != null) FeedbackCard(fb, vm, onTryAgain)
    }
}

@Composable
private fun FeedbackCard(fb: Feedback, vm: ChatViewModel, onTryAgain: () -> Unit) {
    if (fb.ok) {
        if (fb.note.isNotBlank()) Text("✓ ${fb.note}", color = Good, fontSize = 12.sp, modifier = Modifier.padding(top = 2.dp, end = 4.dp))
        return
    }
    if (fb.better_japanese.isBlank()) return
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = Color(0xFFFFF3E0),
        modifier = Modifier.padding(top = 4.dp).widthIn(max = 330.dp),
    ) {
        Column(Modifier.padding(10.dp)) {
            Text("Better:", fontSize = 11.sp, color = Color(0xFFE65100), fontWeight = FontWeight.Bold)
            Text(fb.better_japanese, fontSize = 17.sp, color = Color(0xFF3E2723))
            if (fb.better_kana.isNotBlank() && fb.better_kana != fb.better_japanese) Text(fb.better_kana, fontSize = 13.sp, color = Color(0xFF5D4037))
            if (fb.better_romaji.isNotBlank()) Text(fb.better_romaji, fontSize = 12.sp, color = Color(0xFF6D4C41))
            if (fb.note.isNotBlank()) Text(fb.note, fontSize = 12.sp, color = Color(0xFF4E342E), modifier = Modifier.padding(top = 4.dp))
            Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                TextButton(onClick = { vm.play(fb.better_japanese) }) {
                    Icon(Icons.AutoMirrored.Filled.VolumeUp, null, Modifier.size(16.dp)); Text(" Listen")
                }
                TextButton(onClick = onTryAgain) {
                    Icon(Icons.Default.Mic, null, Modifier.size(16.dp)); Text(" Say it")
                }
            }
        }
    }
}
