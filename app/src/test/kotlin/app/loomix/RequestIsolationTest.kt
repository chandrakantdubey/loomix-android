package app.loomix

import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class RequestIsolationTest {
    private enum class Route { Connected, Direct }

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
            Route.Connected -> chat.connect()
            Route.Direct -> chat.useDirect(capture, tools = false)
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
        val chat = open(Route.Connected, capture)
        chat.rename("Mira")
        chat.newTopic("Pitch")
        chat.ask("Hello")
        val call = capture.calls.single()
        assertEquals("Mira", call.name)
        assertEquals("Hello", call.question)
        assertTrue(call.history.isEmpty())
        assertNull(call.original)
        // These assertions inspect Conversation -> Generator arguments only.
        call.assertOmits("Pitch", "1234567890")
    }

    @Test fun savedNotesNeverLeaveThePhone() = runBlocking {
        for (route in listOf(Route.Connected, Route.Direct)) {
            val capture = Capture()
            val chat = open(route, capture)
            chat.saveNote("NOTE-CLOUD")
            chat.ask("Hello")
            capture.calls.last().assertOmits("NOTE-CLOUD")
            assertEquals("Hello", capture.calls.last().question)

                        chat.ask("Include it")
            capture.calls.last().assertOmits("NOTE-CLOUD")

                        chat.ask("Follow up")
            capture.calls.last().assertOmits("NOTE-CLOUD")
            assertEquals("Follow up", capture.calls.last().question)
        }
    }

    @Test fun providerSwitchFencesEarlierTurnsOnEveryRoute() = runBlocking {
        val capture = Capture()
        val chat = Conversation(this) { capture }
        chat.connect()
        chat.ask("PRIVATE-GW")
        chat.disable()
        chat.useDirect(capture, tools = false)
        chat.ask("Direct follow-up")
        capture.calls.last().assertOmits("PRIVATE-GW")
        assertTrue(capture.calls.last().history.isEmpty())

        chat.disable()
        chat.connect()
        chat.ask("Reconnect follow-up")
        capture.calls.last().assertOmits("PRIVATE-GW", "Direct follow-up")
        assertTrue(capture.calls.last().history.isEmpty())
    }

    @Test fun topicSwitchKeepsOtherTopicFactsOutOfTheNextRequest() = runBlocking {
        for (route in Route.entries) {
            val capture = Capture()
            val chat = open(route, capture)
            chat.newTopic("Pitch")
            val pitch = chat.state.value.topic.id
            chat.saveNote("NOTE-PITCH")
            chat.ask("PRIVATE-5")
            chat.edit("UNSENT-PITCH")
            chat.newTopic("Dinner")
            chat.saveNote("NOTE-DINNER")
            chat.ask("Recipe")
            val dinner = capture.calls.last()
            dinner.assertOmits("PRIVATE-5", "NOTE-PITCH", "UNSENT-PITCH", "Pitch")
            dinner.assertOmits("NOTE-DINNER")
            assertEquals("Recipe", dinner.question)
            assertTrue(dinner.history.isEmpty())

            chat.switchTopic(pitch)
            assertEquals("UNSENT-PITCH", chat.state.value.draft)
            chat.ask("Continue pitch")
            val resumed = capture.calls.last()
            resumed.assertOmits("Recipe", "NOTE-DINNER", "Dinner")
            resumed.assertOmits("NOTE-PITCH")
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
        val chat = open(Route.Connected, capture)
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
        val chat = open(Route.Connected, capture)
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

    @Test fun savedNotesStayOutOfToolCallsAndTheOriginalUtterance() = runBlocking {
        val capture = Capture(answer = "Here is the plan.", card = WorkspaceCard.Plan("Walk", listOf("Light", "Shoot")))
        val chat = Conversation(this) { capture }
        chat.useDirect(capture, tools = true)
        chat.saveNote("NOTE-TOOL")
        chat.ask("Plan")
        capture.calls.last().assertOmits("NOTE-TOOL")
        assertEquals("Plan", capture.calls.last().original)

                chat.ask("Plan again")
        val shared = capture.calls.last()
        shared.assertOmits("NOTE-TOOL")
        assertEquals("Plan again", shared.original)
        assertFalse(shared.original!!.contains("NOTE-TOOL"))
    }
}
