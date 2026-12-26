package app.loomix

import java.io.IOException
import java.net.SocketTimeoutException
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class ConversationTest {
    @Test fun readAloudOnlyOffersAnEligibleCompletedDirectReply() {
        val turn = Turn("Question", "Answer")
        val direct = ConversationState(turns = listOf(turn), assisted = true, direct = true)
        assertTrue(direct.canReadAloud)
        assertFalse(direct.copy(direct = false).canReadAloud)
        assertFalse(direct.copy(turns = emptyList()).canReadAloud)
        assertFalse(direct.copy(turns = listOf(turn.copy(playedUntil = 2))).canReadAloud)
        assertFalse(direct.copy(pending = true).canReadAloud)
        assertFalse(direct.copy(contextStart = 1).canReadAloud)
        assertFalse(direct.copy(profile = direct.profile.revise("Expired", 1L)).canReadAloud)
    }

    @Test fun draftingDoesNotCreateATransport() = runBlocking {
        val chat = Conversation(this) { error("Cloud disabled") }
        chat.edit("Hello")
        chat.send()
        chat.enable("123")
        chat.send()
        assertFalse(chat.state.value.assisted)
        assertEquals("Hello", chat.state.value.draft)
    }

    @Test fun renameKeepsHistoryAndOnlyThreeExchangesLeaveThePhone() = runBlocking {
        val sent = mutableListOf<Triple<String, List<Turn>, String>>()
        val chat = Conversation(this) {
            Generator { name, history, question ->
                sent.add(Triple(name, history, question))
                "Answer"
            }
        }
        chat.enable("1234567890")
        repeat(5) {
            if (it == 4) chat.rename(" Chai ")
            chat.edit("Question $it")
            chat.send()
            chat.send()
            yield()
        }
        assertEquals(5, sent.size)
        assertEquals("Chai", sent.last().first)
        assertEquals((1..3).map { Turn("Question $it", "Answer") }, sent.last().second)
        assertEquals(5, chat.state.value.turns.size)
        assertEquals("", chat.state.value.draft)
    }

    @Test fun lateReplyCannotReplaceRetry() = runBlocking {
        lateinit var late: Continuation<String>
        val chat = Conversation(this) {
            Generator { _, _, question ->
                if (question == "First") suspendCoroutine { late = it } else "New reply"
            }
        }
        chat.enable("1234567890")
        chat.edit("First")
        chat.send()
        yield()
        chat.stop()
        assertEquals("First", chat.state.value.draft)
        chat.edit("Second")
        chat.send()
        yield()
        late.resume("Stale")
        yield()
        assertEquals(listOf(Turn("Second", "New reply")), chat.state.value.turns)
    }

    @Test fun disablingCloudCancelsAndBlocksFurtherSends() = runBlocking {
        var calls = 0
        var cancelled = false
        val chat = Conversation(this) {
            Generator { _, _, _ ->
                calls++
                try {
                    kotlinx.coroutines.awaitCancellation()
                } finally {
                    cancelled = true
                }
            }
        }
        chat.enable("1234567890")
        chat.edit("Hello")
        chat.send()
        yield()
        chat.disable()
        chat.send()
        yield()
        assertTrue(cancelled)
        assertEquals(1, calls)
        assertFalse(chat.state.value.pending)
        assertFalse(chat.state.value.assisted)
    }

    @Test fun failuresPreserveTheDraftWithoutAddingHistory() = runBlocking {
        for (failure in listOf(SocketTimeoutException(), IOException(), ReplyFailure("Denied"))) {
            val chat = Conversation(this) { Generator { _, _, _ -> throw failure } }
            chat.enable("1234567890")
            chat.edit("Hello")
            chat.send()
            yield()
            assertFalse(chat.state.value.pending)
            assertNotNull(chat.state.value.error)
            assertEquals("Hello", chat.state.value.draft)
            assertTrue(chat.state.value.turns.isEmpty())
        }
    }
}
