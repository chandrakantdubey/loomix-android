package app.loomix

import kotlinx.coroutines.delay
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

/** Reads a CV, job description or other document with Sarvam Vision, so a rehearsal can use it. */
internal class DocumentAi(private val api: Sarvam) {
    suspend fun read(name: String, mime: String, bytes: ByteArray, language: String): String {
        if (bytes.isEmpty()) throw ReplyFailure("That file is empty.")
        if (bytes.size > MAX_BYTES) throw ReplyFailure("That file is too large. Try one under 8 MB.")
        val form = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("file", cleanName(name), bytes.toRequestBody(mime.toMediaTypeOrNull()))
            .addFormDataPart("language", language)
            .addFormDataPart("output_format", "json")
            .build()
        val job = api.send("POST", "doc-ai/v1/job/parse", form).optString("job_id")
            .takeIf { it.matches(Regex("[A-Za-z0-9-]{8,64}")) } ?: throw ReplyFailure("Sarvam didn't start reading the document.")
        var status = "pending"
        repeat(POLLS) {
            status = api.send("GET", "doc-ai/v1/job/$job/status").optString("status")
            if (status in TERMINAL) return@repeat
            delay(POLL_MS)
        }
        if (status != "completed" && status != "partially_completed") {
            throw ReplyFailure(if (status in TERMINAL) "Sarvam couldn't read that document." else "Reading the document took too long.")
        }
        return text(api.send("GET", "doc-ai/v1/job/$job/results"))
            .ifBlank { throw ReplyFailure("I couldn't find any text in that document.") }
    }

    companion object {
        const val MAX_BYTES = 8 * 1024 * 1024
        const val MAX_TEXT = 12_000
        private const val POLLS = 40
        private const val POLL_MS = 1500L
        private val TERMINAL = setOf("completed", "partially_completed", "failed", "rejected")

        fun cleanName(name: String) = name.substringAfterLast('/').filter { !it.isISOControl() }.take(60).ifBlank { "document" }

        /** Joins the text blocks of every page in reading order. */
        fun text(results: JSONObject): String {
            val out = StringBuilder()
            val documents = results.optJSONArray("documents") ?: return ""
            for (d in 0 until documents.length()) {
                val pages = documents.optJSONObject(d)?.optJSONArray("pages") ?: continue
                for (p in 0 until pages.length()) {
                    val blocks = pages.optJSONObject(p)?.optJSONArray("blocks") ?: continue
                    val sorted = (0 until blocks.length()).mapNotNull { blocks.optJSONObject(it) }
                        .sortedBy { it.optInt("reading_order", Int.MAX_VALUE) }
                    for (block in sorted) {
                        val line = block.optString("text").trim()
                        if (line.isNotEmpty()) out.append(line).append('\n')
                    }
                    out.append('\n')
                }
            }
            return out.toString().trim().take(MAX_TEXT)
        }
    }
}
