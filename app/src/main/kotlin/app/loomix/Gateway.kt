package app.loomix

import java.io.IOException
import java.net.Proxy
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

class Gateway(private val code: String) : Generator {
    private val client = OkHttpClient.Builder()
        .proxy(Proxy.NO_PROXY)
        .followRedirects(false)
        .retryOnConnectionFailure(false)
        .callTimeout(35, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    override suspend fun reply(name: String, history: List<Turn>, question: String): String =
        suspendCancellableCoroutine { continuation ->
            val call = client.newCall(request(name, history, question))
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    continuation.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    try {
                        val text = response.use {
                            val source = it.body?.source()
                            if (source != null && source.request(65537)) throw invalidReply()
                            readReply(it.code, source?.readUtf8().orEmpty())
                        }
                        continuation.resume(text)
                    } catch (error: IOException) {
                        continuation.resumeWithException(error)
                    }
                }
            })
        }

    internal fun request(name: String, history: List<Turn>, question: String): Request {
        val payload = gatewayPayload(name, history, question)
        return Request.Builder()
            .url("http://127.0.0.1:8787/reply")
            .header("Authorization", "Bearer $code")
            .post(payload.toString().toRequestBody("application/json".toMediaType()))
            .build()
    }
}

internal fun gatewayPayload(name: String, history: List<Turn>, question: String): JSONObject {
    val turns = JSONArray()
    history.forEach {
        turns.put(JSONObject().put("question", it.question).put("reply", it.reply))
    }
    return JSONObject().put("name", name).put("history", turns).put("question", question)
}

private fun invalidReply() = ReplyFailure("No usable reply came back. Try again.")

internal fun readReply(status: Int, body: String): String {
    when (status) {
        200 -> Unit
        401 -> throw ReplyFailure("Check the phone code or request a new one.")
        403 -> throw ReplyFailure("Sarvam denied access. Check the gateway key.")
        429 -> throw ReplyFailure("Request limit reached. Try again later.")
        504 -> throw ReplyFailure("The reply timed out. Try again.")
        else -> throw invalidReply()
    }
    val reply = try {
        JSONObject(body).opt("reply") as? String
    } catch (_: JSONException) {
        null
    }
    return reply?.trim()?.takeIf { it.isNotEmpty() } ?: throw invalidReply()
}
