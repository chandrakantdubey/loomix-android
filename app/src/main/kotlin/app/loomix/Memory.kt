package app.loomix

import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

data class Topic(
    val title: String,
    val id: String = UUID.randomUUID().toString(),
    val note: String = "",
    val expires: Long = 0,
    val updated: Long = System.currentTimeMillis(),
) {
    fun valid(now: Long) = expires == 0L || now < expires
}

data class Profile(
    val id: String = UUID.randomUUID().toString(),
    val name: String = "",
    val pronunciation: String = "",
    val topics: List<Topic> = listOf(Topic("Home")),
    val active: String = topics.first().id,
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
                .put("note", item.note).put("expires", item.expires).put("updated", item.updated))
        }
        return JSONObject().put("version", 1).put("id", id).put("name", name)
            .put("pronunciation", pronunciation).put("topics", list).put("active", active).toString().encodeToByteArray()
    }

    companion object {
        fun decode(data: ByteArray): Profile {
            val json = JSONObject(data.decodeToString())
            require(json.getInt("version") == 1)
            val list = json.getJSONArray("topics")
            val topics = List(list.length()) { index ->
                val item = list.getJSONObject(index)
                Topic(item.getString("title"), item.getString("id"), item.getString("note"),
                    item.getLong("expires"), item.getLong("updated"))
            }
            return Profile(json.getString("id"), json.getString("name"), json.optString("pronunciation"), topics,
                json.getString("active")).also { require(topics.any { t -> t.id == it.active }) }
        }
    }
}

interface Memory {
    suspend fun read(): Profile?
    suspend fun write(profile: Profile)
}
