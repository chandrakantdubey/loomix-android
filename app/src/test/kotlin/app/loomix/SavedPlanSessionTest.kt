package app.loomix

import java.io.IOException
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class SavedPlanSessionTest {
    private class Store : Memory {
        var stored: Profile? = null
        var failNext = false
        override suspend fun read() = stored
        override suspend fun write(profile: Profile) {
            if (failNext) {
                failNext = false
                throw IOException("disk")
            }
            stored = Profile.decode(profile.encode())
        }
    }

    private suspend fun ready(chat: Conversation) {
        repeat(50) {
            if (chat.state.value.ready) return
            yield()
            delay(10)
        }
        fail("Conversation did not become ready")
    }

    private suspend fun idle(chat: Conversation) {
        repeat(80) {
            if (chat.state.value.ready && !chat.state.value.saving) return
            yield()
            delay(10)
        }
        fail("Write did not settle")
    }

    private fun chat(scope: kotlinx.coroutines.CoroutineScope, store: Store): Conversation {
        if (store.stored == null) store.stored = Profile()
        return Conversation(scope, memory = store) { error("No network") }
    }

    private fun plan() = SavedPlan(
        id = "plan-1",
        title = "Pitch",
        steps = listOf(PlanStep("s1", "Open"), PlanStep("s2", "Close")),
        revision = 1,
        updated = 10L,
    )

    @Test fun toggleAndEditStayBoundToTheSavedIds() = runBlocking {
        val store = Store()
        val chat = chat(this, store)
        ready(chat)
        val topicId = chat.state.value.topic.id
        chat.savePlan(topicId, plan())
        idle(chat)
        val session = SavedPlanSession.open(chat, chat.state.value)!!
        assertTrue(session.toggle("s1"))
        idle(chat)
        session.sync(chat.state.value)
        assertTrue(store.stored!!.topic.plan!!.steps.first { it.id == "s1" }.done)
        session.editStep("s2", "Ask a question")
        assertTrue(session.saveEdits())
        idle(chat)
        session.sync(chat.state.value)
        assertEquals("Ask a question", store.stored!!.topic.plan!!.steps.first { it.id == "s2" }.text)
        assertEquals("s1", store.stored!!.topic.plan!!.steps[0].id)
        assertTrue(session.canEdit)
        assertFalse(session.dirty)
        assertTrue(session.toggle("s1"))
        idle(chat)
        session.sync(chat.state.value)
        assertTrue(session.canEdit)
        assertFalse(store.stored!!.topic.plan!!.steps.first { it.id == "s1" }.done)
    }

    @Test fun staleSessionCannotEditAnotherTopic() = runBlocking {
        val store = Store()
        val chat = chat(this, store)
        ready(chat)
        chat.savePlan(chat.state.value.topic.id, plan())
        idle(chat)
        val session = SavedPlanSession.open(chat, chat.state.value)!!
        chat.newTopic("Dinner")
        idle(chat)
        session.editStep("s1", "Changed")
        assertFalse(session.saveEdits())
        session.sync(chat.state.value)
        assertEquals("This topic changed. Open the plan again before editing.", session.message)
        chat.switchTopic(session.topicId)
        idle(chat)
        assertEquals("Open", chat.state.value.confirmed.topic.plan!!.steps.first().text)
    }

    @Test fun deleteKeepsTheNoteAndFailedSaveCanRetry() = runBlocking {
        val store = Store()
        val chat = chat(this, store)
        ready(chat)
        chat.saveNote("Keep Friday")
        idle(chat)
        chat.savePlan(chat.state.value.topic.id, plan())
        idle(chat)
        val session = SavedPlanSession.open(chat, chat.state.value)!!
        session.editTitle("Pitch Friday")
        store.failNext = true
        assertTrue(session.saveEdits())
        idle(chat)
        session.sync(chat.state.value)
        assertEquals(SavedPlanPhase.Failed, session.phase)
        assertEquals("Pitch", store.stored!!.topic.plan!!.title)
        assertTrue(session.retry())
        idle(chat)
        session.sync(chat.state.value)
        assertEquals("Pitch Friday", store.stored!!.topic.plan!!.title)
        session.beginDelete()
        assertTrue(session.confirmDelete())
        idle(chat)
        assertNull(store.stored!!.topic.plan)
        assertEquals("Keep Friday", store.stored!!.topic.note)
    }

    @Test fun blankCreateCancelLeavesThePreviousPlan() = runBlocking {
        val store = Store()
        val chat = chat(this, store)
        ready(chat)
        chat.savePlan(chat.state.value.topic.id, plan())
        idle(chat)
        val editor = PlanEditorSession.capture(
            chat, chat.state.value, "", Worksheet(listOf("", "", "")),
        )
        editor.editTitle("Dinner")
        editor.editStep(0, "Shop")
        editor.close()
        idle(chat)
        assertEquals("plan-1", store.stored!!.topic.plan!!.id)
        assertEquals("Pitch", store.stored!!.topic.plan!!.title)
    }

    @Test fun blankSavedStepEditDoesNotCrashAndCannotSave() = runBlocking {
        val store = Store()
        val chat = chat(this, store)
        ready(chat)
        chat.savePlan(chat.state.value.topic.id, plan())
        idle(chat)
        val session = SavedPlanSession.open(chat, chat.state.value)!!
        session.editStep("s2", "")
        assertEquals("", session.draftText("s2"))
        assertEquals("Close", session.steps.first { it.id == "s2" }.text)
        assertFalse(session.saveEdits())
        assertEquals("Each title and step needs text before saving.", session.message)
        session.editStep("s2", "Ask a question")
        assertTrue(session.saveEdits())
        idle(chat)
        assertEquals("Ask a question", store.stored!!.topic.plan!!.steps.first { it.id == "s2" }.text)
    }
}
