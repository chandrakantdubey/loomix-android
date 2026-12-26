package app.loomix

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class CompanionSceneTest {
    @Test fun onlyPlaybackDrivesTheJaw() {
        val chat = ConversationState(pending = true, local = ModelPack.Small)
        fun input(phase: VoicePhase) = sceneInput(chat, VoiceState(phase, 1f), false, false)
        assertTrue(input(VoicePhase.Off).busyCpu)
        assertEquals(Attention.Thinking, input(VoicePhase.Preparing).attention)
        assertEquals(Attention.Speaking, input(VoicePhase.Speaking).attention)
        assertEquals(Attention.Listening, input(VoicePhase.Hearing).attention)
        assertEquals(Attention.Muted, input(VoicePhase.Muted).attention)
        val scene = CompanionScene()
        for (phase in VoicePhase.entries) {
            val frame = scene.frame(phase.ordinal * 100L, input(phase))
            assertEquals(phase == VoicePhase.Speaking, frame.jaw > 0f)
        }
    }

    @Test fun cameraRemainsInInspectionBounds() {
        assertEquals(Camera(.61f, -.26f, .82f), Camera().orbit(-9f, -9f).pinch(.01f))
        assertEquals(Camera(-.61f, .26f, 1.58f), Camera().orbit(9f, 9f).pinch(4f))
    }

    @Test fun attentionAndInterruptionOverrideIdleMotion() {
        val scene = CompanionScene()
        val idle = SceneInput()
        assertEquals(0f, scene.frame(0, idle).assembly)
        assertEquals(1f, scene.frame(1500, idle).assembly)
        assertTrue(scene.frame(2800, idle).blink > .95f)
        val audio = SceneInput(Attention.Speaking, 1f)
        assertTrue(scene.frame(2900, audio).jaw > .45f)
        val listening = SceneInput(Attention.Listening, 1f)
        assertEquals(0f, scene.frame(2910, listening).jaw)
        assertTrue(scene.frame(3010, listening, .8f, -.7f).eyeX > .3f)
        assertTrue(scene.frame(3110, SceneInput(Attention.Thinking)).brow > .2f)
        assertTrue(scene.frame(3210, SceneInput(workspace = true)).eyeY < 0f)
    }

    @Test fun attentionCompletesAssemblyOnce() {
        val scene = CompanionScene()
        scene.frame(0, SceneInput())
        assertEquals(1f, scene.frame(50, SceneInput(Attention.Listening)).assembly)
        assertEquals(1f, scene.frame(100, SceneInput()).assembly)
    }

    @Test fun reducedMotionIsStaticAndFullyAssembled() {
        val scene = CompanionScene()
        val still = SceneInput(Attention.Speaking, 1f, still = true)
        assertEquals(scene.frame(0, still), scene.frame(3000, still))
        assertEquals(1f, scene.frame(3100, still).assembly)
    }

    @Test fun densityAdaptsWithoutEscalationOnWeakDevices() {
        val high = SceneInput(detail = Detail.High)
        assertEquals(Detail.Smooth, DetailPolicy(false, false).select(high, false))
        assertEquals(Detail.Low, DetailPolicy(true, true).select(high, false))
        val policy = DetailPolicy(true, false)
        assertEquals(Detail.High, policy.select(high, false))
        assertEquals(Detail.Low, policy.select(high, true))
        assertEquals(Detail.Low, policy.select(high.copy(busyCpu = true), false))
        assertEquals(Detail.Medium, policy.select(SceneInput(), false))
        repeat(30) { policy.observe(60) }
        assertEquals(Detail.Low, policy.select(SceneInput(), false))
    }

    @Test fun everyCellTracksAValidTriangle() {
        val assets = File("src/main/assets")
        val mesh = PortraitGeometry(assets.resolve("portrait.mesh").readBytes())
        val data = assets.resolve("portrait.cells").readBytes()
        val points = mesh.instances(data, Detail.High.cells).asFloatBuffer()
        assertEquals(24576 * 16, points.remaining())
        while (points.hasRemaining()) {
            repeat(15) { assertTrue(points.get().isFinite()) }
            val region = points.get()
            assertTrue(region == 0f || region == 2f)
        }
        assertThrows(IllegalArgumentException::class.java) { mesh.instances(data.copyOf(8), 1) }
    }
}
