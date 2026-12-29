package app.loomix

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.runtime.getValue
import kotlinx.coroutines.launch
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import androidx.compose.animation.*
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
internal fun ConversationScreen(
    conversation: Conversation, incoming: StepTarget?, shortcut: String?, shortcutDone: () -> Unit, consumed: () -> Unit,
) {
    val state by conversation.state.collectAsStateWithLifecycle()
    val voice by conversation.voice.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    // A rehearsal is hands-free, so the screen must not lock mid-sentence.
    DisposableEffect(voice.active) {
        val window = (context as? android.app.Activity)?.window
        if (voice.active) window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { window?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }
    val mic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        val cloud = conversation.generator as? Sarvam
        if (allowed && cloud != null) conversation.voice.start(context, SarvamSpeech(cloud))
        else conversation.voiceError("Microphone unavailable. You can still type.")
    }
    var reminder by remember { mutableStateOf<StepTarget?>(null) }
    val reading = rememberCoroutineScope()
    val pickDocument = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) reading.launch(kotlinx.coroutines.Dispatchers.IO) {
            val picked = runCatching { readPicked(context, uri) }.getOrNull()
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                if (picked == null) conversation.voiceError("I couldn't open that file.")
                else conversation.addDocument(picked.first, picked.second, picked.third)
            }
        }
    }
    var panel by remember { mutableStateOf<PanelType?>(null) }
    var expanded by remember { mutableStateOf(false) }
    // First run: show a short welcome once, unless the user already has a key.
    LaunchedEffect(state.preferences.loaded, state.preferences.welcomed) {
        if (state.preferences.loaded && !state.preferences.welcomed && panel == null) {
            if (conversation.access?.available() == true) conversation.configure(state.preferences.copy(welcomed = true))
            else panel = PanelType.Welcome
        }
    }
    // App shortcuts: wait for the connection, then start talking or a rehearsal.
    LaunchedEffect(shortcut, state.direct) {
        if (shortcut == null) return@LaunchedEffect
        if (state.direct) {
            if (shortcut == "interview") conversation.beginRehearsal(Scenario.Interview)
            panel = PanelType.Voice
            shortcutDone()
        } else if (conversation.access?.available() != true) shortcutDone()
    }
    val focus = LocalFocusManager.current
    LaunchedEffect(state.topic.id) { expanded = false }
    LaunchedEffect(voice.canInterrupt) { if (voice.canInterrupt) expanded = false }
    if (!state.ready) {
        Box(Modifier.fillMaxSize().background(Night), contentAlignment = Alignment.Center) {
            Label("Opening Loomix…")
        }
        return
    }
    val showThread = state.turns.isNotEmpty() && expanded
    fun open(value: PanelType?) {
        if (value != null && voice.active) conversation.voice.end()
        focus.clearFocus()
        reminder = null
        panel = value
    }
    LaunchedEffect(incoming, state.saving, state.confirmed, state.topic.id, state.writeFailed) {
        val target = incoming ?: return@LaunchedEffect
        if (state.saving) return@LaunchedEffect
        if (state.writeFailed || target.resolve(state.confirmed) == null || target.resolve(state.profile) == null) {
            consumed()
            return@LaunchedEffect
        }
        if (state.topic.id != target.topic) {
            conversation.switchTopic(target.topic)
            return@LaunchedEffect
        }
        if (state.confirmed.active == target.topic) {
            open(PanelType.SavedPlan)
            reminder = target
        }
        consumed()
    }
    BackHandler(enabled = panel != null || showThread) {
        if (panel != null) open(null) else expanded = false
    }

    Box(Modifier.fillMaxSize().background(Night).safeDrawingPadding().imePadding(),
        contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 640.dp).fillMaxSize().padding(horizontal = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Header(state, { open(PanelType.Settings) }, { open(PanelType.Key) }, { open(PanelType.Library) })
            if (panel == null && (state.saving || state.privateNext)) {
                Row(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (state.saving) { Label("Saving…", color = Soft, size = 14) }
                    if (state.privateNext) { Label("Next turn unsaved", color = Mint, size = 14) }
                }
            }
            BoxWithConstraints(Modifier.weight(1f).padding(bottom = 14.dp)) {
                val compact = maxHeight < 480.dp
                val engaged = state.turns.isNotEmpty() || state.pending || voice.active
                val hasWork = state.turns.lastOrNull()?.workspace != null
                val fraction = when {
                    panel != null -> .29f
                    compact -> .30f
                    voice.playbackOnly || (voice.active && !expanded && !hasWork) -> .56f
                    engaged && (expanded || hasWork) -> .36f
                    engaged -> .43f
                    resumePlan(state) != null -> .54f
                    else -> .58f
                }
                val stage by animateDpAsState(maxHeight * fraction, tween(if (state.preferences.still) 0 else 320), label = "Character height")
                val reserve = if (panel != null) 100.dp else 156.dp
                val height = minOf(stage, (maxHeight - reserve).coerceAtLeast(0.dp))
                Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                    val frame = Modifier.fillMaxWidth().height(height)
                    val down = panel != null || (!voice.playbackOnly && (state.draft.isNotEmpty() || showThread || hasWork))
                    val prefs = state.preferences
                    if (prefs.portrait) Portrait(state, voice, down, prefs.still, frame)
                    else Character(state, frame, down, voice, prefs.still)
                    AnimatedContent(
                        panel,
                        modifier = Modifier.fillMaxWidth().weight(1f),
                        contentAlignment = Alignment.BottomCenter,
                        transitionSpec = {
                            (fadeIn(tween(220)) + slideInVertically(tween(300)) { it / 3 })
                                .togetherWith(fadeOut(tween(120)) + slideOutVertically { it / 4 })
                                .using(SizeTransform(clip = false) { _, _ -> tween(320) })
                        },
                        label = "Conversation workspace",
                    ) { current ->
                        if (current != null) {
                            ConversationPanel(current, state, conversation, reminder, startVoice = {
                                open(null)
                                expanded = false
                                mic.launch(android.Manifest.permission.RECORD_AUDIO)
                            }, open = ::open) {
                                open(null)
                            }
                        } else {
                            Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                                Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                                    when {
                                        engaged -> Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
                                            if (!voice.active && !compact && !expanded && !state.pending) {
                                                resumePlan(state)?.let { resume ->
                                                    Row(Modifier.heightIn(min = 48.dp).clickable(role = Role.Button) {
                                                        open(PanelType.SavedPlan)
                                                    }, verticalAlignment = Alignment.CenterVertically) {
                                                        Label(resume.label, Modifier.weight(1f, fill = false), Mint, size = 14, lines = 1)
                                                        Glyph(Icons.AutoMirrored.Rounded.ArrowForward, Mint, Modifier.padding(start = 8.dp))
                                                    }
                                                }
                                            }
                                            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                                                ConversationFeed(state, voice, expanded, { expanded = !expanded },
                                                    { open(PanelType.Reply) }, { open(PanelType.Listen) },
                                                    conversation::updatePlan,
                                                    act = { action -> performCardAction(context, conversation, action, ::open) },
                                                    newChat = { expanded = false; conversation.clearTurns() })
                                            }
                                        }
                                        !compact || resumePlan(state) != null -> Greeting(state, conversation, ::open) {
                                            pickDocument.launch(arrayOf("application/pdf", "image/*"))
                                        }
                                    }
                                }
                                state.error?.let {
                                    Label(it, Modifier.live().padding(6.dp), Apricot, size = 14, lines = 3)
                                }
                                if (voice.playbackOnly) {
                                    Row(Modifier.fillMaxWidth().padding(bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Label(voice.phase.caption + " · Mic off", Modifier.weight(1f).live(), Mint, size = 15)
                                        Action("Stop playback") { conversation.voice.end() }
                                    }
                                } else if (voice.active) {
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
                                        Action("End") {
                                            conversation.voice.end()
                                            conversation.finishRehearsal()
                                        }
                                    }
                                } else if (!state.pending) {
                                    if (state.rehearsal != null) {
                                        Row(Modifier.fillMaxWidth().padding(bottom = 10.dp), verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            Label("Rehearsal · ${state.rehearsal}", Modifier.weight(1f), Mint, size = 14, lines = 1)
                                            Action("Continue") { open(PanelType.Voice) }
                                            Action("Coach me", primary = true, onClick = conversation::finishRehearsal)
                                        }
                                    }
                                    CompanionActions(conversation.access?.available() == true, compact || engaged, ::open)
                                }
                                state.document?.let { name ->
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                        Label("Using your document · $name", Modifier.weight(1f), Mint, size = 14, lines = 1)
                                        Action("Remove", onClick = conversation::removeDocument)
                                    }
                                }
                                state.stepGrant?.takeIf { it.confirmed }?.let { grant ->
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                        Label("Next message · ${grant.stepText}", Modifier.weight(1f), Mint, size = 14, lines = 1)
                                        Action("Remove", onClick = conversation::cancelStepPreview)
                                    }
                                }
                                Composer(state, conversation) {
                                    focus.clearFocus()
                                    expanded = false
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
private fun Header(state: ConversationState, settings: () -> Unit, key: () -> Unit, library: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).heightIn(min = 48.dp).clip(CircleShape)
            .clickable(enabled = !state.direct, role = Role.Button, onClickLabel = "Add your Sarvam key", onClick = key)
            .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically) {
            val color = if (state.direct) Mint else Soft
            Box(Modifier.size(8.dp).background(color, CircleShape))
            Label(when {
                state.toolsEnabled -> "Sarvam + tools"
                state.direct -> "Sarvam"
                else -> "Add key"
            }, Modifier.padding(start = 8.dp), color, size = 14, lines = 1)
        }
        Box(Modifier.size(48.dp).clip(CircleShape).clickable(role = Role.Button, onClick = library)
            .semantics { contentDescription = "Library" }, contentAlignment = Alignment.Center) {
            Glyph(Icons.Rounded.Menu, Soft)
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
    if (!voiceAvailable) return
    val cyan = Color(0xFF92E6F9)
    val pulse by rememberInfiniteTransition(label = "Mic halo").animateFloat(
        .3f, .75f, infiniteRepeatable(tween(1800), RepeatMode.Reverse), label = "Mic halo")
    Column(Modifier.fillMaxWidth().padding(vertical = if (compact) 0.dp else 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Canvas(Modifier.size(if (compact) 60.dp else 96.dp).clip(CircleShape)
            .clickable(role = Role.Button) { open(PanelType.Voice) }
            .semantics { contentDescription = "Talk" }) {
            val radius = size.minDimension / 2
            drawCircle(Brush.radialGradient(listOf(cyan.copy(alpha = pulse), Color.Transparent)))
            drawCircle(cyan.copy(alpha = .28f), radius * .88f, style = Stroke(1.dp.toPx()))
            drawCircle(Brush.linearGradient(listOf(cyan, Mint)), radius * .72f)
            val unit = size.width / 86
            val stroke = Stroke(width = 2.4f * unit, cap = StrokeCap.Round)
            drawRoundRect(Night, center - Offset(5f, 14f) * unit, Size(10f, 19f) * unit,
                CornerRadius(5f * unit))
            drawArc(Night, 0f, 180f, false, center - Offset(10f, 10f) * unit,
                Size(20f, 19f) * unit, style = stroke)
            drawLine(Night, center + Offset(0f, 9f) * unit, center + Offset(0f, 14f) * unit,
                stroke.width, StrokeCap.Round)
        }
        if (!compact) Label("Tap to talk", Modifier.padding(top = 6.dp), Soft, size = 13, center = true)
    }
}

@Composable
private fun Greeting(state: ConversationState, chat: Conversation, open: (PanelType) -> Unit, pickDocument: () -> Unit) {
    val offerName = state.name.isBlank() && !state.preferences.skipNaming
    val resume = resumePlan(state)
    Column(Modifier.verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
        if (resume != null) {
            PlanFocus(state, chat) { open(PanelType.SavedPlan) }
        } else if (offerName) {
            if (chat.access?.available() != true) {
                Label("Your voice companion for rehearsing and thinking out loud.", color = Soft, size = 16, center = true)
                Label("Connect your Sarvam account", size = 24, bold = true, center = true)
                Action("Add your Sarvam key", Modifier.padding(top = 10.dp), primary = true) { open(PanelType.Key) }
            } else {
                Label("I’m your AI companion.", color = Soft, size = 16, center = true)
                Label("What will you call me?", size = 24, bold = true, center = true)
                Rename("Choose a name") { open(PanelType.Name) }
                if (state.direct) RehearsalChips(state, chat, open, pickDocument)
            }
        } else {
            if (state.name.isNotBlank()) {
                Label(state.name, Modifier.clip(CircleShape).clickable(role = Role.Button,
                    onClickLabel = "Rename your companion") { open(PanelType.Name) }.padding(horizontal = 14.dp, vertical = 6.dp),
                    Mint, size = 15, center = true, lines = 1)
            }
            Label("What’s on your mind?", size = 24, bold = true, center = true)
            if (state.direct) {
                Label("Tap the microphone and just talk, or rehearse something.", Modifier.padding(top = 4.dp),
                    Soft, size = 15, center = true)
                RehearsalChips(state, chat, open, pickDocument)
                RecentChats(chat)
            } else {
                Label("Add your Sarvam key to talk.", Modifier.padding(top = 4.dp), Soft, size = 15, center = true)
                Action("Add your Sarvam key", Modifier.padding(top = 10.dp), primary = true) { open(PanelType.Key) }
            }
        }
    }
}

/** The last few conversations, one tap to carry on. */
@Composable
private fun RecentChats(chat: Conversation) {
    val items by chat.book.items.collectAsState()
    val recent = items.filter { it.kind == ItemKind.CHAT }.sortedByDescending { it.updatedAt }.take(3)
    if (recent.isEmpty()) return
    Label("Pick up where you left off", Modifier.padding(top = 16.dp), Soft, size = 13)
    Row(Modifier.padding(top = 8.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        recent.forEach { item -> Action(clip(item.title, 26)) { chat.continueChat(item) } }
    }
}

@Composable
private fun RehearsalChips(state: ConversationState, chat: Conversation, open: (PanelType) -> Unit, pickDocument: () -> Unit) {
    val last = state.profile.rehearsals.firstOrNull()
    Row(Modifier.padding(top = 14.dp).horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (last != null) Action("Again: ${last.title}", primary = true) {
            chat.beginRehearsal(last.title, last.brief)
            open(PanelType.Voice)
        }
        Scenario.entries.forEach { scenario ->
            Action(scenario.title) {
                chat.beginRehearsal(scenario)
                open(PanelType.Voice)
            }
        }
        Action("Your own") { open(PanelType.Custom) }
        if (state.document == null) Action("Add a document") { pickDocument() }
        else Action("📄 ${clip(state.document, 18)} ✕") { chat.removeDocument() }
        if (state.profile.rehearsals.isNotEmpty()) Action("History") { open(PanelType.History) }
    }
}

@Composable
private fun Composer(
    state: ConversationState, conversation: Conversation, send: () -> Unit,
) {
    Field(state.draft, conversation::edit, "Write a message", readOnly = state.pending) {
        when {
            state.pending -> Action("Stop", onClick = conversation::stop)
            !state.direct -> Label("Add key", color = Soft, size = 14)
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
