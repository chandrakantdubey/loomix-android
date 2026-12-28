package app.loomix

internal const val REQUEST_CHAR_LIMIT = 1200
internal const val HISTORY_LIMIT = 3
internal const val REHEARSAL_HISTORY_LIMIT = 12
internal const val CLOUD_OUTPUT_TOKENS = 512

enum class RequestRoute { Off, Direct }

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
        excerpt?.let(::add)
        history.forEach {
            add(it.question)
            add(it.reply)
        }
        add(original)
    }

    fun inspectLines(): List<String> = buildList {
        add("Companion · ${name.ifEmpty { "Unnamed" }}")
        excerpt?.let { add(it) } ?: add("Plan · Not shared")
        history.forEach {
            add(it.question)
            add(it.reply)
        }
        add("Message · ${original.ifBlank { "No draft" }}")
        add("Reply budget · $outputTokens tokens")
        omitted.forEach { add("Omitted · ${it.field}: ${it.reason}") }
    }
}

internal object ContextAssembler {
    fun route(state: ConversationState): RequestRoute =
        if (state.direct) RequestRoute.Direct else RequestRoute.Off

    fun allowsNetwork(state: ConversationState) = state.direct

    fun requireDispatch(state: ConversationState, provider: Generator) {
        if (!state.direct) throw ReplyFailure("Connect Sarvam to send a message.")
    }

    fun grantIsLive(state: ConversationState, grant: StepGrant?, now: Long = System.currentTimeMillis()): Boolean {
        val live = grant ?: return false
        if (!live.confirmed) return false
        if (live.topicId != state.topic.id) return false
        if (route(state) != live.route || live.route == RequestRoute.Off) return false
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
        omitted += OmittedField("Saved plan", "Plans stay on this phone unless you approve one step.")
        if (state.draft.isNotBlank() && state.draft.trim() != question) {
            omitted += OmittedField("Draft", "Unsent drafts stay on this phone.")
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
        val limit = if (state.rehearsal != null) REHEARSAL_HISTORY_LIMIT else HISTORY_LIMIT
        if (state.turns.size > state.contextStart + limit) {
            omitted += OmittedField("Earlier turns", "Only the last three eligible exchanges leave.")
        }
        if (state.contextStart > 0) {
            omitted += OmittedField("Fenced history", "A reconnect ended earlier context.")
        }
        if (topic.note.isNotBlank()) {
            omitted += OmittedField("Saved note", "Saved notes stay on this phone.")
        }

        val history = if (retryWithoutHistory) {
            if (state.turns.isNotEmpty()) {
                omitted += OmittedField("History", "The retry omitted earlier turns.")
            }
            emptyList()
        } else {
            state.turns.drop(state.contextStart).takeLast(limit).mapNotNull(Turn::forContext)
        }

        val grant = state.stepGrant
        val excerpt = if (grantIsLive(state, grant, now)) grant!!.excerpt else null
        if (grant != null && excerpt == null) {
            omitted += OmittedField("Selected step", "The step grant is no longer valid.")
        }

        val parts = buildList {
            if (excerpt != null) add(excerpt)
            add(question)
        }
        val assembled = parts.joinToString("\n\n")
        val overflow = if (assembled.length > REQUEST_CHAR_LIMIT) {
            "Shorten your message."
        } else null

        return RequestSnapshot(
            profileId = state.profile.id,
            topicId = topic.id,
            route = route,
            name = state.name,
            history = history,
            question = assembled,
            original = question,
            note = null,
            excerpt = excerpt,
            omitted = omitted.distinct(),
            outputTokens = CLOUD_OUTPUT_TOKENS,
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
