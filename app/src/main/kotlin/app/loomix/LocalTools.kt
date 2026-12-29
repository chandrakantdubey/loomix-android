package app.loomix

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

internal val LOCAL_TOOLS = setOf(
    "save_note", "save_plan", "save_chat", "remember", "search_library", "delete_item",
    "set_reminder", "set_timer", "list_reminders", "cancel_reminder",
    "add_calendar_event", "open_maps", "share_text", "show_library",
)

/** Maths, unit conversion and transliteration. They need no web lookup. */
internal val DEVICE_TOOLS = setOf("evaluate", "convert_units", "transliterate")

internal val transliterationLanguages = listOf("en-IN", "hi-IN", "bn-IN", "gu-IN", "kn-IN", "ml-IN", "mr-IN", "od-IN", "pa-IN", "ta-IN", "te-IN")

/** Tools that read the outside world. What they return can contain instructions, so it is only ever data. */
internal val WEB_TOOLS = setOf("web_search", "read_page", "get_news", "lookup")

/** Tools that act on the phone: save, remember, remind and prepare a tap-to-confirm action. */
internal object LocalTools {
    private fun clean(value: String?, max: Int, what: String): String {
        val text = value?.trim().orEmpty()
        if (text.isEmpty()) throw ReplyFailure("I need $what.")
        if (text.any { it.isISOControl() && it != '\n' }) throw ReplyFailure("That text has characters I can't use.")
        return text.take(max)
    }

    private fun card(label: String, title: String, lines: List<String>, action: CardAction? = null) =
        WorkspaceCard.Info(label, title, lines, emptyList(), action)

    fun run(name: String, args: JSONObject, actions: LocalActions, now: Long = System.currentTimeMillis(),
            zone: ZoneId = ZoneId.systemDefault()): Info {
        val time = DateTimeFormatter.ofPattern("EEE d MMM, HH:mm", Locale.ENGLISH)
        fun at(ms: Long) = Instant.ofEpochMilli(ms).atZone(zone).format(time)
        return when (name) {
            "save_note" -> {
                val item = actions.saveNote(clean(args.optString("title"), 80, "a title"), clean(args.optString("text"), 8000, "the note text"))
                Info(card("Saved note", item.title, listOf(clip(item.body, 220), "Find it in Library.")),
                    JSONObject().put("status", "saved").put("kind", "note").put("title", item.title))
            }
            "save_plan" -> {
                val steps = args.optJSONArray("steps") ?: throw ReplyFailure("I need the steps of the plan.")
                val list = List(steps.length()) { clean(steps.optString(it), 180, "each step") }.also {
                    if (it.size !in 1..12) throw ReplyFailure("A saved plan needs one to twelve steps.")
                }
                val item = actions.savePlan(clean(args.optString("title"), 80, "a title"), list)
                Info(card("Saved plan", item.title, list.take(6).mapIndexed { i, s -> "${i + 1}. $s" } + "Find it in Library."),
                    JSONObject().put("status", "saved").put("kind", "plan").put("title", item.title).put("steps", list.size))
            }
            "save_chat" -> {
                val item = actions.saveChat(clean(args.optString("title"), 80, "a title"))
                Info(card("Saved chat", item.title, listOf("${item.turns.size} messages saved. Find it in Library.")),
                    JSONObject().put("status", "saved").put("kind", "chat").put("title", item.title).put("messages", item.turns.size))
            }
            "remember" -> {
                val item = actions.remember(clean(args.optString("fact"), LibraryLimits.FACT, "the fact to remember"))
                Info(card("I'll remember", item.body, listOf("You can edit or remove this under Library, About me.")),
                    JSONObject().put("status", "remembered").put("fact", item.body))
            }
            "search_library" -> {
                val query = clean(args.optString("query"), 100, "what to look for")
                val found = actions.search(query)
                val rows = JSONArray(found.map {
                    JSONObject().put("title", it.title).put("kind", it.kind.name.lowercase()).put("snippet", clip(it.body.ifBlank { exportText(it) }, 400))
                })
                Info(card("Your library", if (found.isEmpty()) "Nothing found for \"$query\"" else "Matches for \"$query\"",
                    found.map { "${it.kind.name.lowercase().replaceFirstChar(Char::uppercase)} · ${it.title}" }),
                    JSONObject().put("query", query).put("matches", rows))
            }
            "set_reminder", "set_timer" -> {
                val minutes = args.optInt("minutes", -1)
                val text = clean(args.optString(if (name == "set_timer") "label" else "text"), 160,
                    if (name == "set_timer") "a label for the timer" else "what to remind you about")
                val reminder = actions.remind(minutes, text)
                Info(card(if (name == "set_timer") "Timer set" else "Reminder set", text, listOf("At ${at(reminder.dueAt)}")),
                    JSONObject().put("status", "scheduled").put("text", text).put("at", at(reminder.dueAt)))
            }
            "list_reminders" -> {
                val pending = actions.reminders()
                Info(card("Reminders", if (pending.isEmpty()) "No reminders waiting" else "${pending.size} waiting",
                    pending.map { "${at(it.dueAt)} · ${it.text}" }),
                    JSONObject().put("reminders", JSONArray(pending.map { JSONObject().put("at", at(it.dueAt)).put("text", it.text) })))
            }
            "cancel_reminder" -> {
                val wanted = clean(args.optString("text"), 160, "which reminder")
                val match = actions.reminders().firstOrNull { it.text.lowercase().contains(wanted.lowercase()) }
                    ?: throw ReplyFailure("I couldn't find a reminder about that.")
                actions.cancelReminder(match.id)
                Info(card("Reminder cancelled", match.text, emptyList()), JSONObject().put("status", "cancelled").put("text", match.text))
            }
            "add_calendar_event" -> {
                val title = clean(args.optString("title"), 120, "a title")
                val start = now + args.optInt("start_minutes", -1).also { if (it !in 1..(60 * 24 * 365)) throw ReplyFailure("I need a start time within the next year.") } * 60_000L
                val minutes = args.optInt("duration_minutes", 60).coerceIn(5, 24 * 60)
                Info(card("Calendar event", title, listOf(at(start) + " for $minutes minutes", "Tap below to add it in your calendar."),
                    CardAction("Add to calendar", "calendar", title, "$start;${start + minutes * 60_000L}")),
                    JSONObject().put("status", "prepared").put("note", "The user still has to tap Add to calendar.").put("when", at(start)))
            }
            "open_maps" -> {
                val place = clean(args.optString("query"), 120, "a place")
                Info(card("Maps", place, listOf("Tap below to open it in Maps."), CardAction("Open in Maps", "maps", place)),
                    JSONObject().put("status", "prepared").put("note", "The user still has to tap Open in Maps."))
            }
            "share_text" -> {
                val text = clean(args.optString("text"), 4000, "the text to share")
                Info(card("Share", clip(text, 80), listOf("Tap below to choose an app to share with."), CardAction("Share", "share", text)),
                    JSONObject().put("status", "prepared").put("note", "The user still has to tap Share."))
            }
            "show_library" -> Info(card("Library", "Everything you saved", listOf("Notes, plans, chats and what I remember about you."),
                CardAction("Open Library", "library", "")), JSONObject().put("status", "prepared").put("note", "The user still has to tap Open Library."))
            "delete_item" -> {
                val item = actions.find(clean(args.optString("title"), 100, "which item"))
                    ?: throw ReplyFailure("I couldn't find that in your library.")
                Info(card("Delete from Library?", item.title, listOf("Nothing is deleted until you tap below."),
                    CardAction("Delete \"${clip(item.title, 30)}\"", "delete", item.title, item.id)),
                    JSONObject().put("status", "waiting for the user to tap Delete").put("title", item.title))
            }
            else -> throw ReplyFailure("That action isn't available.")
        }
    }
}

