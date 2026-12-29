package app.loomix

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.CalendarContract
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val shortDate: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMM, HH:mm")

/** "Today", "Yesterday" or a date, to break a long history into readable parts. */
internal fun dayGroup(ms: Long, now: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault()): String {
    val day = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    return when (java.time.temporal.ChronoUnit.DAYS.between(day, today)) {
        0L -> "Today"
        1L -> "Yesterday"
        in 2L..6L -> "This week"
        else -> day.format(DateTimeFormatter.ofPattern("MMMM yyyy"))
    }
}

private fun whenText(ms: Long) = Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).format(shortDate)

internal fun shareText(context: Context, text: String, title: String = "Share") {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
    context.startActivity(Intent.createChooser(send, title).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

/** Reads a picked file, refusing anything over the size Sarvam accepts. */
internal fun readPicked(context: Context, uri: Uri): Triple<String, String, ByteArray>? {
    val resolver = context.contentResolver
    val name = resolver.query(uri, null, null, null, null)?.use { cursor ->
        val column = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
        if (cursor.moveToFirst() && column >= 0) cursor.getString(column) else null
    } ?: "document"
    val mime = resolver.getType(uri) ?: "application/octet-stream"
    val out = java.io.ByteArrayOutputStream()
    resolver.openInputStream(uri)?.use { input ->
        val buffer = ByteArray(16 * 1024)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            out.write(buffer, 0, count)
            if (out.size() > DocumentAi.MAX_BYTES) return Triple(name, mime, ByteArray(DocumentAi.MAX_BYTES + 1))
        }
    } ?: return null
    return Triple(name, mime, out.toByteArray())
}

/** Runs a button from a card. The user's tap on the button is the confirmation. */
internal fun performCardAction(context: Context, chat: Conversation, action: CardAction, open: (PanelType) -> Unit) {
    try {
        when (action.kind) {
            "calendar" -> {
                val (start, end) = action.extra.split(";").map { it.toLong() }
                context.startActivity(Intent(Intent.ACTION_INSERT).setData(CalendarContract.Events.CONTENT_URI)
                    .putExtra(CalendarContract.Events.TITLE, action.text)
                    .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, start)
                    .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, end).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            "maps" -> context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode(action.text)))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            "share" -> shareText(context, action.text)
            "delete" -> chat.book.remove(action.extra)
            "library" -> open(PanelType.Library)
        }
    } catch (_: android.content.ActivityNotFoundException) {
        chat.voiceError("No app on this phone can do that.")
    } catch (_: RuntimeException) {
        chat.voiceError("That action couldn't be completed.")
    }
}

