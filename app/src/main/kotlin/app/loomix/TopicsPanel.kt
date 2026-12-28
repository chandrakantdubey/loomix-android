package app.loomix

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import java.text.DateFormat
import java.util.Date

@Composable
internal fun TopicsPanel(state: ConversationState, chat: Conversation, close: () -> Unit) {
    val topic = state.topic
    var title by remember { mutableStateOf("") }
    var note by remember(topic.id, topic.note) { mutableStateOf(topic.note) }
    var week by remember(topic.id, topic.expires) { mutableStateOf(topic.expires > 0) }
    var confirm by remember { mutableStateOf(false) }
    val full = Modifier.fillMaxWidth()
    Panel("Topics & memory", close) {
        Label("Current topic · ${topic.title}", color = Mint)
        Field(title, { if (it.length <= 48) title = it }, "New topic", maxLines = 1)
        val unique = state.profile.topics.none { it.title.equals(title.trim(), ignoreCase = true) }
        Action("Create topic", full, enabled = title.isNotBlank() && unique) {
            chat.newTopic(title)
            close()
        }
        state.profile.topics.filterNot { it.id == topic.id }.forEach { item ->
            Action("Resume ${item.title}", full) { chat.switchTopic(item.id); close() }
        }
        ReplyStyleEditor(state, chat)
        Label("Saved note", bold = true)
        Label("Write a fact or next step for this topic. Local models use it automatically. Your other topics stay separate.", color = Soft)
        val last = state.turns.lastOrNull()
        if (last != null && note.isBlank()) {
            Action("Start from my last message") { note = last.question.take(400) }
            Action("Start from the last reply") { note = last.reply.take(400) }
            Label("Review up to 400 characters before saving. Nothing is saved automatically.", color = Soft)
        }
        Field(note, { if (it.length <= 400) note = it }, "What should I remember?")
        Action(if (week) "Keep for 7 days" else "Keep until I forget", full) { week = !week }
        Action("Save note", full, primary = true, enabled = note.isNotBlank()) {
            chat.saveNote(note, if (week) System.currentTimeMillis() + 604800000L else 0)
            close()
        }
        if (topic.note.isNotEmpty()) {
            val date = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
            Label("Written by you · ${date.format(Date(topic.updated))}", color = Soft)
            if (topic.expires > 0) Label("Expires ${date.format(Date(topic.expires))}", color = Soft)
            if (state.assisted) {
                Action(if (state.shareNote) "Stop sharing note" else "Include saved note with cloud requests",
                    full, enabled = note == topic.note) {
                    chat.shareNote(!state.shareNote)
                    close()
                }
                Label("Sharing ends when you change topics, edit the note or disconnect.", color = Soft)
            }
            Action("Forget note", full, tint = Apricot) { chat.saveNote(""); close() }
        }
        Label("Next request", bold = true)
        if (state.toolsEnabled) Label("Sarvam can request one tool. Translation shares an excerpt of the new message. " +
            "Calculations and checklists go back to Sarvam with this context. Only a step you share can receive a suggested change.", color = Soft)
        val snapshot = state.inspect()
        snapshot.inspectLines().forEach { line ->
            Label(line, color = if (line.startsWith("Omitted") || line.startsWith("Plan")) Soft else Bright)
        }
        snapshot.overflow?.let { Label(it, color = Apricot) }
        Label("Credentials and private behavior instructions stay out of this view. Switching topics ends voice.", color = Soft)
        Label("Conversation archive", bold = true)
        Action(if (state.retainArchive || state.preferences.retainConversations) "Stop saving across topics" else "Save conversations across topics", full) {
            chat.retainConversations(!(state.retainArchive || state.preferences.retainConversations))
        }
        Action(if (state.privateNext) "Cancel private turn" else "Keep next turn out of history", full) {
            chat.privateNext(!state.privateNext)
        }
        Label("Kept turns stay on this phone. Opening them does not send them to a provider.", color = Soft)
        if (state.turns.isNotEmpty()) {
            if (state.retainArchive) Action("Remove last turn from history", full) { state.turns.lastOrNull()?.let(chat::markPrivate) }
            Action("Export kept conversation", full) { chat.exportArchive() }
        }
        state.archiveExport?.let { Label(it, color = Soft) }
        Action("Delete kept conversation", full, tint = Apricot) { chat.deleteArchive() }
        if (confirm) {
            Label("Delete this topic, note, draft and conversation?")
            Action("Delete permanently", full, tint = Apricot) { chat.deleteTopic(); close() }
            Action("Cancel", full) { confirm = false }
        } else {
            Action("Clear conversation and draft", full) { chat.clearTurns(); close() }
            Action("Delete topic", full, tint = Apricot) { confirm = true }
        }
    }
}

@Composable
private fun ReplyStyleEditor(state: ConversationState, chat: Conversation) {
    val topic = state.topic
    var editing by remember(topic.id) { mutableStateOf(false) }
    var choice by remember(topic.id, topic.replyStyle) { mutableStateOf(topic.replyStyle) }
    val enabled = state.ready && !state.saving && !state.writeFailed
    if (!editing) {
        Action("Reply style · ${topic.replyStyle.label}", Modifier.fillMaxWidth(), enabled = enabled) {
            choice = topic.replyStyle
            editing = true
        }
        return
    }
    Label("Reply style for ${topic.title} only", bold = true)
    Label("Your chosen provider receives this instruction with each message in this topic.", color = Soft)
    Choices(*ReplyStyle.entries.map { it.label to (choice == it) }.toTypedArray()) {
        choice = ReplyStyle.entries[it]
    }
    Label(choice.instruction ?: "No extra instruction.", color = Mint)
    Action(if (choice == ReplyStyle.Default) "Remove style" else "Save style",
        Modifier.fillMaxWidth(), enabled = enabled && choice != topic.replyStyle) {
        chat.saveReplyStyle(topic.id, choice)
        editing = false
    }
    Action("Cancel") { editing = false }
}
