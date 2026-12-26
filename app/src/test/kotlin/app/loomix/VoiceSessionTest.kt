package app.loomix

import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class VoiceSessionTest {
    private open class Audio : Speech {
        override suspend fun transcribe(audio: ShortArray) = "Question"
        override suspend fun synthesize(text: String, language: String, speed: Double) = byteArrayOf(42)
    }

    @Test fun interruptedSynthesisCannotPlayAfterTheNextTurn() = runBlocking {
        val chat = Conversation(this) { Generator { _, _, _ -> "Answer" } }
        chat.enable("1234567890")
        lateinit var late: Continuation<ByteArray>
        val delayed = object : Audio() {
            override suspend fun synthesize(text: String, language: String, speed: Double) =
                suspendCoroutine { late = it }
        }
        val heard = mutableListOf<String>()
        val first = shortArrayOf(99)
        chat.voice.process(first, delayed) { _, _ -> heard.add("stale") }
        yield()
        assertEquals("Answer", chat.voice.state.value.caption)
        assertTrue(chat.state.value.history().isEmpty())
        chat.voice.interrupt()
        chat.voice.process(shortArrayOf(11), Audio()) { _, text -> heard.add(text) }
        yield()
        val bytes = byteArrayOf(23)
        late.resume(bytes)
        yield()
        assertEquals(listOf("Answer"), heard)
        assertEquals(listOf(Turn("Question", "Answer")), chat.state.value.history())
        assertEquals(0, bytes.single().toInt())
        assertEquals(0, first.single().toInt())
        chat.voice.end()
    }

    @Test fun twoInterruptionsCancelPlaybackAndNeverResumeQueuedClauses() = runBlocking {
        val chat = Conversation(this) { Generator { _, _, _ -> "Long response. ".repeat(20) } }
        chat.enable("1234567890")
        var started = 0
        var stopped = 0
        repeat(2) {
            chat.voice.process(shortArrayOf(1), Audio()) { _, _ ->
                started++
                try { awaitCancellation() } finally { stopped++ }
            }
            yield()
            chat.voice.interrupt()
            yield()
        }
        chat.voice.end()
        yield()
        assertEquals(2, started)
        assertEquals(2, stopped)
        assertFalse(chat.voice.state.value.active)
    }

    @Test fun interruptedPlaybackKeepsGeneratedTextButOnlyFinishedSegmentsReachTheNextRequest() = runBlocking {
        val first = "A complete first sentence with a clear ending."
        val reply = first + "\n\n" + "Second point. ".repeat(12).trim()
        var context = emptyList<Turn>()
        val chat = Conversation(this) { Generator { _, history, _ ->
            context = history
            reply
        } }
        chat.enable("1234567890")
        var started = 0
        chat.voice.process(shortArrayOf(1), Audio()) { _, _ ->
            if (++started == 2) awaitCancellation()
        }
        yield()
        assertEquals(2, started)
        chat.voice.interrupt()
        assertEquals(reply, chat.state.value.turns.single().reply)
        chat.edit("What was that?")
        chat.send()
        yield()
        assertEquals(listOf(Turn("Question", first)), context)
        chat.voice.end()
    }

    @Test fun delayedPlaybackCannotAdvanceAReplacementTurn() = runBlocking {
        val chat = Conversation(this) { Generator { _, _, _ -> "A repeatable answer." } }
        chat.enable("1234567890")
        lateinit var late: Continuation<Unit>
        chat.voice.process(shortArrayOf(1), Audio()) { _, _ -> suspendCoroutine { late = it } }
        yield()
        chat.voice.interrupt()
        chat.voice.process(shortArrayOf(2), Audio()) { _, _ -> awaitCancellation() }
        yield()
        late.resume(Unit)
        yield()
        assertTrue(chat.state.value.history().isEmpty())
        chat.voice.end()
    }

    @Test fun pronunciationUsesWholeNamesWithoutChangingTheTranscript() {
        val profile = Profile(name = "Mira", pronunciation = "Meera")
        val text = "MIRA, Mira and Miranda."
        assertEquals("Meera, Meera and Miranda.", profile.spokenText(text))
        assertEquals(text, profile.copy(name = "").spokenText(text))
        assertEquals("मीरा जी", Profile(name = "मिरा", pronunciation = "मीरा").spokenText("मिरा जी"))
    }

    @Test fun speechStartsBeforeGenerationEndsAndInterruptDiscardsTheTail() = runBlocking {
        val first = "This sentence is ready for speech."
        var cancelled = false
        val chat = Conversation(this) {
            StreamGenerator {
                try {
                    emit(first.dropLast(1))
                    emit(". Next")
                    awaitCancellation()
                } finally {
                    cancelled = true
                }
            }
        }
        chat.enable("1234567890")
        val heard = mutableListOf<String>()
        chat.voice.process(shortArrayOf(1), Audio()) { _, part -> heard.add(part) }
        yield()
        assertEquals(listOf(first), heard)
        assertEquals(first + " Next", chat.state.value.turns.single().reply)
        chat.voice.interrupt()
        yield()
        assertTrue(cancelled)
        assertEquals(first, chat.state.value.history().single().reply)
        assertEquals("", chat.voice.state.value.caption)
        chat.voice.end()
    }

    @Test fun incompleteWordsAndDecimalNumbersStayBuffered() {
        val text = "The temperature is around 23."
        assertTrue(speechSegments(text, final = false).none())
        assertTrue(speechSegments(text + "75 degrees", final = false).none())
        val sentence = text + "75 degrees."
        assertEquals(listOf(sentence), speechSegments(sentence + " More", final = false).toList())
    }

    @Test fun playbackSegmentsPreserveUnicode() {
        val parts = speechSegments("A".repeat(149) + "🙂" + " नमस्ते").toList()
        assertTrue(parts.all { it.length <= 150 && !it.last().isHighSurrogate() })
        assertTrue(parts.last().contains("🙂"))
    }
}
