package app.loomix

import java.io.IOException
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class VoiceCancellationTest {
    private open class Audio : Speech {
        override suspend fun transcribe(audio: ShortArray) = "Question"
        override suspend fun synthesize(text: String, language: String, speed: Double) = byteArrayOf(7, 0)
    }

    private fun Conversation.assertIdleVisor() {
        assertEquals(0f, voice.state.value.amplitude)
        assertEquals(0f, voice.state.value.spread)
    }

    private fun VoiceTiming.assertStopOrder() {
        val stop = checkNotNull(stopRequestedNs)
        val invalidated = checkNotNull(queueInvalidatedNs)
        val head = checkNotNull(playbackHeadStoppedNs)
        assertTrue(stop <= invalidated)
        assertTrue(invalidated <= head)
        listeningResumedNs?.let { assertTrue(head <= it) }
        val line = summary()
        assertFalse(line.contains("Question"))
        assertFalse(line.contains("Answer"))
        assertFalse(line.contains("PRIVATE"))
    }

    @Test fun muteCancelsPlaybackAndLateSynthesisCannotResume() = runBlocking {
        withTimeout(2000) {
            val chat = Conversation(this) { Generator { _, _, _ -> "Answer" } }
        chat.connect()
            var late: Continuation<ByteArray>? = null
            val delayed = object : Audio() {
                override suspend fun synthesize(text: String, language: String, speed: Double) =
                    suspendCoroutine { late = it }
            }
            val heard = mutableListOf<String>()
            chat.voice.process(shortArrayOf(1), delayed) { _, part -> heard.add(part) }
            try {
                yield()
                chat.voice.mute()
                assertEquals(VoicePhase.Muted, chat.voice.state.value.phase)
                chat.voice.lastTiming!!.assertStopOrder()
                late!!.resume(byteArrayOf(9, 0))
                yield()
                assertTrue(heard.isEmpty())
                assertTrue(chat.state.value.history().isEmpty())
                chat.voice.mute()
                assertEquals(VoicePhase.Listening, chat.voice.state.value.phase)
            } finally {
                late?.let { runCatching { it.resume(byteArrayOf(0, 0)) } }
                chat.voice.end()
            }
        }
    }

    @Test fun explicitStopEndsTheSessionAndDropsQueuedSpeech() = runBlocking {
        val chat = Conversation(this) { Generator { _, _, _ -> "Long response. ".repeat(12) } }
        chat.connect()
        var started = 0
        chat.voice.process(shortArrayOf(1), Audio()) { _, _ ->
            started++
            awaitCancellation()
        }
        yield()
        assertEquals(1, started)
        chat.voice.end()
        yield()
        assertEquals(VoiceState(), chat.voice.state.value)
        chat.voice.lastTiming!!.assertStopOrder()
        assertNull(chat.voice.lastTiming!!.listeningResumedNs)
        assertTrue(chat.state.value.history().isEmpty())
    }

    @Test fun routeChangeAndFocusLossEndTheActiveTurn() = runBlocking {
        val chat = Conversation(this) { Generator { _, _, _ -> "Answer" } }
        chat.connect()
        chat.voice.process(shortArrayOf(1), Audio()) { _, _ -> awaitCancellation() }
        yield()
        chat.voice.noteRouteChange()
        assertEquals(VoiceState(), chat.voice.state.value)
        assertEquals("Audio route changed. Tap Talk to resume.", chat.state.value.error)
        chat.voice.lastTiming!!.assertStopOrder()

        chat.edit("")
        val again = Conversation(this) { Generator { _, _, _ -> "Answer" } }
        again.connect()
        again.voice.process(shortArrayOf(2), Audio()) { _, _ -> awaitCancellation() }
        yield()
        again.voice.noteFocusLost()
        assertEquals(VoiceState(), again.voice.state.value)
        assertEquals("Audio focus changed. Tap Talk to resume.", again.state.value.error)
        again.voice.end()
        chat.voice.end()
    }

    @Test fun oneDroppedRequestKeepsVoiceRunningButTwoEndItAndLeaveTextAvailable() = runBlocking {
        val chat = Conversation(this) { Generator { _, _, _ -> "Answer" } }
        chat.connect()
        val failing = object : Audio() {
            override suspend fun transcribe(audio: ShortArray): String =
                throw IOException("offline")
        }
        chat.voice.process(shortArrayOf(4), failing) { _, _ -> fail("No playback after a failed transcription") }
        yield()
        assertEquals(VoicePhase.Listening, chat.voice.state.value.phase)
        assertEquals("Connection problem. Say that again.", chat.state.value.error)
        chat.voice.process(shortArrayOf(4), failing) { _, _ -> fail("No playback after a failed transcription") }
        yield()
        assertEquals(VoiceState(), chat.voice.state.value)
        assertEquals("Voice unavailable. You can still type.", chat.state.value.error)
        chat.edit("Typed instead")
        assertEquals("Typed instead", chat.state.value.draft)
        chat.voice.end()
    }

    @Test fun delayedSynthesisAfterInterruptDoesNotPlayAndKeepsTimestampsContentFree() = runBlocking {
        withTimeout(2000) {
            val chat = Conversation(this) { Generator { _, _, _ -> "PRIVATE-ANSWER" } }
        chat.connect()
            var late: Continuation<ByteArray>? = null
            val delayed = object : Audio() {
                override suspend fun transcribe(audio: ShortArray) = "PRIVATE-QUESTION"
                override suspend fun synthesize(text: String, language: String, speed: Double) =
                    suspendCoroutine { late = it }
            }
            val heard = mutableListOf<String>()
            chat.voice.process(shortArrayOf(3), delayed) { _, part -> heard.add(part) }
            try {
                yield()
                assertEquals("PRIVATE-ANSWER", chat.voice.state.value.caption)
                chat.voice.interrupt()
                val timing = chat.voice.lastTiming!!
                timing.assertStopOrder()
                assertNotNull(timing.listeningResumedNs)
                assertNotNull(timing.transcribeNs)
                val stale = byteArrayOf(5, 0)
                late!!.resume(stale)
                yield()
                assertNull(chat.voice.lastTiming!!.synthesizeNs)
                assertTrue(heard.isEmpty())
                assertEquals(0, stale[0].toInt())
                chat.assertIdleVisor()
            } finally {
                late?.let { runCatching { it.resume(byteArrayOf(0, 0)) } }
                chat.voice.end()
            }
        }
    }

    @Test fun playbackOwnershipDoesNotStartAfterStop() {
        val ownership = PlaybackOwnership()
        val track = Any()
        var plays = 0
        var aborts = 0
        assertTrue(ownership.attach({ true }, track, { plays++ }, { aborts++ }))
        ownership.stop { }
        assertFalse(ownership.owns(track))
        val next = Any()
        assertFalse(ownership.attach({ false }, next, { plays++ }, { aborts++ }))
        assertEquals(1, plays)
        assertEquals(1, aborts)
        assertFalse(ownership.owns(next))
    }

    @Test fun measureSpeechRecordsDurationWithoutKeepingThePayload() = runBlocking {
        var now = 1_000_000L
        val secret = "PRIVATE-SPEECH"
        val (value, elapsed) = measureSpeech({ now }) {
            now += 25_000_000L
            secret
        }
        assertEquals(secret, value)
        assertEquals(25_000_000L, elapsed)
    }
}
