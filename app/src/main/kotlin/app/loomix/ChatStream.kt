package app.loomix

import java.io.EOFException
import okio.BufferedSource
import org.json.JSONException
import org.json.JSONObject

private fun badStream() = ReplyFailure("Sarvam returned an incomplete or unreadable reply.")

// Sarvam V2 sends one JSON object per data line. Never forward reasoning or tool fields.
internal fun readChatStream(
    source: BufferedSource, allowTools: Boolean = false, emit: (String) -> Boolean,
): ChatPiece.Call? {
    var id: String? = null
    var name: String? = null
    val arguments = StringBuilder()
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
                if (!finished) throw badStream()
                if (id != null) return ChatPiece.Call(id!!, name ?: throw badStream(), arguments.toString())
                if (!content) throw badStream()
                return null
            }
            if (data.count { it == '{' || it == '[' } > 128) throw badStream()
            val message = JSONObject(data)
            if (message.has("error")) throw badStream()
            val choices = message.getJSONArray("choices")
            if (choices.length() == 0) return@repeat
            if (choices.length() != 1 || finished) throw badStream()
            val choice = choices.getJSONObject(0)
            if (choice.optInt("index", 0) != 0) throw badStream()
            val delta = choice.getJSONObject("delta")
            if (!delta.isNull("function_call")) throw badStream()
            if (!delta.isNull("tool_calls")) {
                val calls = delta.getJSONArray("tool_calls")
                if (!allowTools || calls.length() != 1) throw badStream()
                val call = calls.getJSONObject(0)
                if (call.get("index") != 0) throw badStream()
                val fn = call.getJSONObject("function")
                if (id == null) {
                    if (call.getString("type") != "function") throw badStream()
                    id = (call.opt("id") as? String)?.takeIf { it.matches(Regex("[A-Za-z0-9_-]{1,128}")) }
                        ?: throw badStream()
                    name = fn.getString("name")
                } else if (!call.isNull("id") || !call.isNull("type") || !fn.isNull("name")) throw badStream()
                if (!fn.isNull("arguments")) arguments.append(fn.get("arguments") as? String ?: throw badStream())
                if (arguments.length > 8192) throw badStream()
            }
            if (!choice.isNull("finish_reason")) {
                val expected = if (id == null) "stop" else "tool_calls"
                if (choice.getString("finish_reason") != expected) throw badStream()
                finished = true
            }
            if (!delta.isNull("content")) {
                val text = delta.get("content") as? String ?: throw badStream()
                if (id != null && text.isNotBlank()) throw badStream()
                size += text.length
                if (size > 16384) throw badStream()
                if (text.isNotBlank()) content = true
                if (text.isNotEmpty() && !emit(text)) return null
            }
        }
        throw badStream()
    } catch (_: EOFException) {
        throw badStream()
    } catch (_: JSONException) {
        throw badStream()
    }
}
