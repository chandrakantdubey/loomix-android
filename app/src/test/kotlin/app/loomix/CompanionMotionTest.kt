package app.loomix

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import org.junit.Assert.*
import org.junit.Test

class CompanionMotionTest {
    @Test fun touchCentersAndClampsWhenDraggingOutsideThePortrait() {
        val bounds = IntSize(300, 500)
        assertEquals(Offset.Zero, focusPoint(Offset(150f, 250f), bounds))
        assertEquals(Offset(-1f, 1f), focusPoint(Offset(-80f, 600f), bounds))
    }

    @Test fun stillMotionKeepsTheFaceOpenAndQuiet() {
        val motion = companionMotion(80, ConversationState(), VoiceState(), true, still = true, replyPulse = 1f, tapPulse = 1f)
        assertEquals(0f, motion.blink)
        assertEquals(0f, motion.mouth)
        assertEquals(0f, motion.tilt)
        assertEquals(1f, motion.lookDown)
        assertEquals(0f, motion.nod)
    }

    @Test fun blinkClosesAndReopensOnAShortCycle() {
        assertEquals(0f, blinkAmount(2000, false))
        assertTrue(blinkAmount(70, false) > .9f)
        assertTrue(blinkAmount(140, false) < .05f)
        assertEquals(0f, blinkAmount(70, true))
    }

    @Test fun speakingUsesPlaybackAmplitudeAndIgnoresReplyPulse() {
        val speaking = VoiceState(VoicePhase.Speaking, amplitude = .8f)
        assertEquals(.8f, mouthAmount(speaking, 0f, false))
        assertEquals(0f, mouthAmount(speaking, 1f, true))
        assertEquals(.4f, mouthAmount(VoiceState(), .4f, false))
    }

    @Test fun thinkingListeningAndTapChangeThePose() {
        val thinking = companionMotion(1000, ConversationState(pending = true), VoiceState(), false, false)
        assertEquals(1f, thinking.tilt)
        val listening = companionMotion(1000, ConversationState(), VoiceState(VoicePhase.Hearing), false, false)
        assertTrue(listening.glow > .6f)
        val tapped = companionMotion(1000, ConversationState(), VoiceState(), false, false, tapPulse = 1f)
        assertEquals(1f, tapped.nod)
    }
}
