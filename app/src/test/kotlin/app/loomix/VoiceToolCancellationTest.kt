package app.loomix

import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class VoiceToolCancellationTest {
    private val plan = WorkspaceCard.Plan("Practice", listOf("Read", "Rehearse"))
    private val heard = "A complete first sentence with a clear ending."
    private val spokenPlan = heard + "\n\n" + "Second point. ".repeat(12).trim()

    private class Tools : ToolGenerator {
        val waiting = CompletableDeferred<Unit>()
        val cardReady = CompletableDeferred<Unit>()
        lateinit var lateWait: Continuation<Unit>
        lateinit var lateCard: Continuation<Unit>
        val plan = WorkspaceCard.Plan("Practice", listOf("Read", "Rehearse"))
        val stale = WorkspaceCard.Plan("STALE-CARD", listOf("Obsolete", "Plan"))
        var spoken = "Here is the plan."

        override suspend fun reply(name: String, history: List<Turn>, question: String) = "Plain"

        override fun withTools(
            name: String, history: List<Turn>, question: String, original: String,
        ): Flow<ReplyPiece> = flow {
            emit(ReplyPiece.Working("Preparing"))
            when (original) {
                "Wait" -> {
                    waiting.complete(Unit)
                    suspendCoroutine { lateWait = it }
                    emit(ReplyPiece.Result(stale))
                    emit(ReplyPiece.Text("STALE-DELTA"))
                }
                "Card" -> {
                    emit(ReplyPiece.Result(plan))
                    cardReady.complete(Unit)
                    suspendCoroutine { lateCard = it }
                    emit(ReplyPiece.Text("STALE-AFTER-CARD"))
                    emit(ReplyPiece.Result(stale))
                }
                "Speak", "Play" -> {
                    emit(ReplyPiece.Result(plan))
                    emit(ReplyPiece.Text(spoken))
                }
                else -> emit(ReplyPiece.Text("Fresh answer."))
            }
        }
    }

    private open class Audio(private val prompt: () -> String) : Speech {
        override suspend fun transcribe(audio: ShortArray) = prompt()
        override suspend fun synthesize(text: String, language: String, speed: Double) = byteArrayOf(7, 0)
    }

    private fun Conversation.assertVisorIdle() {
        assertEquals(0f, voice.state.value.amplitude)
        assertEquals(0f, voice.state.value.spread)
        assertNull(state.value.toolActivity)
    }

    @Test fun interruptBeforeToolSelectionDropsLateCardAndDelta() = runBlocking {
        val tools = Tools()
        val chat = Conversation(this) { tools }
        chat.useDirect(tools, true)
        var prompt = "Wait"
        val played = mutableListOf<String>()
        chat.voice.process(shortArrayOf(1), Audio { prompt }) { _, part -> played.add(part) }
        tools.waiting.await()
        assertEquals("Preparing", chat.state.value.toolActivity)
        chat.voice.interrupt()
        chat.assertVisorIdle()
        assertTrue(chat.state.value.turns.isEmpty())
        assertTrue(played.isEmpty())

        prompt = "Next"
        chat.voice.process(shortArrayOf(2), Audio { prompt }) { _, part -> played.add(part) }
        withTimeout(2000) { chat.state.first { it.turns.singleOrNull()?.reply == "Fresh answer." } }
        tools.lateWait.resume(Unit)
        yield()
        val turn = chat.state.value.turns.single()
        assertEquals("Next", turn.question)
        assertEquals("Fresh answer.", turn.reply)
        assertNull(turn.workspace)
        assertFalse(turn.reply.contains("STALE-DELTA"))
        assertEquals(listOf("Fresh answer."), played)
        chat.voice.end()
    }

    @Test fun interruptAfterCardArrivesKeepsTheCardOffTheNextTurn() = runBlocking {
        val tools = Tools()
        val chat = Conversation(this) { tools }
        chat.useDirect(tools, true)
        var prompt = "Card"
        chat.voice.process(shortArrayOf(1), Audio { prompt }) { _, _ -> fail("Stale audio") }
        tools.cardReady.await()
        assertNull(chat.state.value.toolActivity)
        chat.voice.interrupt()
        chat.assertVisorIdle()
        assertTrue(chat.state.value.turns.isEmpty())

        prompt = "Next"
        val played = mutableListOf<String>()
        chat.voice.process(shortArrayOf(2), Audio { prompt }) { _, part -> played.add(part) }
        withTimeout(2000) { chat.state.first { it.turns.singleOrNull()?.question == "Next" } }
        tools.lateCard.resume(Unit)
        yield()
        val turn = chat.state.value.turns.single()
        assertEquals("Fresh answer.", turn.reply)
        assertNull(turn.workspace)
        assertFalse(chat.state.value.turns.any { it.reply.contains("STALE-AFTER-CARD") })
        assertEquals(listOf("Fresh answer."), played)
        chat.voice.end()
    }

    @Test fun interruptDuringSynthesisIgnoresLateAudioAndKeepsHistoryEmpty() = runBlocking {
        val tools = Tools()
        val chat = Conversation(this) { tools }
        chat.useDirect(tools, true)
        var prompt = "Speak"
        val synthesizing = CompletableDeferred<Unit>()
        lateinit var lateAudio: Continuation<ByteArray>
        val delayed = object : Audio({ prompt }) {
            override suspend fun synthesize(text: String, language: String, speed: Double): ByteArray {
                synthesizing.complete(Unit)
                return suspendCoroutine { lateAudio = it }
            }
        }
        val played = mutableListOf<String>()
        chat.voice.process(shortArrayOf(9), delayed) { _, part -> played.add(part) }
        synthesizing.await()
        assertEquals(plan, chat.state.value.turns.single().workspace)
        assertEquals(0, chat.state.value.turns.single().playedUntil)
        chat.voice.interrupt()
        chat.assertVisorIdle()
        assertTrue(chat.state.value.history().isEmpty())

        prompt = "Next"
        chat.voice.process(shortArrayOf(3), Audio { prompt }) { _, part -> played.add(part) }
        withTimeout(2000) { chat.state.first { it.turns.lastOrNull()?.reply == "Fresh answer." } }
        val staleBytes = byteArrayOf(4, 0)
        lateAudio.resume(staleBytes)
        yield()
        assertEquals(listOf("Fresh answer."), played)
        assertEquals(listOf(Turn("Next", "Fresh answer.")), chat.state.value.history())
        assertEquals(0, staleBytes[0].toInt())
        chat.voice.end()
    }

    @Test fun interruptMidPlaybackKeepsOnlyFinishedSegmentsAndResetsTheVisor() = runBlocking {
        val tools = Tools().apply { spoken = spokenPlan }
        val chat = Conversation(this) { tools }
        chat.useDirect(tools, true)
        var prompt = "Play"
        var started = 0
        val secondStarted = CompletableDeferred<Unit>()
        chat.voice.process(shortArrayOf(1), Audio { prompt }) { _, _ ->
            if (++started == 2) {
                secondStarted.complete(Unit)
                awaitCancellation()
            }
        }
        secondStarted.await()
        assertEquals(2, started)
        assertEquals(plan, chat.state.value.turns.single().workspace)
        chat.voice.interrupt()
        chat.assertVisorIdle()
        assertEquals(spokenPlan, chat.state.value.turns.single().reply)
        assertEquals(listOf(Turn("Play", heard)), chat.state.value.history())
        assertNull(chat.state.value.history().single().workspace)

        prompt = "Next"
        chat.voice.process(shortArrayOf(2), Audio { prompt }) { _, _ -> }
        withTimeout(2000) { chat.state.first { it.turns.lastOrNull()?.reply == "Fresh answer." } }
        yield()
        assertEquals("Fresh answer.", chat.state.value.turns.last().reply)
        assertNull(chat.state.value.turns.last().workspace)
        assertEquals(heard, chat.state.value.history().first().reply)
        chat.voice.end()
    }
}
