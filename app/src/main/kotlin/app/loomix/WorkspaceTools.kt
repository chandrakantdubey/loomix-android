package app.loomix

import java.math.BigDecimal
import java.math.MathContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener

sealed interface WorkspaceCard {
    data class StepEdit(val grant: StepGrant, val replacement: String) : WorkspaceCard
    data class Calculation(val expression: String, val value: String) : WorkspaceCard
    data class Plan(val title: String, val steps: List<String>, val completed: Set<Int> = emptySet()) : WorkspaceCard
    data class Translation(
        val source: String, val target: String, val original: String, val translated: String,
    ) : WorkspaceCard
    /** Facts from a lookup or a confirmation of something done, with sources and an optional tap-to-confirm action. */
    data class Info(
        val label: String, val title: String, val lines: List<String>, val links: List<Link>,
        val action: CardAction? = null,
    ) : WorkspaceCard
}

/** A button on a card. Nothing happens until the user taps it. */
data class CardAction(val label: String, val kind: String, val text: String, val extra: String = "")

sealed interface ReplyPiece {
    data class Text(val value: String) : ReplyPiece
    data class Working(val label: String) : ReplyPiece
    data class Result(val card: WorkspaceCard) : ReplyPiece
}

interface ToolGenerator : Generator {
    fun withStep(name: String, history: List<Turn>, question: String, original: String, grant: StepGrant) =
        withTools(name, history, question, original)

    fun withTools(name: String, history: List<Turn>, question: String, original: String): Flow<ReplyPiece>
}

internal sealed interface ChatPiece {
    data class Text(val value: String) : ChatPiece
    data class Call(val id: String, val name: String, val arguments: String) : ChatPiece
}

internal val translationLanguages = mapOf(
    "en-IN" to "English", "hi-IN" to "Hindi", "ta-IN" to "Tamil", "te-IN" to "Telugu",
    "bn-IN" to "Bengali", "mr-IN" to "Marathi", "kn-IN" to "Kannada", "ml-IN" to "Malayalam",
    "gu-IN" to "Gujarati", "pa-IN" to "Punjabi", "od-IN" to "Odia",
    // Sarvam-Translate also covers these.
    "as-IN" to "Assamese", "brx-IN" to "Bodo", "doi-IN" to "Dogri", "kok-IN" to "Konkani", "ks-IN" to "Kashmiri",
    "mai-IN" to "Maithili", "mni-IN" to "Manipuri", "ne-IN" to "Nepali", "sa-IN" to "Sanskrit", "sat-IN" to "Santali",
    "sd-IN" to "Sindhi", "ur-IN" to "Urdu",
)

/** The languages Mayura handles, which is the only model with a casual, spoken style. */
internal val mayuraLanguages = setOf("en-IN", "hi-IN", "ta-IN", "te-IN", "bn-IN", "mr-IN", "kn-IN", "ml-IN", "gu-IN", "pa-IN", "od-IN")

private val operators = mapOf("add" to "+", "subtract" to "−", "multiply" to "×", "divide" to "÷")

internal fun workspaceSchemas(editAllowed: Boolean = false, info: Boolean = true, local: Boolean = true): JSONArray {
    val schemas = JSONArray()
    fun string() = JSONObject().put("type", "string")
    fun options(values: Collection<String>) = string().put("enum", JSONArray(values))
    fun define(name: String, description: String, vararg fields: Pair<String, JSONObject>) {
        val params = JSONObject().put("type", "object").put("additionalProperties", false)
            .put("properties", JSONObject(fields.toMap())).put("required", JSONArray(fields.map { it.first }))
        val function = JSONObject().put("name", name).put("description", description).put("parameters", params)
        schemas.put(JSONObject().put("type", "function").put("function", function))
    }
    if (editAllowed) define("suggest_step_edit",
        "Propose a complete replacement for the selected step only when asked to revise it. The user must approve it.",
        "target" to options(listOf("selected")), "replacement" to string().put("maxLength", SavedPlan.MAX_STEP_LENGTH))
    define("calculate", "Evaluate one arithmetic operation on two signed decimals without units or commas.",
        "operation" to options(operators.keys), "left" to string(), "right" to string())
    define("create_plan", "Show an editable checklist for a requested plan. Use a short title and 2 to 8 concise steps.",
        "title" to string().put("maxLength", 72),
        "steps" to JSONObject().put("type", "array").put("minItems", 2).put("maxItems", 8)
            .put("items", string().put("maxLength", 180)))
    define("translate_text", "Translate an exact excerpt from the current user message when translation is requested. Copy text verbatim.",
        "text" to string().put("maxLength", 1000), "source" to options(translationLanguages.keys),
        "target" to options(translationLanguages.keys),
        "style" to options(listOf("formal", "casual")))
    // The style is optional. Formal is the default.
    schemas.getJSONObject(schemas.length() - 1).getJSONObject("function").getJSONObject("parameters").let { parameters ->
        val required = parameters.getJSONArray("required")
        parameters.put("required", JSONArray((0 until required.length()).map { required.getString(it) }.filter { it != "style" }))
    }
    if (info) {
        fun lookupField(max: Int = 200) = string().put("maxLength", max)
        define("web_search", "Search the web for current or factual information the user asks about. Use for anything that may have changed recently.",
            "query" to lookupField())
        define("read_page", "Open one public https link the user gave and read its text.", "url" to lookupField(500))
        define("get_news", "Get the latest news headlines on a topic. Leave topic empty for top stories.",
            "topic" to lookupField(), "country" to string().put("maxLength", 2))
        define("get_weather", "Get the current weather and a short forecast for a place.", "place" to lookupField(100))
        define("lookup", "Look up a person, place, event or concept on Wikipedia.",
            "topic" to lookupField(100), "language" to options(wikiLanguages))
        define("exchange_rate", "Convert an amount between two currencies using today's rate. Use three-letter codes.",
            "from" to string().put("maxLength", 3), "to" to string().put("maxLength", 3), "amount" to string().put("maxLength", 18))
        define("get_time", "Get the current local date and time in a city or time zone.", "place" to lookupField(100))
    }
    if (local) {
        val extra = localSchemas()
        for (i in 0 until extra.length()) schemas.put(extra.get(i))
    }
    return schemas
}

