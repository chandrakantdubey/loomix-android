package app.loomix

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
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

    @Test fun readAloudStopsWithoutOpeningTheMicrophoneOrAddingATurn() {
        // Android requires a foreground activity to request audio focus on recent devices.
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        ActivityScenario.launch(MainActivity::class.java).use {
            onMain { chat ->
                chat.disable()
                chat.useDirect(object : ToolGenerator {
                    override suspend fun reply(name: String, history: List<Turn>, question: String) = "Example."
                    override fun withTools(name: String, history: List<Turn>, question: String, original: String) =
                        error("Unexpected tool selection")
                }, false)
                chat.edit("Question")
                chat.send()
                val before = chat.state.first { it.canReadAloud }.turns
                val turn = before.single()
                chat.voice.readAloud(context, turn.copy(), Silence(100))
                assertFalse(chat.voice.state.value.active)
                chat.voice.readAloud(context, turn, Silence(1700))
                val playing = chat.voice.state.first { it.phase == VoicePhase.Speaking || !it.active }
                assertTrue(chat.state.value.error, playing.playbackOnly)
                assertEquals("Example.", playing.caption)
                chat.voice.interrupt()
                assertEquals(VoiceState(), chat.voice.state.value)
                chat.voice.readAloud(context, turn, Silence(100))
                chat.voice.state.first { !it.active }
                assertNull(chat.state.value.error)
                assertSame(before, chat.state.value.turns)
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
