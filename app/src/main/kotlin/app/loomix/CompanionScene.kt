package app.loomix

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin

internal enum class Attention { Idle, Attending, Listening, Thinking, Speaking, Muted }

enum class Detail(val label: String, val cells: Int) {
    Auto("Auto", 0), Smooth("Smooth", 0), Low("Low", 4096),
    Medium("Medium", 12288), High("High", 24576),
}

internal data class SceneInput(
    val attention: Attention = Attention.Idle,
    val amplitude: Float = 0f,
    val workspace: Boolean = false,
    val busyCpu: Boolean = false,
    val still: Boolean = false,
    val detail: Detail = Detail.Auto,
    val spread: Float = 0f,
    val tracking: Boolean = false,
)

internal data class Camera(val yaw: Float = 0f, val pitch: Float = 0f, val zoom: Float = 1f) {
    fun orbit(dx: Float, dy: Float) = copy(
        yaw = (yaw - dx).coerceIn(-.61f, .61f),
        pitch = (pitch + dy).coerceIn(-.26f, .26f),
    )

    fun pinch(factor: Float) = copy(zoom = (zoom * factor).coerceIn(.82f, 1.58f))
}

internal data class Pose(
    val yaw: Float, val pitch: Float, val roll: Float,
    val blink: Float, val voiceLevel: Float, val eyeLift: Float,
    val eyeX: Float, val eyeY: Float, val breath: Float,
    val light: Float, val assembly: Float, val time: Float,
    val spread: Float = 0f,
    val forward: Float = 0f,
    val smile: Float = 0f,
)

// Only the renderer advances this clock. No messages or credentials cross the scene boundary.
internal class CompanionScene {
    private fun pulse(age: Float, peak: Float, halfWidth: Float): Float {
        val u = (1f - abs(age - peak) / halfWidth).coerceIn(0f, 1f)
        return u * u * (3f - 2f * u)
    }

    private var lastMs = -1L
    private var assembled = false
    private var startMs = -1L
    private var lastInput = SceneInput()
    private var interruptedUntil = 0L
    private var yaw = 0f
    private var pitch = 0f
    private var roll = 0f
    private var forward = 0f
    private var smile = 0f
    private var voiceLevel = 0f
    private var spread = 0f
    private var eyeLift = 0f
    private var eyeX = 0f
    private var eyeY = 0f
    private var light = 0f

    private var gesture = Gesture.None
    private var gestureStart = 0L
    private var hearingStart = 0L
    private var emphasis = 0f

    fun react(action: Gesture, now: Long) {
        gesture = action
        gestureStart = now
    }