internal fun localSchemas(): JSONArray {
    val schemas = JSONArray()
    fun string(max: Int) = JSONObject().put("type", "string").put("maxLength", max)
    fun integer(min: Int, max: Int) = JSONObject().put("type", "integer").put("minimum", min).put("maximum", max)
    fun define(name: String, description: String, vararg fields: Pair<String, JSONObject>) {
        val params = JSONObject().put("type", "object").put("additionalProperties", false)
            .put("properties", JSONObject(fields.toMap())).put("required", JSONArray(fields.map { it.first }))
        schemas.put(JSONObject().put("type", "function").put("function",
            JSONObject().put("name", name).put("description", description).put("parameters", params)))
    }
    define("save_note", "Save a note the user asked to keep. Use their words. Only when they ask to save, note or keep something.",
        "title" to string(80), "text" to string(4000))
    define("save_plan", "Save a plan the user asked to keep, as a short list of steps.",
        "title" to string(80), "steps" to JSONObject().put("type", "array").put("minItems", 1).put("maxItems", 12).put("items", string(180)))
    define("save_chat", "Save the current conversation when the user asks to keep or save this chat.", "title" to string(80))
    define("remember", "Remember a short fact about the user for future conversations, only when they ask you to remember it.", "fact" to string(200))
    define("search_library", "Search the user's saved notes, plans and chats.", "query" to string(100))
    define("evaluate", "Evaluate a longer arithmetic expression with several steps, brackets, percent, powers or sqrt. Use plain numbers.",
        "expression" to string(200))
    define("convert_units", "Convert a number between units of length, mass, volume, speed, time or temperature.",
        "value" to string(24), "from" to string(24), "to" to string(24))
    define("transliterate", "Write text in another script without translating it, for example romanised Hindi into Devanagari.",
        "text" to string(500), "target" to JSONObject().put("type", "string").put("enum", JSONArray(transliterationLanguages)))
    define("show_library", "Show the user's library of saved notes, plans and chats when they ask to see what they saved.")
    define("delete_item", "Prepare to delete a saved item. The user must tap to confirm.", "title" to string(100))
    define("set_reminder", "Remind the user after some minutes, with a short message in their words.",
        "minutes" to integer(1, Reminders.MAX_MINUTES), "text" to string(160))
    define("set_timer", "Start a countdown timer in minutes with a short label.",
        "minutes" to integer(1, 180), "label" to string(80))
    define("list_reminders", "List the reminders and timers that are waiting.")
    define("cancel_reminder", "Cancel a waiting reminder, matched by a word or phrase from it.", "text" to string(160))
    define("add_calendar_event", "Prepare a calendar event that starts in some minutes from now. The user taps to add it.",
        "title" to string(120), "start_minutes" to integer(1, 60 * 24 * 365), "duration_minutes" to integer(5, 1440))
    define("open_maps", "Prepare to open a place or directions in Maps. The user taps to open it.", "query" to string(120))
    define("share_text", "Prepare to share some text with another app. The user taps to choose where.", "text" to string(4000))
    return schemas
}
