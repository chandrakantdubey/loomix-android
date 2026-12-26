package app.loomix

import java.io.IOException
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import okio.Buffer
import org.junit.Assert.*
import org.junit.Test

class ChatStreamTest {
    private fun event(delta: String, finish: String = "null") =
        """data: {"choices":[{"index":0,"delta":$delta,"finish_reason":$finish}]}""" + "\r\n\r\n"
    private val complete = event("{}", "\"stop\"") + "data: [DONE]\n\n"

    @Test fun rendersOnlyAssistantTextIncludingCodeSwitches() {
        val source = Buffer().writeUtf8(": ping\n\n" +
            event("""{"role":"assistant","content":null}""") +
            event("""{"reasoning_content":"private"}""") +
            event("""{"content":"Hello "}""") + event("""{"content":"दोस्त"}""") +
            event("{}", "\"stop\"") + "data: {\"choices\":[],\"usage\":{}}\n\ndata: [DONE]\n\n")
        val received = mutableListOf<String>()
        readChatStream(source) { received.add(it) }
        assertEquals(listOf("Hello ", "दोस्त"), received)
    }

    @Test fun rejectsIncompleteOrUnsafeResponsesWithoutRepeatingPayloads() {
        val part = event("""{"content":"private"}""")
        for (stream in listOf(part, complete, part + "data: [DONE]\n",
            part + event("{}", "\"length\"") + "data: [DONE]\n",
            part + event("""{"tool_calls":[{}]}""") + complete,
            part + "data: {\"error\":\"private\"}\n", "data: private\n",
            event("""{"content":"${"x".repeat(16385)}"}""") + complete,
            "data: " + "x".repeat(65537))) {
            val error = assertThrows(ReplyFailure::class.java) {
                readChatStream(Buffer().writeUtf8(stream)) { true }
            }
            assertFalse(error.detail.contains("private"))
        }
    }

    @Test fun cancellationStopsReadingImmediately() {
        val source = Buffer().writeUtf8(event("""{"content":"a"}""") + "data: invalid\n")
        readChatStream(source) { false }
        assertTrue(source.readUtf8().contains("invalid"))
    }

    @Test fun stalledStreamDoesNotCommitAPartialTextTurn() = runBlocking {
        val chat = Conversation(this) {
            StreamGenerator {
                emit("In progress")
                awaitCancellation()
            }
        }
        chat.enable("1234567890")
        chat.edit("Draft")
        chat.send()
        yield()
        assertEquals("In progress", chat.state.value.partialReply)
        chat.stop()
        assertTrue(chat.state.value.partialReply.isEmpty())
        assertTrue(chat.state.value.turns.isEmpty())
        assertEquals("Draft", chat.state.value.draft)
    }

    @Test fun droppedStreamKeepsTheDraftAndClearsPartialText() = runBlocking {
        val chat = Conversation(this) { StreamGenerator { emit("A"); throw IOException() } }
        chat.enable("1234567890")
        chat.edit("Draft")
        chat.send()
        yield()
        assertTrue(chat.state.value.partialReply.isEmpty())
        assertTrue(chat.state.value.turns.isEmpty())
        assertEquals("Draft", chat.state.value.draft)
        assertNotNull(chat.state.value.error)
    }
}

internal class StreamGenerator(
    private val produce: suspend kotlinx.coroutines.flow.FlowCollector<String>.() -> Unit
) : Generator {
    override suspend fun reply(name: String, history: List<Turn>, question: String): String =
        error("Expected a stream")

    override fun chunks(name: String, history: List<Turn>, question: String): Flow<String> = flow(produce)
}
