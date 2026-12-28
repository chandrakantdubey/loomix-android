package app.loomix

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

// Front relief in portrait coordinates. Each sample keeps its original texture coordinate.
// The back of the head is unseen, so restrict turns to the visible front of the rig.
internal class PortraitRig {
    companion object {
        const val COLUMNS = 24
        const val ROWS = 36
        private const val COUNT = (COLUMNS + 1) * (ROWS + 1)
    }

    private val vertices = FloatArray(COUNT * 2)
    private val restX = FloatArray(COUNT)
    private val restY = FloatArray(COUNT)
    private val depth = FloatArray(COUNT)
    private val head = FloatArray(COUNT)
    private val iris = FloatArray(COUNT)
    private val brow = FloatArray(COUNT)
    private val lip = FloatArray(COUNT)
    private val corner = FloatArray(COUNT)
    private val jaw = FloatArray(COUNT)
    private val shoulder = FloatArray(COUNT)

    private fun falloff(x: Float, y: Float): Float {
        val weight = (1f - x * x - y * y).coerceAtLeast(0f)
        return weight * weight
    }

    init {
        for (i in 0 until COUNT) {
            val x = (i % (COLUMNS + 1)) / COLUMNS.toFloat() - .506f
            val y = (i / (COLUMNS + 1)) / ROWS.toFloat()
            restX[i] = x
            restY[i] = (y - .61f) * 4f / 3f
            val eye = abs(x) - .122f
            val neck = ((.82f - y) / .15f).coerceIn(0f, 1f)
            head[i] = neck * neck * (3f - 2f * neck)
            val skull = falloff(x / .34f, (y - .40f) / .39f)
            depth[i] = .06f + .20f * sqrt(skull) + .05f * falloff(x / .095f, (y - .48f) / .11f)
            iris[i] = falloff(eye / .063f, (y - .392f) / .036f)
            brow[i] = falloff(eye / .11f, (y - .337f) / .052f)
            lip[i] = falloff(x / .135f, (y - .578f) / .064f)
            corner[i] = falloff((abs(x) - .098f) / .092f, (y - .58f) / .075f)
            jaw[i] = falloff(x / .215f, (y - .636f) / .096f)
            shoulder[i] = falloff((abs(x) - .33f) / .36f, (y - .886f) / .17f)
        }
    }

    // Rotate around the neck, then project onto the display. Reuse one buffer per portrait.
    fun project(pose: Pose, width: Float, height: Float): FloatArray {
        val yaw = -pose.yaw.coerceIn(-.24f, .24f)
        val pitch = pose.pitch.coerceIn(-.22f, .22f)
        val roll = pose.roll.coerceIn(-.14f, .14f)
        val cy = cos(yaw)
        val sy = sin(yaw)
        val cp = cos(pitch)
        val sp = sin(pitch)
        val cr = cos(roll)
        val sr = sin(roll)
        for (i in 0 until COUNT) {
            val x = restX[i]
            val y = restY[i]
            val side = x * cy + depth[i] * sy
            val front = depth[i] * cy - x * sy
            val vertical = y * cp + front * sp
            val z = front * cp - y * sp
            val scale = 1f + (z - depth[i]) * .18f + pose.forward * .045f
            val dx = ((side * cr - vertical * sr) * scale - x) * head[i]
            val dy = ((side * sr + vertical * cr) * scale - y) * head[i]
            val gaze = iris[i] * (1f - pose.blink)
            val breath = pose.breath * shoulder[i]
            vertices[i * 2] = width * (.506f + x + dx + gaze * pose.eyeX * .010f +
                x * (breath * .6f + lip[i] * pose.spread * pose.voiceLevel * .8f))
            vertices[i * 2 + 1] = height * (.61f + (y + dy) * .75f -
                gaze * pose.eyeY * .006f - brow[i] * pose.eyeLift * .011f -
                corner[i] * pose.smile * .023f - breath * .30f + jaw[i] * pose.voiceLevel * .017f)
        }
        return vertices
    }
}
