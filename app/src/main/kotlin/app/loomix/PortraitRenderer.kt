package app.loomix

import android.content.Context
import android.opengl.GLES20.*
import android.opengl.GLES30.glDrawArraysInstanced
import android.opengl.GLES30.glVertexAttribDivisor
import android.opengl.GLSurfaceView
import android.os.SystemClock
import android.util.Log
import java.nio.ByteBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.exp

private class Material(context: Context, particles: Boolean) {
    private val id = glCreateProgram()
    private val pose: Int
    private val spread: Int
    private val motion: Int
    private val camera: Int
    private val focus: Int
    private val scale: Int

    init {
        fun attach(type: Int, file: String) {
            val shader = glCreateShader(type)
            val code = context.assets.open(file).bufferedReader().use { it.readText() }
            glShaderSource(shader, (if (particles) "#define CELLS\n" else "") + code)
            glCompileShader(shader)
            val result = IntArray(1)
            glGetShaderiv(shader, GL_COMPILE_STATUS, result, 0)
            check(result[0] == GL_TRUE) { glGetShaderInfoLog(shader) }
            glAttachShader(id, shader)
            glDeleteShader(shader)
        }
        attach(GL_VERTEX_SHADER, "portrait.vert")
        attach(GL_FRAGMENT_SHADER, "portrait.frag")
        listOf("position", "normal", "closure", "jaw", "brow", "eye", "corner")
            .forEachIndexed { i, name -> glBindAttribLocation(id, i, name) }
        glLinkProgram(id)
        val result = IntArray(1)
        glGetProgramiv(id, GL_LINK_STATUS, result, 0)
        check(result[0] == GL_TRUE) { glGetProgramInfoLog(id) }
        spread = glGetUniformLocation(id, "spread")
        pose = glGetUniformLocation(id, "pose")
        motion = glGetUniformLocation(id, "motion")
        camera = glGetUniformLocation(id, "camera")
        focus = glGetUniformLocation(id, "focus")
        scale = glGetUniformLocation(id, "scale")
    }

    fun bind(frame: Pose, view: Camera, aspectX: Float, aspectY: Float, radius: Float) {
        glUseProgram(id)
        glUniform2f(scale, aspectX, aspectY)
        glUniform4f(camera, view.yaw, view.pitch, view.zoom, radius)
        glUniform1f(spread, frame.spread)
        glUniform4f(pose, frame.yaw, frame.pitch, frame.blink, frame.jaw)
        glUniform4f(motion, frame.roll, frame.breath, frame.brow, frame.time)
        glUniform4f(focus, frame.eyeX, frame.eyeY, frame.light, frame.assembly)
    }
}

internal data class Gaze(val x: Float, val y: Float, val at: Long)

internal class PortraitRenderer(
    private val app: Context,
    private val lowRam: Boolean,
    private val fallback: () -> Unit,
) : GLSurfaceView.Renderer {
    @Volatile var input = SceneInput()
    @Volatile var camera = Camera()
    @Volatile var look = Gaze(0f, 0f, 0)
    @Volatile var saving = false
    @Volatile var resting = false
    private var surface: Material? = null
    private var particles: Material? = null
    private var indexCount = 0
    private val buffers = IntArray(4)
    private var policy = DetailPolicy(false, lowRam)
    private val scene = CompanionScene()
    private var sx = 0f
    private var sy = 0f
    private var previous = 0L
    private var lastDetail: Detail? = null

    private fun upload(index: Int, data: ByteBuffer) {
        val target = if (index == 1) GL_ELEMENT_ARRAY_BUFFER else GL_ARRAY_BUFFER
        glBindBuffer(target, buffers[index])
        glBufferData(target, data.remaining(), data, GL_STATIC_DRAW)
        check(glGetError() == GL_NO_ERROR)
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        particles = null
        try {
            val mesh = PortraitGeometry(app.assets.open("portrait.mesh").use { it.readBytes() })
            surface = Material(app, false)
            glGenBuffers(4, buffers, 0)
            upload(0, mesh.vertices)
            upload(1, mesh.indices)
            indexCount = mesh.indexCount
            if (glGetString(GL_VERSION).startsWith("OpenGL ES 3")) {
                try {
                    val data = app.assets.open("portrait.cells").use { it.readBytes() }
                    upload(2, mesh.instances(data, if (lowRam) Detail.Low.cells else Detail.High.cells))
                    upload(3, PortraitGeometry.prism())
                    particles = Material(app, true)
                } catch (failure: Exception) {
                    Log.w("Portrait", "Using the smooth surface", failure)
                }
            }
            policy = DetailPolicy(particles != null, lowRam)
            glEnable(GL_DEPTH_TEST)
            glEnable(GL_BLEND)
            glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA)
            glClearColor(7f / 255, 10f / 255, 15f / 255, 1f)
        } catch (failure: Exception) {
            surface = null
            Log.w("Portrait", "Using the alternate character", failure)
            fallback()
        }
    }

    override fun onSurfaceChanged(gl: GL10?, w: Int, h: Int) {
        val width = w.coerceAtLeast(1)
        val height = h.coerceAtLeast(1)
        val size = minOf(width, height) * .54f
        sx = size / width
        sy = size / height
        glViewport(0, 0, width, height)
    }

    private fun attributes(buffer: Int, instanced: Boolean) {
        glBindBuffer(GL_ARRAY_BUFFER, buffers[buffer])
        for (i in 0..5) {
            glEnableVertexAttribArray(i)
            glVertexAttribPointer(i, if (i == 5) 1 else 3, GL_FLOAT, false, STRIDE, i * 12)
            if (particles != null) glVertexAttribDivisor(i, if (instanced) 1 else 0)
        }
    }

    override fun onDrawFrame(gl: GL10?) {
        val base = surface ?: return
        val now = SystemClock.uptimeMillis()
        val state = input
        val gaze = look
        val view = camera
        val intensity = exp(-((now - gaze.at - 510L).coerceAtLeast(0L)) / 285f)
        if (state.detail == Detail.Auto && !resting && !saving && !state.still && !state.busyCpu) {
            policy.observe(now - previous)
        }
        previous = now
        val detail = policy.select(state, saving)
        if (detail != lastDetail) {
            Log.d("Portrait", "Surface detail $detail")
            lastDetail = detail
        }
        val pose = scene.frame(now, state, gaze.x * intensity, gaze.y * intensity)
        glClear(GL_COLOR_BUFFER_BIT or GL_DEPTH_BUFFER_BIT)
        base.bind(pose, view, sx, sy, 0f)
        attributes(0, false)
        glDrawElements(GL_TRIANGLES, indexCount, GL_UNSIGNED_SHORT, 0)
        val cells = particles ?: return
        if (detail.cells == 0) return
        val radius = when (detail) {
            Detail.High -> .0123f
            Detail.Medium -> .0175f
            else -> .026f
        }
        cells.bind(pose, view, sx, sy, radius)
        attributes(2, true)
        glBindBuffer(GL_ARRAY_BUFFER, buffers[3])
        glEnableVertexAttribArray(6)
        glVertexAttribPointer(6, 4, GL_FLOAT, false, 16, 0)
        glEnable(GL_CULL_FACE)
        glDrawArraysInstanced(GL_TRIANGLES, 0, 36, detail.cells)
        glDisable(GL_CULL_FACE)
        glDisableVertexAttribArray(6)
        if (glGetError() != GL_NO_ERROR) {
            for (i in 0..5) glVertexAttribDivisor(i, 0)
            particles = null
            policy = DetailPolicy(false, lowRam)
        }
    }
}
