package app.loomix

import java.io.EOFException
import okio.BufferedSource
import org.json.JSONException
import org.json.JSONObject

private fun badStream() = ReplyFailure("Sarvam returned an incomplete or unreadable reply.")

// Sarvam V2 sends one JSON object per data line. Never forward reasoning or tool fields.
internal fun readChatStream(source: BufferedSource, emit: (String) -> Boolean) {
    var size = 0
    var content = false
    var finished = false
    try {
        repeat(4096) {
            val line = source.readUtf8LineStrict(65536)
            if (line.isBlank() || line.startsWith(':')) return@repeat
            if (!line.startsWith("data:")) throw badStream()
            val data = line.substring(5).trim()
            if (data == "[DONE]") {
                if (!finished || !content) throw badStream()
                return
            }
            val message = JSONObject(data)
            if (message.has("error")) throw badStream()
            val choices = message.getJSONArray("choices")
            if (choices.length() == 0) return@repeat
            if (choices.length() != 1 || finished) throw badStream()
            val choice = choices.getJSONObject(0)
            if (choice.optInt("index", 0) != 0) throw badStream()
            val delta = choice.getJSONObject("delta")
            if (!delta.isNull("tool_calls") || !delta.isNull("function_call")) throw badStream()
            if (!choice.isNull("finish_reason")) {
                if (choice.getString("finish_reason") != "stop") throw badStream()
                finished = true
            }
            if (!delta.isNull("content")) {
                val text = delta.get("content") as? String ?: throw badStream()
                size += text.length
                if (size > 16384) throw badStream()
                if (text.isNotBlank()) content = true
                if (text.isNotEmpty() && !emit(text)) return
            }
        }
        throw badStream()
    } catch (_: EOFException) {
        throw badStream()
    } catch (_: JSONException) {
        throw badStream()
    }
}
