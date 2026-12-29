package app.loomix

import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

enum class ItemKind { NOTE, PLAN, CHAT, FACT }

/** One thing the user keeps: a note, a plan, a conversation or a fact about themselves. */
data class LibraryItem(
    val id: String = UUID.randomUUID().toString(),
    val kind: ItemKind,
    val title: String,
    val body: String,
    val createdAt: Long,
    val updatedAt: Long = createdAt,
    val pinned: Boolean = false,
    /** True for conversations kept automatically, false for things the user asked to save. */
    val auto: Boolean = false,
    val turns: List<Pair<String, String>> = emptyList(),
)

internal object LibraryLimits {
    const val ITEMS = 300
    const val AUTO_CHATS = 30
    const val FACTS = 20
    const val TITLE = 80
    const val BODY = 8000
    const val FACT = 200
    const val CHAT_TURNS = 60
    const val CHAT_REPLY = 2000
}

internal object LibraryCodec {
    fun encode(items: List<LibraryItem>): ByteArray {
        val array = JSONArray()
        items.forEach { item ->
            array.put(JSONObject().put("id", item.id).put("kind", item.kind.name).put("title", item.title)
                .put("body", item.body).put("createdAt", item.createdAt).put("updatedAt", item.updatedAt)
                .put("pinned", item.pinned).put("auto", item.auto)
                .put("turns", JSONArray(item.turns.map { JSONArray().put(it.first).put(it.second) })))
        }
        return JSONObject().put("version", 1).put("items", array).toString().encodeToByteArray()
    }

    fun decode(bytes: ByteArray): List<LibraryItem> {
        val root = JSONObject(bytes.decodeToString())
        require(root.getInt("version") == 1)
        val array = root.getJSONArray("items")
        return List(array.length()) { index ->
            val o = array.getJSONObject(index)
            val turns = o.optJSONArray("turns")
            LibraryItem(
                id = o.getString("id"), kind = ItemKind.valueOf(o.getString("kind")), title = o.getString("title"),
                body = o.getString("body"), createdAt = o.getLong("createdAt"), updatedAt = o.getLong("updatedAt"),
                pinned = o.optBoolean("pinned"), auto = o.optBoolean("auto"),
                turns = if (turns == null) emptyList() else List(turns.length()) {
                    val pair = turns.getJSONArray(it); pair.getString(0) to pair.getString(1)
                },
            )
        }
    }
}

internal interface LibraryStorage {
    suspend fun read(): List<LibraryItem>
    suspend fun write(items: List<LibraryItem>)
}

/** Keeps the library in one file encrypted with the phone's Keystore key. */
internal class SealedLibraryStorage(private val access: DeviceAccess) : LibraryStorage {
    override suspend fun read(): List<LibraryItem> =
        access.readBlob("library.bin")?.let(LibraryCodec::decode) ?: emptyList()

    override suspend fun write(items: List<LibraryItem>) = access.writeBlob("library.bin", LibraryCodec.encode(items))
}

