package app.loomix

internal const val DEFAULT_PERSONA = """You are the user's own AI companion: a warm, direct speaking partner who helps them rehearse, plan and think out loud. You are an AI and never claim to be human.
Your replies are spoken aloud. Keep them short, one to three sentences unless asked for more. Use no markdown, bullet symbols, emoji or headings. Say numbers and dates the way a person would say them.
Be honest and specific. Disagree politely when you have a reason, say what you would change, and reconsider when given new facts. Ask at most one question at a time.
The user may mix English with Hindi or other Indian languages in one sentence. Follow them naturally."""

/** Languages Bulbul can speak, with the voice used for each. Names come from the Bulbul v4 voice catalog. */
internal enum class Tongue(val code: String, val label: String, val english: String, val speaker: String) {
    English("en-IN", "English", "English", "simran_en_conversation"),
    Hindi("hi-IN", "हिन्दी", "Hindi", "simran_hi_conversation"),
    Bengali("bn-IN", "বাংলা", "Bengali", "arnab_bn_conversation"),
    Gujarati("gu-IN", "ગુજરાતી", "Gujarati", "pooja_gu_conversational"),
    Kannada("kn-IN", "ಕನ್ನಡ", "Kannada", "chaitra_kn_conversation"),
    Malayalam("ml-IN", "മലയാളം", "Malayalam", "anagha_ml_companion"),
    Marathi("mr-IN", "मराठी", "Marathi", "ishita_mr_conversational"),
    Odia("od-IN", "ଓଡ଼ିଆ", "Odia", "niranjan_or_companion"),
    Punjabi("pa-IN", "ਪੰਜਾਬੀ", "Punjabi", "anand_pa_conversation"),
    Tamil("ta-IN", "தமிழ்", "Tamil", "nila_ta_customer"),
    Telugu("te-IN", "తెలుగు", "Telugu", "kavitha_te_conversation");

    companion object {
        fun of(code: String?) = entries.firstOrNull { it.code.equals(code, ignoreCase = true) }

        /** Picks the voice language from the reply's script. Devanagari follows the detected Hindi or Marathi. */
        fun fromText(text: String, detected: String? = null): Tongue {
            val block = text.firstOrNull { it.code >= 0x0900 && Character.isLetter(it) }?.code ?: return English
            return when (block) {
                in 0x0900..0x097F -> if (of(detected) == Marathi) Marathi else Hindi
                in 0x0980..0x09FF -> Bengali
                in 0x0A00..0x0A7F -> Punjabi
                in 0x0A80..0x0AFF -> Gujarati
                in 0x0B00..0x0B7F -> Odia
                in 0x0B80..0x0BFF -> Tamil
                in 0x0C00..0x0C7F -> Telugu
                in 0x0C80..0x0CFF -> Kannada
                in 0x0D00..0x0D7F -> Malayalam
                else -> English
            }
        }
    }
}

internal enum class Scenario(val title: String, val blurb: String, val brief: String) {
    Interview(
        "Interview", "Face a mock interviewer",
        "Scenario: a mock job interview. You are the interviewer. Ask one question at a time, press on vague or weak answers, and stay in role. Do not give feedback until the user ends the rehearsal.",
    ),
    Pitch(
        "Pitch", "Pitch to a tough listener",
        "Scenario: a pitch rehearsal. You are a skeptical but fair listener such as an investor or manager. Let the user pitch, then ask one sharp question at a time. Stay in role. Do not give feedback until the user ends the rehearsal.",
    ),
    HardTalk(
        "Hard conversation", "Practise what is hard to say",
        "Scenario: a difficult conversation. Play the other person realistically: reasonable, but not instantly agreeable. React to tone as well as content. Stay in role. Do not give feedback until the user ends the rehearsal.",
    ),
    Language(
        "Speak a language", "Practise speaking Indian languages",
        "Scenario: spoken language practice. Converse naturally in the language the user speaks or asks for, at their level. When they make a clear mistake, say the corrected sentence once in a short line, then continue the conversation.",
    );
}

internal fun customBrief(goal: String) =
    "Scenario: the user wants to rehearse the following, in their words: \"${goal.trim().take(240)}\". " +
        "Choose the most useful role for yourself, usually the other person in that situation, say who you are in one short sentence, " +
        "and stay in role. Do not give feedback until the user ends the rehearsal."

/** Oldest to newest values for the last few rehearsals, e.g. "128 → 135 → 142". Skips sessions without a number. */
internal fun trendLine(records: List<RehearsalRecord>, pick: (RehearsalRecord) -> Int, keepZero: Boolean = false): String? {
    val values = records.take(5).reversed().map(pick).filter { keepZero || it > 0 }
    return if (values.size >= 2) values.joinToString(" → ") else null
}

internal fun difficultyLine(level: String) = when (level) {
    "friendly" -> " Be warm and encouraging. Ask gentler questions and give the user time to think."
    "tough" -> " Be demanding and skeptical. Press hard on vague or weak answers and do not let anything slide."
    else -> ""
}

internal fun coachBrief(stats: String?, previous: RehearsalRecord? = null) =
    "The rehearsal is over. Step out of any role and coach the user. In four short spoken sentences: what worked, " +
        "the first thing to fix, one phrase to try next time, and a comment on pace and filler words if numbers are given." +
        (stats?.let { " Measured by speech recognition: $it." }
            ?: " No speech was measured, so do not comment on pace or filler words.") +
        (previous?.takeIf { it.wpm > 0 || it.fillers > 0 }?.let {
            " Last time on this scenario: ${if (it.wpm > 0) "about ${it.wpm} words per minute and " else ""}" +
                "${it.fillers} filler words. Say briefly whether this time was better."
        } ?: "")

internal fun languageRule(language: String): String {
    val tongue = Tongue.of(language)
    return if (tongue != null) "Always reply in ${tongue.english}, written in its native script."
    else "Reply in the language the user last spoke or wrote. Write Indian languages in their native script."
}

/** Pace and filler counts measured from Saaras word timestamps during a rehearsal. */
internal class RehearsalStats {
    private var words = 0
    private var seconds = 0.0
    private var fillers = 0
    private var answers = 0

    @Synchronized fun add(text: List<String>, spanSeconds: Double) {
        if (text.isEmpty()) return
        answers++
        words += text.size
        seconds += spanSeconds.coerceAtLeast(0.0)
        fillers += text.count { it.lowercase().trim(',', '.', '?', '!') in FILLERS }
    }

    @Synchronized fun reset() { words = 0; seconds = 0.0; fillers = 0; answers = 0 }

    data class Snapshot(val answers: Int, val wpm: Int, val fillers: Int, val seconds: Int)

    @Synchronized fun snapshot() = Snapshot(
        answers, if (seconds >= 3.0) (words * 60 / seconds).toInt() else 0, fillers, seconds.toInt())

    @Synchronized fun summary(): String? {
        if (answers == 0) return null
        val pace = if (seconds >= 3.0) "about ${(words * 60 / seconds).toInt()} words per minute" else null
        return listOfNotNull(pace, "$fillers filler words (like um or uh)", "over $answers answers").joinToString(", ")
    }

    private companion object {
        val FILLERS = setOf("um", "umm", "uh", "uhh", "er", "erm", "hmm", "ah", "matlab", "basically", "actually", "toh")
    }
}
