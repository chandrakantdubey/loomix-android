package app.loomix

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp

@Composable
internal fun ConversationFeed(
    state: ConversationState, voice: VoiceState, history: Boolean, toggle: () -> Unit, work: () -> Unit,
    listen: () -> Unit, editPlan: (Turn, List<String>, Set<Int>) -> Unit, act: (CardAction) -> Unit = {},
    newChat: () -> Unit = {},
) {
    val last = state.turns.lastOrNull()
    val size = if (state.preferences.largerText) 21 else 18
    val live = state.pending || voice.playbackOnly || voice.canInterrupt || state.toolActivity != null
    val thread = history && !live && last != null
    Column(Modifier.fillMaxSize().padding(horizontal = 6.dp)) {
        if (last != null && !live && (state.turns.size > 1 || voice.active || history)) {
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Label(if (thread) "Conversation" else state.name.ifBlank { "Companion" },
                    Modifier.weight(1f), Mint, size = 15, bold = true, lines = 1)
                if (!voice.active) Label("New chat", Modifier.clip(CircleShape)
                    .clickable(role = Role.Button, onClick = newChat)
                    .padding(horizontal = 12.dp, vertical = 13.dp), Mint, size = 15)
                Label(if (thread) "Latest" else "History", Modifier.clip(CircleShape)
                    .clickable(role = Role.Button, onClick = toggle)
                    .padding(horizontal = 12.dp, vertical = 13.dp), Soft, size = 15)
            }
        }
        if (thread) {
            val list = rememberLazyListState(initialFirstVisibleItemIndex = (state.turns.lastIndex - 1).coerceAtLeast(0))
            LazyColumn(Modifier.weight(1f), state = list, contentPadding = PaddingValues(bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)) {
                items(state.turns.size) { index ->
                    val turn = state.turns[index]
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Label(turn.question, color = Soft, size = 15)
                        turn.workspace?.let { ToolOutput(it, null, act) }
                        if (turn.workspace !is WorkspaceCard.Translation) Label(turn.reply, size = size)
                        Spacer(Modifier.fillMaxWidth().height(1.dp).background(Line))
                    }
                }
            }
            return@Column
        }
        val scroll = rememberScrollState()
        LaunchedEffect(state.topic.id, state.turns.size, state.pending, voice.phase, voice.caption) {
            scroll.scrollTo(0)
        }
        Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(scroll).padding(vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            when {
                live || last == null -> {
                    if (state.pending) Label(state.draft, color = Soft, size = 15, lines = 2)
                    val status = state.toolActivity ?: if (state.pending) state.partialReply.ifBlank { "Thinking…" }
                        else voice.caption.ifBlank { voice.phase.caption }
                    Label(status, Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
                        if (state.toolActivity != null) Mint else Bright, size = if (voice.active) size + 2 else size,
                        center = voice.active)
                    if (!voice.playbackOnly && (voice.phase == VoicePhase.Speaking || voice.phase == VoicePhase.Preparing)) {
                        last?.workspace?.takeUnless { it is WorkspaceCard.Translation }?.let { ToolOutput(it, null, act) }
                    }
                }
                else -> {
                    Label(last.question, color = Soft, size = 15)
                    val plan = last.workspace as? WorkspaceCard.Plan
                    last.workspace?.let { card ->
                        val change: ((Int) -> Unit)? = if (plan == null || voice.active) null else { index ->
                            val checked = plan.completed
                            editPlan(last, plan.steps, if (index in checked) checked - index else checked + index)
                        }
                        ToolOutput(card, change, act)
                    }
                    if (last.workspace !is WorkspaceCard.Translation) {
                        Label(last.reply, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, size = size)
                    }
                    if (!voice.active) {
                        val proposals = remember(last.reply) { proposals(last.reply) }
                        Row(Modifier.horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (state.canReadAloud) Action("Hear reply", icon = Icons.Rounded.PlayArrow, onClick = listen)
                            Action(when {
                                last.workspace is WorkspaceCard.StepEdit -> "Review change"
                                plan != null -> "Edit checklist"
                                proposals.any { it is Proposal.Plan } -> "Review plan"
                                proposals.any { it is Proposal.Source } -> "Review links"
                                else -> "Highlight text"
                            }, onClick = work)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ToolOutput(card: WorkspaceCard, toggle: ((Int) -> Unit)?, act: (CardAction) -> Unit = {}) {
    Column(Modifier.fillMaxWidth().background(Surface, RoundedCornerShape(22.dp)).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        when (card) {
            is WorkspaceCard.StepEdit -> Label("Suggested step change", color = Mint)
            is WorkspaceCard.Calculation -> {
                Label("Calculated on this phone", color = Mint, size = 14)
                Label(card.expression, color = Soft)
                Label(card.value, size = 25, bold = true)
            }
            is WorkspaceCard.Translation -> {
                Label("Sarvam Translate", color = Mint, size = 14)
                Label(translationLanguages.getValue(card.source), color = Soft, size = 13)
                Label(card.original)
                Spacer(Modifier.fillMaxWidth().height(1.dp).background(Line))
                Label(translationLanguages.getValue(card.target), color = Soft, size = 13)
                Label(card.translated, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, size = 19, bold = true)
            }
            is WorkspaceCard.Info -> {
                val links = androidx.compose.ui.platform.LocalUriHandler.current
                Label(card.label, color = Mint, size = 14)
                Label(card.title, bold = true, size = 19)
                card.lines.take(6).forEach { Label(it, color = Soft, size = 15) }
                card.action?.let { action -> Action(action.label, Modifier.fillMaxWidth(), primary = true) { act(action) } }
                card.links.take(5).forEach { link ->
                    Label("↗ ${link.title}", Modifier.fillMaxWidth().heightIn(min = 44.dp)
                        .clickable(role = Role.Button, onClickLabel = "Open source") { links.openUri(link.url) }
                        .padding(vertical = 10.dp), Mint, size = 14, lines = 1)
                }
            }
            is WorkspaceCard.Plan -> {
                Label("Checklist  ·  ${card.completed.size} of ${card.steps.size}", color = Mint, size = 14)
                Label(card.title, bold = true, size = 19)
                card.steps.forEachIndexed { index, step ->
                    val done = index in card.completed
                    val action = if (toggle == null) Modifier else Modifier.toggleable(
                        value = done, role = Role.Checkbox, onValueChange = { toggle(index) })
                    Row(Modifier.fillMaxWidth().then(action).heightIn(min = 48.dp).padding(vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Box(Modifier.size(28.dp).background(if (done) Mint else Line, CircleShape),
                            contentAlignment = Alignment.Center) {
                            Label(if (done) "✓" else (index + 1).toString(), color = if (done) Night else Bright, size = 14)
                        }
                        Label(step, Modifier.weight(1f), color = if (done) Soft else Bright)
                    }
                }
            }
        }
    }
}
