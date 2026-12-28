package app.loomix

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class StepGrantTest {
    private class Capture : ToolGenerator {
        val questions = mutableListOf<String>()
        val originals = mutableListOf<String>()
        val histories = mutableListOf<List<Turn>>()
        override suspend fun reply(name: String, history: List<Turn>, question: String): String {
            questions += question
            histories += history
            return "OK"
        }
        override fun withTools(
            name: String, history: List<Turn>, question: String, original: String,
        ): Flow<ReplyPiece> = flow {
            questions += question
            originals += original
            histories += history
            emit(ReplyPiece.Text(if ("STEP-GRANT" in question) "Echo STEP-GRANT" else "OK"))
        }
    }

    private suspend fun ready(chat: Conversation) {
        repeat(40) {
            if (chat.state.value.ready && !chat.state.value.saving) return
            yield()
            kotlinx.coroutines.delay(10)
        }
    }

    private suspend fun Conversation.ask(text: String) {
        edit(text)
        send()
        yield()
    }

    @Test fun makeThisStepEasierUsesTheSelectedEditedTextOnce() = runBlocking {
        val capture = Capture()
        val chat = Conversation(this) { capture }
        chat.useDirect(capture, tools = true)
        val plan = SavedPlan.create("Pitch", listOf("Draft the opening", "Time the close"), emptySet())
        chat.savePlan(chat.state.value.topic.id, plan)
        yield()
        val edited = plan.editStep(plan.steps[0].id, "STEP-EDITED opening", plan.revision)
        chat.updateSavedPlan(chat.state.value.topic.id, plan.id, plan.revision, edited)
        yield()
        val saved = chat.state.value.confirmed.topic.plan!!
        val step = saved.steps.first()
        chat.previewStep(saved.id, saved.revision, step.id, step.text, saved.completedCount, saved.steps.size)
        assertFalse(chat.state.value.inspect().question.contains("STEP-EDITED"))
        assertTrue(chat.confirmStepGrant())
        val preview = chat.state.value.inspect()
        chat.edit("Make this step easier")
        val ready = chat.state.value.inspect()
        assertTrue(ready.question.contains("STEP-EDITED opening"))
        assertTrue(ready.question.contains("Make this step easier"))
        assertFalse(ready.question.contains("Time the close"))
        chat.send()
        yield()
        assertTrue(capture.questions.single().contains("STEP-EDITED opening"))
        assertTrue(capture.questions.single().contains("Make this step easier"))
        assertFalse(capture.questions.single().contains("Time the close"))
        assertNull(chat.state.value.stepGrant)
        chat.ask("Follow up")
        assertFalse(capture.questions.last().contains("STEP-EDITED"))
        assertFalse(capture.histories.last().any { it.question.contains("STEP-EDITED") })
        assertEquals("Make this step easier", chat.state.value.turns.first().question)
        assertNotNull(preview)
    }

    @Test fun staleGrantFailsClosedAfterEditTopicStopOrProviderChange() = runBlocking {
        val capture = Capture()
        val chat = Conversation(this) { capture }
        chat.useDirect(capture, tools = false)
        val plan = SavedPlan.create("Pitch", listOf("One", "Two"), emptySet())
        chat.savePlan(chat.state.value.topic.id, plan)
        yield()
        val saved = chat.state.value.confirmed.topic.plan!!
        fun grant() {
            val step = chat.state.value.confirmed.topic.plan!!.steps.first()
            val current = chat.state.value.confirmed.topic.plan!!
            chat.previewStep(current.id, current.revision, step.id, step.text, 0, 2)
            chat.confirmStepGrant()
        }

        grant()
        val updated = saved.editStep(saved.steps[0].id, "Changed", saved.revision)
        chat.updateSavedPlan(chat.state.value.topic.id, saved.id, saved.revision, updated)
        yield()
        chat.edit("Make this step easier")
        chat.send()
        yield()
        assertTrue(capture.questions.isEmpty() || !capture.questions.last().contains("Selected step"))
        assertEquals("That step request is no longer valid.", chat.state.value.error)

        grant()
        chat.newTopic("Dinner")
        chat.edit("Make this step easier")
        chat.send()
        yield()
        assertFalse(capture.questions.last().contains("Selected step"))

        chat.switchTopic(saved.let { chat.state.value.profile.topics.first { topic -> topic.plan != null }.id })
        grant()
        chat.stop()
        chat.edit("Make this step easier")
        chat.send()
        yield()
        assertFalse(capture.questions.last().contains("One"))

        grant()
        chat.disable()
        chat.useLocal(ModelPack.Small, capture)
        chat.edit("Make this step easier")
        chat.send()
        yield()
        assertFalse(capture.questions.last().contains("Selected step"))
    }

    @Test fun deletedPlanAndRevokedGrantCannotReenterThroughHistoryOrTools() = runBlocking {
        val capture = Capture()
        val chat = Conversation(this) { capture }
        chat.useDirect(capture, tools = true)
        val plan = SavedPlan.create("Pitch", listOf("STEP-GRANT", "Two"), emptySet())
        chat.savePlan(chat.state.value.topic.id, plan)
        yield()
        val saved = chat.state.value.confirmed.topic.plan!!
        val step = saved.steps.first()
        chat.previewStep(saved.id, saved.revision, step.id, step.text, 0, 2)
        chat.confirmStepGrant()
        chat.ask("Make this step easier")
        assertTrue(capture.questions.last().contains("STEP-GRANT"))
        assertEquals("Make this step easier", capture.originals.last())

        chat.deleteSavedPlan(chat.state.value.topic.id, saved.id, saved.revision)
        yield()
        chat.ask("What next?")
        assertFalse(capture.questions.last().contains("STEP-GRANT"))
        capture.histories.last().forEach { turn ->
            assertFalse(turn.question.contains("STEP-GRANT"))
            assertFalse(turn.reply.contains("STEP-GRANT"))
        }
        assertEquals("What next?", capture.originals.last())
    }

    @Test fun reviewingASavedStepPreservesTheDraftAndAllowsRemoval() = runBlocking {
        val capture = Capture()
        val chat = Conversation(this) { capture }
        val plan = SavedPlan.create("Talk", listOf("Practise", "Practise"))
        chat.savePlan(chat.state.value.topic.id, plan)
        val session = SavedPlanSession.open(chat, chat.state.value)!!
        assertFalse(session.beginAsk())
        assertFalse(session.asking)
        chat.useDirect(capture, tools = true)
        chat.edit("How much time should I allow?")
        assertTrue(session.beginAsk())
        assertTrue(session.confirmAsk())
        assertEquals("How much time should I allow?", chat.state.value.draft)
        assertTrue(chat.state.value.inspect().question.contains("Practise"))
        chat.cancelStepPreview()
        assertEquals(chat.state.value.draft, chat.state.value.inspect().question)
        assertTrue(capture.questions.isEmpty())
        assertTrue(session.beginAsk())
        session.select(plan.steps.last().id)
        assertFalse(session.confirmAsk())
        assertNull(chat.state.value.stepGrant)
    }
}
