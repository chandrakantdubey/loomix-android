package app.loomix

internal const val REQUEST_CHAR_LIMIT = 1200
internal const val HISTORY_LIMIT = 3
internal const val CLOUD_OUTPUT_TOKENS = 512
internal const val LOCAL_OUTPUT_TOKENS = 192

enum class RequestRoute { Off, Local, Gateway, Direct }

data class OmittedField(val field: String, val reason: String)

data class StepGrant(
    val topicId: String,
    val planId: String,
    val revision: Int,
    val stepId: String,
    val stepText: String,
    val completed: Int,
    val total: Int,
    val route: RequestRoute,
    val confirmed: Boolean = false,
) {
    val excerpt: String
        get() = "Selected step — $stepText\nProgress — $completed of $total done"
}

data class RequestSnapshot(
    val profileId: String,
    val topicId: String,
    val route: RequestRoute,
    val name: String,
    val history: List<Turn>,
    val question: String,
    val original: String,
    val note: String?,
    val excerpt: String?,
    val omitted: List<OmittedField>,
    val outputTokens: Int,
    val overflow: String? = null,
    val retryWithoutHistory: Boolean = false,
    val style: String? = null,
    val resumed: Boolean = false,
) {
    fun userFields(): List<String> = buildList {
        add(name)
        style?.let(::add)
        note?.let(::add)
        excerpt?.let(::add)
        history.forEach {
            add(it.question)
            add(it.reply)
        }
        add(original)
    }

    fun inspectLines(): List<String> = buildList {
        add("Companion · ${name.ifEmpty { "Unnamed" }}")
        style?.let { add("Reply style · $it") }
        add("Note · " + (note ?: "Excluded"))
        excerpt?.let { add(it) } ?: add("Plan · Not shared")
        if (resumed) add("One selected exchange · next message only")
        history.forEach {
            add(it.question)
            add(it.reply)
        }
        add("Message · ${original.ifBlank { "No draft" }}")
        if (retryWithoutHistory) add("Retry · History omitted")
        add("Reply budget · $outputTokens tokens")
        omitted.forEach { add("Omitted · ${it.field}: ${it.reason}") }
    }
}

internal object ContextAssembler {
    fun route(state: ConversationState): RequestRoute = when {
        state.local != null -> RequestRoute.Local
        state.direct -> RequestRoute.Direct
        state.assisted -> RequestRoute.Gateway
        else -> RequestRoute.Off
    }

    fun allowsNetwork(state: ConversationState) = state.local == null && state.assisted

    fun requireDispatch(state: ConversationState, provider: Generator) {
        if (state.local != null) {
            if (provider is Gateway || provider is Sarvam) {
                throw ReplyFailure("Cloud is off. This request stays on this phone.")
            }
            return
        }
        if (!state.assisted) throw ReplyFailure("Choose a reply provider.")
        if (provider is LocalModel) throw ReplyFailure("Choose a reply provider.")
    }

    fun grantIsLive(state: ConversationState, grant: StepGrant?, now: Long = System.currentTimeMillis()): Boolean {
        val live = grant ?: return false
        if (!live.confirmed) return false
        if (live.topicId != state.topic.id) return false
        if (route(state) != live.route || live.route == RequestRoute.Off) return false
        if (!state.topic.valid(now)) return false
        val plan = state.confirmed.topics.firstOrNull { it.id == live.topicId }?.plan
        if (live.planId == DRAFT_PLAN) {
            return live.stepText.isNotBlank()
        }
        return plan != null && plan.id == live.planId && plan.revision == live.revision &&
            plan.steps.any { it.id == live.stepId && it.text == live.stepText }
    }