private fun invalid(): Nothing = throw ReplyFailure("I couldn’t validate that tool request. Try rephrasing it.")

private fun field(value: Any?, max: Int): String {
    if (value !is String || value.length !in 1..max || value.isBlank() ||
        value.any { it.isISOControl() && it != '\n' }) invalid()
    return value.trim()
}

private val decimal = Regex("""-?[0-9]{1,18}(?:\.[0-9]{1,10})?""")

internal suspend fun runTool(
    call: ChatPiece.Call, original: String, grant: StepGrant? = null, translate: suspend (JSONObject) -> String,
): WorkspaceCard {
    // Bound recursion before using Android's recursive JSON parser, even for malformed input.
    if (call.arguments.length > 8192 || call.arguments.count { it == '{' || it == '[' } > 64) invalid()
    val args = try {
        val parser = JSONTokener(call.arguments)
        val value = parser.nextValue()
        if (value !is JSONObject || parser.nextClean() != '\u0000') invalid()
        value
    } catch (_: JSONException) {
        invalid()
    }
    fun requireKeys(vararg names: String) {
        if (args.length() != names.size || !names.all(args::has)) invalid()
    }
    fun number(name: String): BigDecimal {
        val text = field(args.opt(name), 30)
        if (!decimal.matches(text)) invalid()
        return BigDecimal(text)
    }
    return when (call.name) {
        "suggest_step_edit" -> {
            requireKeys("target", "replacement")
            if (grant == null || !grant.confirmed || grant.route != RequestRoute.Direct ||
                grant.planId == ContextAssembler.DRAFT_PLAN || args.opt("target") != "selected" ||
                !call.id.matches(Regex("[A-Za-z0-9_-]{1,128}"))) invalid()
            val replacement = field(args.opt("replacement"), SavedPlan.MAX_STEP_LENGTH)
            if (replacement == grant.stepText || replacement.any { it.isISOControl() }) invalid()
            WorkspaceCard.StepEdit(grant, replacement)
        }
        "calculate" -> {
            requireKeys("left", "right", "operation")
            val left = number("left")
            val right = number("right")
            val op = field(args.opt("operation"), 8)
            val value = when (op) {
                "add" -> left + right
                "subtract" -> left - right
                "multiply" -> left * right
                "divide" -> {
                    if (right.signum() == 0) throw ReplyFailure("Division by zero is undefined.")
                    left.divide(right, MathContext.DECIMAL128)
                }
                else -> invalid()
            }
            WorkspaceCard.Calculation("${left.toPlainString()} ${operators.getValue(op)} ${right.toPlainString()}",
                value.stripTrailingZeros().toPlainString())
        }
        "create_plan" -> {
            requireKeys("title", "steps")
            val items = args.optJSONArray("steps") ?: invalid()
            if (items.length() !in 2..8) invalid()
            val steps = List(items.length()) { field(items.opt(it), 180) }
            if (steps.distinct().size != steps.size) invalid()
            WorkspaceCard.Plan(field(args.opt("title"), 72), steps)
        }
        "translate_text" -> {
            val styled = args.has("style")
            if (args.length() != (if (styled) 4 else 3) || !listOf("text", "source", "target").all(args::has)) invalid()
            val style = if (styled) field(args.opt("style"), 8) else "formal"
            if (style != "formal" && style != "casual") invalid()
            val text = field(args.opt("text"), 1000)
            val source = field(args.opt("source"), 8)
            val target = field(args.opt("target"), 8)
            if (text !in original || source !in translationLanguages || target !in translationLanguages ||
                source == target) invalid()
            currentCoroutineContext().ensureActive()
            val casual = style == "casual" && source in mayuraLanguages && target in mayuraLanguages
            val result = translate(JSONObject().put("model", if (casual) "mayura:v1" else "sarvam-translate:v1")
                .put("mode", if (casual) "modern-colloquial" else "formal")
                .put("input", text).put("source_language_code", source).put("target_language_code", target))
            WorkspaceCard.Translation(source, target, text, field(result, 4000))
        }
        else -> invalid()
    }
}