/** The user's saved items, newest first, with limits that keep the file small. */
internal class LibraryBook(private val scope: CoroutineScope, private val storage: LibraryStorage? = null,
                           private val clock: () -> Long = { System.currentTimeMillis() }) {
    private val current = MutableStateFlow<List<LibraryItem>>(emptyList())
    val items: StateFlow<List<LibraryItem>> = current.asStateFlow()
    private val writes = Mutex()
    @Volatile var loaded = storage == null
        private set

    init {
        if (storage != null) scope.launch {
            val saved = runCatching { storage.read() }.getOrDefault(emptyList())
            current.value = (current.value + saved).distinctBy { it.id }.sortedByDescending { it.updatedAt }
            loaded = true
        }
    }

    /** Called after every change, so the conversation can refresh what the model is told to remember. */
    var onChange: (() -> Unit)? = null

    private fun commit(next: List<LibraryItem>) {
        current.value = next
        onChange?.invoke()
        val store = storage ?: return
        scope.launch { writes.withLock { runCatching { store.write(current.value) } } }
    }

    private fun trim(list: List<LibraryItem>): List<LibraryItem> {
        var autos = 0
        val kept = list.sortedByDescending { it.updatedAt }.filter {
            if (it.auto && !it.pinned) { autos++; autos <= LibraryLimits.AUTO_CHATS } else true
        }
        return kept.take(LibraryLimits.ITEMS)
    }

    fun add(kind: ItemKind, title: String, body: String, turns: List<Pair<String, String>> = emptyList(), auto: Boolean = false,
            id: String = UUID.randomUUID().toString()): LibraryItem {
        val now = clock()
        val item = LibraryItem(id, kind, title.trim().take(LibraryLimits.TITLE).ifBlank { "Untitled" },
            body.trim().take(if (kind == ItemKind.FACT) LibraryLimits.FACT else LibraryLimits.BODY), now, now, auto = auto,
            turns = turns.takeLast(LibraryLimits.CHAT_TURNS).map { it.first.take(LibraryLimits.CHAT_REPLY) to it.second.take(LibraryLimits.CHAT_REPLY) })
        commit(trim(listOf(item) + current.value.filterNot { it.id == id }))
        return item
    }

    fun get(id: String) = current.value.firstOrNull { it.id == id }

    /** Adds or refreshes the automatic copy of a conversation. A chat the user kept stays kept. */
    fun upsertChat(id: String, title: String, turns: List<Pair<String, String>>) {
        if (get(id) == null) add(ItemKind.CHAT, title, "", turns, auto = true, id = id)
        else update(id) { it.copy(turns = turns.takeLast(LibraryLimits.CHAT_TURNS)
            .map { t -> t.first.take(LibraryLimits.CHAT_REPLY) to t.second.take(LibraryLimits.CHAT_REPLY) }) }
    }

    fun update(id: String, change: (LibraryItem) -> LibraryItem) {
        val old = get(id) ?: return
        val next = change(old).copy(updatedAt = clock())
        commit(current.value.map { if (it.id == id) next else it }.sortedByDescending { it.updatedAt })
    }

    fun rename(id: String, title: String) = update(id) { it.copy(title = title.trim().take(LibraryLimits.TITLE).ifBlank { it.title }) }
    fun togglePin(id: String) = update(id) { it.copy(pinned = !it.pinned) }
    /** Turns an automatic chat into one the user chose to keep. */
    fun keep(id: String) = update(id) { it.copy(auto = false) }
    fun remove(id: String) = commit(current.value.filterNot { it.id == id })
    fun clearAutoChats() = commit(current.value.filterNot { it.auto && !it.pinned })
    fun clearAll() = commit(emptyList())

    fun facts() = current.value.filter { it.kind == ItemKind.FACT }.map { it.body }

    fun search(query: String, limit: Int = 5): List<LibraryItem> {
        val words = query.lowercase().split(Regex("\\s+")).filter { it.length > 1 }
        if (words.isEmpty()) return emptyList()
        return current.value.map { item ->
            val haystack = (item.title + " " + item.body + " " + item.turns.joinToString(" ") { it.first + " " + it.second }).lowercase()
            item to words.count { haystack.contains(it) }
        }.filter { it.second > 0 }.sortedWith(compareByDescending<Pair<LibraryItem, Int>> { it.second }
            .thenByDescending { it.first.updatedAt }).take(limit).map { it.first }
    }

    fun findByTitle(text: String): LibraryItem? {
        val q = text.trim().lowercase()
        return current.value.firstOrNull { it.id == text } ?: current.value.firstOrNull { it.title.lowercase() == q }
            ?: current.value.firstOrNull { it.title.lowercase().contains(q) }
    }
}

/** What the model's save, remember, search and reminder tools can do on the phone. */
internal interface LocalActions {
    fun saveNote(title: String, text: String): LibraryItem
    fun savePlan(title: String, steps: List<String>): LibraryItem
    fun saveChat(title: String): LibraryItem
    fun remember(fact: String): LibraryItem
    fun search(query: String): List<LibraryItem>
    fun find(text: String): LibraryItem?
    fun remind(minutes: Int, text: String): Reminders.Reminder
    fun reminders(): List<Reminders.Reminder>
    fun cancelReminder(id: String): Boolean
}

internal fun exportText(item: LibraryItem): String = buildString {
    appendLine(item.title)
    appendLine()
    if (item.turns.isNotEmpty()) item.turns.forEach { (q, a) -> appendLine("You: $q"); appendLine("Loomix: $a"); appendLine() }
    else append(item.body)
}.trim()

internal fun exportAll(items: List<LibraryItem>): String =
    items.joinToString("\n\n---\n\n") { "[${it.kind.name.lowercase()}] " + exportText(it) }
