package app.loomix

import java.nio.ShortBuffer
import kotlin.math.PI
import kotlin.math.sin
import org.junit.Assert.*
import org.junit.Test

class ArticulationTest {
    private fun tone(hz: Int) = ShortArray(FRAME) { (6500 * sin(2 * PI * hz * it / 16000)).toInt().toShort() }

    @Test fun neverReadsAheadOfPlaybackOrPastTheEnd() {
        val pcm = ShortBuffer.wrap(ShortArray(FRAME) + tone(330) + ShortArray(FRAME))
        assertEquals(Articulation(), articulation(pcm, 0))
        assertEquals(Articulation(), articulation(pcm, FRAME))
        assertTrue(articulation(pcm, FRAME * 2).amplitude > .5f)
        assertEquals(Articulation(), articulation(pcm, pcm.limit()))
        assertEquals(0, pcm.position())
    }

    @Test fun louderSyllablesStillChangeTheVoiceTrace() {
        fun shape(value: Short) = articulation(ShortBuffer.wrap(ShortArray(FRAME) { value }), FRAME - 1)
        assertTrue(shape(9000).amplitude > shape(6000).amplitude)
        assertTrue(shape(Short.MAX_VALUE).amplitude < 1f)
    }

    @Test fun similarVolumeCanDriveDifferentMouthShapesAndInterruptImmediately() {
        val low = articulation(ShortBuffer.wrap(tone(300)), FRAME - 1)
        val high = articulation(ShortBuffer.wrap(tone(2400)), FRAME - 1)
        assertEquals(low.amplitude, high.amplitude, .01f)
        assertTrue(low.spread < 0 && high.spread > 0)
        val scene = CompanionScene()
        val voice = VoiceState(VoicePhase.Speaking, high.amplitude, spread = high.spread)
        val input = sceneInput(ConversationState(), voice, false, false)
        assertTrue(scene.frame(0, input).spread > 0)
        assertEquals(0f, scene.frame(16, SceneInput(Attention.Listening)).spread)
        assertEquals(0f, scene.frame(32, input.copy(still = true)).spread)
    }
}