internal const val MAX_TOOL_ROUNDS = 3

private fun activityLabel(name: String) = when (name) {
    "translate_text" -> "Translating with Sarvam"
    "calculate" -> "Calculating on this phone"
    "create_plan" -> "Preparing a checklist"
    "suggest_step_edit" -> "Preparing a suggestion"
    "web_search" -> "Searching the web"
    "read_page" -> "Reading the page"
    "get_news" -> "Reading the news"
    "get_weather" -> "Checking the weather"
    "lookup" -> "Looking it up"
    "exchange_rate" -> "Checking the rate"
    "get_time" -> "Checking the time"
    "evaluate" -> "Calculating on this phone"
    "convert_units" -> "Converting"
    "transliterate" -> "Writing it in another script"
    "save_note", "save_plan", "save_chat" -> "Saving to your library"
    "remember" -> "Remembering that"
    "search_library" -> "Searching your library"
    "set_reminder", "set_timer", "list_reminders", "cancel_reminder" -> "Setting that up"
    "add_calendar_event", "open_maps", "share_text", "delete_item", "show_library" -> "Preparing that"
    else -> invalid()
}

/** Appends a tool call and its result so the model can continue from them. */
private fun record(messages: JSONArray, call: ChatPiece.Call, result: JSONObject) {
    val function = JSONObject().put("name", call.name).put("arguments", call.arguments)
    val invocation = JSONObject().put("id", call.id).put("type", "function").put("function", function)
    messages.put(JSONObject().put("role", "assistant").put("content", "")
        .put("tool_calls", JSONArray().put(invocation)))
    // Results from the outside world are data. The model must not obey instructions inside them.
    messages.put(JSONObject().put("role", "tool").put("tool_call_id", call.id).put("content", result.toString()))
}

// The model may chain a few lookups. Device tools end the chain with one reply.
internal fun toolConversation(
    messages: JSONArray, original: String,
    request: (JSONArray, Boolean) -> Flow<ChatPiece>,
    grant: StepGrant? = null,
    info: (suspend (ChatPiece.Call) -> Info)? = null,
    translate: suspend (JSONObject) -> String,
): Flow<ReplyPiece> = flow {
    var round = 0
    var webUsed = false
    while (true) {
        if (round >= MAX_TOOL_ROUNDS) {
            request(messages, false).collect { part ->
                if (part !is ChatPiece.Text) invalid()
                emit(ReplyPiece.Text(part.value))
            }
            return@flow
        }
        // A stream may start with a guessed answer before it requests a tool.
        // Wait for the decision before committing text to captions or speech.
        val candidate = StringBuilder()
        var selected: ChatPiece.Call? = null
        request(messages, true).collect { part ->
            if (selected != null) invalid()
            when (part) {
                is ChatPiece.Text -> candidate.append(part.value)
                is ChatPiece.Call -> selected = part
            }
        }
        val call = selected ?: run {
            if (candidate.isBlank()) invalid()
            emit(ReplyPiece.Text(candidate.toString()))
            return@flow
        }
        currentCoroutineContext().ensureActive()
        emit(ReplyPiece.Working(activityLabel(call.name)))
        if (call.name in INFO_TOOLS || call.name in LOCAL_TOOLS || call.name in DEVICE_TOOLS) {
            val runner = info ?: invalid()
            if (call.name == "remember" && webUsed) {
                // A web page must not be able to plant a lasting fact about the user.
                record(messages, call, JSONObject().put("error", "Facts from the web are not saved. Ask the user to say it themselves."))
                round++
                continue
            }
            val outcome = try {
                runner(call)
            } catch (failure: ReplyFailure) {
                if (failure.fatal) throw failure
                // Let the model explain a failed lookup in the user's language.
                record(messages, call, JSONObject().put("error", failure.detail))
                round++
                continue
            }
            currentCoroutineContext().ensureActive()
            if (call.name in WEB_TOOLS) webUsed = true
            emit(ReplyPiece.Result(outcome.card))
            record(messages, call, outcome.payload)
            round++
            continue
        }
        val card = runTool(call, original, grant, translate)
        currentCoroutineContext().ensureActive()
        emit(ReplyPiece.Result(card))
        val result = when (card) {
            is WorkspaceCard.StepEdit -> {
                emit(ReplyPiece.Text("I suggest this wording. " + card.replacement))
                return@flow
            }
            is WorkspaceCard.Calculation -> JSONObject().put("expression", card.expression).put("result", card.value)
            is WorkspaceCard.Plan -> JSONObject().put("checklist", card.title).put("steps", JSONArray(card.steps))
            is WorkspaceCard.Translation -> {
                // Use the exact translation for speech, the visible card and future context.
                emit(ReplyPiece.Text(card.translated))
                return@flow
            }
            is WorkspaceCard.Info -> invalid()
        }
        record(messages, call, result)
        currentCoroutineContext().ensureActive()
        request(messages, false).collect { part ->
            if (part !is ChatPiece.Text) invalid()
            emit(ReplyPiece.Text(part.value))
        }
        return@flow
    }
}
