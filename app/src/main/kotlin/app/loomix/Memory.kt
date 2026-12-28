package app.loomix

import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

enum class ReplyStyle(val label: String, val instruction: String?) {
    Default("Default", null),
    Brief("Brief", "Keep the answer to a few sentences when possible."),
    Example("Examples", "Start with a concrete example when explaining a concept."),
    Encouraging("Encouraging", "Encourage me, explain disagreements respectfully and reconsider when evidence changes."),
}

data class Topic(
    val title: String,
    val id: String = UUID.randomUUID().toString(),
    val note: String = "",
    val expires: Long = 0,
    val updated: Long = System.currentTimeMillis(),
    val plan: SavedPlan? = null,
    val replyStyle: ReplyStyle = ReplyStyle.Default,
) {
    fun valid(now: Long) = expires == 0L || now < expires
}

/** The outcome of one finished rehearsal, kept encrypted on the phone so progress is visible over days. */
data class RehearsalRecord(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val brief: String,
    val startedAt: Long,
    val seconds: Int,
    val answers: Int,
    val wpm: Int,
    val fillers: Int,
    val coaching: String,
)

data class Profile(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "",
    val pronunciation: String = "",
    val topics: List<Topic> = listOf(Topic("Home")),
    val active: String = topics.first().id,
    val rehearsals: List<RehearsalRecord> = emptyList(),
) {
    val topic get() = topics.first { it.id == active }

    fun revise(note: String, expiry: Long = 0, now: Long = System.currentTimeMillis()) =
        copy(topics = topics.map {
            if (it.id == active) it.copy(note = note.trim(), expires = expiry, updated = now) else it
        })

    fun purge(now: Long) = copy(topics = topics.map {
        if (it.valid(now)) it else it.copy(note = "", expires = 0, updated = now)
    })

    fun encode(): ByteArray {
        val list = JSONArray()
        topics.forEach { item ->
            list.put(JSONObject().put("title", item.title).put("id", item.id)
                .put("note", item.note).put("expires", item.expires).put("updated", item.updated)
                .apply {
                    item.plan?.let { put("plan", it.toJson()) }
                    if (item.replyStyle != ReplyStyle.Default) put("replyStyle", item.replyStyle.name)
                })
        }
        return JSONObject().put("version", 2).put("id", id).put("name", name)
            .put("pronunciation", pronunciation).put("topics", list).put("active", active)
            .apply {
                if (rehearsals.isNotEmpty()) put("rehearsals", JSONArray().also { array ->
                    rehearsals.forEach { r ->
                        array.put(JSONObject().put("id", r.id).put("title", r.title).put("brief", r.brief)
                            .put("startedAt", r.startedAt).put("seconds", r.seconds).put("answers", r.answers)
                            .put("wpm", r.wpm).put("fillers", r.fillers).put("coaching", r.coaching))
                    }
                })
            }.toString()
            .encodeToByteArray(throwOnInvalidSequence = true)
    }

    companion object {
        fun decode(data: ByteArray): Profile {
            val json = JSONObject(data.decodeToString(throwOnInvalidSequence = true))
            val version = json.get("version")
            require(version == 1 || version == 2)
            val list = json.getJSONArray("topics")
            val topics = List(list.length()) { index ->
                val item = list.getJSONObject(index)
                Topic(
                    title = item.string("title"), id = item.string("id"), note = item.string("note"),
                    expires = item.integer("expires"), updated = item.integer("updated"),
                    replyStyle = ReplyStyle.entries.find { it.name == item.optString("replyStyle") }
                        ?: ReplyStyle.Default,
                    plan = if (version == 2 && item.has("plan")) item.getJSONObject("plan").toPlan() else null,
                )
            }
            require(topics.map { it.id }.distinct().size == topics.size)
            val active = json.string("active")
            require(topics.any { it.id == active })
            val pronunciation = if (version == 1 && !json.has("pronunciation")) "" else json.string("pronunciation")
            val records = json.optJSONArray("rehearsals")?.let { array ->
                List(array.length()) { index ->
                    val r = array.getJSONObject(index)
                    RehearsalRecord(
                        id = r.string("id"), title = r.string("title"), brief = r.string("brief"),
                        startedAt = r.integer("startedAt"), seconds = r.integer("seconds").toInt(),
                        answers = r.integer("answers").toInt(), wpm = r.integer("wpm").toInt(),
                        fillers = r.integer("fillers").toInt(), coaching = r.string("coaching"),
                    )
                }
            } ?: emptyList()
            return Profile(json.string("id"), json.string("name"), pronunciation, topics, active, records)
        }
    }
}

// Android's JSON getters coerce values, including fractional revisions and null strings.
private fun JSONObject.string(key: String) = get(key) as String

private fun JSONObject.integer(key: String): Long = when (val number = get(key)) {
    is Int -> number.toLong()
    is Long -> number
    else -> throw IllegalArgumentException("Expected an integer")
}

private fun SavedPlan.toJson(): JSONObject {
    val items = JSONArray()
    for (step in steps) {
        items.put(JSONObject().put("id", step.id).put("text", step.text).put("done", step.done))
    }
    return JSONObject().put("id", id).put("title", title).put("steps", items)
        .put("revision", revision).put("updated", updated)
}

private fun JSONObject.toPlan(): SavedPlan {
    val items = getJSONArray("steps")
    return SavedPlan(
        id = string("id"), title = string("title"),
        steps = List(items.length()) { index ->
            val item = items.getJSONObject(index)
            PlanStep(item.string("id"), item.string("text"), item.get("done") as Boolean)
        },
        revision = get("revision") as Int,
        updated = integer("updated"),
    )
}

interface Memory {
    suspend fun read(): Profile?
    suspend fun write(profile: Profile)
}
