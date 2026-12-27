package app.loomix

import android.Manifest
import android.content.pm.PackageManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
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
        assertNotNull(chat.voice.lastTiming?.firstPlaybackProgressNs)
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
        val timing = chat.voice.lastTiming
        assertNotNull(timing)
        assertNotNull(timing!!.stopRequestedNs)
        assertNotNull(timing.queueInvalidatedNs)
        assertNotNull(timing.playbackHeadStoppedNs)
        assertNotNull(timing.listeningResumedNs)
        assertNotNull(timing.utteranceFinalizedNs)
        assertNotNull(timing.interruptedGeneration)
        assertEquals(2L, timing.turn)
        // Track head frames are an internal marker, not an audible measurement.
        assertTrue(timing.summary().contains("playback_head_frames="))
        assertTrue(timing.summary().contains("utterance_finalized_ns="))
        assertFalse(timing.summary().contains("A short answer."))
    }

    @Test fun backgroundingEndsSilentPlayback() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            check(scenario.state == Lifecycle.State.RESUMED) {
                "Start with the phone awake and unlocked to exercise the pause transition."
            }
            lateinit var chat: Conversation
            scenario.onActivity { activity ->
                chat = ViewModelProvider(activity)[CompanionModel::class.java].conversation
            }
            runBlocking {
                withContext(Dispatchers.Main.immediate) {
                    withTimeout(8000) {
                        chat.state.first { it.ready }
                        chat.disable()
                        chat.useDirect(object : ToolGenerator {
                            override suspend fun reply(name: String, history: List<Turn>, question: String) =
                                "A short answer."
                            override fun withTools(
                                name: String, history: List<Turn>, question: String, original: String,
                            ) = error("Unexpected tool selection")
                        }, false)
                        chat.voice.process(shortArrayOf(0), Silence(1700))
                        val playing = chat.voice.state.first { it.phase == VoicePhase.Speaking || !it.active }
                        assertEquals(chat.state.value.error, VoicePhase.Speaking, playing.phase)
                    }
                }
                scenario.moveToState(Lifecycle.State.CREATED)
                withContext(Dispatchers.Main.immediate) {
                    withTimeout(4000) { chat.voice.state.first { !it.active } }
                    assertEquals(VoiceState(), chat.voice.state.value)
                    chat.voice.end()
                }
            }
        }
    }

    @Test fun deniedMicrophoneDoesNotStartCapture() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        ActivityScenario.launch(MainActivity::class.java).use {
            onMain { chat ->
                assertEquals(
                    PackageManager.PERMISSION_DENIED,
                    context.checkSelfPermission(Manifest.permission.RECORD_AUDIO),
                )
                chat.voice.start(context, Silence(60))
                val stopped = chat.voice.state.first { !it.active || it.phase == VoicePhase.Listening }
                assertFalse(stopped.active)
                assertNotNull(chat.state.value.error)
            }
        }
    }
}
