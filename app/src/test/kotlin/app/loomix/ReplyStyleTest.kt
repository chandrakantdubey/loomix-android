package app.loomix

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class ReplyStyleTest {
    @Test fun styleFollowsTheTopicAcrossRenameCorrectionAndRemoval() = runBlocking {
        val chat = Conversation(this) { error("No provider") }
        val original = chat.state.value.profile
        chat.saveReplyStyle(original.active, ReplyStyle.Example)
        chat.rename("Mira")
        chat.newTopic("Gardening")
        chat.saveReplyStyle(original.active, ReplyStyle.Brief)
        assertEquals("Why?", chat.state.value.assembledInput("Why?"))
        chat.switchTopic(original.active)
        val restored = Profile.decode(chat.state.value.profile.encode())
        assertEquals(original.id, restored.id)
        assertEquals("Mira", restored.name)
        assertEquals(ReplyStyle.Example, restored.topic.replyStyle)
        chat.saveReplyStyle(original.active, ReplyStyle.Brief)
        assertEquals(ReplyStyle.Brief.instruction + "\n\nWhy?", chat.state.value.assembledInput("Why?"))
        chat.saveReplyStyle(original.active, ReplyStyle.Default)
        val data = chat.state.value.profile.encode()
        assertFalse(data.decodeToString().contains("replyStyle"))
        assertEquals(ReplyStyle.Default, Profile.decode(data).topic.replyStyle)
    }

    @Test fun instructionIsVisibleBudgetedAndSeparateFromToolInput() {
        val topic = Topic("Private title", replyStyle = ReplyStyle.Encouraging)
        val state = ConversationState(profile = Profile(topics = listOf(topic)), draft = "Why?")
        val request = ContextAssembler.inspect(state)
        val instruction = requireNotNull(topic.replyStyle.instruction)
        assertTrue(request.inspectLines().any { it.contains(instruction) })
        assertTrue(instruction in request.userFields())
        assertEquals("Why?", request.original)
        assertEquals("$instruction\n\nWhy?", request.question)
        assertNotNull(ContextAssembler.assemble(state, "a".repeat(REQUEST_CHAR_LIMIT)).overflow)
    }

    @Test fun pendingAndFailedChoicesStayOutOfRequestsUntilRetrySucceeds() = runBlocking {
        var fail = true
        val memory = object : Memory {
            override suspend fun read() = Profile()
            override suspend fun write(profile: Profile) { check(!fail) }
        }
        val chat = Conversation(this, memory = memory) { error("No provider") }
        yield()
        chat.saveReplyStyle(chat.state.value.topic.id, ReplyStyle.Brief)
        assertNull(ContextAssembler.inspect(chat.state.value).style)
        yield()
        assertTrue(chat.state.value.writeFailed)
        assertEquals(ReplyStyle.Default, chat.state.value.topic.replyStyle)
        fail = false
        chat.retryWrite()
        yield()
        assertEquals(ReplyStyle.Brief.instruction, ContextAssembler.inspect(chat.state.value).style)
    }
}
