package app.loomix

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class RecallTest {
    private val saved = Turn("Name the group", "Fireflies. Unheard ending.", playedUntil = 10)

    private suspend fun restored(scope: kotlinx.coroutines.CoroutineScope, provider: Generator): Conversation {
        val archive = MemoryArchive()
        val chat = Conversation(scope, archive = archive) { error("No cloud") }
        val topic = chat.state.value.topic.id
        archive.write(ArchiveThread.fromTurns(topic, listOf(Turn("Unrelated", "Other"), saved)))
        chat.retainConversations(true)
        yield()
        chat.useLocal(ModelPack.Small, provider)
        return chat
    }

    @Test fun selectedHistoryMatchesPreviewAndIsConsumedOnce() = runBlocking {
        val requests = mutableListOf<List<Turn>>()
        val chat = restored(this) { _, history, _ ->
            requests.add(history)
            "Fireflies."
        }
        chat.edit("Which name?")
        val state = chat.state.value
        assertTrue(state.history().isEmpty())
        val preview = requireNotNull(state.reviewExchange(1))
        assertEquals(Turn("Name the group", "Fireflies."), preview.exchange)
        assertTrue(chat.attachExchange(preview))
        assertEquals("Which name?", chat.state.value.draft)
        val snapshot = chat.state.value.inspect()
        assertEquals(listOf(preview.exchange), snapshot.history)
        assertTrue(snapshot.resumed)
        assertFalse(snapshot.userFields().any { "Unheard" in it || "Unrelated" in it })
        assertTrue(requests.isEmpty())
        chat.send()
        assertNull(chat.state.value.recall)
        yield()
        assertEquals(snapshot.history, requests.single())
        assertTrue(chat.state.value.turns.last().usedRecall)
        chat.edit("Different subject")
        chat.send()
        yield()
        assertTrue(requests.last().isEmpty())
    }

    @Test fun recallCanReplaceAnAbandonedStepPreviewButNotAnApprovedStep() = runBlocking {
        val chat = restored(this) { _, _, _ -> error("Unexpected request") }
        chat.previewStep("plan", 1, "step", "Draft", 0, 1)
        val state = chat.state.value
        val selection = requireNotNull(state.reviewExchange(1))
        val grant = requireNotNull(state.stepGrant)
        assertFalse(selection.valid(state.copy(stepGrant = grant.copy(confirmed = true)), System.currentTimeMillis()))
        assertTrue(chat.attachExchange(selection))
        assertNull(chat.state.value.stepGrant)
    }

    @Test fun voiceUsesTheReviewedExchangeAndDoesNotCarryItIntoAnotherTurn() = runBlocking {
        val requests = mutableListOf<List<Turn>>()
        val chat = restored(this) { _, history, _ ->
            requests.add(history)
            "Fireflies."
        }
        val preview = requireNotNull(chat.state.value.reviewExchange(1))
        assertTrue(chat.attachExchange(preview))
        val response = chat.SpokenReply("What was it?")
        response.generate {}
        response.played("Fireflies.")
        assertEquals(listOf(preview.exchange), requests.single())
        assertNull(chat.state.value.recall)
        assertTrue(chat.state.value.history().isEmpty())
    }

    @Test fun changedProviderDeletionAndTopicSwitchRevokeSelection() = runBlocking {
        val chat = restored(this) { _, _, _ -> error("Unexpected request") }
        val preview = requireNotNull(chat.state.value.reviewExchange(1))
        assertTrue(chat.attachExchange(preview))
        chat.onBackground()
        assertNull(chat.state.value.recall)
        assertTrue(chat.attachExchange(preview))
        chat.newTopic("Another")
        assertNull(chat.state.value.recall)
        assertFalse(chat.attachExchange(preview))
        chat.switchTopic(chat.state.value.profile.topics.first().id)
        assertTrue(chat.attachExchange(preview))
        chat.disable()
        assertFalse(chat.attachExchange(preview))
        assertNull(chat.state.value.recall)
        chat.useLocal(ModelPack.Small) { _, _, _ -> error("Unexpected request") }
        assertTrue(chat.attachExchange(preview))
        chat.markPrivate(chat.state.value.turns.last())
        assertFalse(chat.attachExchange(preview))
        assertNull(chat.state.value.recall)
        chat.deleteArchive()
        assertTrue(chat.state.value.turns.isEmpty())
    }

    @Test fun privateUnheardAndDerivedExchangesCannotBeSelected() {
        val turns = listOf(Turn("ExcludedQuestion", "ExcludedAnswer", privateTurn = true), saved.copy(playedUntil = 0),
            saved.copy(usedStep = true), saved.copy(usedRecall = true))
        val decoded = ArchiveThread.decode(ArchiveThread.fromTurns("topic", turns).encode())
        val restored = decoded.turns.map { it.toTurn() }
        assertEquals(turns.drop(1), restored)
        assertFalse(decoded.index.any { it.startsWith("excluded") })
        assertFalse(decoded.exportText().contains("Excluded"))
        val state = ConversationState(turns = turns, contextStart = turns.size)
        turns.indices.forEach { assertNull(state.reviewExchange(it)) }
        assertNull(state.reviewExchange(99))
    }

    @Test fun excerptLimitsAndExpiryFailClosed() {
        val turn = Turn("a".repeat(318) + "🌙end", "b".repeat(800))
        val topic = Topic("Home", expires = 100)
        val state = ConversationState(profile = Profile(topics = listOf(topic)), turns = listOf(turn),
            contextStart = 1, assisted = true)
        val selection = requireNotNull(state.reviewExchange(0))
        assertEquals("a".repeat(318) + "…", selection.exchange.question)
        assertEquals(640, selection.exchange.reply.length)
        val confirmed = state.copy(recall = selection)
        assertEquals(listOf(selection.exchange), confirmed.history(99))
        for (snapshot in listOf(ContextAssembler.inspect(confirmed, 100),
            ContextAssembler.inspect(confirmed.copy(turns = listOf(turn.copy())), 99),
            ContextAssembler.assemble(confirmed, "Follow up", 99, retryWithoutHistory = true))) {
            assertTrue(snapshot.history.isEmpty())
            assertNotNull(snapshot.overflow)
        }
    }

    @Test fun directAndGatewayUseOnlyTheReviewedExchangeAsHistory() {
        val turns = listOf(saved, Turn("New topic", "Unrelated exchange"))
        for (direct in listOf(false, true)) {
            val state = ConversationState(turns = turns, contextStart = 1, direct = direct, assisted = true)
            val selection = requireNotNull(state.reviewExchange(0))
            val snapshot = state.copy(recall = selection, draft = "Which name?").inspect()
            val payload = if (direct) sarvamMessages("", "", snapshot.history, snapshot.question).toString()
                else gatewayPayload("", snapshot.history, snapshot.question).toString()
            assertTrue(payload.contains("Fireflies."))
            assertTrue(payload.contains("Which name?"))
            assertFalse(payload.contains("Unheard"))
            assertFalse(payload.contains("Unrelated"))
            assertFalse(payload.contains("New topic"))
        }
    }
}
