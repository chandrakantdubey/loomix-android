package app.loomix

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
internal fun ConversationScreen(conversation: Conversation, incoming: StepTarget?, consumed: () -> Unit) {
    val state by conversation.state.collectAsStateWithLifecycle()
    val voice by conversation.voice.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val mic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        val cloud = conversation.generator as? Sarvam
        if (allowed && cloud != null) conversation.voice.start(context, SarvamSpeech(cloud))
        else conversation.voiceError("Microphone unavailable. You can still type.")
    }
    var review by remember(state.topic.id) { mutableStateOf<Recall?>(null) }
    var reminder by remember { mutableStateOf<StepTarget?>(null) }
    var panel by remember { mutableStateOf<PanelType?>(null) }
    var expanded by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    LaunchedEffect(state.topic.id) { expanded = false }
    LaunchedEffect(voice.canInterrupt) { if (voice.canInterrupt) expanded = false }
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
        if (value != PanelType.Recall) review = null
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
        // Wait for the topic switch to be durable before opening its editor.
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
            Header(state, { open(PanelType.Name) }, { open(PanelType.Settings) }) {
                open(if (panel == PanelType.Cloud) null else PanelType.Cloud)
            }
            if (panel == null && (state.topic.title != "Home" || state.saving || state.shareNote || state.privateNext)) {
                Row(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .clickable(role = Role.Button) { open(PanelType.Topics) }
                        .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Glyph(Icons.AutoMirrored.Rounded.List, Mint)
                    Label(state.topic.title, Modifier.weight(1f).padding(start = 10.dp), lines = 1)
                    if (state.saving) { Label("Saving…", color = Soft, size = 14) }
                    if (state.privateNext) { Label("Next turn unsaved", color = Mint, size = 14) }
                    if (state.shareNote) { Label("Note shared", color = Apricot, size = 14) }
                    Glyph(Icons.Rounded.KeyboardArrowDown, Soft)
                }
            }
            BoxWithConstraints(Modifier.weight(1f).padding(bottom = 14.dp)) {
                val compact = maxHeight < 480.dp
                val engaged = state.turns.isNotEmpty() || state.pending || voice.active
                val hasWork = state.turns.lastOrNull()?.workspace != null
                // Reserve the upper viewport independently of token count and scroll position.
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
                            ConversationPanel(current, state, conversation, reminder, review, startVoice = {
                                open(null)
                                expanded = false
                                mic.launch(android.Manifest.permission.RECORD_AUDIO)
                            }, open = ::open) {
                                if (current == PanelType.Recall && conversation.state.value.recall != null) expanded = false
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
                                                    { selection ->
                                                        review = selection
                                                        open(PanelType.Recall)
                                                    }, conversation::updatePlan)
                                            }
                                        }
                                        !compact || resumePlan(state) != null -> Greeting(state, conversation, ::open)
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
                                        Action("End") { conversation.voice.end() }
                                    }
                                } else if (!state.pending) {
                                    CompanionActions(conversation.access?.debug == true, compact || engaged, ::open)
                                }
                                state.recall?.let { selection ->
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                        Label("Continuing · ${selection.exchange.question}",
                                            Modifier.weight(1f).clickable(role = Role.Button, onClickLabel = "Review exchange") {
                                                review = selection
                                                open(PanelType.Recall)
                                            }.padding(vertical = 12.dp), Mint, size = 14, lines = 1)
                                        Action("Remove", onClick = conversation::removeExchange)
                                    }
                                }
                                state.stepGrant?.takeIf { it.confirmed }?.let { grant ->
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                        Label("Next message · ${grant.stepText}", Modifier.weight(1f), Mint, size = 14, lines = 1)
                                        Action("Remove", onClick = conversation::cancelStepPreview)
                                    }
                                }
                                Composer(state, conversation, { open(PanelType.Cloud) }) {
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
                state.toolsEnabled -> "Sarvam + tools"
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
private fun Greeting(state: ConversationState, chat: Conversation, open: (PanelType) -> Unit) {
    val offerName = state.name.isBlank() && !state.preferences.skipNaming
    val resume = resumePlan(state)
    val note = state.topic.note.isNotBlank() && state.topic.valid(System.currentTimeMillis())
    Column(Modifier.verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
        if (resume != null) {
            PlanFocus(state, chat) { open(PanelType.SavedPlan) }
        }
        if (note) {
            Row(Modifier.heightIn(min = 48.dp).clickable(role = Role.Button) { open(PanelType.Resume) },
                verticalAlignment = Alignment.CenterVertically) {
                Label("Resume from your note", color = Mint, size = 16)
                Glyph(Icons.AutoMirrored.Rounded.ArrowForward, Mint, Modifier.padding(start = 8.dp))
            }
            if (resume == null) Action("Something else") { open(PanelType.Topics) }
        } else if (resume == null) {
            if (offerName) {
                Label("I’m your AI companion.", color = Soft, size = 16, center = true)
                Label("What will you call me?", size = 24, bold = true, center = true)
                Rename("Choose a name") { open(PanelType.Name) }
            } else {
                Label("What’s on your mind?", size = 24, bold = true, center = true)
                if (!state.assisted && state.local == null) {
                    Label("You can start a plan in Workspace.", color = Soft, size = 15, center = true)
                }
            }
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
            !state.assisted && state.local == null -> Action("Set up", onClick = setup)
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
