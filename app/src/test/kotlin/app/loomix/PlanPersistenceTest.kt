package app.loomix

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class PlanPersistenceTest {
    private class Store : Memory {
        var stored: Profile? = null
        var writes = 0
        var failNext = false
        var gate: CompletableDeferred<Unit>? = null

        override suspend fun read() = stored
        override suspend fun write(profile: Profile) {
            gate?.await()
            writes++
            if (failNext) {
                failNext = false
                throw IOException("disk")
            }
            stored = Profile.decode(profile.encode())
        }
    }

    private fun plan(
        id: String = "plan-1",
        title: String = "Pitch",
        revision: Int = 1,
        done: Boolean = false,
    ) = SavedPlan(
        id = id,
        title = title,
        steps = listOf(PlanStep("s1", "Open", done), PlanStep("s2", "Close")),
        revision = revision,
        updated = 10L,
    )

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

    @Test fun saveIsNotConfirmedUntilTheWriteSucceeds() = runBlocking {
        val store = Store()
        val chat = chat(this, store)
        ready(chat)
        val topicId = chat.state.value.topic.id
        store.gate = CompletableDeferred()
        chat.savePlan(topicId, plan())
        yield()
        assertEquals(PlanStatus.Saving, chat.state.value.planStatus)
        assertTrue(chat.state.value.saving)
        assertNull(chat.state.value.confirmed.topic.plan)
        assertEquals(0, store.writes)
        store.gate!!.complete(Unit)
        idle(chat)
        assertEquals(PlanStatus.Saved, chat.state.value.planStatus)
        assertEquals("plan-1", chat.state.value.confirmed.topic.plan?.id)
        assertEquals("plan-1", store.stored?.topic?.plan?.id)
        assertFalse(chat.state.value.saving)
    }

    @Test fun failedReplaceKeepsTheOldPlan() = runBlocking {
        val store = Store()
        val chat = chat(this, store)
        ready(chat)
        val topicId = chat.state.value.topic.id
        chat.savePlan(topicId, plan())
        idle(chat)
        store.failNext = true
        chat.replacePlan(topicId, "plan-1", 1, plan(id = "plan-2", title = "Replacement"))
        idle(chat)
        assertEquals(PlanStatus.Failed, chat.state.value.planStatus)
        assertTrue(chat.state.value.writeFailed)
        assertEquals("plan-1", chat.state.value.topic.plan?.id)
        assertEquals("plan-1", chat.state.value.confirmed.topic.plan?.id)
        assertEquals("plan-1", store.stored?.topic?.plan?.id)
        chat.retryWrite()
        idle(chat)
        assertEquals(PlanStatus.Saved, chat.state.value.planStatus)
        assertEquals("plan-2", store.stored?.topic?.plan?.id)
    }

    @Test fun cancellingAnEditWritesNothing() = runBlocking {
        val store = Store()
        val chat = chat(this, store)
        ready(chat)
        val before = store.writes
        chat.holdPlanEdit(plan())
        chat.cancelPlanEdit()
        idle(chat)
        assertNull(chat.state.value.pendingPlan)
        assertNull(chat.state.value.topic.plan)
        assertEquals(before, store.writes)
        assertNull(store.stored?.topic?.plan)
    }

    @Test fun deletingAPlanPreservesTheNote() = runBlocking {
        val store = Store()
        val chat = chat(this, store)
        ready(chat)
        chat.saveNote("Keep the three-minute limit")
        idle(chat)
        val topicId = chat.state.value.topic.id
        chat.savePlan(topicId, plan())
        idle(chat)
        chat.deleteSavedPlan(topicId, "plan-1", 1)
        idle(chat)
        assertNull(chat.state.value.topic.plan)
        assertEquals("Keep the three-minute limit", chat.state.value.topic.note)
        assertEquals("Keep the three-minute limit", store.stored?.topic?.note)
        assertNull(store.stored?.topic?.plan)
    }

    @Test fun newestConfirmedStateWinsAfterRenameNoteAndTopicDelete() = runBlocking {
        val store = Store()
        val chat = chat(this, store)
        ready(chat)
        store.gate = CompletableDeferred()
        chat.rename("Mira")
        chat.saveNote("Tuesday")
        yield()
        assertEquals("Mira", chat.state.value.name)
        assertTrue(chat.state.value.saving)
        store.gate!!.complete(Unit)
        idle(chat)
        chat.newTopic("Dinner")
        idle(chat)
        chat.deleteTopic()
        idle(chat)
        assertEquals("Mira", store.stored?.name)
        assertEquals("Home", store.stored?.topic?.title)
        assertEquals("Tuesday", store.stored?.topic?.note)
        val restarted = chat(this, store)
        ready(restarted)
        assertEquals("Mira", restarted.state.value.name)
        assertEquals("Home", restarted.state.value.topic.title)
        assertEquals(store.stored, restarted.state.value.confirmed)
    }

    @Test fun twoRapidTogglesRejectTheStaleRevision() = runBlocking {
        val store = Store()
        val chat = chat(this, store)
        ready(chat)
        val topicId = chat.state.value.topic.id
        chat.savePlan(topicId, plan())
        idle(chat)
        store.gate = CompletableDeferred()
        chat.toggleSavedStep(topicId, "plan-1", "s1", 1)
        chat.toggleSavedStep(topicId, "plan-1", "s2", 1)
        yield()
        assertEquals(PlanStatus.Saving, chat.state.value.planStatus)
        assertEquals(1, chat.state.value.confirmed.topic.plan?.revision)
        store.gate!!.complete(Unit)
        idle(chat)
        val saved = store.stored!!.topic.plan!!
        assertEquals(2, saved.revision)
        assertTrue(saved.steps.first { it.id == "s1" }.done)
        assertFalse(saved.steps.first { it.id == "s2" }.done)
        chat.toggleSavedStep(topicId, "plan-1", "s2", 2)
        idle(chat)
        assertEquals(3, store.stored!!.topic.plan!!.revision)
        assertTrue(store.stored!!.topic.plan!!.steps.first { it.id == "s2" }.done)
    }

    @Test fun staleWriteCannotRestoreADeletedPlan() = runBlocking {
        val store = Store()
        val chat = chat(this, store)
        ready(chat)
        val topicId = chat.state.value.topic.id
        chat.savePlan(topicId, plan())
        idle(chat)
        store.gate = CompletableDeferred()
        chat.replacePlan(topicId, "plan-1", 1, plan(id = "plan-2", title = "Late"))
        chat.deleteSavedPlan(topicId, "plan-1", 1)
        yield()
        store.gate!!.complete(Unit)
        idle(chat)
        assertNull(chat.state.value.topic.plan)
        assertNull(store.stored?.topic?.plan)
        val restarted = chat(this, store)
        ready(restarted)
        assertNull(restarted.state.value.topic.plan)
    }

    @Test fun processRecreationRestoresTheConfirmedPlan() = runBlocking {
        val store = Store()
        val first = chat(this, store)
        ready(first)
        first.saveNote("Reflections")
        idle(first)
        first.savePlan(first.state.value.topic.id, plan())
        idle(first)
        val next = chat(this, store)
        ready(next)
        assertEquals("plan-1", next.state.value.topic.plan?.id)
        assertEquals("Reflections", next.state.value.topic.note)
        assertEquals(PlanStatus.Idle, next.state.value.planStatus)
    }

    @Test fun discardAfterFailureKeepsTheConfirmedPlan() = runBlocking {
        val store = Store()
        val chat = chat(this, store)
        ready(chat)
        val topicId = chat.state.value.topic.id
        chat.savePlan(topicId, plan())
        idle(chat)
        store.failNext = true
        chat.replacePlan(topicId, "plan-1", 1, plan(id = "plan-2", title = "Replacement"))
        idle(chat)
        chat.discardWrite()
        assertFalse(chat.state.value.writeFailed)
        assertEquals("plan-1", chat.state.value.topic.plan?.id)
        assertEquals("plan-1", store.stored?.topic?.plan?.id)
        assertEquals(PlanStatus.Idle, chat.state.value.planStatus)
    }

    @Test fun failedTopicSwitchNeverPairsADraftWithAnotherTopicsNote() = runBlocking {
        val store = Store()
        val chat = chat(this, store)
        idle(chat)
        val first = chat.state.value.topic.id
        chat.saveNote("Pitch only")
        chat.edit("Pitch draft")
        idle(chat)
        chat.newTopic("Dinner")
        idle(chat)
        val second = chat.state.value.topic.id
        chat.saveNote("Dinner only")
        chat.edit("Dinner draft")
        idle(chat)
        store.failNext = true
        chat.switchTopic(first)
        idle(chat)
        chat.discardWrite()
        assertEquals("Pitch draft", chat.state.value.draft)
        assertEquals("Pitch only", chat.state.value.topic.note)
        chat.savePlan(second, plan())
        idle(chat)
        assertNull(chat.state.value.profile.topics.single { it.id == second }.plan)
    }

    @Test fun laterRenameConfirmsQueuedPlanAndRejectsStaleDelete() = runBlocking {
        val store = Store()
        val chat = chat(this, store)
        idle(chat)
        val id = chat.state.value.topic.id
        chat.savePlan(id, plan())
        idle(chat)
        store.gate = CompletableDeferred()
        chat.toggleSavedStep(id, "plan-1", "s1", 1)
        chat.deleteSavedPlan(id, "plan-1", 1)
        chat.rename("Mira")
        store.gate!!.complete(Unit)
        idle(chat)
        assertEquals(PlanStatus.Saved, chat.state.value.planStatus)
        assertEquals(2, store.stored!!.topic.plan!!.revision)
        assertEquals("Mira", store.stored!!.name)
    }

    @Test fun temporaryUpdatePlanStaysSessionOnly() = runBlocking {
        val store = Store()
        val chat = chat(this, store)
        ready(chat)
        val turn = Turn("Plan a walk", "Here", workspace = WorkspaceCard.Plan("Walk", listOf("Go"), emptySet()))
        val stateField = Conversation::class.java.getDeclaredField("current")
        stateField.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val flow = stateField.get(chat) as kotlinx.coroutines.flow.MutableStateFlow<ConversationState>
        flow.value = flow.value.copy(turns = listOf(turn))
        chat.updatePlan(turn, listOf("Stay"), setOf(0))
        idle(chat)
        assertEquals(listOf("Stay"), (chat.state.value.turns.single().workspace as WorkspaceCard.Plan).steps)
        assertNull(store.stored?.topic?.plan)
        assertEquals(0, store.writes)
    }
}
