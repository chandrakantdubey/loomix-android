package app.loomix

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

/** Conversational Bulbul v4 Flash voices for each language, taken from Sarvam's published catalog. */
internal val voiceOptions: Map<String, List<String>> = mapOf(
    "en-IN" to listOf("simran_en_conversation", "deven_en_conversation", "aparna_en_companion", "dev_en_conversational", "sophia_en_conversational"),
    "hi-IN" to listOf("simran_hi_conversation", "ritu_hi_conversation", "kabir_hi_conversational", "rahul_hi_conversational", "shalini_hi_companion", "sarika_hi_conversation"),
    "bn-IN" to listOf("arnab_bn_conversation", "roopa_bn_conversational"),
    "gu-IN" to listOf("pooja_gu_conversational", "bhavik_gu_conversation"),
    "kn-IN" to listOf("chaitra_kn_conversation", "chetan_kn_conversation"),
    "ml-IN" to listOf("anagha_ml_companion", "midhun_ml_companion", "nimisha_ml_companion"),
    "mr-IN" to listOf("ishita_mr_conversational", "nilesh_mr_conversation"),
    "od-IN" to listOf("niranjan_or_companion", "rashmita_or_companion"),
    "pa-IN" to listOf("anand_pa_conversation"),
    "ta-IN" to listOf("nila_ta_customer", "arun_ta_customer", "thenmozhi_ta_customer"),
    "te-IN" to listOf("kavitha_te_conversation", "pooja_te_conversation", "charan_te_companion", "sravani_te_companion"),
)

internal val previewLines = mapOf(
    "en-IN" to "Hi, I'm your companion. How does this voice sound?",
    "hi-IN" to "नमस्ते, मैं आपका साथी हूँ। यह आवाज़ कैसी लगी?",
    "bn-IN" to "নমস্কার, আমি আপনার সঙ্গী। এই কণ্ঠস্বর কেমন লাগছে?",
    "gu-IN" to "નમસ્તે, હું તમારો સાથી છું. આ અવાજ કેવો લાગ્યો?",
    "kn-IN" to "ನಮಸ್ಕಾರ, ನಾನು ನಿಮ್ಮ ಸಂಗಾತಿ. ಈ ಧ್ವನಿ ಹೇಗಿದೆ?",
    "ml-IN" to "നമസ്കാരം, ഞാൻ നിങ്ങളുടെ കൂട്ടുകാരനാണ്. ഈ ശബ്ദം എങ്ങനെയുണ്ട്?",
    "mr-IN" to "नमस्कार, मी तुमचा सोबती आहे. हा आवाज कसा वाटला?",
    "od-IN" to "ନମସ୍କାର, ମୁଁ ଆପଣଙ୍କ ସାଥୀ। ଏହି ସ୍ୱର କେମିତି ଲାଗୁଛି?",
    "pa-IN" to "ਸਤ ਸ੍ਰੀ ਅਕਾਲ, ਮੈਂ ਤੁਹਾਡਾ ਸਾਥੀ ਹਾਂ। ਇਹ ਆਵਾਜ਼ ਕਿਵੇਂ ਲੱਗੀ?",
    "ta-IN" to "வணக்கம், நான் உங்கள் துணை. இந்தக் குரல் எப்படி இருக்கிறது?",
    "te-IN" to "నమస్కారం, నేను మీ తోడు. ఈ గొంతు ఎలా ఉంది?",
)

/** The saved choices are only used when they are voices we know, so a bad value can't pick an arbitrary speaker. */
internal fun parseVoices(json: String): Map<String, String> = runCatching {
    val o = JSONObject(json)
    o.keys().asSequence().associateWith { o.getString(it) }.filter { (language, voice) -> voiceOptions[language]?.contains(voice) == true }
}.getOrDefault(emptyMap())

internal fun voicesJson(map: Map<String, String>) = JSONObject(map).toString()

/** "simran_hi_conversation" becomes "Simran, conversation". */
internal fun voiceLabel(id: String): String {
    val parts = id.split("_")
    return parts.first().replaceFirstChar(Char::uppercase) + (parts.getOrNull(2)?.let { ", $it" } ?: "")
}

/** Makes the companion's name sound right using Sarvam's Pronunciation Dictionary instead of editing the text. */
internal object PronunciationDictionary {
    fun file(name: String, spoken: String): String {
        val blocks = JSONObject()
        Tongue.entries.forEach { blocks.put(it.code, JSONObject().put(name, spoken)) }
        return JSONObject().put("pronunciations", blocks).toString()
    }

    fun fingerprint(name: String, spoken: String) = "$name|$spoken"

    /** Creates the dictionary, or updates the one we already made, and returns its id. */
    suspend fun sync(api: Sarvam, existingId: String, name: String, spoken: String): String {
        fun form() = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("file", "pronunciations.json", file(name, spoken).toRequestBody("application/json".toMediaType())).build()
        if (existingId.matches(ID)) {
            try {
                api.send("PUT", "text-to-speech/pronunciation-dictionary?dict_id=$existingId", form())
                return existingId
            } catch (failure: ReplyFailure) {
                if (failure.fatal) throw failure
                // The old dictionary may be gone. Make a new one.
            }
        }
        return api.send("POST", "text-to-speech/pronunciation-dictionary", form()).optString("dictionary_id")
            .takeIf { it.matches(ID) } ?: throw ReplyFailure("Sarvam didn't save the pronunciation.")
    }

    private val ID = Regex("p_[0-9a-f]{8}")
}

/** Plays a short clip of linear 16-bit, 16 kHz speech, for hearing a voice before choosing it. */
internal object VoicePreview {
    private var track: AudioTrack? = null
    private val handler = Handler(Looper.getMainLooper())

    @Synchronized
    fun play(pcm: ByteArray) {
        stop()
        if (pcm.size < 2) return
        val next = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(16000).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setBufferSizeInBytes(pcm.size).setTransferMode(AudioTrack.MODE_STATIC).build()
        next.write(pcm, 0, pcm.size)
        next.play()
        track = next
        handler.postDelayed({ synchronized(this) { if (track === next) stop() } }, pcm.size / 32L + 400L)
    }

    @Synchronized
    fun stop() {
        track?.let { runCatching { it.stop() }; it.release() }
        track = null
    }
}
