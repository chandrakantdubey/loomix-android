package app.loomix

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

interface Speech {
    suspend fun transcribe(audio: ShortArray): String
    suspend fun synthesize(text: String, language: String, speed: Double): ByteArray
    /** Language Saaras heard in the latest clip, when known. */
    fun detectedLanguage(): String? = null
}

// Duration only. Callers must not log transcript, synthesis text, or audio bytes.
internal suspend fun <T> measureSpeech(clock: () -> Long, block: suspend () -> T): Pair<T, Long> {
    val started = clock()
    val value = block()
    return value to (clock() - started).coerceAtLeast(0L)
}

internal fun Profile.spokenText(text: String): String {
    if (name.isBlank() || pronunciation.isBlank()) return text
    val standalone = Regex("(?<![\\p{L}\\p{M}\\p{N}])" + Regex.escape(name) +
        "(?![\\p{L}\\p{M}\\p{N}])", RegexOption.IGNORE_CASE)
    return standalone.replace(text) { pronunciation }
}

internal fun speechSegments(reply: String, final: Boolean = true) = sequence {
    var remaining = reply.trimStart()
    while (remaining.isNotEmpty()) {
        val limit = minOf(remaining.length, 150)
        val end = remaining.take(limit)
        // Wait for the next character before committing a period split across deltas.
        val pause = (24 until limit).firstOrNull { i ->
            end[i] == '\n' || (end[i] in ".?!।" && remaining.getOrNull(i + 1)?.isWhitespace() == true)
        }
        val cut = when {
            pause != null -> pause + 1
            final && remaining.length <= limit -> limit
            remaining.length <= limit -> break
            end.lastIndexOf(' ') > 0 -> end.lastIndexOf(' ')
            end.last().isHighSurrogate() -> limit - 1
            else -> limit
        }
        yield(remaining.take(cut))
        remaining = remaining.drop(cut).trimStart()
    }
}

class SarvamSpeech(private val api: Sarvam) : Speech {
    override suspend fun transcribe(audio: ShortArray): String {
        val request = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("file", "turn.wav", wave(audio).toRequestBody("audio/wav".toMediaType()))
            .addFormDataPart("model", "saaras:v4")
            .addFormDataPart("mode", if (rehearsing) "verbatim" else "codemix")
            .addFormDataPart("language_code", "unknown")
            .apply { if (rehearsing) addFormDataPart("timestamp_granularity", "word") }
            .apply {
                val terms = api.keyterms.take(50)
                if (terms.isNotEmpty()) addFormDataPart("keyterms", org.json.JSONArray(terms).toString())
            }
            .build()
        val response = api.post("speech-to-text", request)
        api.lastLanguage = response.optString("language_code").takeIf { it.isNotBlank() && it != "null" }
        val transcript = response.optString("transcript").trim()
        if (rehearsing) response.optJSONArray("words")?.let { list ->
            val words = (0 until list.length()).mapNotNull { list.optJSONObject(it) }
            val begin = words.firstNotNullOfOrNull { it.optDouble("start").takeIf { v -> !v.isNaN() } }
            val end = words.lastOrNull { !it.optDouble("end").isNaN() }?.optDouble("end")
            api.stats.add(words.map { it.optString("text") }, if (begin != null && end != null) end - begin else 0.0)
        }
        return transcript
    }

    private val rehearsing get() = api.scenario != null

    override fun detectedLanguage() = api.lastLanguage

    override suspend fun synthesize(text: String, language: String, speed: Double): ByteArray =
        synthesize(text, language, speed, null)

    /** [speaker] overrides the saved voice, which is how a preview plays a voice before it is chosen. */
    suspend fun synthesize(text: String, language: String, speed: Double, speaker: String?): ByteArray {
        val json = JSONObject().put("text", text).put("language_code", language)
            .put("model", "bulbul:v4-flash").put("speaker", speaker ?: api.voices[language] ?: (Tongue.of(language) ?: Tongue.English).speaker)
            .put("speech_sample_rate", 16000).put("output_audio_codec", "linear16")
            .put("pace", speed)
        if (api.dictId.isNotBlank()) json.put("dict_id", api.dictId)
        val audio = api.post("text-to-speech", json.jsonBody()).optJSONArray("audios")
            ?.optString(0)?.takeIf { it.isNotBlank() } ?: throw ReplyFailure("No audio returned.")
        return Base64.getDecoder().decode(audio)
    }
}

internal fun wave(samples: ShortArray): ByteArray {
    val bytes = samples.size * 2
    val buffer = ByteBuffer.allocate(bytes + 44).order(ByteOrder.LITTLE_ENDIAN)
    buffer.put("RIFF".toByteArray()).putInt(bytes + 36).put("WAVEfmt ".toByteArray())
    buffer.putInt(16).putShort(1).putShort(1).putInt(16000).putInt(32000)
    buffer.putShort(2).putShort(16).put("data".toByteArray()).putInt(bytes)
    buffer.asShortBuffer().put(samples)
    return buffer.array()
}
