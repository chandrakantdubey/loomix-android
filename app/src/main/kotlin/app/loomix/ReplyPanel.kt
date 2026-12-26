package app.loomix

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

@Composable
internal fun ReplyPanel(state: ConversationState, chat: Conversation, close: () -> Unit) {
    val turn = state.turns.lastOrNull() ?: return
    val reply = turn.reply
    val checklist = turn.workspace as? WorkspaceCard.Plan
    val tools = remember(reply) { proposals(reply) }
    val plan = checklist?.let { Proposal.Plan(it.steps) } ?: tools.filterIsInstance<Proposal.Plan>().firstOrNull()
    val focus = tools.filterIsInstance<Proposal.Highlight>().firstOrNull()?.text
    val links = tools.filterIsInstance<Proposal.Source>()
    var sheet by remember(turn) { mutableStateOf(Worksheet(plan?.steps.orEmpty(), checklist?.completed.orEmpty())) }
    var undo by remember(reply) { mutableStateOf<Worksheet?>(null) }
    var quote by remember(reply) { mutableStateOf(focus ?: reply.take(240)) }
    val context = LocalContext.current
    var unavailable by remember { mutableStateOf(false) }
    val full = Modifier.fillMaxWidth()

    @Composable
    fun Append(text: String) {
        val draft = listOf(state.draft, text).filter { it.isNotBlank() }.joinToString("\n")
        Action(if (draft.length > 1200) "Too long for draft" else "Add to draft", full,
            enabled = !state.pending && text.isNotBlank() && draft.length <= 1200, primary = true) {
            chat.edit(draft)
            close()
        }
    }

    Panel(if (plan == null) "Work with this reply" else "Review plan", close) {
        Label(if (checklist == null) "Changes here stay in this panel until you add them to your draft."
            else "Save edits for this session or add them to a draft to share them.", color = Soft)
        if (plan != null) {
            Label("${sheet.completed.size} of ${sheet.lines.size} done", color = Mint)
            sheet.lines.forEachIndexed { index, line ->
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Action(if (index in sheet.completed) "✓" else (index + 1).toString()) {
                        undo = sheet
                        sheet = sheet.toggle(index)
                    }
                    Spacer(Modifier.width(8.dp))
                    Field(line, {
                        if (undo == null || undo?.lines?.get(index) == line) undo = sheet
                        sheet = sheet.edit(index, it)
                    }, "Step ${index + 1}", Modifier.weight(1f))
                }
            }
            Action("Undo", enabled = undo != null) { undo?.let { sheet = it }; undo = null }
            if (checklist != null) Action("Save checklist", full, primary = true,
                enabled = sheet.lines.none { it.isBlank() }) {
                chat.updatePlan(turn, sheet.lines, sheet.completed)
                close()
            }
            Append(sheet.summary())
        }
        Label("Highlight", color = Mint, bold = true)
        val sentences = remember(reply) {
            reply.split(Regex("""(?<=[.!?।])\s+|\n+""")).map { it.trim().replace("**", "") }
                .filter { it.length in 1..240 }.take(16)
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            sentences.forEachIndexed { index, text ->
                Action("Line ${index + 1}", primary = text == quote) { quote = text }
            }
        }
        Field(quote, { if (it.length <= 240) quote = it }, "Selected text")
        if (quote.isNotBlank()) Append("“$quote”")
        if (links.isNotEmpty()) {
            Label("Links in this reply", bold = true)
            Label("These links are unverified. Opening one takes you to your browser.", color = Soft)
            links.forEach { source ->
                Label(source.url)
                Action("Open in browser") {
                    unavailable = runCatching {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(source.url))
                            .addCategory(Intent.CATEGORY_BROWSABLE))
                    }.isFailure
                }
            }
            if (unavailable) Label("Couldn’t open the link.", color = Apricot)
        }
    }
}
