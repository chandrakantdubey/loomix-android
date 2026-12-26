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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.vector.ImageVector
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
            Header(state, { open(PanelType.Name) }, { open(PanelType.Settings) }) {
                open(if (panel == PanelType.Cloud) null else PanelType.Cloud)
            }
            if (panel == null && (state.topic.title != "Home" || state.saving || state.shareNote)) {
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .clickable(role = Role.Button) { open(PanelType.Topics) }
                    .padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Glyph(Icons.AutoMirrored.Rounded.List, Mint)
                    Label(state.topic.title, Modifier.weight(1f).padding(start = 10.dp), lines = 1)
                    if (state.saving) Label("Saving…", color = Soft, size = 14)
                    if (state.shareNote) Label("Note shared", color = Apricot, size = 14)
                    Glyph(Icons.Rounded.KeyboardArrowDown, Soft)
                }
            }
            BoxWithConstraints(Modifier.weight(1f).padding(bottom = 14.dp)) {
                val compact = maxHeight < 480.dp
                val panelHeight = maxHeight * when {
                    compact -> 1f
                    panel == null -> .68f
                    else -> .79f
                }
                val small = panel != null || showThread || compact
                Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                    Column(Modifier.weight(1f).fillMaxWidth(),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally) {
                        val frame = Modifier.weight(1f, fill = false).fillMaxWidth().height(600.dp)
                        val down = panel != null || state.draft.isNotEmpty() || showThread
                        val prefs = state.preferences
                        val offerName = state.name.isBlank() && !prefs.skipNaming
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
                                    Label(if (offerName) "What will you call me?" else "What’s on your mind?",
                                        Modifier.padding(top = 8.dp), size = 24, bold = true, center = true)
                                }
                                if (offerName) Rename("") { open(PanelType.Name) }
                            }
                        }
                        if (state.pending && panel == null) {
                            if (state.partialReply.isBlank()) {
                                Label("Thinking…", Modifier.live().padding(8.dp), Mint, bold = true)
                            } else {
                                Label(state.partialReply, Modifier.padding(8.dp), lines = 4)
                            }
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
                                expanded = false
                                mic.launch(android.Manifest.permission.RECORD_AUDIO)
                            }, open = ::open) { open(null) }
                        } else {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Box(Modifier.weight(1f, fill = false)) {
                                    if (state.turns.isNotEmpty()) {
                                        Transcript(state, expanded, { expanded = !expanded },
                                            { open(PanelType.Name) }, { open(PanelType.Reply) })
                                    }
                                }
                                state.error?.let { Label(it, Modifier.live().padding(8.dp), Apricot) }
                                if (voice.caption.isNotBlank()) {
                                    Label(voice.caption, Modifier.fillMaxWidth().padding(vertical = 8.dp).live(),
                                        color = Bright, size = if (state.preferences.largerText) 21 else 17, lines = 3)
                                }
                                if (voice.active) {
                                    Row(Modifier.padding(bottom = 10.dp), verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Column(Modifier.weight(1f).heightIn(min = 48.dp)
                                            .clickable(enabled = voice.canInterrupt, role = Role.Button,
                                                onClickLabel = "Interrupt", onClick = conversation.voice::interrupt),
                                            verticalArrangement = Arrangement.Center) {
                                            Label(voice.phase.caption, Modifier.live(), Mint, size = 14)
                                            if (voice.canInterrupt) Label("Tap to interrupt", color = Soft, size = 13)
                                        }
                                        Action(if (voice.phase == VoicePhase.Muted) "Resume" else "Mute",
                                            onClick = conversation.voice::mute)
                                        Action("End") { conversation.voice.end() }
                                    }
                                } else if (!state.pending) {
                                    CompanionActions(conversation.access?.debug == true, compact, ::open)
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
private fun Header(state: ConversationState, name: () -> Unit, settings: () -> Unit, cloud: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).heightIn(min = 48.dp)
            .clickable(role = Role.Button, onClickLabel = "Name your companion", onClick = name),
            verticalAlignment = Alignment.CenterVertically) {
            Canvas(Modifier.size(25.dp)) {
                val stroke = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round)
                rotate(-35f) {
                    val ring = Size(size.width * .68f, size.height * .68f)
                    drawArc(Mint, 40f, 280f, false, Offset(0f, size.height * .16f), ring, style = stroke)
                    drawArc(Lilac, 220f, 280f, false, Offset(size.width * .32f, size.height * .16f), ring, style = stroke)
                }
            }
            Label(state.name.ifBlank { "Loomix" }, Modifier.padding(horizontal = 9.dp), size = 20,
                bold = true, lines = 1)
        }
        Row(Modifier.heightIn(min = 48.dp).clip(CircleShape)
            .clickable(role = Role.Button, onClickLabel = "Reply settings", onClick = cloud)
            .padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            val color = if (state.assisted) Mint else Soft
            Box(Modifier.size(7.dp).background(color, CircleShape))
            Label(when {
                state.assisted -> "Sarvam"
                state.local != null -> if (androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.3f)
                    "Local" else "Local · ${state.local.label}"
                else -> "Cloud off"
            }, Modifier.padding(start = 7.dp), color, size = 14, lines = 1)
            Glyph(Icons.Rounded.KeyboardArrowDown, color)
        }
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
private fun CompanionActions(voiceAvailable: Boolean, compact: Boolean, open: (PanelType) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = if (compact) 0.dp else 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Shortcut("Memory", Icons.AutoMirrored.Rounded.List, compact) { open(PanelType.Topics) }
        if (voiceAvailable) {
            val cyan = Color(0xFF92E6F9)
            Canvas(Modifier.size(if (compact) 54.dp else 86.dp).clip(CircleShape)
                .clickable(role = Role.Button) { open(PanelType.Voice) }
                .semantics { contentDescription = "Talk" }) {
                val radius = size.minDimension / 2
                drawCircle(Brush.radialGradient(listOf(cyan.copy(alpha = .55f), Color.Transparent)))
                drawCircle(cyan.copy(alpha = .25f), radius * .87f, style = Stroke(1.dp.toPx()))
                drawCircle(Brush.linearGradient(listOf(cyan, Mint)), radius * .73f)
                val unit = size.width / 86
                val stroke = Stroke(width = 2.4f * unit, cap = StrokeCap.Round)
                drawRoundRect(Night, center - Offset(5f, 14f) * unit, Size(10f, 19f) * unit,
                    CornerRadius(5f * unit))
                drawArc(Night, 0f, 180f, false, center - Offset(10f, 10f) * unit,
                    Size(20f, 19f) * unit, style = stroke)
                drawLine(Night, center + Offset(0f, 9f) * unit, center + Offset(0f, 14f) * unit,
                    stroke.width, StrokeCap.Round)
            }
        }
        Shortcut("Workspace", Icons.Rounded.DateRange, compact) { open(PanelType.Workspace) }
    }
}

@Composable
private fun RowScope.Shortcut(title: String, icon: ImageVector, compact: Boolean, action: () -> Unit) {
    Column(Modifier.weight(1f).heightIn(min = 48.dp).clip(RoundedCornerShape(20.dp))
        .clickable(role = Role.Button, onClick = action)
        .semantics { if (compact) contentDescription = title }.padding(vertical = 8.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally) {
        Glyph(icon, Bright, Modifier.size(24.dp))
        if (!compact) Label(title, Modifier.padding(top = 4.dp), Soft, size = 14, center = true, lines = 2)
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
}

private fun Modifier.live() = semantics { liveRegion = LiveRegionMode.Polite }
