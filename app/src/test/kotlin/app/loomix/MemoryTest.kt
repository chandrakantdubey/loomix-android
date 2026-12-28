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
        chat.connect()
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
                chat.send()
        yield()
        assertTrue(requests.last().first.isEmpty())
        assertFalse(requests.last().second.contains("Practice opening"))
        assertFalse(chat.state.value.input("Hello").contains("Practice opening"))
    }

    @Test fun savedNotesNeverEnterRequestInput() {
        val profile = Profile().revise("Tuesday", 100L, 10L)
        val state = ConversationState(profile = profile)
        assertEquals("Hello", state.input("Hello", 99))
        assertEquals("Hello", state.input("Hello", 100))
        assertTrue(profile.purge(100).topic.note.isEmpty())
    }
}
