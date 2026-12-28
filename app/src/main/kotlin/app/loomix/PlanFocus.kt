package app.loomix

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Check
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

// An undo belongs to the exact step and revision shown when the person tapped Done.
internal data class StepCheck(val topic: String, val plan: String, val step: String, val revision: Int) {
    fun available(state: ConversationState, undo: Boolean): Boolean {
        if (state.saving || state.writeFailed || state.topic.id != topic || state.confirmed.active != topic) return false
        val saved = state.confirmed.topic.plan ?: return false
        if (saved.id != plan || saved.revision != revision || state.topic.plan != saved) return false
        return if (undo) saved.steps.any { it.id == step && it.done } else saved.nextStep?.id == step
    }

    fun apply(chat: Conversation, undo: Boolean = false) {
        if (available(chat.state.value, undo)) chat.toggleSavedStep(topic, plan, step, revision)
    }
}

@Composable
internal fun PlanProgress(done: Int, total: Int) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        repeat(total) { index ->
            Box(Modifier.weight(1f).height(3.dp).background(if (index < done) Mint else Line, CircleShape))
        }
    }
}

@Composable
internal fun PlanFocus(state: ConversationState, chat: Conversation, open: () -> Unit) {
    val plan = state.confirmed.topic.plan ?: return
    val topic = state.topic.id
    val step = plan.nextStep
    var last by remember(topic, plan.id) { mutableStateOf<StepCheck?>(null) }
    val undo = last?.takeIf { it.available(state, undo = true) }
    LaunchedEffect(undo) {
        if (undo != null) {
            delay(5000)
            last = null
        }
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).clip(RoundedCornerShape(12.dp))
                .clickable(role = Role.Button, onClickLabel = "Resume plan", onClick = open)
                .padding(vertical = 10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Label(plan.title, Modifier.weight(1f, fill = false), Mint, size = 14, bold = true, lines = 1)
                    Label("  ·  ${plan.completedCount}/${plan.steps.size}", color = Soft, size = 14)
                    Glyph(Icons.AutoMirrored.Rounded.ArrowForward, Soft, Modifier.padding(start = 8.dp).size(16.dp))
                }
                Label(step?.text ?: "Plan complete", Modifier.padding(top = 4.dp),
                    size = if (state.preferences.largerText) 24 else 21, bold = true, lines = 3)
            }
            Spacer(Modifier.width(12.dp))
            if (undo != null) {
                Action("Undo") { undo.apply(chat, undo = true) }
            } else if (step != null) {
                val check = StepCheck(topic, plan.id, step.id, plan.revision)
                Action("Done", Modifier.semantics { contentDescription = "Mark ${step.text} done" },
                    icon = Icons.Rounded.Check, enabled = check.available(state, undo = false)) {
                    last = check.copy(revision = check.revision + 1)
                    check.apply(chat)
                }
            }
        }
        PlanProgress(plan.completedCount, plan.steps.size)
    }
}
