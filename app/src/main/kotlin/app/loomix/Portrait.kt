package app.loomix

import android.content.Context
import android.opengl.GLES20.*
import android.opengl.GLSurfaceView
import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.abs
import kotlin.math.sin
import kotlinx.coroutines.delay

@Composable
internal fun Portrait(
    state: ConversationState, voice: VoiceState, down: Boolean,
    still: Boolean, modifier: Modifier,
) {
    var view by remember { mutableStateOf<FaceView?>(null) }
    var failed by remember { mutableStateOf(false) }
    if (failed) {
        Character(state, modifier, down, voice, still)
        return
    }
    AndroidView(
        factory = { context -> FaceView(context) { failed = true }.also { view = it } },
        modifier = modifier,
        onRelease = { view = null },
        update = {
            it.contentDescription = state.name.ifBlank { "Companion" }
            it.face.update(state, voice, down, still)
            it.requestRender()
        },
    )
    LaunchedEffect(view, still) {
        val surface = view ?: return@LaunchedEffect
        if (!still) while (true) {
            delay(40)
            if (surface.isShown && surface.hasWindowFocus()) surface.requestRender()
        }
    }
}

private class FaceView(context: Context, failed: () -> Unit) : GLSurfaceView(context) {
    val face = FaceRenderer(context.applicationContext) { post { failed() } }
    init {
        setEGLContextClientVersion(2)
        setEGLConfigChooser(8, 8, 8, 0, 16, 0)
        setRenderer(face)
        renderMode = RENDERMODE_WHEN_DIRTY
    }
}

private class FaceRenderer(private val app: Context, private val failed: () -> Unit) : GLSurfaceView.Renderer {
    private var program = 0
    private var count = 0
    private var width = 1
    private var height = 1
    private var scale = 0
    private var pose = 0
    private var motion = 0
    private var yaw = 0f
    private var pitch = 0f
    private var open = 0f
    private var lastReply: Turn? = null
    @Volatile private var animateUntil = 0L
    @Volatile private var still = false
    @Volatile private var down = false
    @Volatile private var thinking = false
    @Volatile private var listening = false
    @Volatile private var audio = 0f

    fun update(state: ConversationState, voice: VoiceState, down: Boolean, still: Boolean) {
        this.still = still
        this.down = down
        thinking = state.pending || voice.phase == VoicePhase.Thinking
        listening = voice.phase == VoicePhase.Hearing
        audio = voice.amplitude
        val reply = state.turns.lastOrNull()
        if (reply != lastReply) {
            lastReply = reply
            animateUntil = if (voice.active || reply == null) 0L else
                SystemClock.uptimeMillis() + (reply.reply.length * 45L).coerceIn(1000, 4600)
        }
    }

    private fun shader(type: Int, filename: String): Int {
        val code = app.assets.open(filename).bufferedReader().use { it.readText() }
        return glCreateShader(type).also {
            glShaderSource(it, code)
            glCompileShader(it)
            val result = IntArray(1)
            glGetShaderiv(it, GL_COMPILE_STATUS, result, 0)
            check(result[0] == GL_TRUE) { glGetShaderInfoLog(it) }
        }
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        try {
            program = glCreateProgram()
            glAttachShader(program, shader(GL_VERTEX_SHADER, "portrait.vert"))
            glAttachShader(program, shader(GL_FRAGMENT_SHADER, "portrait.frag"))
            glLinkProgram(program)
            val result = IntArray(1)
            glGetProgramiv(program, GL_LINK_STATUS, result, 0)
            check(result[0] == GL_TRUE) { glGetProgramInfoLog(program) }
            glUseProgram(program)
            scale = glGetUniformLocation(program, "scale")
            pose = glGetUniformLocation(program, "pose")
            motion = glGetUniformLocation(program, "motion")
            val data = app.assets.open("portrait.mesh").use { it.readBytes() }
            val buffer = ByteBuffer.allocateDirect(data.size).order(ByteOrder.LITTLE_ENDIAN)
            buffer.put(data).rewind()
            val vertices = buffer.int
            count = buffer.int
            val ids = IntArray(2)
            glGenBuffers(2, ids, 0)
            // 16 floats per vertex, then unsigned 16-bit triangle indices.
            glBindBuffer(GL_ARRAY_BUFFER, ids[0])
            glBufferData(GL_ARRAY_BUFFER, vertices * 64, buffer, GL_STATIC_DRAW)
            buffer.position(8 + vertices * 64)
            glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, ids[1])
            glBufferData(GL_ELEMENT_ARRAY_BUFFER, count * 2, buffer, GL_STATIC_DRAW)
            listOf("position", "normal", "closure", "jaw", "brow", "eye").forEachIndexed { i, key ->
                val location = glGetAttribLocation(program, key)
                glEnableVertexAttribArray(location)
                glVertexAttribPointer(location, if (key == "eye") 1 else 3, GL_FLOAT, false, 64, i * 12)
            }
            glEnable(GL_DEPTH_TEST)
            glEnable(GL_BLEND)
            glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA)
            glClearColor(9f / 255, 14f / 255, 24f / 255, 1f)
        } catch (error: Exception) {
            program = 0
            android.util.Log.w("Portrait", "Unable to initialize portrait", error)
            failed()
        }
    }

    override fun onSurfaceChanged(gl: GL10?, w: Int, h: Int) {
        width = w.coerceAtLeast(1)
        height = h.coerceAtLeast(1)
        glViewport(0, 0, width, height)
    }

    override fun onDrawFrame(gl: GL10?) {
        if (program == 0) return
        val now = SystemClock.uptimeMillis()
        val t = if (still) 0f else (now % 360000L) * .001f
        val blink = (1f - abs(t % 4.23f - 3.8f) * 7.7f).coerceAtLeast(0f)
        val syllable = if (now < animateUntil) .17f + .12f * sin(t * 22) else audio * .59f
        open += (syllable - open) * .58f
        pitch += ((if (down) .15f else if (thinking) -.1f else -.025f) - pitch) * .12f
        yaw += ((if (thinking) -.29f else .065f * sin(t*.78f)) - yaw) * .09f
        glClear(GL_COLOR_BUFFER_BIT or GL_DEPTH_BUFFER_BIT)
        val size = minOf(width, height) * .53f
        glUniform2f(scale, size / width, size / height)
        glUniform4f(pose, if (still) 0f else yaw, if (still) 0f else pitch, blink, if (still) 0f else open)
        glUniform4f(motion, .024f*sin(t*.95f), .035f*sin(t*1.6f),
            if (still) 0f else if (listening || thinking) .55f else .14f + open, t)
        glDrawElements(GL_TRIANGLES, count, GL_UNSIGNED_SHORT, 0)
    }
}
