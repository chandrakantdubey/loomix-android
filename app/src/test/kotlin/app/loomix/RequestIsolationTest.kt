package app.loomix

import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class RequestIsolationTest {
    private enum class Route { Gateway, Direct, Local }

    private data class Call(
        val name: String,
        val history: List<Turn>,
        val question: String,
        val original: String? = null,
    ) {
        fun text() = buildString {
            append(name)
            history.forEach {
                append('\n').append(it.question).append('\n').append(it.reply)
                it.workspace?.let { card -> append('\n').append(card) }
            }
            append('\n').append(question)
            original?.let { append('\n').append(it) }
        }
    }

    private class Capture(
        var answer: String = "OK",
        var card: WorkspaceCard? = null,
    ) : ToolGenerator {
        val calls = mutableListOf<Call>()

        override suspend fun reply(name: String, history: List<Turn>, question: String): String {
            calls += Call(name, history, question)
            return answer
        }

        override fun withTools(
            name: String, history: List<Turn>, question: String, original: String,
        ): Flow<ReplyPiece> = flow {
            calls += Call(name, history, question, original)
            card?.let { emit(ReplyPiece.Result(it)) }
            emit(ReplyPiece.Text(answer))
        }
    }

    private class Audio(private val spoken: String = "Question") : Speech {
        override suspend fun transcribe(audio: ShortArray) = spoken
        override suspend fun synthesize(text: String, language: String, speed: Double) = byteArrayOf(1)
    }

    private fun kotlinx.coroutines.CoroutineScope.open(route: Route, capture: Capture): Conversation {
        val chat = Conversation(this) { capture }
        when (route) {
            Route.Gateway -> chat.enable("1234567890")
            Route.Direct -> chat.useDirect(capture, tools = false)
            Route.Local -> chat.useLocal(ModelPack.Small, capture)
        }
        return chat
    }

    private suspend fun Conversation.ask(text: String) {
        edit(text)
        send()
        yield()
    }

    private fun Call.assertOmits(vararg markers: String) {
        val blob = text()
        markers.forEach { marker ->
            assertFalse("Generator arguments contained $marker: $blob", blob.contains(marker))
        }
        history.forEach { turn ->
            assertNull("Structured card entered generator history", turn.workspace)
        }
    }

    @Test fun generatorArgumentsAreNotSerializedNetworkEvidence() = runBlocking {
        val capture = Capture()
        val chat = open(Route.Gateway, capture)
        chat.rename("Mira")
        chat.newTopic("Pitch")
        chat.ask("Hello")
        val call = capture.calls.single()
        assertEquals("Mira", call.name)
        assertEquals("Hello", call.question)
        assertTrue(call.history.isEmpty())
        assertNull(call.original)
        // These assertions inspect Conversation -> Generator arguments only.
        // Sarvam, Gateway and localInput serialization stay out of this task.
        call.assertOmits("Pitch", "1234567890")
    }

    @Test fun cloudNotesStayOutUntilOptInAndLeaveAfterRevocation() = runBlocking {
        for (route in listOf(Route.Gateway, Route.Direct)) {
            val capture = Capture()
            val chat = open(route, capture)
            chat.saveNote("NOTE-CLOUD")
            chat.ask("Hello")
            capture.calls.last().assertOmits("NOTE-CLOUD")
            assertEquals("Hello", capture.calls.last().question)

            chat.shareNote(true)
            chat.ask("Include it")
            assertTrue(capture.calls.last().question.contains("NOTE-CLOUD"))
            assertTrue(capture.calls.last().history.isEmpty())

            chat.shareNote(false)
            chat.ask("Follow up")
            capture.calls.last().assertOmits("NOTE-CLOUD", "Include it")
            assertEquals("Follow up", capture.calls.last().question)
            assertTrue(capture.calls.last().history.isEmpty())
        }
    }

    @Test fun localRequestsIncludeTheActiveNoteWithoutCloudSharing() = runBlocking {
        val capture = Capture()
        val chat = open(Route.Local, capture)
        chat.saveNote("NOTE-LOCAL")
        chat.ask("Hello")
        assertTrue(capture.calls.single().question.contains("NOTE-LOCAL"))
        assertTrue(capture.calls.single().question.endsWith("Hello"))
        assertFalse(chat.state.value.shareNote)
        assertFalse(chat.state.value.assisted)
    }

    @Test fun expiredNotesAndHistoryStayOutOfLaterRequests() = runBlocking {
        for (route in Route.entries) {
            val capture = Capture()
            val chat = open(route, capture)
            val expires = System.currentTimeMillis() + 250
            chat.saveNote("NOTE-EXPIRED", expires)
            if (route != Route.Local) chat.shareNote(true)
            chat.ask("PRIVATE-LIVE")
            assertTrue(capture.calls.last().question.contains("NOTE-EXPIRED"))
            Thread.sleep(300)
            chat.ask("Hello")
            val call = capture.calls.last()
            call.assertOmits("NOTE-EXPIRED", "PRIVATE-LIVE")
            assertEquals("Hello", call.question)
            assertTrue(call.history.isEmpty())
            assertTrue(chat.state.value.history().isEmpty())
        }
    }

    @Test fun providerSwitchFencesEarlierTurnsOnEveryRoute() = runBlocking {
        val capture = Capture()
        val chat = Conversation(this) { capture }
        chat.enable("1234567890")
        chat.ask("PRIVATE-GW")
        chat.disable()
        chat.useLocal(ModelPack.Small, capture)
        chat.ask("Local follow-up")
        capture.calls.last().assertOmits("PRIVATE-GW")
        assertTrue(capture.calls.last().history.isEmpty())

        chat.disable()
        chat.useDirect(capture, tools = false)
        chat.ask("Direct follow-up")
        capture.calls.last().assertOmits("PRIVATE-GW", "Local follow-up")
        assertTrue(capture.calls.last().history.isEmpty())

        chat.disable()
        chat.enable("1234567890")
        chat.ask("Gateway follow-up")
        capture.calls.last().assertOmits("PRIVATE-GW", "Local follow-up", "Direct follow-up")
        assertTrue(capture.calls.last().history.isEmpty())
    }

    @Test fun topicSwitchKeepsOtherTopicFactsOutOfTheNextRequest() = runBlocking {
        for (route in Route.entries) {
            val capture = Capture()
            val chat = open(route, capture)
            chat.newTopic("Pitch")
            val pitch = chat.state.value.topic.id
            chat.saveNote("NOTE-PITCH")
            if (route != Route.Local) chat.shareNote(true)
            chat.ask("PRIVATE-5")
            chat.edit("UNSENT-PITCH")
            chat.newTopic("Dinner")
            chat.saveNote("NOTE-DINNER")
            chat.ask("Recipe")
            val dinner = capture.calls.last()
            dinner.assertOmits("PRIVATE-5", "NOTE-PITCH", "UNSENT-PITCH", "Pitch")
            if (route == Route.Local) {
                assertTrue(dinner.question.contains("NOTE-DINNER"))
                assertTrue(dinner.question.endsWith("Recipe"))
            } else {
                dinner.assertOmits("NOTE-DINNER")
                assertEquals("Recipe", dinner.question)
            }
            assertTrue(dinner.history.isEmpty())

            chat.switchTopic(pitch)
            assertEquals("UNSENT-PITCH", chat.state.value.draft)
            chat.ask("Continue pitch")
            val resumed = capture.calls.last()
            resumed.assertOmits("Recipe", "NOTE-DINNER", "Dinner")
            if (route == Route.Local) assertTrue(resumed.question.contains("NOTE-PITCH"))
            else resumed.assertOmits("NOTE-PITCH")
        }
    }

    @Test fun onlyTheLastThreeEligibleExchangesReachEachRoute() = runBlocking {
        for (route in Route.entries) {
            val capture = Capture()
            val chat = open(route, capture)
            repeat(5) { index ->
                chat.ask("EXCHANGE-$index")
            }
            val history = capture.calls.last().history
            assertEquals(listOf("EXCHANGE-1", "EXCHANGE-2", "EXCHANGE-3"), history.map { it.question })
            capture.calls.last().assertOmits("EXCHANGE-0")
            assertEquals("EXCHANGE-4", capture.calls.last().question)
        }
    }

    @Test fun unsentDraftsStayLocalAndCopiedDraftTextIsSent() = runBlocking {
        for (route in Route.entries) {
            val capture = Capture()
            val chat = open(route, capture)
            chat.ask("Hello")
            chat.edit("UNSENT-DRAFT")
            chat.ask("Follow-up")
            capture.calls.last().assertOmits("UNSENT-DRAFT")
            assertEquals("Follow-up", capture.calls.last().question)

            chat.ask("Please review: COPIED-STEP")
            assertTrue(capture.calls.last().question.contains("COPIED-STEP"))
        }
    }

    @Test fun interruptedSpeechKeepsOnlyHeardTextInTheNextRequest() = runBlocking {
        val heard = "A complete first sentence with a clear ending."
        val unheard = "UNHEARD-TAIL. ".repeat(12).trim()
        val capture = Capture(answer = heard + "\n\n" + unheard)
        val chat = open(Route.Gateway, capture)
        var started = 0
        chat.voice.process(shortArrayOf(1), Audio()) { _, _ ->
            if (++started == 2) awaitCancellation()
        }
        yield()
        assertEquals(2, started)
        chat.voice.interrupt()
        assertEquals(heard + "\n\n" + unheard, chat.state.value.turns.single().reply)
        chat.ask("What was that?")
        val partial = capture.calls.last()
        assertEquals(listOf(Turn("Question", heard)), partial.history)
        partial.assertOmits("UNHEARD-TAIL")
        chat.voice.end()
    }

    @Test fun fullyUnheardRepliesDoNotEnterLaterHistory() = runBlocking {
        val capture = Capture(answer = "UNHEARD-ONLY")
        val chat = open(Route.Gateway, capture)
        chat.voice.process(shortArrayOf(1), Audio()) { _, _ -> awaitCancellation() }
        yield()
        assertEquals("UNHEARD-ONLY", chat.state.value.turns.single().reply)
        assertEquals(0, chat.state.value.turns.single().playedUntil)
        chat.voice.interrupt()
        chat.ask("Continue")
        capture.calls.last().assertOmits("UNHEARD-ONLY", "Question")
        assertTrue(capture.calls.last().history.isEmpty())
        chat.voice.end()
    }

    @Test fun editedChecklistAndStructuredCardsStayOutOfLaterHistory() = runBlocking {
        val plan = WorkspaceCard.Plan("Practice", listOf("Read", "Rehearse"))
        val capture = Capture(answer = "Here is the plan.", card = plan)
        val chat = Conversation(this) { capture }
        chat.useDirect(capture, tools = true)
        chat.ask("Plan a rehearsal")
        val turn = chat.state.value.turns.single()
        assertEquals(plan, turn.workspace)
        chat.updatePlan(turn, listOf("STEP-EDIT", "Rehearse"), setOf(1))
        assertEquals("STEP-EDIT", (chat.state.value.turns.single().workspace as WorkspaceCard.Plan).steps.first())

        chat.ask("What next?")
        val followUp = capture.calls.last()
        followUp.assertOmits("STEP-EDIT", "Read", "Rehearse", "Practice")
        assertEquals("What next?", followUp.question)
        assertEquals("What next?", followUp.original)
        assertEquals(listOf(Turn("Plan a rehearsal", "Here is the plan.")), followUp.history)

        chat.ask("Please review: STEP-EDIT")
        assertTrue(capture.calls.last().question.contains("STEP-EDIT"))
        capture.calls.last().history.forEach { assertNull(it.workspace) }
        assertFalse(capture.calls.last().history.any { it.reply.contains("STEP-EDIT") || it.question.contains("STEP-EDIT") })
    }

    @Test fun sharedNotesReachToolCallsWithoutEnteringTheOriginalUtterance() = runBlocking {
        val capture = Capture(answer = "Here is the plan.", card = WorkspaceCard.Plan("Walk", listOf("Light", "Shoot")))
        val chat = Conversation(this) { capture }
        chat.useDirect(capture, tools = true)
        chat.saveNote("NOTE-TOOL")
        chat.ask("Plan")
        capture.calls.last().assertOmits("NOTE-TOOL")
        assertEquals("Plan", capture.calls.last().original)

        chat.shareNote(true)
        chat.ask("Plan again")
        val shared = capture.calls.last()
        assertTrue(shared.question.contains("NOTE-TOOL"))
        assertEquals("Plan again", shared.original)
        assertFalse(shared.original!!.contains("NOTE-TOOL"))
    }
}