/** Everything the user saved or talked about, with search, sharing and deletion. */
@Composable
internal fun LibraryPanel(chat: Conversation, open: (PanelType) -> Unit, close: () -> Unit) {
    val context = LocalContext.current
    val items by chat.book.items.collectAsState()
    val state by chat.state.collectAsState()
    var tab by remember { mutableIntStateOf(0) }
    var query by remember { mutableStateOf("") }
    var openId by remember { mutableStateOf<String?>(null) }
    var confirmDelete by remember { mutableStateOf<String?>(null) }
    var newFact by remember { mutableStateOf("") }
    var rename by remember { mutableStateOf<String?>(null) }

    val selected = openId?.let { id -> items.firstOrNull { it.id == id } }
    if (selected != null) {
        Panel(selected.title, { openId = null; confirmDelete = null; rename = null }) {
            Label(buildString {
                append(selected.kind.name.lowercase().replaceFirstChar(Char::uppercase))
                append(" · ").append(whenText(selected.updatedAt))
                if (selected.auto) append(" · recent chat")
            }, color = Mint, size = 14)
            if (selected.turns.isNotEmpty()) {
                selected.turns.forEach { (q, a) ->
                    Label(q, color = Soft, size = 15)
                    Label(a, size = 16)
                }
            } else Label(selected.body)
            if (selected.kind == ItemKind.CHAT) {
                Action("Continue this chat", Modifier.fillMaxWidth(), primary = true, enabled = state.direct && !state.pending) {
                    chat.continueChat(selected)
                    close()
                }
                if (selected.auto) Action("Keep this chat", Modifier.fillMaxWidth()) { chat.book.keep(selected.id) }
            }
            Action("Share", Modifier.fillMaxWidth()) { shareText(context, exportText(selected), selected.title) }
            Action(if (selected.pinned) "Unpin" else "Pin to top", Modifier.fillMaxWidth()) { chat.book.togglePin(selected.id) }
            val editing = rename
            if (editing == null) {
                Action("Rename", Modifier.fillMaxWidth()) { rename = selected.title }
            } else {
                Field(editing, { if (it.length <= LibraryLimits.TITLE) rename = it }, "Title", maxLines = 1)
                Action("Save name", Modifier.fillMaxWidth(), primary = true) { chat.book.rename(selected.id, editing); rename = null }
            }
            if (confirmDelete == selected.id) {
                Action("Tap again to delete for good", Modifier.fillMaxWidth(), tint = Apricot) {
                    chat.book.remove(selected.id)
                    openId = null; confirmDelete = null
                }
            } else Action("Delete", Modifier.fillMaxWidth(), tint = Apricot) { confirmDelete = selected.id }
        }
        return
    }

    Panel("Library", close) {
        Choices("Saved" to (tab == 0), "Chats" to (tab == 1), "About me" to (tab == 2), "Rehearsals" to (tab == 3)) { tab = it }
        if (tab == 3) {
            Label("Your finished rehearsals, with pace and coaching.", color = Soft)
            Action("Open past rehearsals", Modifier.fillMaxWidth(), primary = true) { open(PanelType.History) }
            return@Panel
        }
        if (tab != 2) Field(query, { query = it.take(80) }, "Search what you saved", maxLines = 1)
        val searched = if (query.isBlank()) items else chat.book.search(query, 20)
        val shown = when (tab) {
            0 -> searched.filter { it.kind == ItemKind.NOTE || it.kind == ItemKind.PLAN || (it.kind == ItemKind.CHAT && !it.auto) }
            1 -> searched.filter { it.kind == ItemKind.CHAT }
            else -> items.filter { it.kind == ItemKind.FACT }
        }.sortedWith(compareByDescending<LibraryItem> { it.pinned }.thenByDescending { it.updatedAt })

        if (tab == 2) {
            Label("Things you asked me to remember. They are sent with your messages so I can use them.", color = Soft)
            Field(newFact, { newFact = it.take(LibraryLimits.FACT) }, "Add something to remember", maxLines = 2)
            Action("Remember this", Modifier.fillMaxWidth(), primary = true, enabled = newFact.isNotBlank() &&
                items.count { it.kind == ItemKind.FACT } < LibraryLimits.FACTS) {
                chat.book.add(ItemKind.FACT, newFact.take(40), newFact)
                newFact = ""
            }
        }
        if (shown.isEmpty()) {
            Label(when (tab) {
                0 -> "Nothing saved yet. Say \"save this plan\" or \"note that down\" and it lands here."
                1 -> "Your recent conversations appear here."
                else -> "Nothing remembered yet. Say \"remember that my interview is on Friday\"."
            }, color = Soft)
        }
        var lastGroup = ""
        shown.forEach { item ->
            val group = if (item.pinned) "Pinned" else dayGroup(item.updatedAt)
            if (group != lastGroup) {
                lastGroup = group
                Label(group, Modifier.padding(top = 8.dp), Mint, size = 13, bold = true)
            }
            Column(Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(role = Role.Button) { openId = item.id }.padding(vertical = 8.dp)) {
                Label((if (item.pinned) "📌 " else "") + item.title, bold = true, lines = 1)
                val preview = item.body.takeIf { it.isNotBlank() } ?: item.turns.lastOrNull()?.second.orEmpty()
                Label("${item.kind.name.lowercase().replaceFirstChar(Char::uppercase)} · ${whenText(item.updatedAt)}" +
                    (if (item.turns.isNotEmpty()) " · ${item.turns.size} messages" else ""), color = Soft, size = 13, lines = 1)
                if (preview.isNotBlank()) Label(clip(preview.replace('\n', ' '), 90), color = Soft, size = 14, lines = 2)
            }
        }
        if (tab == 1) {
            Choices("Keep recent chats" to state.preferences.recentChats, "Don't keep" to !state.preferences.recentChats) {
                chat.configure(state.preferences.copy(recentChats = it == 0))
            }
            if (items.any { it.auto && !it.pinned }) Action("Clear recent chats", Modifier.fillMaxWidth(), tint = Apricot) { chat.book.clearAutoChats() }
        }
        if (items.isNotEmpty()) {
            Action("Share everything as text", Modifier.fillMaxWidth()) { shareText(context, exportAll(items), "Loomix library") }
            if (confirmDelete == "all") {
                Action("Tap again to delete everything", Modifier.fillMaxWidth(), tint = Apricot) { chat.book.clearAll(); confirmDelete = null }
            } else Action("Delete everything", Modifier.fillMaxWidth(), tint = Apricot) { confirmDelete = "all" }
        }
    }
}
