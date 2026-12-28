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
        assertTrue(coachBrief(null).contains("do not comment on pace"))
        assertTrue(coachBrief("about 140 words per minute").contains("about 140 words per minute"))
    }
}

class RehearsalRecordTest {
    @Test fun recordsSurviveEncodingAndOlderProfilesStillDecode() {
        val record = RehearsalRecord(title = "Interview", brief = "Scenario: x", startedAt = 1000L,
            seconds = 300, answers = 4, wpm = 142, fillers = 3, coaching = "Good pace.")
        val profile = Profile(name = "Mira", rehearsals = listOf(record))
        assertEquals(listOf(record), Profile.decode(profile.encode()).rehearsals)
        assertFalse(Profile(name = "Mira").encode().decodeToString().contains("rehearsals"))
        assertTrue(Profile.decode(Profile(name = "Mira").encode()).rehearsals.isEmpty())
    }

    @Test fun customBriefQuotesTheGoalAndLimitsItsLength() {
        val brief = customBrief("asking my manager for a raise")
        assertTrue(brief.contains("asking my manager for a raise"))
        assertTrue(brief.contains("stay in role"))
        assertTrue(customBrief("x".repeat(1000)).length < 700)
    }

    @Test fun statsSnapshotGivesNumbersForTheRecord() {
        val stats = RehearsalStats()
        stats.add("um so we start now".split(" "), 3.0)
        val snap = stats.snapshot()
        assertEquals(1, snap.answers)
        assertEquals(100, snap.wpm)
        assertEquals(1, snap.fillers)
    }
}

class DailyReminderTest {
    private val zone = java.time.ZoneId.of("Asia/Kolkata")
    private fun at(hour: Int, minute: Int = 0) = java.time.ZonedDateTime.of(2026, 12, 28, hour, minute, 0, 0, zone)

    @Test fun nextReminderIsLaterTodayWhenTheHourHasNotPassed() {
        assertEquals(2 * 3_600_000L, DailyReminder.delayMillis(at(16), 18))
        assertEquals(30 * 60_000L, DailyReminder.delayMillis(at(17, 30), 18))
    }

    @Test fun nextReminderIsTomorrowWhenTheHourHasPassedOrIsNow() {
        assertEquals(23 * 3_600_000L, DailyReminder.delayMillis(at(19), 18))
        assertEquals(24 * 3_600_000L, DailyReminder.delayMillis(at(18), 18))
    }

    @Test fun invalidHoursAreRejected() {
        assertTrue(runCatching { DailyReminder.delayMillis(at(9), 24) }.isFailure)
        assertTrue(runCatching { DailyReminder.delayMillis(at(9), -1) }.isFailure)
    }
}

class CoachingContextTest {
    @Test fun difficultyChangesTheBriefOnlyForFriendlyAndTough() {
        assertEquals("", difficultyLine("realistic"))
        assertTrue(difficultyLine("friendly").contains("warm"))
        assertTrue(difficultyLine("tough").contains("demanding"))
    }

    @Test fun coachingMentionsLastTimeOnlyWhenThereWasANumber() {
        val earlier = RehearsalRecord(title = "Pitch", brief = "b", startedAt = 1L, seconds = 60,
            answers = 2, wpm = 150, fillers = 7, coaching = "")
        val brief = coachBrief("about 140 words per minute", earlier)
        assertTrue(brief, brief.contains("Last time on this scenario: about 150 words per minute and 7 filler words"))
        assertFalse(coachBrief("x", null).contains("Last time"))
        assertFalse(coachBrief("x", earlier.copy(wpm = 0, fillers = 0)).contains("Last time"))
    }

    @Test fun beginningARehearsalAddsTheChosenDifficulty() = kotlinx.coroutines.runBlocking {
        val api = Sarvam("test-key-123", DEFAULT_PERSONA)
        val chat = Conversation(this) { api }
        chat.useDirect(api, tools = false)
        chat.configure(chat.state.value.preferences.copy(difficulty = "tough"))
        chat.beginRehearsal(Scenario.Pitch)
        assertTrue(api.scenario!!.contains("demanding"))
        chat.finishRehearsal()
    }

    @Test fun clearingRehearsalsEmptiesTheHistory() = kotlinx.coroutines.runBlocking {
        val chat = Conversation(this) { Generator { _, _, _ -> "ok" } }
        chat.clearRehearsals()
        assertTrue(chat.state.value.profile.rehearsals.isEmpty())
    }
}

class TrendTest {
    private fun record(wpm: Int, fillers: Int) = RehearsalRecord(title = "t", brief = "b", startedAt = 0, seconds = 1,
        answers = 1, wpm = wpm, fillers = fillers, coaching = "")

    @Test fun trendShowsOldestToNewestAndNeedsTwoValues() {
        val newestFirst = listOf(record(142, 2), record(135, 4), record(128, 6))
        assertEquals("128 → 135 → 142", trendLine(newestFirst, { it.wpm }))
        assertEquals("6 → 4 → 2", trendLine(newestFirst, { it.fillers }, keepZero = true))
        assertNull(trendLine(listOf(record(142, 2)), { it.wpm }))
        assertNull(trendLine(listOf(record(0, 1), record(150, 1)), { it.wpm }))
    }
}
