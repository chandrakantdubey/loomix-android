package app.loomix

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class RehearsalTest {
    private fun turns(count: Int) = List(count) { Turn("Q$it", "A$it") }

    @Test fun rehearsalKeepsMoreHistoryThanOrdinaryChat() {
        val ordinary = ConversationState(turns = turns(8), direct = true)
        assertEquals(HISTORY_LIMIT, ContextAssembler.assemble(ordinary, "Next").history.size)
        val rehearsal = ordinary.copy(rehearsal = "Interview")
        assertEquals(8, ContextAssembler.assemble(rehearsal, "Next").history.size)
        val long = rehearsal.copy(turns = turns(20))
        assertEquals(REHEARSAL_HISTORY_LIMIT, ContextAssembler.assemble(long, "Next").history.size)
    }

    @Test fun beginningARehearsalFencesEarlierChatAndSetsTheBrief() = runBlocking {
        val api = Sarvam("test-key-123", DEFAULT_PERSONA)
        val chat = Conversation(this) { api }
        chat.useDirect(api, tools = false)
        chat.beginRehearsal(Scenario.Interview)
        assertEquals("Interview", chat.state.value.rehearsal)
        assertTrue(api.scenario!!.contains("interviewer"))
        val system = api.messages("Mira", emptyList(), "Hi").getJSONObject(0).getString("content")
        assertTrue(system.contains("interviewer"))
        assertTrue(system.contains("Reply in the language the user last spoke"))
        chat.finishRehearsal()
        assertNull(chat.state.value.rehearsal)
        assertNull(api.scenario)
    }

    @Test fun chosenLanguageIsNamedInTheSystemPrompt() {
        val api = Sarvam("test-key-123", DEFAULT_PERSONA)
        api.language = "ta-IN"
        val system = api.messages("Mira", emptyList(), "Hi").getJSONObject(0).getString("content")
        assertTrue(system.contains("Always reply in Tamil"))
    }

    @Test fun voiceLanguageFollowsTheScriptOfTheReply() {
        assertEquals(Tongue.English, Tongue.fromText("Hello there"))
        assertEquals(Tongue.Hindi, Tongue.fromText("नमस्ते, कैसे हैं?"))
        assertEquals(Tongue.Marathi, Tongue.fromText("नमस्कार", "mr-IN"))
        assertEquals(Tongue.Tamil, Tongue.fromText("வணக்கம்"))
        assertEquals(Tongue.Telugu, Tongue.fromText("నమస్తే"))
        assertEquals(Tongue.Bengali, Tongue.fromText("নমস্কার"))
        assertEquals(Tongue.Hindi, Tongue.fromText("Hello नमस्ते"))
        assertEquals(11, Tongue.entries.map { it.code }.toSet().size)
    }

    @Test fun statsReportPaceAndFillers() {
        val stats = RehearsalStats()
        assertNull(stats.summary())
        stats.add("so um I think uh we should start".split(" "), 4.0)
        stats.add("it is good".split(" "), 2.0)
        val summary = stats.summary()!!
        assertTrue(summary, summary.contains("words per minute"))
        assertTrue(summary, summary.contains("2 filler words"))
        assertTrue(summary, summary.contains("2 answers"))
        stats.reset()
        assertNull(stats.summary())
    }

    @Test fun coachBriefIncludesMeasuredNumbersOnlyWhenPresent() {
        assertFalse(coachBrief(null).contains("Measured"))
        assertTrue(coachBrief("about 140 words per minute").contains("about 140 words per minute"))
    }
}