    fun assemble(
        state: ConversationState,
        question: String,
        now: Long = System.currentTimeMillis(),
        retryWithoutHistory: Boolean = false,
    ): RequestSnapshot {
        val omitted = mutableListOf<OmittedField>()
        val route = route(state)
        val topic = state.topic
        omitted += OmittedField("Topic title", "Topic titles stay on this phone.")
        omitted += OmittedField("Saved plan", "Plans stay local unless you approve one step.")
        if (state.draft.isNotBlank() && state.draft.trim() != question) {
            omitted += OmittedField("Draft", "Unsent drafts stay local.")
        }
        if (state.turns.any { it.workspace != null }) {
            omitted += OmittedField("Workspace cards", "Structured cards stay out of later history.")
        }
        if (state.turns.any { it.playedUntil == 0 }) {
            omitted += OmittedField("Unheard reply", "Fully unheard speech does not enter later history.")
        }
        if (state.turns.any { it.playedUntil in 1 until it.reply.length }) {
            omitted += OmittedField("Unplayed speech", "Only heard text can enter later history.")
        }
        if (state.recall == null && state.turns.size > state.contextStart + HISTORY_LIMIT) {
            omitted += OmittedField("Earlier turns", "Only the last three eligible exchanges leave.")
        }
        if (state.recall == null && state.contextStart > 0) {
            omitted += OmittedField("Fenced history", "A topic, provider or sharing change ended earlier context.")
        }
        if (state.recall == null && state.archiveTurns.isNotEmpty() && state.contextStart >= state.archiveTurns.size) {
            omitted += OmittedField("Retained conversation", "Opening a saved thread does not send it.")
        }

        val selection = state.recall
        val resumed = selection != null && selection.valid(state, now) && !retryWithoutHistory
        val history = if (selection != null) {
            omitted += OmittedField("Other exchanges", "Only the reviewed excerpt is selected.")
            if (resumed) listOf(selection.exchange) else emptyList()
        } else if (retryWithoutHistory || !topic.valid(now)) {
            if (!topic.valid(now) && state.turns.isNotEmpty()) {
                omitted += OmittedField("History", "The note expired, so earlier turns stay out.")
            }
            if (retryWithoutHistory && state.turns.isNotEmpty()) {
                omitted += OmittedField("History", "The local retry omitted earlier turns.")
            }
            emptyList()
        } else {
            state.turns.drop(state.contextStart).takeLast(HISTORY_LIMIT).mapNotNull(Turn::forContext)
        }

        val noteAllowed = topic.note.isNotBlank() && topic.valid(now) &&
            (route == RequestRoute.Local || state.shareNote)
        val note = if (noteAllowed) topic.note else null
        if (topic.note.isNotBlank() && note == null) {
            omitted += OmittedField(
                "Saved note",
                when {
                    !topic.valid(now) -> "The note expired."
                    route != RequestRoute.Local && !state.shareNote -> "Cloud requests need a separate share."
                    else -> "The note is unavailable."
                },
            )
        }

        val grant = state.stepGrant
        val excerpt = if (grantIsLive(state, grant, now)) grant!!.excerpt else null
        if (grant != null && excerpt == null) {
            omitted += OmittedField("Selected step", "The step grant is no longer valid.")
        }

        val style = state.confirmed.topics.firstOrNull { it.id == topic.id }
            ?.replyStyle?.takeIf { it == topic.replyStyle }?.instruction
        val parts = buildList {
            if (style != null) add(style)
            if (note != null) add("Saved note — $note")
            if (excerpt != null) add(excerpt)
            add(question)
        }
        val assembled = parts.joinToString("\n\n")
        val overflow = if (selection != null && !resumed) {
            "Review the earlier exchange again before continuing."
        } else if (assembled.length > REQUEST_CHAR_LIMIT) {
            "Shorten your message or turn off the saved note."
        } else null

        return RequestSnapshot(
            profileId = state.profile.id,
            topicId = topic.id,
            route = route,
            name = state.name,
            history = history,
            resumed = resumed,
            question = assembled,
            style = style,
            original = question,
            note = note,
            excerpt = excerpt,
            omitted = omitted.distinct(),
            outputTokens = if (route == RequestRoute.Local) LOCAL_OUTPUT_TOKENS else CLOUD_OUTPUT_TOKENS,
            overflow = overflow,
            retryWithoutHistory = retryWithoutHistory,
        )
    }

    fun inspect(state: ConversationState, now: Long = System.currentTimeMillis()) =
        assemble(state, state.draft.trim(), now)

    const val DRAFT_PLAN = "draft"
}

internal fun ConversationState.assembledHistory(now: Long = System.currentTimeMillis()) =
    ContextAssembler.assemble(this, "", now).history

internal fun ConversationState.assembledInput(question: String, now: Long = System.currentTimeMillis()): String {
    val snapshot = ContextAssembler.assemble(this, question, now)
    snapshot.overflow?.let { throw ReplyFailure(it) }
    return snapshot.question
}
