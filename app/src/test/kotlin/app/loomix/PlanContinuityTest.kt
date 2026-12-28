package app.loomix

import java.io.IOException
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class PlanContinuityTest {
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

    private fun plan(
        id: String,
        title: String,
        vararg steps: String,
        done: Set<Int> = emptySet(),
    ) = SavedPlan.create(title, steps.toList(), done, now = 20L, id = id, nextId = ids(*steps.indices.map { "$id-$it" }.toTypedArray()))

    private fun ids(vararg values: String): () -> String {
        val iterator = values.iterator()
        return { iterator.next() }
    }

    @Test fun restartRestoresTheActivePlanAndDropsSessionTurns() = runBlocking {
        val store = Store()
        val first = chat(this, store)
        ready(first)
        first.savePlan(first.state.value.topic.id, plan("plan-manual", "Pitch", "Open", "Close", done = setOf(0)))
        idle(first)
        first.edit("unsaved draft PRIVATE-DRAFT")
        val restarted = chat(this, store)
        ready(restarted)
        val resume = resumePlan(restarted.state.value)!!
        assertEquals("Home · 1 of 2 done · Resume", resume.label)
        assertEquals("Close", resume.nextStep)
        assertTrue(restarted.state.value.turns.isEmpty())
        assertEquals("", restarted.state.value.draft)
        assertFalse(restarted.state.value.assisted)
        val encoded = store.stored!!.encode().decodeToString()
        assertFalse(encoded.contains("PRIVATE-DRAFT"))
        assertFalse(encoded.contains("unsaved draft"))
    }

    @Test fun twoTopicsKeepSeparatePlansAndAnEmptyTopicHasNone() = runBlocking {
        val store = Store()
        val chat = chat(this, store)
        ready(chat)
        val home = chat.state.value.topic.id
        chat.savePlan(home, plan("plan-home", "Pitch", "Open", "Close"))
        idle(chat)
        chat.newTopic("Dinner")
        idle(chat)
        assertNull(resumePlan(chat.state.value))
        chat.savePlan(chat.state.value.topic.id, plan("plan-dinner", "Dinner", "Shop", "Cook", "Cook"))
        idle(chat)
        chat.switchTopic(home)
        idle(chat)
        assertEquals("plan-home", chat.state.value.topic.plan?.id)
        chat.switchTopic(chat.state.value.profile.topics.first { it.title == "Dinner" }.id)
        idle(chat)
        assertEquals(listOf("Shop", "Cook", "Cook"), chat.state.value.topic.plan!!.steps.map { it.text })
    }

    @Test fun parsedAndToolPlansSurviveReloadWithDuplicateLabels() = runBlocking {
        val store = Store()
        val chat = chat(this, store)
        ready(chat)
        val parsed = PlanEditorSession.capture(
            chat, chat.state.value, "Walk", Worksheet(listOf("Go", "Pause", "Go"), setOf(1)),
            nextId = ids("plan-parsed", "a", "b", "c"), clock = { 30L },
        )
        assertTrue(parsed.beginSave())
        assertTrue(parsed.confirmSave())
        idle(chat)
        val tool = SavedPlan.fromCard(
            WorkspaceCard.Plan("Walk", listOf("Go", "Pause", "Go"), setOf(0)),
            now = 31L, id = "plan-tool", nextId = ids("d", "e", "f"),
        )
        chat.replacePlan(chat.state.value.topic.id, "plan-parsed", 1, tool)
        idle(chat)
        val restarted = chat(this, store)
        ready(restarted)
        val saved = restarted.state.value.topic.plan!!
        assertEquals("plan-tool", saved.id)
        assertEquals(listOf("Go", "Pause", "Go"), saved.steps.map { it.text })
        assertTrue(saved.steps[0].done)
    }

    @Test fun deletionSurvivesRestartAndLeavesTheOtherTopic() = runBlocking {
        val store = Store()
        val chat = chat(this, store)
        ready(chat)
        val home = chat.state.value.topic.id
        chat.saveNote("Keep Friday")
        idle(chat)
        chat.savePlan(home, plan("plan-home", "Pitch", "Open"))
        idle(chat)
        chat.newTopic("Dinner")
        idle(chat)
        chat.savePlan(chat.state.value.topic.id, plan("plan-dinner", "Dinner", "Shop"))
        idle(chat)
        chat.switchTopic(home)
        idle(chat)
        chat.deleteSavedPlan(home, "plan-home", 1)
        idle(chat)
        val restarted = chat(this, store)
        ready(restarted)
        assertNull(restarted.state.value.profile.topics.first { it.id == home }.plan)
        assertEquals("Keep Friday", restarted.state.value.profile.topics.first { it.id == home }.note)
        assertEquals("plan-dinner", restarted.state.value.profile.topics.first { it.title == "Dinner" }.plan?.id)
    }

    @Test fun expiredNoteDoesNotRemoveThePlanAndSharingStaysOffAfterRestart() = runBlocking {
        val store = Store()
        val chat = chat(this, store)
        ready(chat)
        chat.saveNote("PRIVATE-NOTE", expires = 1L)
        idle(chat)
        chat.savePlan(chat.state.value.topic.id, plan("plan-home", "Pitch", "Open"))
        idle(chat)
        chat.shareNote(true)
        val restarted = chat(this, store)
        ready(restarted)
        assertEquals("", restarted.state.value.topic.note)
        assertEquals("plan-home", restarted.state.value.topic.plan?.id)
        assertFalse(restarted.state.value.shareNote)
        assertEquals("What next?", restarted.state.value.input("What next?", now = 10L))
        assertFalse(restarted.state.value.input("What next?", now = 10L).contains("PRIVATE-NOTE"))
    }

    @Test fun failedWriteDoesNotLookSavedAfterReload() = runBlocking {
        val store = Store()
        val chat = chat(this, store)
        ready(chat)
        chat.savePlan(chat.state.value.topic.id, plan("plan-home", "Pitch", "Open"))
        idle(chat)
        store.failNext = true
        chat.toggleSavedStep(chat.state.value.topic.id, "plan-home", chat.state.value.topic.plan!!.steps[0].id, 1)
        idle(chat)
        assertTrue(chat.state.value.writeFailed)
        assertFalse(chat.state.value.confirmed.topic.plan!!.steps[0].done)
        val restarted = chat(this, store)
        ready(restarted)
        assertFalse(restarted.state.value.topic.plan!!.steps[0].done)
        assertEquals(1, restarted.state.value.topic.plan!!.revision)
    }

    @Test fun topicDeletionRemovesItsPlanOnly() = runBlocking {
        val store = Store()
        val chat = chat(this, store)
        ready(chat)
        chat.savePlan(chat.state.value.topic.id, plan("plan-home", "Pitch", "Open"))
        idle(chat)
        chat.newTopic("Dinner")
        idle(chat)
        chat.savePlan(chat.state.value.topic.id, plan("plan-dinner", "Dinner", "Shop"))
        idle(chat)
        chat.deleteTopic()
        idle(chat)
        val restarted = chat(this, store)
        ready(restarted)
        assertEquals(1, restarted.state.value.profile.topics.size)
        assertEquals("plan-home", restarted.state.value.topic.plan?.id)
    }

    @Test fun homeCompletionAndUndoOnlyChangeTheDisplayedStep() = runBlocking {
        val store = Store()
        val chat = chat(this, store)
        ready(chat)
        val topic = chat.state.value.topic.id
        val plan = plan("walk", "Walk", "Pack", "Pack")
        chat.savePlan(topic, plan)
        idle(chat)
        val check = StepCheck(topic, plan.id, plan.steps.first().id, plan.revision)
        check.copy(step = plan.steps.last().id).apply(chat)
        assertFalse(chat.state.value.saving)
        check.apply(chat)
        check.apply(chat)
        assertEquals(0, resumePlan(chat.state.value)!!.completed)
        idle(chat)
        assertEquals(listOf(true, false), store.stored!!.topic.plan!!.steps.map { it.done })
        val undo = check.copy(revision = plan.revision + 1)
        undo.apply(chat, undo = true)
        idle(chat)
        assertEquals(plan.steps, store.stored!!.topic.plan!!.steps)
        assertFalse(undo.available(chat.state.value, undo = true))
        assertFalse(check.available(chat.state.value, undo = false))
        assertTrue(chat.state.value.turns.isEmpty())
    }

    @Test fun failedCheckAndTopicSwitchCannotExposeOrToggleAnotherPlan() = runBlocking {
        val store = Store()
        val chat = chat(this, store)
        ready(chat)
        val topic = chat.state.value.topic.id
        val plan = plan("walk", "Walk", "Pack")
        chat.savePlan(topic, plan)
        idle(chat)
        val check = StepCheck(topic, plan.id, plan.steps.single().id, plan.revision)
        store.failNext = true
        check.apply(chat)
        idle(chat)
        assertTrue(chat.state.value.writeFailed)
        assertFalse(check.available(chat.state.value, undo = false))
        assertFalse(resumePlan(chat.state.value)!!.complete)
        chat.discardWrite()
        chat.newTopic("Other")
        assertNull(resumePlan(chat.state.value))
        assertNull(SavedPlanSession.open(chat, chat.state.value))
        check.apply(chat)
        idle(chat)
        assertEquals(plan, store.stored!!.topics.first { it.id == topic }.plan)
    }
}
