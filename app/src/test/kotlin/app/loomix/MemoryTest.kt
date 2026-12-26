package app.loomix

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class MemoryTest {
    private class Store : Memory {
        var data: ByteArray? = null
        override suspend fun read() = data?.let(Profile::decode)
        override suspend fun write(profile: Profile) { data = profile.encode() }
    }

    @Test fun restartRestoresOnlyApprovedState() = runBlocking {
        val store = Store()
        fun chat() = Conversation(this, memory = store) { error("No network") }
        val first = chat()
        yield()
        first.rename("Mira", "Meera")
        first.newTopic("Pitch")
        first.saveNote("Friday")
        first.saveNote("Tuesday")
        first.edit("PRIVATE-5")
        yield()
        val next = chat()
        yield()
        assertEquals(first.state.value.profile.id, next.state.value.profile.id)
        assertEquals("Mira", next.state.value.name)
        assertEquals("Meera", next.state.value.profile.pronunciation)
        assertEquals("Tuesday", next.state.value.topic.note)
        assertEquals("Pitch", next.state.value.topic.title)
        assertEquals("", next.state.value.draft)
        assertFalse(store.data!!.decodeToString().contains("Friday"))
        next.saveNote("")
        yield()
        assertTrue(store.read()!!.topic.note.isEmpty())
        next.deleteTopic()
        yield()
        assertEquals("Home", store.read()!!.topic.title)
    }

    @Test fun pivotRestoresDraftAndExcludesPrivateContext() = runBlocking {
        val requests = mutableListOf<Pair<List<Turn>, String>>()
        val chat = Conversation(this) {
            Generator { _, history, question -> requests.add(history to question); "OK" }
        }
        chat.enable("1234567890")
        chat.newTopic("Pitch")
        val id = chat.state.value.topic.id
        chat.edit("PRIVATE-5")
        chat.send()
        yield()
        chat.saveNote("Practice opening")
        chat.edit("Unsent")
        chat.newTopic("Dinner")
        chat.edit("Recipe")
        chat.send()
        yield()
        assertEquals(emptyList<Turn>() to "Recipe", requests.last())
        chat.switchTopic(id)
        assertEquals("Unsent", chat.state.value.draft)
        assertEquals("PRIVATE-5", chat.state.value.turns.single().question)
        assertEquals("Hello", chat.state.value.input("Hello"))
        chat.shareNote(true)
        chat.send()
        yield()
        assertTrue(requests.last().first.isEmpty())
        assertTrue(requests.last().second.contains("Practice opening"))
        chat.shareNote(false)
        assertTrue(chat.state.value.history().isEmpty())
        assertFalse(chat.state.value.input("Hello").contains("Practice opening"))
    }

    @Test fun expiredNotesCannotBeRetrieved() {
        val profile = Profile().revise("Tuesday", 100L, 10L)
        val state = ConversationState(profile = profile, local = ModelPack.Small)
        assertTrue(state.input("Hello", 99).contains("Tuesday"))
        assertEquals("Hello", state.input("Hello", 100))
        assertTrue(profile.purge(100).topic.note.isEmpty())
    }
}
