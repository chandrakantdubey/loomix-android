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
    val edit = turn.workspace as? WorkspaceCard.StepEdit
    if (edit != null) {
        StepEditReview(state, chat, edit, close)
        return
    }
    val reply = turn.reply
    val checklist = turn.workspace as? WorkspaceCard.Plan
    val tools = remember(reply) { proposals(reply) }
    val plan = checklist?.let { Proposal.Plan(it.steps) } ?: tools.filterIsInstance<Proposal.Plan>().firstOrNull()
    val focus = tools.filterIsInstance<Proposal.Highlight>().firstOrNull()?.text
    val links = tools.filterIsInstance<Proposal.Source>()
    val initialSheet = remember(turn) {
        Worksheet(plan?.steps.orEmpty(), checklist?.completed.orEmpty())
    }
    val session = remember(turn) {
        PlanEditorSession.capture(
            chat,
            state,
            title = checklist?.title.orEmpty(),
            sheet = initialSheet,
        )
    }
    DisposableEffect(session) { onDispose { session.close() } }
    var sheet by remember(session) { mutableStateOf(session.sheet) }
    var quote by remember(reply) { mutableStateOf(focus ?: reply.take(240)) }
    val context = LocalContext.current
    var unavailable by remember { mutableStateOf(false) }
    val full = Modifier.fillMaxWidth()

    fun leave() {
        session.close()
        close()
    }

    @Composable
    fun Append(text: String) {
        val draft = listOf(state.draft, text).filter { it.isNotBlank() }.joinToString("\n")
        Action(if (draft.length > 1200) "Too long for draft" else "Add to draft", full,
            enabled = !state.pending && text.isNotBlank() && draft.length <= 1200, primary = true) {
            chat.edit(draft)
            leave()
        }
    }

    Panel(if (plan == null) "Work with this reply" else "Review plan", ::leave) {
        if (plan != null) {
            PlanEditor(state, session, turn.takeIf { checklist != null }, onChanged = { sheet = session.sheet }) {
                chat.updatePlan(turn, session.sheet.lines, session.sheet.completed)
                leave()
            }
            Append(sheet.summary())
        } else {
            Label("Changes here stay in this panel until you add them to your draft.", color = Soft)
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

@Composable
private fun StepEditReview(state: ConversationState, chat: Conversation, edit: WorkspaceCard.StepEdit, close: () -> Unit) {
    val plan = state.confirmed.topic.plan
    val submitted = state.submittedEdit
    val grant = edit.grant
    Panel("Review change", close) {
        Label("Original step", color = Soft)
        Label(grant.stepText)
        Label("Suggested wording", color = Mint)
        Label(edit.replacement, bold = true)
        when {
            state.saving -> Label("Saving…", color = Soft)
            state.writeFailed && submitted != null -> {
                Label("The change could not be saved.", color = Apricot)
                Action("Retry save") { chat.retryWrite() }
                Action("Discard failed save") { chat.discardWrite() }
            }
            plan != null && plan == submitted && plan.revision == grant.revision + 1 -> {
                Label("Change saved on this phone.", color = Mint)
                Action("Undo change") { chat.applyEdit(edit, undo = true) }
            }
            plan != null && plan == submitted && plan.revision == grant.revision + 2 ->
                Label("Original wording restored.", color = Mint)
            ContextAssembler.grantIsLive(state, grant) && !state.writeFailed -> {
                Action("Apply change", Modifier.fillMaxWidth(), primary = true) { chat.applyEdit(edit) }
                Action("Decline") {
                    chat.dismissEdit(edit)
                    close()
                }
            }
            else -> Label("This suggestion is out of date. Reopen the saved plan.", color = Apricot)
        }
    }
}
