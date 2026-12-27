package app.loomix

import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class VoiceTurnTakingTest {
    private open class Audio(private val prompt: () -> String = { "Question" }) : Speech {
        override suspend fun transcribe(audio: ShortArray) = prompt()
        override suspend fun synthesize(text: String, language: String, speed: Double) = byteArrayOf(7, 0)
    }

    private fun Conversation.assertIdleVisor() {
        assertEquals(0f, voice.state.value.amplitude)
        assertEquals(0f, voice.state.value.spread)
        assertEquals("", voice.state.value.caption)
    }

    private fun VoiceTiming.assertContentFree(vararg forbidden: String) {
        val line = summary()
        forbidden.forEach { assertFalse(line.contains(it)) }
        assertFalse(line.contains("Question"))
        assertTrue(line.contains("session="))
        assertTrue(line.contains("turn="))
        assertTrue(line.contains("generation="))
        assertTrue(line.contains("interrupted_generation="))
        assertTrue(line.contains("utterance_finalized_ns="))
        assertTrue(line.contains("first_playback_progress_ns="))
    }

    @Test fun twoInterruptionsAcrossThreeTurnsKeepHistoryAndTurnIdentity() = runBlocking {
        withTimeout(3000) {
            val first = "A complete first sentence with a clear ending."
            val longReply = first + "\n\n" + "Second point. ".repeat(12).trim()
            var replies = 0
            val chat = Conversation(this) {
                Generator { _, _, _ ->
                    replies++
                    if (replies == 1) "First answer." else longReply
                }
            }
            chat.enable("1234567890")
            var prompt = "One"
            chat.voice.process(shortArrayOf(1), Audio { prompt }) { _, _ -> }
            withTimeout(2000) { chat.voice.state.first { it.phase == VoicePhase.Listening } }
            assertEquals(listOf(Turn("One", "First answer.")), chat.state.value.history())
            val completed = chat.voice.lastTiming!!
            assertEquals(1L, completed.turn)
            assertNotNull(completed.utteranceFinalizedNs)
            assertNotNull(completed.firstPlaybackProgressNs)
            assertNotNull(completed.listeningResumedNs)
            completed.assertContentFree("First answer.", "One")

            prompt = "Two"
            var started = 0
            chat.voice.process(shortArrayOf(2), Audio { prompt }) { _, _ ->
                if (++started == 2) awaitCancellation()
            }
            yield()
            assertEquals(2, started)
            val secondGeneration = chat.voice.lastTiming!!.generation
            chat.voice.interrupt()
            chat.assertIdleVisor()
            val interrupted = chat.voice.lastTiming!!
            assertEquals(2L, interrupted.turn)
            assertEquals(secondGeneration, interrupted.interruptedGeneration)
            assertNotNull(interrupted.stopRequestedNs)
            assertNotNull(interrupted.queueInvalidatedNs)
            assertNotNull(interrupted.listeningResumedNs)
            assertEquals(listOf(Turn("One", "First answer."), Turn("Two", first)), chat.state.value.history())

            prompt = "Three"
            started = 0
            chat.voice.process(shortArrayOf(3), Audio { prompt }) { _, _ ->
                if (++started == 2) awaitCancellation()
            }
            yield()
            val thirdGeneration = chat.voice.lastTiming!!.generation
            val thirdTurn = chat.voice.lastTiming!!.turn
            chat.voice.interrupt()
            chat.assertIdleVisor()
            val again = chat.voice.lastTiming!!
            assertEquals(3L, thirdTurn)
            assertEquals(3L, again.turn)
            assertEquals(thirdGeneration, again.interruptedGeneration)
            assertEquals(
                listOf(Turn("One", "First answer."), Turn("Two", first), Turn("Three", first)),
                chat.state.value.history(),
            )
            assertTrue(chat.voice.recentTimings.any { it.turn == 1L && it.interruptedGeneration == null })
            assertTrue(chat.voice.recentTimings.any { it.turn == 2L && it.interruptedGeneration == secondGeneration })
            assertTrue(chat.voice.recentTimings.any { it.turn == 3L && it.interruptedGeneration == thirdGeneration })
            again.assertContentFree("Second point", "Three")
            chat.voice.end()
        }
    }

    @Test fun lateAudioAndToolResultsCannotChangeANewerTurnOrItsMeasurements() = runBlocking {
        withTimeout(3000) {
            val tools = object : ToolGenerator {
                val cardReady = CompletableDeferred<Unit>()
                var lateCard: Continuation<Unit>? = null
                override suspend fun reply(name: String, history: List<Turn>, question: String) = "Plain"
                override fun withTools(
                    name: String, history: List<Turn>, question: String, original: String,
                ): Flow<ReplyPiece> = flow {
                    if (original == "Plan") {
                        emit(ReplyPiece.Result(WorkspaceCard.Plan("Practice", listOf("Read"))))
                        emit(ReplyPiece.Text("Here is the plan for your next walk. More"))
                        cardReady.complete(Unit)
                        suspendCoroutine { lateCard = it }
                        emit(ReplyPiece.Text("STALE-DELTA"))
                    } else {
                        emit(ReplyPiece.Text("Fresh answer."))
                    }
                }
            }
            val chat = Conversation(this) { tools }
            chat.useDirect(tools, true)
            var prompt = "Plan"
            val synthesizing = CompletableDeferred<Unit>()
            var lateAudio: Continuation<ByteArray>? = null
            val delayed = object : Audio({ prompt }) {
                override suspend fun synthesize(text: String, language: String, speed: Double): ByteArray {
                    synthesizing.complete(Unit)
                    return suspendCoroutine { lateAudio = it }
                }
            }
            val played = mutableListOf<String>()
            try {
                chat.voice.process(shortArrayOf(1), delayed) { _, part -> played.add(part) }
                synthesizing.await()
                tools.cardReady.await()
                withTimeout(2000) { while (tools.lateCard == null) yield() }
                chat.voice.interrupt()
                prompt = "Next"
                chat.voice.process(shortArrayOf(2), Audio { prompt }) { _, part -> played.add(part) }
                withTimeout(2000) { chat.voice.state.first { it.phase == VoicePhase.Listening } }
                val newer = chat.voice.lastTiming!!
                checkNotNull(tools.lateCard).resume(Unit)
                checkNotNull(lateAudio).resume(byteArrayOf(4, 0))
                tools.lateCard = null
                lateAudio = null
                yield()
                val after = chat.voice.lastTiming!!
                assertEquals(newer.turn, after.turn)
                assertEquals(newer.generation, after.generation)
                assertEquals(newer.transcribeNs, after.transcribeNs)
                assertEquals(newer.synthesizeNs, after.synthesizeNs)
                assertEquals(newer.firstPlaybackProgressNs, after.firstPlaybackProgressNs)
                assertEquals("Next", chat.state.value.turns.last().question)
                assertEquals("Fresh answer.", chat.state.value.turns.last().reply)
                assertNull(chat.state.value.turns.last().workspace)
                assertEquals(listOf("Fresh answer."), played)
                after.assertContentFree("STALE", "Fresh answer.", "Next")
            } finally {
                tools.lateCard?.resume(Unit)
                lateAudio?.resume(byteArrayOf(0, 0))
                chat.voice.end()
            }
        }
    }

    @Test fun midSentenceCorrectionKeepsOnlyFinishedSegments() = runBlocking {
        withTimeout(3000) {
            val first = "Start at the gate and check the light."
            val reply = first + "\n\n" + "Then shoot the reflections. ".repeat(8).trim()
            var prompt = "Plan a photo walk"
            val chat = Conversation(this) {
                Generator { _, _, question ->
                    if (question.startsWith("No,")) "Use the river path first."
                    else reply
                }
            }
            chat.enable("1234567890")
            var started = 0
            chat.voice.process(shortArrayOf(1), Audio { prompt }) { _, _ ->
                if (++started == 2) awaitCancellation()
            }
            yield()
            chat.voice.interrupt()
            chat.assertIdleVisor()
            prompt = "No, start at the river"
            chat.voice.process(shortArrayOf(2), Audio { prompt }) { _, _ -> }
            withTimeout(2000) { chat.voice.state.first { it.phase == VoicePhase.Listening } }
            assertEquals(
                listOf(Turn("Plan a photo walk", first), Turn("No, start at the river", "Use the river path first.")),
                chat.state.value.history(),
            )
            assertEquals(2L, chat.voice.lastTiming!!.turn)
            assertNull(chat.voice.lastTiming!!.interruptedGeneration)
            chat.voice.end()
        }
    }

    @Test fun languageChangeUsesHindiThenEnglishWithoutLeakingTheInterruptedReply() = runBlocking {
        withTimeout(3000) {
            val languages = mutableListOf<String>()
            var prompt = "Say hello"
            var lateHindi: Continuation<ByteArray>? = null
            val chat = Conversation(this) {
                Generator { _, _, question ->
                    if (question.contains("Hindi")) "नमस्ते। यह योजना तीन चरणों में है।"
                    else "Hello again."
                }
            }
            chat.enable("1234567890")
            val speech = object : Audio({ prompt }) {
                override suspend fun synthesize(text: String, language: String, speed: Double): ByteArray {
                    languages.add(language)
                    return if (language == "hi-IN") suspendCoroutine { lateHindi = it } else byteArrayOf(7, 0)
                }
            }
            try {
                chat.voice.process(shortArrayOf(1), speech) { _, _ -> }
                withTimeout(2000) { chat.voice.state.first { it.phase == VoicePhase.Listening } }
                assertEquals(listOf("en-IN"), languages)

                prompt = "Now in Hindi"
                chat.voice.process(shortArrayOf(2), speech) { _, _ -> fail("Interrupted Hindi audio must not play") }
                withTimeout(2000) { while (lateHindi == null) yield() }
                assertTrue(languages.contains("hi-IN"))
                chat.voice.interrupt()
                chat.assertIdleVisor()
                assertTrue(chat.state.value.history().none { it.reply.contains("नमस्ते") })

                prompt = "Back to English"
                chat.voice.process(shortArrayOf(3), Audio { prompt }) { _, _ -> }
                withTimeout(2000) { chat.voice.state.first { it.phase == VoicePhase.Listening } }
                lateHindi!!.resume(byteArrayOf(9, 0))
                yield()
                assertEquals("Hello again.", chat.state.value.turns.last().reply)
                assertEquals(3L, chat.voice.lastTiming!!.turn)
                assertTrue(chat.state.value.history().none { it.reply.contains("नमस्ते") })
            } finally {
                lateHindi?.let { runCatching { it.resume(byteArrayOf(0, 0)) } }
                chat.voice.end()
            }
        }
    }

    @Test fun interruptedPlanExplanationKeepsTheCardOffLaterHistory() = runBlocking {
        withTimeout(3000) {
            val heard = "A complete first sentence with a clear ending."
            val spokenPlan = heard + "\n\n" + "Second point. ".repeat(12).trim()
            val plan = WorkspaceCard.Plan("Practice", listOf("Read", "Rehearse"))
            val tools = object : ToolGenerator {
                override suspend fun reply(name: String, history: List<Turn>, question: String) = "Plain"
                override fun withTools(
                    name: String, history: List<Turn>, question: String, original: String,
                ): Flow<ReplyPiece> = flow {
                    if (original == "Explain") {
                        emit(ReplyPiece.Result(plan))
                        emit(ReplyPiece.Text(spokenPlan))
                    } else {
                        emit(ReplyPiece.Text("Fresh answer."))
                    }
                }
            }
            val chat = Conversation(this) { tools }
            chat.useDirect(tools, true)
            var prompt = "Explain"
            var started = 0
            val second = CompletableDeferred<Unit>()
            chat.voice.process(shortArrayOf(1), Audio { prompt }) { _, _ ->
                if (++started == 2) {
                    second.complete(Unit)
                    awaitCancellation()
                }
            }
            second.await()
            assertEquals(plan, chat.state.value.turns.single().workspace)
            chat.voice.interrupt()
            chat.assertIdleVisor()
            assertEquals(listOf(Turn("Explain", heard)), chat.state.value.history())
            assertNull(chat.state.value.history().single().workspace)
            assertNotNull(chat.voice.lastTiming!!.interruptedGeneration)
            prompt = "Next"
            chat.voice.process(shortArrayOf(2), Audio { prompt }) { _, _ -> }
            withTimeout(2000) { chat.voice.state.first { it.phase == VoicePhase.Listening } }
            assertEquals(heard, chat.state.value.history().first().reply)
            assertNull(chat.state.value.turns.last().workspace)
            chat.voice.end()
        }
    }

    @Test fun missingMarkersStayUnsetAndMuteOrRouteChangeKeepsInterruptedIdentity() = runBlocking {
        withTimeout(3000) {
            val chat = Conversation(this) { Generator { _, _, _ -> "Answer" } }
            chat.enable("1234567890")
            chat.voice.process(shortArrayOf(1), Audio()) { _, _ -> awaitCancellation() }
            yield()
            val playing = chat.voice.lastTiming!!
            assertNull(playing.speechDetectedNs)
            assertTrue(playing.summary().contains("speech_detected_ns=na"))
            assertNotNull(playing.utteranceFinalizedNs)
            assertNotNull(playing.firstPlaybackProgressNs)
            val generation = playing.generation
            chat.voice.mute()
            assertEquals(VoicePhase.Muted, chat.voice.state.value.phase)
            assertEquals(generation, chat.voice.lastTiming!!.interruptedGeneration)
            assertNull(chat.voice.lastTiming!!.listeningResumedNs)
            chat.voice.mute()
            assertEquals(VoicePhase.Listening, chat.voice.state.value.phase)
            chat.assertIdleVisor()

            chat.voice.process(shortArrayOf(2), Audio()) { _, _ -> awaitCancellation() }
            yield()
            val beforeRoute = chat.voice.lastTiming!!
            chat.voice.noteRouteChange()
            assertEquals(VoiceState(), chat.voice.state.value)
            assertEquals(beforeRoute.session, chat.voice.lastTiming!!.session)
            assertEquals(beforeRoute.turn, chat.voice.lastTiming!!.turn)
            assertEquals(beforeRoute.generation, chat.voice.lastTiming!!.interruptedGeneration)
            assertNull(chat.voice.lastTiming!!.listeningResumedNs)
            chat.voice.lastTiming!!.assertContentFree("Answer")
            chat.voice.end()
        }
    }

    @Test fun stalePlaybackCannotRewriteTheNextTurnsMeasurements() = runBlocking {
        withTimeout(3000) {
            val chat = Conversation(this) { Generator { _, _, _ -> "A repeatable answer." } }
            chat.enable("1234567890")
            lateinit var late: Continuation<Unit>
            chat.voice.process(shortArrayOf(1), Audio()) { _, _ -> suspendCoroutine { late = it } }
            yield()
            chat.voice.interrupt()
            chat.voice.process(shortArrayOf(2), Audio()) { _, _ -> }
            withTimeout(2000) { chat.voice.state.first { it.phase == VoicePhase.Listening } }
            val newer = chat.voice.lastTiming!!
            late.resume(Unit)
            yield()
            val after = chat.voice.lastTiming!!
            assertEquals(2L, after.turn)
            assertEquals(newer.generation, after.generation)
            assertEquals(newer.utteranceFinalizedNs, after.utteranceFinalizedNs)
            assertEquals(newer.firstPlaybackProgressNs, after.firstPlaybackProgressNs)
            assertEquals(newer.listeningResumedNs, after.listeningResumedNs)
            assertEquals(listOf(Turn("Question", "A repeatable answer.")), chat.state.value.history())
            chat.assertIdleVisor()
            chat.voice.end()
        }
    }
}
