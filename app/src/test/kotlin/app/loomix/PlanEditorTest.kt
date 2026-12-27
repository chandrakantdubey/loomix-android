package app.loomix

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class PlanEditorTest {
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

    private fun ids(vararg values: String): () -> String {
        val iterator = values.iterator()
        return { iterator.next() }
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

    private fun setTurns(chat: Conversation, turns: List<Turn>) {
        val stateField = Conversation::class.java.getDeclaredField("current")
        stateField.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val flow = stateField.get(chat) as MutableStateFlow<ConversationState>
        flow.value = flow.value.copy(turns = turns)
    }

    private fun twelveLineReply(): String =
        (1..12).joinToString("\n") { index ->
            if (index == 4 || index == 9) "$index. Pause" else "$index. Step $index"
        }

    private fun parsedSheet(reply: String): Worksheet {
        val plan = proposals(reply).filterIsInstance<Proposal.Plan>().single()
        return Worksheet(plan.steps)
    }

    private fun session(
        chat: Conversation,
        title: String,
        sheet: Worksheet,
        nextId: () -> String,
    ) = PlanEditorSession.capture(
        chat,
        chat.state.value,
        title = title,
        sheet = sheet,
        nextId = nextId,
        clock = { 42L },
    )

    private suspend fun save(session: PlanEditorSession, chat: Conversation) {
        assertTrue(session.beginSave())
        assertTrue(session.confirmSave())
        idle(chat)
        session.sync(chat.state.value)
    }

    @Test fun twelveParsedStepsKeepOrderDuplicatesEditsAndCheckmarks() = runBlocking {
        val store = Store()
        val chat = chat(this, store)
        ready(chat)
        val reply = twelveLineReply()
        val sheet = parsedSheet(reply)
        assertEquals(12, sheet.lines.size)
        assertEquals("Pause", sheet.lines[3])
        assertEquals("Pause", sheet.lines[8])
        val editor = session(
            chat,
            title = "",
            sheet = sheet,
            nextId = ids("plan-12", *(1..12).map { "s$it" }.toTypedArray()),
        )
        assertTrue(editor.needsTitle)
        editor.editTitle("Photo walk")
        editor.editStep(1, "Check the light")
        editor.toggle(0)
        editor.toggle(3)
        editor.undoEdit()
        assertFalse(3 in editor.sheet.completed)
        editor.toggle(3)
        save(editor, chat)
        assertEquals(PlanEditorPhase.Saved, editor.phase)
        val saved = chat.state.value.confirmed.topic.plan!!
        assertEquals("plan-12", saved.id)
        assertEquals("Photo walk", saved.title)
        assertEquals(12, saved.steps.size)
        assertEquals("Step 1", saved.steps[0].text)
        assertEquals("Check the light", saved.steps[1].text)
        assertEquals("Pause", saved.steps[3].text)
        assertEquals("Pause", saved.steps[8].text)
        assertEquals((1..12).map { if (it == 2) "Check the light" else if (it == 4 || it == 9) "Pause" else "Step $it" }, saved.steps.map(PlanStep::text))
        assertTrue(saved.steps[0].done)
        assertTrue(saved.steps[3].done)
        assertFalse(saved.steps[8].done)
        assertEquals(saved.steps.map { it.text }, store.stored!!.topic.plan!!.steps.map { it.text })
        assertEquals(saved.steps.map { it.done }, store.stored!!.topic.plan!!.steps.map { it.done })
    }

    @Test fun editedToolCardPersistsExactReviewedSteps() = runBlocking {
        val store = Store()
        val chat = chat(this, store)
        ready(chat)
        val turn = Turn(
            "Plan a walk",
            "Here is a walk.",
            workspace = WorkspaceCard.Plan("Walk", listOf("Go", "Pause", "Go"), setOf(1)),
        )
        setTurns(chat, listOf(turn))
        val card = turn.workspace as WorkspaceCard.Plan
        val editor = session(
            chat,
            title = card.title,
            sheet = Worksheet(card.steps, card.completed),
            nextId = ids("plan-card", "a", "b", "c"),
        )
        editor.editStep(0, "Leave now")
        editor.toggle(2)
        save(editor, chat)
        val saved = chat.state.value.confirmed.topic.plan!!
        assertEquals(listOf("Leave now", "Pause", "Go"), saved.steps.map(PlanStep::text))
        assertEquals(listOf(false, true, true), saved.steps.map(PlanStep::done))
        assertEquals(1, chat.state.value.turns.size)
        assertEquals(turn, chat.state.value.turns.single())
        chat.updatePlan(turn, listOf("Session only", "Pause", "Go"), setOf(0))
        idle(chat)
        assertEquals(listOf("Leave now", "Pause", "Go"), store.stored!!.topic.plan!!.steps.map { it.text })
        assertEquals(listOf("Session only", "Pause", "Go"), (chat.state.value.turns.single().workspace as WorkspaceCard.Plan).steps)
    }

    @Test fun invalidTitleOrBlankStepDoesNotWrite() = runBlocking {
        val store = Store()
        val chat = chat(this, store)
        ready(chat)
        val before = store.writes
        val untitled = session(chat, "", Worksheet(listOf("One", "Two")), ids("p", "s1", "s2"))
        assertFalse(untitled.beginSave())
        assertEquals("Add a title before saving this plan.", untitled.message)
        untitled.editTitle("Ready")
        untitled.editStep(1, "   ")
        assertFalse(untitled.beginSave())
        assertEquals("Each step needs 1 to ${SavedPlan.MAX_STEP_LENGTH} characters.", untitled.message)
        untitled.editStep(1, "Two")
        untitled.editTitle("x".repeat(SavedPlan.MAX_TITLE_LENGTH + 1))
        assertEquals("Ready", untitled.title)
        assertNull(store.stored?.topic?.plan)
        assertEquals(before, store.writes)
        assertNull(chat.state.value.pendingPlan)
    }

    @Test fun previewCancelAndReplaceConfirmationKeepTheOldPlanUntilStored() = runBlocking {
        val store = Store()
        val chat = chat(this, store)
        ready(chat)
        val first = session(chat, "Pitch", Worksheet(listOf("Open", "Close")), ids("plan-1", "s1", "s2"))
        save(first, chat)
        val writesAfterFirst = store.writes
        val replacement = session(
            chat,
            "Trip",
            Worksheet(listOf("Pack", "Leave"), setOf(0)),
            ids("discarded", "x1", "x2", "plan-2", "t1", "t2"),
        )
        assertEquals("plan-1", replacement.binding.existingPlanId)
        assertEquals(1, replacement.binding.existingRevision)
        assertTrue(replacement.beginSave())
        assertEquals(PlanEditorPhase.ConfirmReplace, replacement.phase)
        assertEquals(listOf("Trip", "✓ Pack", "2. Leave"), replacement.previewLines())
        replacement.cancelPreview()
        idle(chat)
        assertEquals(PlanEditorPhase.Editing, replacement.phase)
        assertEquals("plan-1", store.stored!!.topic.plan!!.id)
        assertEquals(writesAfterFirst, store.writes)
        assertNull(chat.state.value.pendingPlan)
        assertTrue(replacement.beginSave())
        store.gate = CompletableDeferred()
        assertTrue(replacement.confirmSave())
        yield()
        replacement.sync(chat.state.value)
        assertEquals(PlanEditorPhase.Saving, replacement.phase)
        assertEquals("plan-1", chat.state.value.confirmed.topic.plan?.id)
        assertEquals("plan-1", store.stored!!.topic.plan!!.id)
        store.gate!!.complete(Unit)
        idle(chat)
        replacement.sync(chat.state.value)
        assertEquals(PlanEditorPhase.Saved, replacement.phase)
        assertEquals("plan-2", store.stored!!.topic.plan!!.id)
        assertEquals(listOf("Pack", "Leave"), store.stored!!.topic.plan!!.steps.map { it.text })
        assertTrue(store.stored!!.topic.plan!!.steps[0].done)
    }

    @Test fun duplicateConfirmTapsWriteOnce() = runBlocking {
        val store = Store()
        val chat = chat(this, store)
        ready(chat)
        val editor = session(chat, "Pitch", Worksheet(listOf("Open", "Close")), ids("plan-1", "s1", "s2"))
        assertTrue(editor.beginSave())
        assertFalse(editor.beginSave())
        store.gate = CompletableDeferred()
        assertTrue(editor.confirmSave())
        assertFalse(editor.confirmSave())
        yield()
        store.gate!!.complete(Unit)
        idle(chat)
        editor.sync(chat.state.value)
        assertEquals(PlanEditorPhase.Saved, editor.phase)
        assertEquals(1, store.writes)
        assertEquals("plan-1", store.stored!!.topic.plan!!.id)
    }

    @Test fun failedWriteKeepsEditsAndRetryStoresTheSamePlan() = runBlocking {
        val store = Store()
        val chat = chat(this, store)
        ready(chat)
        val editor = session(chat, "Pitch", Worksheet(listOf("Open", "Close")), ids("plan-1", "s1", "s2"))
        editor.editStep(0, "Open slowly")
        editor.toggle(1)
        assertTrue(editor.beginSave())
        store.failNext = true
        assertTrue(editor.confirmSave())
        idle(chat)
        editor.sync(chat.state.value)
        assertEquals(PlanEditorPhase.Failed, editor.phase)
        assertFalse(editor.canEdit)
        assertEquals("Open slowly", editor.sheet.lines[0])
        assertTrue(1 in editor.sheet.completed)
        assertNull(chat.state.value.confirmed.topic.plan)
        assertNull(store.stored?.topic?.plan)
        assertTrue(editor.retry())
        idle(chat)
        editor.sync(chat.state.value)
        assertEquals(PlanEditorPhase.Saved, editor.phase)
        assertEquals("Open slowly", store.stored!!.topic.plan!!.steps[0].text)
        assertTrue(store.stored!!.topic.plan!!.steps[1].done)
    }

    @Test fun discardAfterFailureLeavesEditsAndThePreviousPlan() = runBlocking {
        val store = Store()
        val chat = chat(this, store)
        ready(chat)
        val first = session(chat, "Pitch", Worksheet(listOf("Open", "Close")), ids("plan-1", "s1", "s2"))
        save(first, chat)
        val replacement = session(chat, "Trip", Worksheet(listOf("Pack", "Leave")), ids("plan-2", "t1", "t2"))
        replacement.editStep(0, "Pack bags")
        assertTrue(replacement.beginSave())
        store.failNext = true
        assertTrue(replacement.confirmSave())
        idle(chat)
        replacement.sync(chat.state.value)
        assertEquals(PlanEditorPhase.Failed, replacement.phase)
        replacement.discardFailure()
        assertEquals(PlanEditorPhase.Editing, replacement.phase)
        assertEquals("Pack bags", replacement.sheet.lines[0])
        assertEquals("plan-1", chat.state.value.confirmed.topic.plan?.id)
        assertEquals("plan-1", store.stored!!.topic.plan!!.id)
        assertFalse(chat.state.value.writeFailed)
    }

    @Test fun staleTopicCannotSaveOrReplaceAnotherTopicsPlan() = runBlocking {
        val store = Store()
        val chat = chat(this, store)
        ready(chat)
        val home = chat.state.value.topic.id
        val editor = session(chat, "Pitch", Worksheet(listOf("Open", "Close")), ids("plan-1", "s1", "s2"))
        chat.newTopic("Dinner")
        idle(chat)
        editor.sync(chat.state.value)
        assertFalse(editor.beginSave())
        assertEquals("This topic changed. Open the plan again before saving.", editor.message)
        assertNull(chat.state.value.confirmed.topics.first { it.id == home }.plan)
        assertNull(chat.state.value.topic.plan)
        chat.switchTopic(home)
        idle(chat)
        save(editor, chat)
        val stale = session(chat, "Trip", Worksheet(listOf("Pack", "Leave")), ids("plan-2", "t1", "t2"))
        assertEquals("plan-1", stale.binding.existingPlanId)
        assertEquals(1, stale.binding.existingRevision)
        chat.newTopic("Notes")
        idle(chat)
        stale.sync(chat.state.value)
        assertFalse(stale.beginSave())
        chat.switchTopic(home)
        idle(chat)
        chat.toggleSavedStep(home, "plan-1", "s1", 1)
        idle(chat)
        assertFalse(stale.beginSave())
        assertEquals("The saved plan changed. Open it again before replacing.", stale.message)
        assertEquals("plan-1", store.stored!!.topics.first { it.id == home }.plan!!.id)
        assertEquals(2, store.stored!!.topics.first { it.id == home }.plan!!.revision)
        assertTrue(store.stored!!.topics.first { it.id == home }.plan!!.steps[0].done)
    }

    @Test fun closingAnUnsavedPanelWritesNothingAndDoesNotSendOrShare() = runBlocking {
        val store = Store()
        val sent = mutableListOf<String>()
        store.stored = Profile()
        val chat = Conversation(this, memory = store) {
            Generator { _, _, question ->
                sent.add(question)
                "unused"
            }
        }
        ready(chat)
        val before = store.writes
        val turn = Turn("Plan a walk", twelveLineReply())
        setTurns(chat, listOf(turn))
        chat.edit("Keep this draft")
        val editor = session(chat, "Walk", parsedSheet(turn.reply), ids("plan-x", *(1..12).map { "s$it" }.toTypedArray()))
        editor.editStep(0, "Edited")
        editor.toggle(1)
        assertTrue(editor.beginSave())
        editor.close()
        idle(chat)
        assertNull(chat.state.value.pendingPlan)
        assertNull(chat.state.value.confirmed.topic.plan)
        assertNull(store.stored?.topic?.plan)
        assertEquals(before, store.writes)
        assertEquals(listOf(turn), chat.state.value.turns)
        assertEquals("Keep this draft", chat.state.value.draft)
        assertFalse(chat.state.value.shareNote)
        assertTrue(sent.isEmpty())
        assertFalse(chat.state.value.pending)
    }

    @Test fun successWaitsForDurableAcknowledgement() = runBlocking {
        val store = Store()
        val chat = chat(this, store)
        ready(chat)
        val editor = session(chat, "Pitch", Worksheet(listOf("Open", "Close")), ids("plan-1", "s1", "s2"))
        assertTrue(editor.beginSave())
        store.gate = CompletableDeferred()
        assertTrue(editor.confirmSave())
        yield()
        editor.sync(chat.state.value)
        assertEquals(PlanEditorPhase.Saving, editor.phase)
        assertEquals("Saving plan on this phone…", editor.message)
        assertNull(chat.state.value.confirmed.topic.plan)
        assertEquals(0, store.writes)
        store.gate!!.complete(Unit)
        idle(chat)
        editor.sync(chat.state.value)
        assertEquals(PlanEditorPhase.Saved, editor.phase)
        assertEquals("Saved on this phone.", editor.message)
        assertEquals("plan-1", store.stored!!.topic.plan!!.id)
    }
}
