package app.loomix

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

class Sarvam(private val key: String, private val persona: String) : Generator {
    private val client = OkHttpClient.Builder()
        .followRedirects(false)
        .retryOnConnectionFailure(false)
        .callTimeout(40, TimeUnit.SECONDS)
        .readTimeout(35, TimeUnit.SECONDS)
        .build()

    override suspend fun reply(name: String, history: List<Turn>, question: String): String {
        val messages = JSONArray()
        fun add(role: String, text: String) {
            messages.put(JSONObject().put("role", role).put("content", text))
        }
        add("system", persona + "\n" + JSONObject().put("name", name))
        history.forEach {
            add("user", it.question)
            add("assistant", it.reply)
        }
        add("user", question)
        val response = post("v2/chat/completions", JSONObject()
            .put("model", "sarvam-105b-conversations").put("messages", messages)
            .put("max_tokens", 512).put("reasoning_effort", JSONObject.NULL)
            .put("stream", false).jsonBody())
        val answer = response.optJSONArray("choices")?.optJSONObject(0)
            ?.optJSONObject("message")?.opt("content") as? String
        return answer?.trim()?.takeIf { it.isNotEmpty() }
            ?: throw ReplyFailure("Sarvam returned an empty reply.")
    }

    internal suspend fun post(path: String, body: RequestBody): JSONObject =
        suspendCancellableCoroutine { result ->
            val request = Request.Builder().url("https://api.sarvam.ai/$path")
                .header("api-subscription-key", key).post(body).build()
            val call = client.newCall(request)
            result.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) = result.resumeWithException(e)

                override fun onResponse(call: Call, response: Response) {
                    try {
                        val data = response.use {
                            when (it.code) {
                                200 -> Unit
                                401, 403 -> throw ReplyFailure("Sarvam denied access. Check your key.")
                                429 -> throw ReplyFailure("Sarvam request limit reached.")
                                else -> throw ReplyFailure("Sarvam could not complete this request (${it.code}).")
                            }
                            val source = it.body?.source() ?: throw IOException()
                            if (source.request(8_388_609)) throw ReplyFailure("Response too large.")
                            JSONObject(source.readUtf8())
                        }
                        result.resume(data)
                    } catch (_: JSONException) {
                        result.resumeWithException(ReplyFailure("Unreadable response from Sarvam."))
                    } catch (e: IOException) {
                        result.resumeWithException(e)
                    }
                }
            })
        }
}

internal fun JSONObject.jsonBody() = toString().toRequestBody("application/json".toMediaType())