    fun frame(now: Long, input: SceneInput, lookX: Float = 0f, lookY: Float = 0f): Pose {
        if (startMs < 0) startMs = now
        val dt = if (lastMs < 0) .04f else (now - lastMs).coerceIn(0, 100) * .001f
        lastMs = now
        val elapsed = now - startMs
        val t = (elapsed % 3600000L) * .001f
        val speaking = input.attention == Attention.Speaking
        if (!speaking && lastInput.attention == Attention.Speaking) {
            voiceLevel = 0f
            spread = 0f
            interruptedUntil = now + 320
        }
        if (input.attention == Attention.Listening && lastInput.attention != Attention.Listening) {
            hearingStart = now
        }
        val changed = lastInput.attention != input.attention
        val showingReply = (gesture == Gesture.Present || gesture == Gesture.Reconsider) &&
            lastInput.attention == Attention.Thinking &&
            input.attention == Attention.Idle
        if (input.still || input.tracking || (changed && !showingReply)) {
            gesture = Gesture.None
            emphasis = 0f
        }
        lastInput = input
        if (input.still || elapsed >= 1150L || input.attention != Attention.Idle ||
            lookX != 0f || lookY != 0f) assembled = true
        if (input.still) {
            voiceLevel = 0f
            spread = 0f
            forward = 0f
            smile = 0f
            return Pose(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, .25f, 1f, 0f)
        }
        val listening = input.attention == Attention.Listening
        val thinking = input.attention == Attention.Thinking
        val engaged = input.attention != Attention.Idle || now < interruptedUntil
        val k = 1f - exp(-dt * 6f)
        val gaze = 1f - exp(-dt * 17f)
        val idle = if (engaged) .2f else 1f
        val age = (now - gestureStart) * .001f
        val hearing = (now - hearingStart) * .001f
        val celebrate = gesture == Gesture.Celebrate
        val nod = when {
            listening -> .075f * pulse(hearing, .55f, .39f)
            speaking -> .065f * emphasis
            celebrate -> .20f * pulse(age, .24f, .24f) + .15f * pulse(age, .65f, .20f)
            gesture == Gesture.Nod -> .21f * pulse(age, .24f, .24f)
            else -> 0f
        }
        val lift = if (celebrate) pulse(age, .52f, .52f) else 0f
        val welcome = if (!engaged && !input.tracking) pulse(t, 1.1f, 1.1f) else 0f
        val warmth = when {
            speaking || thinking || listening || gesture == Gesture.Reconsider -> 0f
            celebrate -> pulse(age, .7f, .7f)
            gesture == Gesture.Nod -> .68f * pulse(age, .45f, .45f)
            else -> .6f * welcome
        }
        smile += (warmth - smile) * k
        val hesitation = if (gesture == Gesture.Reconsider) pulse(age, .46f, .46f) else 0f
        val present = if (gesture == Gesture.Present) pulse(age, .42f, .42f) else 0f
        val gazeX = when {
            input.tracking -> lookX
            present > 0f -> .32f * present
            thinking -> -.5f
            input.workspace -> .23f
            else -> lookX + .18f * sin(t * 1.3f) * idle
        }
        val gazeY = when {
            input.tracking -> lookY
            input.workspace -> -.75f
            present > 0f -> -.82f * present
            thinking -> .42f
            else -> lookY
        }
        eyeX += (gazeX.coerceIn(-1f, 1f) - eyeX) * gaze
        eyeY += (gazeY.coerceIn(-1f, 1f) - eyeY) * gaze
        yaw += (-eyeX * .23f + idle * sin(t * .87f) * .074f - yaw) * k
        pitch += (-.028f - eyeY * .20f + nod + .018f * sin(t * 1.5f) - pitch) * k
        forward += ((if (listening) 1f else 0f) - forward) * k
        val lean = when {
            thinking -> .095f
            listening -> -.05f
            else -> .024f * sin(t * .9f) - .074f * welcome - hesitation * .11f + lift * .055f
        }
        roll += (lean - roll) * k
        val target = if (speaking) input.amplitude.coerceIn(0f, 1f) * .68f else 0f
        voiceLevel += (target - voiceLevel) * (1f - exp(-dt * if (target > voiceLevel) 34f else 19f))
        emphasis += (voiceLevel - emphasis) * (1f - exp(-dt * 9f))
        val shape = if (speaking) input.spread.coerceIn(-1f, 1f) else 0f
        spread += (shape - spread) * (1f - exp(-dt * 23f))
        eyeLift += ((if (thinking || listening) .55f else .11f + voiceLevel * .38f + lift * .72f + hesitation * .4f) - eyeLift) * k
        light += ((when {
            listening -> .9f
            thinking -> .65f + .22f * sin(t * 5)
            speaking -> .42f + voiceLevel
            else -> .22f + lift * .72f
        }) - light) * k
        val clock = t % 12.8f
        val blink = (1f - minOf(abs(clock - 2.8f), abs(clock - 7.65f),
            abs(clock - 11.1f)) * 8.7f).coerceAtLeast(0f)
        val assembly = if (assembled) 1f else elapsed / 1150f
        return Pose(yaw, pitch, roll, blink, voiceLevel, eyeLift, eyeX, eyeY,
            .032f * sin(t * 1.65f), light, assembly, t, spread, forward, smile)
    }
}

// Back off sustained slow rendering. Avoid oscillating detail during a conversation.
internal class DetailPolicy(private val instancing: Boolean, private val lowRam: Boolean) {
    private var slow = 0
    private var ceiling = Detail.Medium
    fun select(input: SceneInput, saving: Boolean): Detail {
        if (!instancing || input.detail == Detail.Smooth) return Detail.Smooth
        if (input.busyCpu || saving || lowRam) return Detail.Low
        return if (input.detail == Detail.Auto) ceiling else input.detail
    }

    fun observe(intervalMs: Long) {
        if (intervalMs !in 1..200) return
        slow = (slow + if (intervalMs > 48) 2 else -1).coerceAtLeast(0)
        if (slow >= 36) ceiling = Detail.Low
    }
}
