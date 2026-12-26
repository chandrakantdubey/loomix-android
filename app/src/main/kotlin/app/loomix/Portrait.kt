package app.loomix

import android.animation.ValueAnimator
import android.app.ActivityManager
import android.content.Context
import android.opengl.GLSurfaceView
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.view.Choreographer
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.viewinterop.AndroidView
import javax.microedition.khronos.egl.EGL10
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.egl.EGLContext
import javax.microedition.khronos.egl.EGLDisplay

internal fun sceneInput(state: ConversationState, voice: VoiceState, down: Boolean, still: Boolean) =
    SceneInput(
        attention = when {
            voice.phase == VoicePhase.Speaking -> Attention.Speaking
            voice.phase == VoicePhase.Hearing -> Attention.Listening
            voice.phase == VoicePhase.Muted -> Attention.Muted
            state.pending || voice.phase in listOf(VoicePhase.Thinking, VoicePhase.Preparing,
                VoicePhase.Finalizing) -> Attention.Thinking
            voice.active || down -> Attention.Attending
            else -> Attention.Idle
        },
        amplitude = voice.amplitude,
        spread = voice.spread,
        workspace = down,
        busyCpu = state.local != null && state.pending,
        still = still,
        detail = state.preferences.detail,
    )

@Composable
internal fun Portrait(
    state: ConversationState, voice: VoiceState, down: Boolean,
    still: Boolean, modifier: Modifier,
) {
    var view by remember { mutableStateOf<FaceView?>(null) }
    val context = androidx.compose.ui.platform.LocalContext.current
    var failed by remember {
        val info = context.getSystemService(ActivityManager::class.java).deviceConfigurationInfo
        mutableStateOf(info.reqGlEsVersion < 0x20000)
    }
    if (failed) {
        Character(state, modifier, down, voice, still)
        return
    }
    AndroidView(
        factory = { host -> FaceView(host) { failed = true }.also { view = it } },
        modifier = modifier.semantics {
            customActions = listOf(
                CustomAccessibilityAction("Reset view") { view?.resetView(); true },
                CustomAccessibilityAction("Turn left") { view?.orbit(-.2f, 0f); true },
                CustomAccessibilityAction("Turn right") { view?.orbit(.2f, 0f); true },
            )
        },
        onRelease = { view = null },
        update = {
            it.contentDescription = state.name.ifBlank { "Companion" }
            it.update(sceneInput(state, voice, down, still || !ValueAnimator.areAnimatorsEnabled()))
        },
    )
}

// Use a compatible ES 2 config so that a rejected ES 3 context can fall back in place.
private class ContextFactory(private val tryEs3: Boolean) : GLSurfaceView.EGLContextFactory {
    override fun createContext(egl: EGL10, display: EGLDisplay, config: EGLConfig): EGLContext {
        fun create(version: Int) = egl.eglCreateContext(display, config, EGL10.EGL_NO_CONTEXT,
            intArrayOf(0x3098, version, EGL10.EGL_NONE))
        if (tryEs3) {
            val context = create(3)
            if (context != null && context != EGL10.EGL_NO_CONTEXT) return context
            egl.eglGetError()
        }
        return create(2)
    }

    override fun destroyContext(egl: EGL10, display: EGLDisplay, context: EGLContext) {
        egl.eglDestroyContext(display, context)
    }
}

private class FaceView @JvmOverloads constructor(context: Context, failed: () -> Unit = {}) : GLSurfaceView(context), Choreographer.FrameCallback {
    private val manager = context.getSystemService(ActivityManager::class.java)
    private val power = context.getSystemService(PowerManager::class.java)
    private val face = PortraitRenderer(context.applicationContext, manager.isLowRamDevice) { post { failed() } }
    private val clock = Choreographer.getInstance()
    private var next = 0L
    private var nextPowerCheck = 0L
    private var lastActivity = SystemClock.uptimeMillis()
    private var visible = false
    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private val scale = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            face.camera = face.camera.pinch(detector.scaleFactor)
            wake()
            return true
        }
    })
    private val gesture = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            lastTouchX = 2f * e.x / width - 1
            lastTouchY = 1 - 2f * e.y / height
            return performClick()
        }
        override fun onDoubleTap(e: MotionEvent): Boolean {
            resetView()
            return true
        }
        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
            if (!scale.isInProgress && e2.pointerCount == 1) {
                orbit(-distanceX * 1.9f / width, -distanceY * 1.2f / height)
            }
            return true
        }
    })

    init {
        isClickable = true
        setEGLContextClientVersion(2)
        setEGLContextFactory(ContextFactory(manager.deviceConfigurationInfo.reqGlEsVersion >= 0x30000))
        setRenderer(face)
        renderMode = RENDERMODE_WHEN_DIRTY
    }

    // onSingleTapConfirmed calls performClick after double-tap detection.
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        scale.onTouchEvent(event)
        gesture.onTouchEvent(event)
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        face.look = Gaze(lastTouchX, lastTouchY, SystemClock.uptimeMillis())
        wake()
        return true
    }

    fun resetView() {
        face.camera = Camera()
        wake()
    }

    fun orbit(x: Float, y: Float) {
        face.camera = face.camera.orbit(x, y)
        wake()
    }

    fun update(input: SceneInput) {
        if (face.input == input) return
        val previous = face.input
        face.input = input
        if (previous.attention != input.attention || previous.detail != input.detail ||
            previous.still != input.still || previous.workspace != input.workspace) wake()
    }

    private fun wake() {
        lastActivity = SystemClock.uptimeMillis()
        next = 0
        clock.removeFrameCallback(this)
        if (visible && !face.input.still) clock.postFrameCallback(this)
        else if (visible) requestRender()
    }

    override fun onWindowFocusChanged(focused: Boolean) {
        super.onWindowFocusChanged(focused)
        visible = focused && windowVisibility == VISIBLE
        wake()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        visible = hasWindowFocus() && windowVisibility == VISIBLE
        wake()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (!isAttachedToWindow) return
        visible = visibility == VISIBLE && hasWindowFocus()
        wake()
    }

    override fun onDetachedFromWindow() {
        visible = false
        clock.removeFrameCallback(this)
        super.onDetachedFromWindow()
    }

    override fun doFrame(time: Long) {
        if (!visible || face.input.still) return
        val now = SystemClock.uptimeMillis()
        if (now >= nextPowerCheck) {
            face.saving = power.isPowerSaveMode || (Build.VERSION.SDK_INT >= 29 &&
                power.currentThermalStatus >= PowerManager.THERMAL_STATUS_MODERATE)
            nextPowerCheck = now + 3000
        }
        val resting = face.input.attention == Attention.Idle && now - lastActivity > 25000
        face.resting = resting
        val period = when {
            resting -> 100000000L
            face.saving || face.input.busyCpu -> 50000000L
            else -> 33333333L
        }
        if (isShown && time + 1000000L >= next) {
            requestRender()
            next = if (next == 0L || time - next >= period) time + period else next + period
        }
        if (resting) clock.postFrameCallbackDelayed(this, 72) else clock.postFrameCallback(this)
    }
}
