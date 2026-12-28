package app.loomix

// Keep only an in-memory reference. Approval must match the exact turn that was reviewed.
class Recall internal constructor(
    private val profileId: String,
    private val topicId: String,
    val route: RequestRoute,
    private val index: Int,
    private val source: Turn,
    val exchange: Turn,
) {
    internal fun valid(state: ConversationState, now: Long): Boolean =
        state.profile.id == profileId && state.topic.id == topicId && state.topic.valid(now) &&
            route != RequestRoute.Off && route == ContextAssembler.route(state) &&
            state.turns.getOrNull(index) === source && state.stepGrant?.confirmed != true
}

internal fun ConversationState.canResume(index: Int): Boolean {
    val turn = turns.getOrNull(index) ?: return false
    return index < maxOf(contextStart, turns.size - HISTORY_LIMIT) &&
        !pending && !turn.privateTurn && !turn.usedStep && !turn.usedRecall && turn.playedUntil > 0 &&
        turn.question.isNotBlank() && turn.reply.take(turn.playedUntil).isNotBlank()
}

internal fun ConversationState.reviewExchange(index: Int): Recall? {
    if (!canResume(index)) return null
    val turn = turns[index]
    val heard = turn.forContext() ?: return null
    val excerpt = Turn(heard.question.excerpt(320), heard.reply.excerpt(640))
    return Recall(profile.id, topic.id, ContextAssembler.route(this), index, turn, excerpt)
}

private fun String.excerpt(limit: Int): String {
    if (length <= limit) return this
    val end = if (this[limit - 2].isHighSurrogate()) limit - 2 else limit - 1
    return take(end).trimEnd() + "…"
}
