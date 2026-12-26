package app.loomix

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

// Uses the actual AudioTrack route with silence. No microphone, account or network.
@RunWith(AndroidJUnit4::class)
class PlaybackTest {
    private class Silence(val durationMs: Int) : Speech {
        override suspend fun transcribe(audio: ShortArray) = "Test"
        override suspend fun synthesize(text: String, language: String, speed: Double) =
            ByteArray(durationMs * 32)
    }

    private fun onMain(block: suspend (Conversation) -> Unit) = runBlocking {
        withContext(Dispatchers.Main.immediate) {
            val chat = Conversation(this) { Generator { _, _, _ -> "A short answer." } }
            chat.enable("1234567890")
            try {
                withTimeout(8000) { block(chat) }
            } finally {
                chat.voice.end()
            }
        }
    }

    @Test fun shortClipDrainsEvenWhenSmallerThanTheRouteBuffer() = onMain { chat ->
        chat.voice.process(shortArrayOf(0), Silence(60))
        val result = chat.voice.state.first { it.phase == VoicePhase.Listening || it.phase == VoicePhase.Off }
        assertEquals(chat.state.value.error, VoicePhase.Listening, result.phase)
        assertEquals("A short answer.", chat.state.value.history().single().reply)
    }

    @Test fun repeatedInterruptionsClearCaptionsAndLeaveUnplayedSpeechOutOfHistory() = onMain { chat ->
        repeat(2) {
            chat.voice.process(shortArrayOf(0), Silence(1400))
            val playing = chat.voice.state.first { it.phase == VoicePhase.Speaking || it.phase == VoicePhase.Off }
            assertEquals(chat.state.value.error, VoicePhase.Speaking, playing.phase)
            assertEquals(0f, playing.amplitude)
            chat.voice.interrupt()
            assertEquals(VoiceState(VoicePhase.Listening), chat.voice.state.value)
        }
        delay(1500)
        assertEquals(VoiceState(VoicePhase.Listening), chat.voice.state.value)
        assertEquals(2, chat.state.value.turns.size)
        assertTrue(chat.state.value.history().isEmpty())
    }
}
