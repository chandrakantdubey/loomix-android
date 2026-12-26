package app.loomix

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.List
import androidx.compose.material.icons.rounded.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
fun ConversationScreen(conversation: Conversation) {
    val state by conversation.state.collectAsStateWithLifecycle()
    val voice by conversation.voice.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val mic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        val cloud = conversation.generator as? Sarvam
        if (allowed && cloud != null) conversation.voice.start(context, SarvamSpeech(cloud))
        else conversation.voiceError("Microphone unavailable. You can still type.")
    }
    var panel by remember { mutableStateOf<PanelType?>(null) }
    var expanded by remember { mutableStateOf(true) }
    val focus = LocalFocusManager.current
    LaunchedEffect(state.topic.id) { expanded = true }
    if (!state.ready) {
        Box(Modifier.fillMaxSize().background(Night), contentAlignment = Alignment.Center) {
            Label("Opening topics…")
        }
        return
    }
    val showThread = state.turns.isNotEmpty() && expanded
    fun open(value: PanelType?) {
        if (value != null && voice.active) conversation.voice.end()
        focus.clearFocus()
        panel = value
    }
    BackHandler(enabled = panel != null || showThread) {
        if (panel != null) open(null) else expanded = false
    }

    Box(Modifier.fillMaxSize().background(Night).safeDrawingPadding().imePadding(),
        contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 640.dp).fillMaxSize().padding(horizontal = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Header(state.assisted, state.local, { open(PanelType.Settings) }) { open(if (panel == PanelType.Cloud) null else PanelType.Cloud) }
            if (panel == null) {
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(CircleShape)
                    .clickable(role = Role.Button) { open(PanelType.Topics) }
                    .padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Glyph(Icons.AutoMirrored.Rounded.List, Mint)
                    Label(state.topic.title, Modifier.weight(1f).padding(start = 10.dp), lines = 1, bold = true)
                    Label(when {
                        state.saving -> "Saving…"
                        state.shareNote -> "Note shared"
                        else -> "Topics & memory"
                    }, color = if (state.shareNote) Apricot else Soft, size = 14)
                    Glyph(Icons.Rounded.KeyboardArrowDown, Soft)
                }
            }
            BoxWithConstraints(Modifier.weight(1f).padding(bottom = 14.dp)) {
                val compact = maxHeight < 480.dp
                val panelHeight = maxHeight * if (compact) .95f else .79f
                val small = panel != null || showThread || compact
                Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                    Column(Modifier.weight(1f).fillMaxWidth(),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally) {
                        val frame = Modifier.weight(1f, fill = false).size(440.dp)
                        val down = panel != null || state.draft.isNotEmpty()
                        val prefs = state.preferences
                        if (prefs.portrait) Portrait(state, voice, down, prefs.still, frame)
                        else Character(state, frame, down, voice, prefs.still)
                        AnimatedVisibility(!small && !state.pending && !voice.active && state.turns.isEmpty()) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                if (state.topic.note.isNotBlank() && state.topic.valid(System.currentTimeMillis())) {
                                    Action("Resume from your note", icon = Icons.Rounded.PlayArrow, primary = true) {
                                        open(PanelType.Resume)
                                    }
                                    Action("Something else") { open(PanelType.Topics) }
                                } else {
                                    Label("What’s on your mind?", Modifier.padding(top = 12.dp),
                                        size = 27, bold = true, center = true)
                                }
                                Rename(state.name) { open(PanelType.Name) }
                            }
                        }
                        if (state.pending && panel == null) {
                            Label("Thinking…", Modifier.live().padding(8.dp), Mint, bold = true)
                        }
                    }
                    AnimatedContent(
                        panel,
                        modifier = Modifier.fillMaxWidth().heightIn(max = panelHeight),
                        contentAlignment = Alignment.BottomCenter,
                        transitionSpec = {
                            (fadeIn(tween(220)) + slideInVertically(tween(300)) { it / 3 })
                                .togetherWith(fadeOut(tween(120)) + slideOutVertically { it / 4 })
                                .using(SizeTransform(clip = false) { _, _ -> tween(320) })
                        },
                        label = "Conversation workspace",
                    ) { current ->
                        if (current != null) {
                            ConversationPanel(current, state, conversation, startVoice = {
                                open(null)
                                expanded = true
                                mic.launch(android.Manifest.permission.RECORD_AUDIO)
                            }) { open(null) }
                        } else {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Box(Modifier.weight(1f, fill = false)) {
                                    if (state.turns.isNotEmpty()) {
                                        Transcript(state, expanded, { expanded = !expanded },
                                            { open(PanelType.Name) }, { open(PanelType.Reply) })
                                    }
                                }
                                AnimatedVisibility(!showThread && !compact && !state.pending && !voice.active) {
                                    Starters(::open)
                                }
                                state.error?.let { Label(it, Modifier.live().padding(8.dp), Apricot) }
                                if (voice.caption.isNotBlank()) {
                                    Label(voice.caption, Modifier.fillMaxWidth().padding(vertical = 8.dp).live(),
                                        color = Bright, size = if (state.preferences.largerText) 21 else 17, lines = 3)
                                }
                                if (state.direct) {
                                    Row(Modifier.padding(bottom = 10.dp), verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        if (voice.active) {
                                            Label(voice.phase.caption, Modifier.weight(1f).live(), Mint, size = 14)
                                            Action(if (voice.phase == VoicePhase.Muted) "Resume" else "Mute",
                                                onClick = conversation.voice::mute)
                                            Action("End") { conversation.voice.end() }
                                        } else {
                                            Action("Talk", icon = Icons.Rounded.Call, enabled = !state.pending) {
                                                open(PanelType.Voice)
                                            }
                                        }
                                    }
                                }
                                Composer(state, conversation, { open(PanelType.Cloud) }) {
                                    focus.clearFocus()
                                    expanded = true
                                    conversation.send()
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Header(assisted: Boolean, model: ModelPack?, settings: () -> Unit, cloud: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Canvas(Modifier.size(30.dp)) {
            val stroke = Stroke(width = 3.4.dp.toPx(), cap = StrokeCap.Round)
            rotate(-35f) {
                drawArc(Mint, 40f, 280f, false, Offset(0f, size.height * .16f),
                    size.copy(width = size.width * .68f, height = size.height * .68f), style = stroke)
                drawArc(Lilac, 220f, 280f, false, Offset(size.width * .32f, size.height * .16f),
                    size.copy(width = size.width * .68f, height = size.height * .68f), style = stroke)
            }
        }
        if (androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.35f) {
            Spacer(Modifier.weight(1f))
        } else {
            Label("Loomix", Modifier.weight(1f).padding(start = 8.dp), size = 20, bold = true, lines = 1)
        }
        Action(if (assisted) "Sarvam 105B" else model?.let { "Local · ${it.label}" } ?: "Cloud off",
            icon = if (assisted) Icons.Rounded.KeyboardArrowDown else Icons.Rounded.Lock,
            tint = if (assisted) Mint else Soft, onClick = cloud)
        Box(Modifier.size(48.dp).clip(CircleShape).clickable(role = Role.Button, onClick = settings)
            .semantics { contentDescription = "Settings" }, contentAlignment = Alignment.Center) {
            Glyph(Icons.Rounded.Settings, Soft)
        }
    }
}

@Composable
private fun Rename(name: String, onClick: () -> Unit) {
    Row(Modifier.clip(CircleShape).clickable(role = Role.Button, onClick = onClick)
        .heightIn(min = 48.dp).padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
        Glyph(Icons.Rounded.Edit, Mint, Modifier.size(16.dp))
        Label(name.ifBlank { "Name your companion" }, Modifier.padding(start = 8.dp), Mint,
            size = 15, lines = 1)
    }
}

@Composable
private fun Starters(open: (PanelType) -> Unit) {
    Row(Modifier.padding(vertical = 14.dp).horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Action("Make a plan", icon = Icons.Rounded.DateRange, tint = Lilac) {
            open(PanelType.Plan)
        }
        Action("Compare options", icon = Icons.AutoMirrored.Rounded.List, tint = Apricot) {
            open(PanelType.Compare)
        }
    }
}

@Composable
private fun Transcript(
    state: ConversationState, expanded: Boolean, toggle: () -> Unit, rename: () -> Unit,
    work: () -> Unit,
) {
    val list = rememberLazyListState()
    val name = state.name.ifBlank { "Companion" }
    val corners = RoundedCornerShape(24.dp)
    Column(Modifier.fillMaxWidth().padding(bottom = 12.dp).clip(corners)
        .background(Surface).border(1.dp, Line, corners).animateContentSize(tween(280))) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { Rename(name, rename) }
            Row(Modifier.clip(CircleShape).clickable(role = Role.Button, onClick = toggle)
                .heightIn(min = 48.dp).padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Label(if (expanded) "Minimize" else "Conversation", color = Soft, size = 14)
                Glyph(if (expanded) Icons.Rounded.KeyboardArrowDown else Icons.Rounded.KeyboardArrowUp, Soft)
            }
        }
        if (expanded) {
            LazyColumn(Modifier.fillMaxWidth(), state = list,
                contentPadding = PaddingValues(start = 18.dp, end = 18.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp)) {
                items(state.turns) { turn ->
                    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Label(turn.question, Modifier.align(Alignment.End).padding(start = 22.dp)
                            .background(Color(0xFF203C42), RoundedCornerShape(18.dp, 18.dp, 4.dp, 18.dp))
                            .padding(horizontal = 14.dp, vertical = 10.dp), size = if (state.preferences.largerText) 21 else 16)
                        Label(turn.reply, Modifier.live(), size = if (state.preferences.largerText) 22 else 17)
                        if (turn === state.turns.last()) {
                            val tools = remember(turn) { proposals(turn.reply) }
                            Action(when {
                                tools.any { it is Proposal.Plan } -> "Review plan"
                                tools.any { it is Proposal.Source } -> "Review links"
                                else -> "Highlight text"
                            }, enabled = !state.pending, onClick = work)
                        }
                    }
                }
            }
            LaunchedEffect(state.turns.size) { list.scrollToItem(state.turns.lastIndex) }
        } else {
            Label(state.turns.last().reply, Modifier.padding(start = 18.dp, end = 18.dp, bottom = 14.dp),
                color = Soft, lines = 2)
        }
    }
}

@Composable
private fun Composer(
    state: ConversationState, conversation: Conversation, setup: () -> Unit, send: () -> Unit,
) {
    Field(state.draft, conversation::edit, "Write a message", readOnly = state.pending) {
        when {
            state.pending -> Action("Stop", onClick = conversation::stop)
            !state.assisted && state.local == null -> Action("Set up", primary = true, onClick = setup)
            else -> {
                val enabled = state.draft.isNotBlank()
                Box(Modifier.size(48.dp).clip(CircleShape).background(if (enabled) Mint else Line)
                    .clickable(enabled = enabled, role = Role.Button, onClick = send)
                    .semantics { contentDescription = "Send" }, contentAlignment = Alignment.Center) {
                    Glyph(Icons.AutoMirrored.Rounded.ArrowForward, if (enabled) Night else Soft,
                        Modifier.rotate(-90f).size(25.dp))
                }
            }
        }
    }
    if (!state.assisted && state.local == null) {
        Label("Drafts stay on this phone until you send.", Modifier.padding(top = 9.dp),
            Soft, size = 13, center = true)
    }
}

private fun Modifier.live() = semantics { liveRegion = LiveRegionMode.Polite }
