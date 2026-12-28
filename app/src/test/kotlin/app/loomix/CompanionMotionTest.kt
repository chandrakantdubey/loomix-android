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

    @Test fun reactToConfirmedCompletionOnlyOnceAndNeverToAnotherTopic() {
        val plan = SavedPlan.create("Walk", listOf("Pack", "Leave"))
        val step = plan.toggleStep(plan.steps.first().id, plan.revision)
        val done = step.toggleStep(step.steps.last().id, step.revision)
        val start = Profile(topics = listOf(Topic("Home", plan = plan)))
        fun profile(value: SavedPlan) = start.copy(topics = listOf(start.topic.copy(plan = value)))
        val initial = ConversationState(start).motionCue()
        val pending = ConversationState(profile(step), confirmed = start, saving = true).motionCue()
        val saved = ConversationState(profile(step)).motionCue()
        val finished = ConversationState(profile(done)).motionCue()
        assertEquals(Gesture.None, initial.transition(pending))
        assertEquals(Gesture.Nod, pending.transition(saved))
        assertEquals(Gesture.Celebrate, saved.transition(finished))
        assertEquals(Gesture.None, finished.transition(finished))
        assertEquals(Gesture.None, saved.transition(finished.copy(topic = "other")))
    }

    @Test fun aReplyDirectsAttentionDownAndAnErrorDoesNotCelebrate() {
        val pending = ConversationState(pending = true).motionCue()
        val reply = pending.copy(pending = false, replies = 1)
        assertEquals(Gesture.Present, pending.transition(reply))
        assertEquals(Gesture.Reconsider, pending.transition(reply.copy(failed = true)))
        assertEquals(Gesture.None, pending.transition(pending.copy(pending = false)))
        val scene = CompanionScene()
        scene.frame(0, SceneInput(Attention.Thinking))
        scene.react(Gesture.Present, 0)
        assertTrue(scene.frame(420, SceneInput()).eyeY < -.4f)
    }

    @Test fun tapNodsAndTrackingTakesPriorityOverWorkspace() {
        val scene = CompanionScene()
        scene.react(Gesture.Nod, 0)
        assertTrue(scene.frame(240, SceneInput()).pitch > 0f)
        val touch = SceneInput(workspace = true, tracking = true)
        val pose = scene.frame(340, touch, -1f, 1f)
        assertTrue(pose.eyeX < -.7f && pose.eyeY > .7f)
        assertEquals(0f, scene.frame(440, touch.copy(still = true)).pitch)
    }

    @Test fun hearingLeansForwardAndStillResetsThePose() {
        val scene = CompanionScene()
        val hearing = SceneInput(Attention.Listening)
        val start = scene.frame(0, hearing)
        assertTrue(scene.frame(80, hearing).forward > start.forward)
        assertEquals(0f, scene.frame(120, hearing.copy(still = true)).forward)
        assertEquals(0f, scene.frame(160, SceneInput()).forward)
    }

    @Test fun aWelcomeSoftensAndCompletionBrieflySmiles() {
        val scene = CompanionScene()
        scene.frame(0, SceneInput())
        assertTrue(scene.frame(1100, SceneInput()).smile > 0f)
        for (i in 12..40) scene.frame(i * 100L, SceneInput())
        assertTrue(scene.frame(4100, SceneInput()).smile < .01f)
        scene.react(Gesture.Celebrate, 4200)
        assertTrue(scene.frame(4900, SceneInput()).smile > .4f)
        assertEquals(0f, scene.frame(5000, SceneInput(still = true)).smile)
    }

    @Test fun headTurnsWithoutDraggingTheShoulders() {
        val rig = PortraitRig()
        val rest = CompanionScene().frame(0, SceneInput(still = true))
        val a = rig.project(rest, 432f, 576f).copyOf()
        val b = rig.project(rest.copy(yaw = -.22f), 432f, 576f)
        val nose = (PortraitRig.ROWS / 2 * (PortraitRig.COLUMNS + 1) + PortraitRig.COLUMNS / 2) * 2
        assertTrue(b[nose] > a[nose] + 20f)
        assertEquals(a.last(), b.last())
        assertEquals(a[a.size - 2], b[b.size - 2])
    }

    @Test fun projectedTrianglesKeepTheirWindingAtMotionLimits() {
        val rig = PortraitRig()
        val rest = CompanionScene().frame(0, SceneInput(still = true))
        for (x in listOf(-1f, 1f)) for (y in listOf(-1f, 1f)) for (shape in listOf(-1f, 1f)) {
            val pose = rest.copy(yaw = -.24f * x, pitch = -.22f * y, roll = .14f * x,
                eyeX = x, eyeY = y, eyeLift = 1f, smile = 1f, voiceLevel = .68f, spread = shape, breath = .032f)
            val v = rig.project(pose, 432f, 576f)
            fun area(a: Int, b: Int, c: Int) = (v[b] - v[a]) * (v[c + 1] - v[a + 1]) -
                (v[c] - v[a]) * (v[b + 1] - v[a + 1])
            val stride = (PortraitRig.COLUMNS + 1) * 2
            for (row in 0 until PortraitRig.ROWS) for (col in 0 until PortraitRig.COLUMNS) {
                val i = row * stride + col * 2
                val j = i + stride
                assertTrue("Fold at $row, $col", area(i, i + 2, j) > 0 && area(j + 2, j, i + 2) > 0)
            }
        }
    }
}
