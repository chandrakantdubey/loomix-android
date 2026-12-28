package app.loomix

import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

data class ArchivedTurn(
    val id: String = UUID.randomUUID().toString(),
    val topicId: String,
    val question: String,
    val generated: String,
    val heardUntil: Int,
    val private: Boolean = false,
    val created: Long = System.currentTimeMillis(),
    val usedStep: Boolean = false,
    val usedRecall: Boolean = false,
) {
    init {
        require(heardUntil in 0..generated.length)
    }

    fun toTurn() = Turn(question, generated, heardUntil, usedStep = usedStep, usedRecall = usedRecall)
}

data class ArchiveThread(
    val topicId: String,
    val turns: List<ArchivedTurn> = emptyList(),
    val summary: String = "",
    val index: List<String> = emptyList(),
    val grants: List<String> = emptyList(),
    val jobs: List<String> = emptyList(),
    val retainUntil: Long = 0,
) {
    fun encode(): ByteArray {
        val list = JSONArray()
        turns.filterNot { it.private }.forEach { turn ->
            list.put(
                JSONObject()
                    .put("id", turn.id)
                    .put("topicId", turn.topicId)
                    .put("question", turn.question)
                    .put("generated", turn.generated)
                    .put("heardUntil", turn.heardUntil)
                    .put("usedStep", turn.usedStep)
                    .put("usedRecall", turn.usedRecall)
                    .put("created", turn.created),
            )
        }
        return JSONObject()
            .put("version", 1)
            .put("topicId", topicId)
            .put("turns", list)
            .put("summary", summary)
            .put("index", JSONArray(index))
            .put("grants", JSONArray(grants))
            .put("jobs", JSONArray(jobs))
            .put("retainUntil", retainUntil)
            .toString()
            .encodeToByteArray(throwOnInvalidSequence = true)
    }

    fun exportText(): String = buildString {
        append("Topic archive\n")
        turns.filterNot { it.private }.forEach { turn ->
            append("Q: ").append(turn.question).append('\n')
            append("A: ").append(turn.generated.take(turn.heardUntil)).append('\n')
        }
        if (summary.isNotBlank()) append("Summary: ").append(summary).append('\n')
    }

    companion object {
        fun decode(data: ByteArray): ArchiveThread {
            val json = JSONObject(data.decodeToString(throwOnInvalidSequence = true))
            require(json.get("version") == 1)
            val topicId = json.get("topicId") as String
            val list = json.getJSONArray("turns")
            val turns = List(list.length()) { index ->
                val item = list.getJSONObject(index)
                ArchivedTurn(
                    id = item.get("id") as String,
                    topicId = item.get("topicId") as String,
                    question = item.get("question") as String,
                    generated = item.get("generated") as String,
                    heardUntil = (item.get("heardUntil") as Number).toInt(),
                    created = (item.get("created") as Number).toLong(),
                    usedStep = item.optBoolean("usedStep"),
                    usedRecall = item.optBoolean("usedRecall"),
                )
            }
            fun strings(key: String): List<String> {
                val array = json.optJSONArray(key) ?: return emptyList()
                return List(array.length()) { array.getString(it) }
            }
            return ArchiveThread(
                topicId = topicId,
                turns = turns,
                summary = json.optString("summary"),
                index = strings("index"),
                grants = strings("grants"),
                jobs = strings("jobs"),
                retainUntil = json.optLong("retainUntil"),
            )
        }

        fun fromTurns(topicId: String, turns: List<Turn>, now: Long = System.currentTimeMillis()): ArchiveThread {
            val approved = turns.filterNot { it.privateTurn }
            return ArchiveThread(
                topicId = topicId,
                turns = approved.map {
                    ArchivedTurn(
                        topicId = topicId,
                        question = it.question,
                        generated = it.reply,
                        heardUntil = it.playedUntil,
                        created = now,
                        usedStep = it.usedStep,
                        usedRecall = it.usedRecall,
                    )
                },
                index = approved.flatMap { listOf(it.question, it.reply.take(it.playedUntil)) }
                    .flatMap { it.lowercase().split(Regex("\\W+")) }
                    .filter { it.length >= 3 }
                    .distinct(),
            )
        }
    }
}

interface ArchiveStore {
    suspend fun read(topicId: String): ArchiveThread?
    suspend fun write(thread: ArchiveThread)
    suspend fun delete(topicId: String)
    suspend fun topics(): List<String>
}

internal class MemoryArchive : ArchiveStore {
    private val data = mutableMapOf<String, ByteArray>()

    override suspend fun read(topicId: String) = data[topicId]?.let(ArchiveThread::decode)

    override suspend fun write(thread: ArchiveThread) {
        data[thread.topicId] = thread.encode()
    }

    override suspend fun delete(topicId: String) {
        data.remove(topicId)
    }

    override suspend fun topics() = data.keys.toList()

    fun raw(topicId: String) = data[topicId]
}
