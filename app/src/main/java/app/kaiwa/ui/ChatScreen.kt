package app.kaiwa.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Lightbulb
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AssistChip
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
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
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import app.kaiwa.App
import app.kaiwa.data.Line
import app.kaiwa.data.RubySeg
import app.kaiwa.data.Settings
import app.kaiwa.data.Suggestion
import app.kaiwa.data.VocabList
import kotlinx.coroutines.launch

private val BubbleMaxWidth = 340.dp

/** Green "success" colour that stays readable on both light and dark surfaces. */
@Composable
private fun goodColor(): Color =
    if (MaterialTheme.colorScheme.background.luminance() > 0.5f) Color(0xFF2E7D32) else Color(0xFF81C784)

@Composable
private fun onGoodColor(): Color =
    if (MaterialTheme.colorScheme.background.luminance() > 0.5f) Color.White else Color(0xFF0B2A0D)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(listId: String?, onBack: () -> Unit) {
    val vm: ChatViewModel = viewModel()
    val state by vm.state.collectAsState()
    val context = LocalContext.current
    val settings by (context.applicationContext as App).store.settings.collectAsState()
    val listState = rememberLazyListState()
    var typing by rememberSaveable { mutableStateOf(false) }
    var draft by rememberSaveable { mutableStateOf("") }
    var askedMic by rememberSaveable { mutableStateOf(false) }
    var micDenied by rememberSaveable { mutableStateOf(false) }
    // True only when the permission dialog was opened by tapping the mic, so we start listening on grant.
    var listenAfterGrant by remember { mutableStateOf(false) }

    fun hasMic() = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
        PackageManager.PERMISSION_GRANTED

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        micDenied = !granted
        if (granted && listenAfterGrant) vm.startListening()
        if (!granted) typing = true
        listenAfterGrant = false
    }

    LaunchedEffect(Unit) { vm.begin(listId) }
    // Ask for the mic once per chat (not on every recomposition / rotation) so auto-listen
    // works after the tutor's first reply.
    LaunchedEffect(Unit) {
        if (!askedMic && !hasMic()) {
            askedMic = true
            permission.launch(Manifest.permission.RECORD_AUDIO)
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { vm.onPause() }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.onResume() }
    LaunchedEffect(typing) { vm.setTyping(typing) }

    fun mic() {
        typing = false
        vm.setTyping(false)
        if (hasMic()) vm.micTapped()
        else { listenAfterGrant = true; permission.launch(Manifest.permission.RECORD_AUDIO) }
    }


    // ---- auto-scroll: follow new messages unless the user has scrolled up to read ----
    var follow by remember { mutableStateOf(true) }
    LaunchedEffect(listState) {
        var dragged = false
        // Only user drags change "follow"; our own animateScrollToItem calls don't emit drags.
        launch {
            listState.interactionSource.interactions.collect { if (it is DragInteraction.Start) dragged = true }
        }
        snapshotFlow { listState.isScrollInProgress }.collect { scrolling ->
            if (!scrolling && dragged) {
                follow = !listState.canScrollForward
                dragged = false
            }
        }
    }
    val lastItem = state.items.lastOrNull()
    LaunchedEffect(state.items.size, state.phase == Phase.THINKING) {
        if (lastItem is ChatItem.Learner) follow = true // the user just spoke: always show it
        if (follow && state.items.isNotEmpty()) listState.animateScrollToItem(state.items.size)
    }
    val lastId = lastItem?.id

    Scaffold(
        // We handle bottom/IME insets ourselves on the control bar; avoids double padding.
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                title = { Text(state.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            )
        },
    ) { pad ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(pad)
                .consumeWindowInsets(pad)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
        ) {
            MetricsBar(state)
            state.vocab?.let { VocabTracker(it, state.usedItems) }

            LazyColumn(
                Modifier.weight(1f).fillMaxWidth(),
                state = listState,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(
                    state.items,
                    key = { it.id },
                    contentType = { if (it is ChatItem.Tutor) 0 else 1 },
                ) { item ->
                    when (item) {
                        is ChatItem.Tutor -> TutorBubble(item, settings, isLast = item.id == lastId, vm)
                        is ChatItem.Learner -> LearnerBubble(item, settings)
                    }
                }
                item(key = "footer") {
                    if (state.phase == Phase.THINKING) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(8.dp)) {
                            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(10.dp))
                            Text(
                                "考え中…  thinking",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    } else {
                        Spacer(Modifier.size(1.dp))
                    }
                }
            }

            state.error?.let { err ->
                Surface(color = MaterialTheme.colorScheme.errorContainer, modifier = Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(err, Modifier.weight(1f), color = MaterialTheme.colorScheme.onErrorContainer, style = MaterialTheme.typography.bodyMedium)
                        if (state.retryText != null) TextButton(onClick = vm::retry) { Text("Retry") }
                        IconButton(onClick = vm::dismissError) {
                            Icon(Icons.Default.Close, "Dismiss", tint = MaterialTheme.colorScheme.onErrorContainer)
                        }
                    }
                }
            }

            // Control bar: draws behind the nav bar, pads for nav bar or keyboard (whichever is taller).
            Surface(tonalElevation = 3.dp, modifier = Modifier.fillMaxWidth()) {
                Column(
                    Modifier.windowInsetsPadding(
                        WindowInsets.navigationBars.union(WindowInsets.ime).only(WindowInsetsSides.Bottom)
                    ),
                ) {
                    if (typing) {
                        TypingBar(
                            text = draft,
                            onText = { draft = it },
                            canSend = draft.isNotBlank() && state.phase != Phase.THINKING,
                            onSend = { vm.sendText(draft); draft = "" },
                            onVoice = { typing = false },
                            micDenied = micDenied,
                        )
                    } else {
                        VoiceBar(
                            state = state,
                            onMic = ::mic,
                            onCancel = vm::cancelListening,
                            onKeyboard = { vm.stopAudio(); typing = true },
                            onLanguage = { english -> if (english != state.englishMic) vm.toggleMicLanguage() },
                        )
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- vocab tracker

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VocabTracker(vocab: VocabList, used: Set<Int>) {
    val total = vocab.items.size
    if (total == 0) return
    var expanded by rememberSaveable { mutableStateOf(total <= 8) }
    val good = goodColor()
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
        Column {
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded }
                    .padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "Target words  ${used.size}/$total",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.width(12.dp))
                LinearProgressIndicator(
                    progress = { used.size / total.toFloat() },
                    modifier = Modifier.weight(1f).clip(RoundedCornerShape(4.dp)),
                    color = good,
                )
                Icon(
                    if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    if (expanded) "Hide words" else "Show words",
                    Modifier.padding(start = 8.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            AnimatedVisibility(expanded) {
                FlowRow(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = 132.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(start = 12.dp, end = 12.dp, bottom = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    vocab.items.forEachIndexed { i, item ->
                        val isUsed = i in used
                        Text(
                            (if (isUsed) "✓ " else "") + item.substringBefore(" -").substringBefore(" –").trim(),
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            color = if (isUsed) onGoodColor() else MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier
                                .widthIn(max = 200.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(if (isUsed) good else MaterialTheme.colorScheme.secondaryContainer)
                                .padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- controls

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun VoiceBar(
    state: ChatState,
    onMic: () -> Unit,
    onCancel: () -> Unit,
    onKeyboard: () -> Unit,
    onLanguage: (english: Boolean) -> Unit,
) {
    val listening = state.phase == Phase.LISTENING
    Column(
        Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // Live transcript / prompt
        Text(
            when {
                listening && state.partial.isNotEmpty() -> state.partial
                listening -> if (state.englishMic) "Listening… ask in English" else "聞いています… speak Japanese"
                state.englishMic -> "Ask “How do I say…?” in English"
                else -> "Reply in Japanese"
            },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
            textAlign = TextAlign.Center,
            style = if (listening && state.partial.isNotEmpty()) MaterialTheme.typography.titleLarge
            else MaterialTheme.typography.bodyMedium,
            color = if (listening && state.partial.isNotEmpty()) MaterialTheme.colorScheme.onSurface
            else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.size(10.dp))
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(56.dp), contentAlignment = Alignment.Center) {
                IconButton(onClick = onKeyboard) { Icon(Icons.Default.Keyboard, "Type instead") }
            }
            MicButton(state.phase, state.level, onClick = onMic)
            Box(Modifier.size(56.dp), contentAlignment = Alignment.Center) {
                if (listening) IconButton(onClick = onCancel) { Icon(Icons.Default.Close, "Cancel listening") }
            }
        }
        Text(
            when (state.phase) {
                Phase.IDLE -> "Tap to speak"
                Phase.LISTENING -> "Tap when done"
                Phase.THINKING -> "Thinking…"
                Phase.SPEAKING -> "Tap to answer now"
            },
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 6.dp, bottom = 10.dp),
        )
        SingleChoiceSegmentedButtonRow(Modifier.padding(horizontal = 24.dp)) {
            SegmentedButton(
                selected = !state.englishMic,
                onClick = { onLanguage(false) },
                shape = SegmentedButtonDefaults.itemShape(0, 2),
                icon = {},
                label = { Text("日本語", maxLines = 1) },
            )
            SegmentedButton(
                selected = state.englishMic,
                onClick = { onLanguage(true) },
                shape = SegmentedButtonDefaults.itemShape(1, 2),
                icon = {},
                label = { Text("English help", maxLines = 1) },
            )
        }
    }
}

@Composable
private fun MicButton(phase: Phase, level: Float, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val listening = phase == Phase.LISTENING
    // SpeechRecognizer RMS is roughly -2..10 dB.
    val pulse by animateFloatAsState(
        if (listening) 1f + (level.coerceIn(0f, 10f) / 10f) * 0.3f else 1f, label = "pulse",
    )
    val breathe = rememberInfiniteTransition(label = "breathe")
    val speakingRing by breathe.animateFloat(
        1f, 1.15f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "speak",
    )
    val container by animateColorAsState(
        when (phase) {
            Phase.LISTENING -> scheme.error
            Phase.THINKING -> scheme.surfaceVariant
            Phase.SPEAKING -> scheme.secondary
            Phase.IDLE -> scheme.primary
        },
        label = "micColor",
    )
    val content = when (phase) {
        Phase.LISTENING -> scheme.onError
        Phase.THINKING -> scheme.onSurfaceVariant
        Phase.SPEAKING -> scheme.onSecondary
        Phase.IDLE -> scheme.onPrimary
    }
    Box(Modifier.size(120.dp), contentAlignment = Alignment.Center) {
        // Halo: follows voice level while listening, gently breathes while the tutor speaks.
        val halo = when (phase) {
            Phase.LISTENING -> pulse
            Phase.SPEAKING -> speakingRing
            else -> 0f
        }
        if (halo > 0f) {
            Box(
                Modifier.size(88.dp).scale(halo * 1.1f).clip(CircleShape)
                    .background(container.copy(alpha = 0.25f)),
            )
        }
        Surface(
            onClick = onClick,
            enabled = phase != Phase.THINKING,
            shape = CircleShape,
            color = container,
            contentColor = content,
            shadowElevation = 4.dp,
            modifier = Modifier.size(88.dp),
        ) {
            Box(contentAlignment = Alignment.Center) {
                when (phase) {
                    Phase.THINKING -> CircularProgressIndicator(Modifier.size(36.dp), color = content, strokeWidth = 3.dp)
                    Phase.LISTENING -> Icon(Icons.Default.Stop, "Stop and send", Modifier.size(40.dp))
                    Phase.SPEAKING -> Icon(Icons.AutoMirrored.Filled.VolumeUp, "Tutor speaking; tap to answer", Modifier.size(40.dp))
                    Phase.IDLE -> Icon(Icons.Default.Mic, "Speak", Modifier.size(40.dp))
                }
            }
        }
    }
}

@Composable
private fun TypingBar(
    text: String,
    onText: (String) -> Unit,
    canSend: Boolean,
    onSend: () -> Unit,
    onVoice: () -> Unit,
    micDenied: Boolean,
) {
    Column(Modifier.padding(8.dp)) {
        if (micDenied) {
            Text(
                "Microphone permission is off — you can type, or allow it in system settings.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onVoice) { Icon(Icons.Default.Mic, "Use voice") }
            OutlinedTextField(
                text, onText, Modifier.weight(1f),
                placeholder = { Text("日本語で… (or English for help)") },
                textStyle = MaterialTheme.typography.bodyLarge.copy(fontSize = 18.sp),
                maxLines = 4,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { if (canSend) onSend() }),
            )
            IconButton(onClick = onSend, enabled = canSend) { Icon(Icons.AutoMirrored.Filled.Send, "Send") }
        }
    }
}

// ---------------------------------------------------------------- bubbles

private const val CLOSERS = "。、，．？！?!,.…」』）)"
private const val OPENERS = "「『（("

/**
 * Groups segments that must never be split across lines: closing punctuation stays with the word before it,
 * opening quotes and the polite prefixes お / ご stay with the word after them.
 */
private fun groupSegments(segs: List<RubySeg>): List<List<RubySeg>> {
    val groups = ArrayList<MutableList<RubySeg>>()
    var carry = ArrayList<RubySeg>()
    for (seg in segs) {
        val t = seg.text
        when {
            t.isNotEmpty() && t.all { it in CLOSERS } && groups.isNotEmpty() -> groups.last().add(seg)
            (t.isNotEmpty() && t.all { it in OPENERS }) || ((t == "お" || t == "ご") && seg.ruby.isEmpty()) -> carry.add(seg)
            else -> { groups.add((carry + seg).toMutableList()); carry = ArrayList() }
        }
    }
    if (carry.isNotEmpty()) groups.add(carry)
    return groups
}

/** Japanese text with small hiragana (furigana) above each kanji word; wraps like normal text. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RubyText(segs: List<RubySeg>, color: Color) {
    FlowRow {
        groupSegments(segs).forEach { group ->
            Row {
                group.forEach { seg ->
                    if (seg.text.isBlank()) {
                        Spacer(Modifier.width(6.dp))
                    } else {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            // An empty line keeps every segment's baseline aligned.
                            Text(
                                seg.ruby.ifEmpty { " " }, fontSize = 12.sp, lineHeight = 14.sp,
                                color = color.copy(alpha = 0.8f),
                            )
                            Text(seg.text, fontSize = 22.sp, lineHeight = 28.sp, color = color)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Scripts(line: Line, settings: Settings, revealEnglish: Boolean, color: Color) {
    if (settings.showKana && line.ruby.any { it.ruby.isNotEmpty() }) {
        RubyText(line.ruby, color)
    } else {
        Text(line.kanji, fontSize = 22.sp, lineHeight = 32.sp, color = color)
    }
    if (settings.showRomaji && line.romaji.isNotBlank()) {
        Text(line.romaji, fontSize = 14.sp, lineHeight = 19.sp, color = color.copy(alpha = 0.65f))
    }
    if ((settings.showEnglish || revealEnglish) && line.english.isNotBlank()) {
        Text(
            line.english, fontSize = 14.sp, lineHeight = 19.sp, color = color.copy(alpha = 0.75f),
            fontWeight = FontWeight.Medium, modifier = Modifier.padding(top = 4.dp),
        )
    }
}

@Composable
private fun TutorBubble(item: ChatItem.Tutor, settings: Settings, isLast: Boolean, vm: ChatViewModel) {
    var reveal by rememberSaveable { mutableStateOf(false) }
    val fg = MaterialTheme.colorScheme.onSecondaryContainer
    Column(Modifier.fillMaxWidth()) {
        Surface(
            shape = RoundedCornerShape(4.dp, 20.dp, 20.dp, 20.dp),
            color = MaterialTheme.colorScheme.secondaryContainer,
            modifier = Modifier.widthIn(max = BubbleMaxWidth).clickable { reveal = !reveal },
        ) {
            Row(Modifier.padding(start = 14.dp, top = 12.dp, bottom = 12.dp, end = 4.dp)) {
                Column(Modifier.weight(1f, fill = false)) {
                    Scripts(item.line, settings, reveal, fg)
                }
                IconButton(onClick = { vm.play(item.line.kanji) }, modifier = Modifier.size(40.dp)) {
                    Icon(Icons.AutoMirrored.Filled.VolumeUp, "Play again", Modifier.size(22.dp), tint = fg)
                }
            }
        }
        if (item.tip.isNotBlank()) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.tertiaryContainer,
                modifier = Modifier.padding(top = 6.dp).widthIn(max = BubbleMaxWidth),
            ) {
                val fg = MaterialTheme.colorScheme.onTertiaryContainer
                val better = item.tipLine
                Column(Modifier.padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 6.dp)) {
                    if (better == null) {
                        // still streaming, or a tip with no Japanese in it
                        Text(item.tip, style = MaterialTheme.typography.bodyMedium, color = fg, modifier = Modifier.padding(end = 8.dp, bottom = 6.dp))
                    } else {
                        Text("You could say:", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.tertiary, fontWeight = FontWeight.Bold)
                        Row(verticalAlignment = Alignment.Top) {
                            Column(Modifier.weight(1f).padding(top = 2.dp)) {
                                Scripts(better, settings, false, fg)
                            }
                            IconButton(onClick = { vm.play(better.kanji) }, modifier = Modifier.size(40.dp)) {
                                Icon(Icons.AutoMirrored.Filled.VolumeUp, "Listen", Modifier.size(22.dp), tint = fg)
                            }
                        }
                        if (item.tipWhy.isNotBlank()) {
                            Text(item.tipWhy, style = MaterialTheme.typography.bodyMedium, color = fg, modifier = Modifier.padding(end = 8.dp, bottom = 6.dp))
                        }
                    }
                }
            }
        }
        // The grammar explanation is generated in the background right after the reply, so it is usually ready.
        var open by rememberSaveable(item.id) { mutableStateOf(false) }
        val explanation = item.explanation
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = {
                if (!item.explainDone && !item.explaining) vm.startExplain(item.id)
                open = !open
            }) {
                Icon(Icons.Default.Lightbulb, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    when {
                        item.explaining -> if (open) "Writing explanation…" else "Explanation (preparing…)"
                        explanation != null -> if (open) "Hide explanation" else "Show explanation"
                        else -> "Explain"
                    }
                )
            }
            if (item.explaining) CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
            if (isLast && item.suggestions.isEmpty()) {
                TextButton(onClick = { vm.ideas(item.id) }, enabled = !item.ideasBusy) {
                    Icon(Icons.Default.Mic, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Stuck? Ideas")
                }
                if (item.ideasBusy) CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
            }
        }
        if (open && !explanation.isNullOrBlank()) {
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier.widthIn(max = BubbleMaxWidth),
            ) {
                Text(
                    explanation, style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(12.dp),
                )
            }
        }
        if (item.suggestions.isNotEmpty()) {
            Column(Modifier.padding(top = 6.dp, start = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                item.suggestions.forEach { s -> SuggestionRow(s, vm) }
            }
        }
    }
}

@Composable
private fun SuggestionRow(s: Suggestion, vm: ChatViewModel) {
    AssistChip(
        onClick = { vm.play(s.japanese) },
        modifier = Modifier.widthIn(max = BubbleMaxWidth),
        label = {
            Column(Modifier.padding(vertical = 6.dp)) {
                Text(s.japanese, fontSize = 17.sp, lineHeight = 24.sp)
                if (s.kana.isNotBlank() && s.kana != s.japanese) {
                    Text(s.kana, fontSize = 13.sp, lineHeight = 18.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                val sub = listOf(s.romaji, s.english).filter { it.isNotBlank() }.joinToString(" — ")
                if (sub.isNotEmpty()) {
                    Text(sub, fontSize = 13.sp, lineHeight = 17.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        },
        leadingIcon = { Icon(Icons.AutoMirrored.Filled.VolumeUp, "Listen", Modifier.size(18.dp)) },
    )
}

@Composable
private fun LearnerBubble(item: ChatItem.Learner, settings: Settings) {
    var reveal by rememberSaveable { mutableStateOf(false) }
    val fg = MaterialTheme.colorScheme.onPrimaryContainer
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
        Surface(
            shape = RoundedCornerShape(20.dp, 4.dp, 20.dp, 20.dp),
            color = MaterialTheme.colorScheme.primaryContainer,
            modifier = Modifier.widthIn(max = BubbleMaxWidth).clickable { reveal = !reveal },
        ) {
            Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
                val line = item.line
                if (line == null || line.kanji.isBlank()) {
                    Text(item.raw, fontSize = 22.sp, lineHeight = 32.sp, color = fg)
                } else {
                    Scripts(line, settings, reveal, fg)
                }
            }
        }
    }
}

/** Compact performance readout: speech recognition time, time to first token, decode speed, process RAM. */
@Composable
private fun MetricsBar(state: ChatState) {
    fun ms(v: Long?) = when {
        v == null -> "–"
        v >= 1000 -> "%.1f s".format(v / 1000.0)
        else -> "$v ms"
    }
    val tps = if (state.tokensPerSec > 0) "%.1f tok/s".format(state.tokensPerSec) else "–"
    val ram = if (state.ramMb > 0) "%.2f GB".format(state.ramMb / 1024.0) else "–"
    Text(
        "ASR ${ms(state.asrMs)}  ·  TTFT ${ms(state.ttftMs)}  ·  $tps  ·  RAM $ram",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp),
        maxLines = 1,
    )
}
