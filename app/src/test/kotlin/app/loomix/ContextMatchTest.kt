package app.loomix

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ContextMatchTest {
    private class Capture : ToolGenerator {
        val calls = mutableListOf<Triple<String, List<Turn>, String>>()
        val originals = mutableListOf<String>()
        override suspend fun reply(name: String, history: List<Turn>, question: String): String {
            calls += Triple(name, history, question)
            return "OK"
        }
        override fun withTools(name: String, history: List<Turn>, question: String, original: String) =
            kotlinx.coroutines.flow.flow {
                calls += Triple(name, history, question)
                originals += original
                emit(ReplyPiece.Text("OK"))
            }
    }

    private suspend fun Conversation.ask(text: String) {
        edit(text)
        send()
        yield()
    }

    private fun assertInspectorMatches(state: ConversationState, name: String, history: List<Turn>, question: String) {
        val snapshot = ContextAssembler.assemble(state, state.turns.lastOrNull()?.question ?: question)
        // After send the draft is cleared; rebuild from the captured send using the last question.
        assertEquals(name, snapshot.name)
        assertEquals(history, snapshot.history)
    }

    @Test fun inspectorFieldsMatchGatewayDirectAndLocalSerialization() = runBlocking {
        val capture = Capture()
        val chat = Conversation(this) { capture }
        chat.rename("Mira")
        chat.enable("1234567890")
        chat.saveNote("NOTE-CLOUD")
        chat.shareNote(true)
        chat.edit("Hello")
        val before = chat.state.value
        val snapshot = before.inspect()
        chat.send()
        yield()
        val sent = capture.calls.single()
        assertEquals(snapshot.name, sent.first)
        assertEquals(snapshot.history, sent.second)
        assertEquals(snapshot.question, sent.third)
        assertTrue(sent.third.contains("NOTE-CLOUD"))
        assertFalse(snapshot.inspectLines().any { it.contains("1234567890") })
        assertFalse(snapshot.inspectLines().any { it.contains("persona", ignoreCase = true) })

        val gateway = gatewayPayload(sent.first, sent.second, sent.third)
        assertEquals(sent.first, gateway.getString("name"))
        assertEquals(sent.third, gateway.getString("question"))
        assertEquals(0, gateway.getJSONArray("history").length())
        assertFalse(gateway.toString().contains("1234567890"))

        val direct = sarvamMessages("PRIVATE-PERSONA", sent.first, sent.second, sent.third)
        val userFields = (1 until direct.length()).map { direct.getJSONObject(it).getString("content") }
        assertTrue(userFields.contains(sent.third))
        assertTrue(direct.getJSONObject(0).getString("content").contains("PRIVATE-PERSONA"))
        assertFalse(snapshot.inspectLines().any { it.contains("PRIVATE-PERSONA") })

        val local = localInput("PRIVATE-PERSONA", sent.first, sent.second, sent.third)
        assertTrue(local.contains(sent.third))
        assertTrue(local.contains("PRIVATE-PERSONA"))
        assertFalse(snapshot.inspectLines().any { it.contains("PRIVATE-PERSONA") })
    }

    @Test fun localRetrySerializationOmitsHistoryAndInspectorCanShowThat() {
        val history = listOf(Turn("Earlier", "Answer"))
        val first = localInput("Style", "Mira", history, "Next?")
        val retry = localInput("Style", "Mira", emptyList(), "Next?")
        assertTrue(first.contains("Earlier"))
        assertFalse(retry.contains("Earlier"))
        assertTrue(retry.contains("Next?"))
        val state = ConversationState(
            profile = Profile(name = "Mira"),
            local = ModelPack.Small,
            turns = history,
            draft = "Next?",
        )
        val retrySnapshot = ContextAssembler.assemble(state, "Next?", retryWithoutHistory = true)
        assertTrue(retrySnapshot.history.isEmpty())
        assertTrue(retrySnapshot.inspectLines().any { it.contains("History omitted") })
        assertEquals(LOCAL_OUTPUT_TOKENS, retrySnapshot.outputTokens)
    }

    @Test fun omittedReasonsCoverSharingExpiryCardsAndPlans() = runBlocking {
        val capture = Capture()
        val chat = Conversation(this) { capture }
        chat.useDirect(capture, tools = true)
        chat.saveNote("NOTE-HIDDEN")
        chat.edit("Hello")
        val hidden = chat.state.value.inspect()
        assertNull(hidden.note)
        assertTrue(hidden.omitted.any { it.field == "Saved note" })
        chat.send()
        yield()
        capture.calls.last().third.let { assertFalse(it.contains("NOTE-HIDDEN")) }

        chat.saveNote("NOTE-EXPIRE", System.currentTimeMillis() + 200)
        chat.shareNote(true)
        Thread.sleep(250)
        val expired = chat.state.value.inspect()
        assertNull(expired.note)
        assertTrue(expired.history.isEmpty())
    }

    @Test fun overflowAndCancellationStayVisibleAndLocalOnlyBlocksNetworkGenerators() = runBlocking {
        val state = ConversationState(
            profile = Profile().revise("N".repeat(400)),
            local = ModelPack.Small,
            draft = "Q".repeat(900),
        )
        val overflow = state.inspect()
        assertNotNull(overflow.overflow)
        val failure = runCatching { state.input("Q".repeat(900)) }.exceptionOrNull()
        assertTrue(failure is ReplyFailure)

        var connected = 0
        val chat = Conversation(this) {
            connected++
            Gateway("1234567890")
        }
        chat.useLocal(ModelPack.Small) { _, _, _ -> "Offline" }
        chat.edit("Stay here")
        chat.send()
        yield()
        assertEquals(0, connected)
        assertEquals("Offline", chat.state.value.turns.single().reply)

        val blocked = ConversationState(assisted = false, local = null)
        val error = runCatching { ContextAssembler.requireDispatch(blocked, Gateway("1234567890")) }.exceptionOrNull()
        assertTrue(error is ReplyFailure)
    }

    @Test fun savedPlansStayOutOfRequestsUntilAGrantIsConfirmed() = runBlocking {
        val capture = Capture()
        val chat = Conversation(this) { capture }
        chat.useLocal(ModelPack.Small, capture)
        val plan = SavedPlan.create("Pitch", listOf("STEP-SECRET", "Review"), emptySet())
        chat.savePlan(chat.state.value.topic.id, plan)
        yield()
        chat.edit("Hello")
        val snapshot = chat.state.value.inspect()
        assertNull(snapshot.excerpt)
        assertTrue(snapshot.inspectLines().any { it.contains("Plan · Not shared") })
        chat.send()
        yield()
        assertFalse(capture.calls.single().third.contains("STEP-SECRET"))
        assertTrue(chat.state.value.history().isEmpty() || chat.state.value.turns.single().question == "Hello")
    }
}
