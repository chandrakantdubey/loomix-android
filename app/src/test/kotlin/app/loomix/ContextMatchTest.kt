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

    @Test fun inspectorFieldsMatchTheSarvamRequest() = runBlocking {
        val capture = Capture()
        val chat = Conversation(this) { capture }
        chat.rename("Mira")
        chat.connect()
        chat.saveNote("NOTE-CLOUD")
                chat.edit("Hello")
        val before = chat.state.value
        val snapshot = before.inspect()
        chat.send()
        yield()
        val sent = capture.calls.single()
        assertEquals(snapshot.name, sent.first)
        assertEquals(snapshot.history, sent.second)
        assertEquals(snapshot.question, sent.third)
        assertFalse(sent.third.contains("NOTE-CLOUD"))
        assertFalse(snapshot.inspectLines().any { it.contains("1234567890") })
        assertFalse(snapshot.inspectLines().any { it.contains("persona", ignoreCase = true) })

        val direct = sarvamMessages("PRIVATE-PERSONA", sent.first, sent.second, sent.third)
        val userFields = (1 until direct.length()).map { direct.getJSONObject(it).getString("content") }
        assertTrue(userFields.contains(sent.third))
        assertTrue(direct.getJSONObject(0).getString("content").contains("PRIVATE-PERSONA"))
        assertFalse(snapshot.inspectLines().any { it.contains("PRIVATE-PERSONA") })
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
                Thread.sleep(250)
        val expired = chat.state.value.inspect()
        assertNull(expired.note)
        assertTrue(expired.history.isEmpty())
    }

    @Test fun overflowStaysVisibleAndSendingRequiresASarvamConnection() = runBlocking {
        val state = ConversationState(
            direct = true,
            draft = "Q".repeat(REQUEST_CHAR_LIMIT + 100),
        )
        val overflow = state.inspect()
        assertNotNull(overflow.overflow)
        val failure = runCatching { state.input("Q".repeat(REQUEST_CHAR_LIMIT + 100)) }.exceptionOrNull()
        assertTrue(failure is ReplyFailure)

        val blocked = ConversationState(assisted = false, direct = false)
        val error = runCatching { ContextAssembler.requireDispatch(blocked, Capture()) }.exceptionOrNull()
        assertTrue(error is ReplyFailure)
    }

    @Test fun savedPlansStayOutOfRequestsUntilAGrantIsConfirmed() = runBlocking {
        val capture = Capture()
        val chat = Conversation(this) { capture }
        chat.useDirect(capture, tools = false)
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
