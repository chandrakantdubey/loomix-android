package app.loomix

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class StepEditTest {
    private val plan = SavedPlan.create("Talk", listOf("Practise", "Rest"))
    private val topic = Topic("Pitch", plan = plan)
    private val first = plan.steps.first()
    private val grant = StepGrant(topic.id, plan.id, 1, first.id, first.text, 0, 2, RequestRoute.Direct, true)
    private val call = ChatPiece.Call("one", "suggest_step_edit", """{"target":"selected","replacement":"Read aloud"}""")

    private class Store(var profile: Profile) : Memory {
        var fail = false
        var writes = 0
        override suspend fun read() = profile
        override suspend fun write(profile: Profile) {
            writes++
            if (fail) error("Unavailable")
            this.profile = profile
        }
    }

    @Test fun onlyApprovedSavedStepsAcceptAValidatedSuggestion() = runBlocking {
        assertFalse(workspaceSchemas().toString().contains(call.name))
        assertTrue(workspaceSchemas(true).toString().contains(call.name))
        suspend fun parse(c: ChatPiece.Call, g: StepGrant?) = runTool(c, "", g) { error("Unexpected translation") }
        for (g in listOf(null, grant.copy(confirmed = false), grant.copy(route = RequestRoute.Local),
            grant.copy(planId = ContextAssembler.DRAFT_PLAN))) {
            assertTrue(runCatching { parse(call, g) }.exceptionOrNull() is ReplyFailure)
        }
        for (c in listOf(call.copy(id = "bad id"), call.copy(arguments = "{}"),
            call.copy(arguments = call.arguments.replace("selected", "another")),
            call.copy(arguments = call.arguments.replace("Read aloud", " ")),
            call.copy(arguments = call.arguments.replace("Read aloud", "x".repeat(241))),
            call.copy(arguments = call.arguments.replace("Read aloud", first.text)))) {
            assertTrue(runCatching { parse(c, grant) }.exceptionOrNull() is ReplyFailure)
        }
        val duplicate = toolConversation(JSONArray(), "", { _, _ -> flowOf(call, call) }, grant) { error("Unexpected") }
        assertTrue(runCatching { duplicate.toList() }.exceptionOrNull() is ReplyFailure)
    }

    private fun exercise(block: suspend (Conversation, Store, WorkspaceCard.StepEdit) -> Unit) = runBlocking {
        withTimeout(4000) {
            val store = Store(Profile(topics = listOf(topic)))
            val provider = object : ToolGenerator {
                override suspend fun reply(name: String, history: List<Turn>, question: String) = error("No fallback")
                override fun withTools(name: String, history: List<Turn>, question: String, original: String) =
                    error("Missing grant")
                override fun withStep(name: String, history: List<Turn>, question: String, original: String, grant: StepGrant) =
                    toolConversation(JSONArray(), original, { _, enabled ->
                        check(enabled)
                        flowOf(call)
                    }, grant) { error("Unexpected translation") }
            }
            val chat = Conversation(this, memory = store) { provider }
            chat.state.first { it.ready }
            chat.useDirect(provider, true)
            chat.previewStep(plan.id, 1, first.id, first.text, 0, 2)
            check(chat.confirmStepGrant())
            chat.edit("Make this concrete")
            chat.send()
            val state = chat.state.first { !it.pending }
            assertNull(state.stepGrant)
            assertEquals(0, store.writes)
            block(chat, store, state.turns.single().workspace as WorkspaceCard.StepEdit)
        }
    }

    @Test fun applyingTwiceWritesOnceAndUndoPreservesIds() = exercise { chat, store, edit ->
        chat.applyEdit(edit)
        chat.applyEdit(edit)
        assertEquals(plan, chat.state.value.confirmed.topic.plan)
        chat.state.first { !it.saving }
        chat.applyEdit(edit)
        assertEquals(1, store.writes)
        assertEquals(first.copy(text = "Read aloud"), store.profile.topic.plan!!.steps.first())
        chat.applyEdit(edit, undo = true)
        chat.state.first { !it.saving }
        assertEquals(plan.steps, store.profile.topic.plan!!.steps)
        assertEquals(3, store.profile.topic.plan!!.revision)
        chat.applyEdit(edit)
        assertEquals(2, store.writes)
    }

    @Test fun declinedChangeIsInert() = exercise { chat, store, edit ->
        chat.dismissEdit(edit)
        chat.applyEdit(edit)
        assertFalse(chat.state.value.saving)
        assertEquals(plan, store.profile.topic.plan)
    }

    @Test fun stoppedSessionCannotApplySuggestion() = exercise { chat, _, edit ->
        chat.stop()
        chat.applyEdit(edit)
        assertFalse(chat.state.value.saving)
    }

    @Test fun staleRevisionCannotOverwriteManualEdit() = exercise { chat, store, edit ->
        chat.updateSavedPlan(topic.id, plan.id, 1, plan.editStep(first.id, "Manual", 1))
        chat.state.first { !it.saving }
        chat.applyEdit(edit)
        assertFalse(chat.state.value.saving)
        assertEquals("Manual", store.profile.topic.plan!!.steps.first().text)
    }

    @Test fun failedSaveKeepsOriginalUntilRetry() = exercise { chat, store, edit ->
        store.fail = true
        chat.applyEdit(edit)
        val failed = chat.state.first { it.writeFailed }
        assertEquals(plan, failed.confirmed.topic.plan)
        assertEquals(plan, store.profile.topic.plan)
        store.fail = false
        chat.retryWrite()
        chat.state.first { !it.saving }
        assertEquals("Read aloud", store.profile.topic.plan!!.steps.first().text)
    }
}
