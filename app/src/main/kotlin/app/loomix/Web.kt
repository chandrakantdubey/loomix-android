package app.loomix

import java.io.IOException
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
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Fetches public web data for the information tools. Replaceable in tests. */
internal interface Fetcher {
    suspend fun get(url: String, headers: Map<String, String> = emptyMap()): String
    suspend fun post(url: String, json: String, headers: Map<String, String> = emptyMap()): String
}

/** Only public HTTPS addresses are allowed, never the phone's own network. */
internal fun safeUrl(url: String): Boolean {
    val parsed = url.toHttpUrlOrNull() ?: return false
    if (parsed.scheme != "https") return false
    val host = parsed.host.lowercase()
    if (host == "localhost" || host.endsWith(".local") || host.endsWith(".internal")) return false
    if (host.all { it.isDigit() || it == '.' } || host.contains(':')) return false
    return true
}


internal class Web : Fetcher {
    private val client = OkHttpClient.Builder()
        .followRedirects(true).followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .callTimeout(10, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .cookieJar(okhttp3.CookieJar.NO_COOKIES)
        .addNetworkInterceptor { chain ->
            // A redirect must not lead to the phone's own network.
            val address = chain.connection()?.route()?.socketAddress?.address
            if (address != null && (address.isLoopbackAddress || address.isSiteLocalAddress || address.isLinkLocalAddress)) {
                throw IOException("Blocked a private address.")
            }
            chain.proceed(chain.request())
        }
        .build()

    override suspend fun get(url: String, headers: Map<String, String>) = run(build(url, headers).get().build())

    override suspend fun post(url: String, json: String, headers: Map<String, String>) =
        run(build(url, headers).post(json.toRequestBody("application/json".toMediaType())).build())

    private fun build(url: String, headers: Map<String, String>): Request.Builder {
        if (!safeUrl(url)) throw ReplyFailure("That address can't be opened.")
        val builder = Request.Builder().url(url).header("User-Agent", "Loomix/1.3 (+https://github.com/chandrakantdubey/loomix-android)")
        headers.forEach { (k, v) -> builder.header(k, v) }
        return builder
    }

    private suspend fun run(request: Request): String = suspendCancellableCoroutine { result ->
        val call: Call = client.newCall(request)
        result.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) = result.resumeWithException(e)

            override fun onResponse(call: Call, response: Response) {
                try {
                    val text = response.use {
                        if (!it.isSuccessful) throw ReplyFailure("The lookup service answered ${it.code}.")
                        val source = it.body?.source() ?: throw IOException("Empty answer.")
                        if (source.request(MAX_BYTES + 1)) {
                            source.readUtf8(MAX_BYTES)
                        } else source.readUtf8()
                    }
                    result.resume(text)
                } catch (e: IOException) {
                    result.resumeWithException(e)
                }
            }
        })
    }

    companion object { const val MAX_BYTES = 1_500_000L }
}
