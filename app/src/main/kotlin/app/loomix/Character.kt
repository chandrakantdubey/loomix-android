package app.loomix

import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.geometry.Size
import kotlin.math.PI
import kotlin.math.sin
import android.os.SystemClock
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.res.imageResource
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

@Composable
fun Character(
    state: ConversationState,
    modifier: Modifier = Modifier,
    lookingDown: Boolean = false,
    voice: VoiceState = VoiceState(),
    still: Boolean = false,
) {
    var now by remember { mutableLongStateOf(SystemClock.uptimeMillis()) }
    var touch by remember(still) { mutableStateOf<Offset?>(null) }
    val resting = !state.pending && !voice.active && touch == null
    LaunchedEffect(still, resting) {
        if (still) return@LaunchedEffect
        while (true) {
            withFrameMillis {
                val frame = SystemClock.uptimeMillis()
                if (!resting || frame - now >= 30L) now = frame
            }
        }
    }
    val scene = remember { CompanionScene() }
    val rig = remember { PortraitRig() }
    val paint = remember {
        Paint(Paint.FILTER_BITMAP_FLAG).apply {
            // Crush the artwork's near-black backdrop to true black so it blends into the screen.
            colorFilter = ColorMatrixColorFilter(ColorMatrix(floatArrayOf(
                1.1f, 0f, 0f, 0f, -22f,
                0f, 1.1f, 0f, 0f, -22f,
                0f, 0f, 1.1f, 0f, -22f,
                0f, 0f, 0f, 1f, 0f,
            )))
        }
    }
    val haptics = LocalHapticFeedback.current
    val face = ImageBitmap.imageResource(R.drawable.companion_face).asAndroidBitmap()
    val talk = ImageBitmap.imageResource(R.drawable.companion_face_talk).asAndroidBitmap()
    val blink = ImageBitmap.imageResource(R.drawable.companion_face_blink).asAndroidBitmap()
    val input = sceneInput(state, voice, lookingDown, still)
    val cue = state.motionCue()
    var previous by remember { mutableStateOf(cue) }
    LaunchedEffect(input.attention, still) {
        if (!still && input.attention == Attention.Listening) {
            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
    }
    LaunchedEffect(cue, still) {
        val action = previous.transition(cue)
        previous = cue
        if (!still && (action != Gesture.None || input.attention == Attention.Idle)) {
            scene.react(action, SystemClock.uptimeMillis())
        }
    }
    Box(
        modifier.semantics { contentDescription = state.name.ifBlank { "Your companion" } }
            .pointerInput(still) {
                if (still) return@pointerInput
                awaitEachGesture {
                    val first = awaitFirstDown(requireUnconsumed = false)
                    try {
                        touch = focusPoint(first.position, size)
                        do {
                            val change = awaitPointerEvent().changes.firstOrNull { it.id == first.id } ?: break
                            if (change.pressed) {
                                touch = focusPoint(change.position, size)
                                if ((change.position - first.position).getDistance() > viewConfiguration.touchSlop) {
                                    change.consume()
                                }
                            }
                        } while (change.pressed)
                    } finally {
                        touch = null
                    }
                }
            }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                enabled = !still,
                role = Role.Button,
                onClickLabel = "Acknowledge",
            ) {
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                scene.react(Gesture.Nod, SystemClock.uptimeMillis())
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize().graphicsLayer()) {
            if (size.minDimension <= 0f) return@Canvas
            val point = touch
            val pose = scene.frame(now, if (point == null) input else input.copy(tracking = true),
                point?.x ?: 0f, -(point?.y ?: 0f))
            val height = minOf(size.height, size.width * 4f / 3f)
            val width = height * .75f
            val vertices = rig.project(pose, width, height)
            val canvas = drawContext.canvas.nativeCanvas
            val checkpoint = canvas.save()
            canvas.translate((size.width - width) / 2f, (size.height - height) / 2f)
            paint.alpha = 255
            canvas.drawBitmapMesh(face, PortraitRig.COLUMNS, PortraitRig.ROWS, vertices, 0, null, 0, paint)
            if (pose.voiceLevel > 0f) {
                paint.alpha = (255f * pose.voiceLevel / .68f).toInt().coerceIn(0, 255)
                canvas.drawBitmapMesh(talk, PortraitRig.COLUMNS, PortraitRig.ROWS, vertices, 0, null, 0, paint)
            }
            if (pose.blink > 0f) {
                // Isolate the lids so a blink cannot close a speaking mouth.
                canvas.clipRect(0f, height * .24f, width, height * .51f)
                paint.alpha = (255f * pose.blink).toInt()
                canvas.drawBitmapMesh(blink, PortraitRig.COLUMNS, PortraitRig.ROWS, vertices, 0, null, 0, paint)
            }
            canvas.restoreToCount(checkpoint)
            drawAura(input.attention, pose, Offset(size.width / 2f, size.height * .47f), height)
            drawCircle(
                Brush.radialGradient(
                    0f to Color(0x553DDCFF).copy(alpha = .18f + pose.light * .22f),
                    1f to Color.Transparent,
                ),
                radius = size.minDimension * .48f,
                center = center,
            )
        }
        Canvas(Modifier.fillMaxSize()) {
            val width = minOf(size.width, size.height * .75f)
            val edge = (size.width - width) / 2f
            drawRect(
                Brush.verticalGradient(
                    0f to Night,
                    .10f to Color.Transparent,
                    .68f to Color.Transparent,
                    1f to Night,
                ),
            )
            drawRect(
                Brush.horizontalGradient(
                    0f to Night,
                    .16f to Color.Transparent,
                    .84f to Color.Transparent,
                    1f to Night,
                    startX = edge, endX = edge + width,
                ),
            )
        }
    }
}

// A halo around the head that shows what the companion is doing: it ripples outward while
// listening, sweeps while thinking and swells with the voice while speaking.
private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawAura(
    attention: Attention, pose: Pose, center: Offset, height: Float,
) {
    val base = height * .43f
    val stroke = 1.5.dp.toPx()
    val t = pose.time
    when (attention) {
        Attention.Listening -> for (i in 0..2) {
            val p = ((t * .55f) + i / 3f) % 1f
            drawCircle(Mint.copy(alpha = (1f - p) * .38f), base * (.9f + p * .5f), center,
                style = Stroke(stroke))
        }
        Attention.Thinking -> {
            val sweep = (t * 140f) % 360f
            val box = Size(base * 2f, base * 2f)
            drawArc(Lilac.copy(alpha = .75f), sweep, 70f, false, center - Offset(base, base), box,
                style = Stroke(stroke * 2f, cap = StrokeCap.Round))
            drawArc(Lilac.copy(alpha = .3f), sweep + 180f, 40f, false, center - Offset(base, base), box,
                style = Stroke(stroke * 2f, cap = StrokeCap.Round))
        }
        Attention.Speaking -> {
            val v = (pose.voiceLevel / .68f).coerceIn(0f, 1f)
            for (i in 0..1) {
                drawCircle(Mint.copy(alpha = (.5f - i * .2f) * (.25f + v)), base * (1f + i * .07f + v * .08f),
                    center, style = Stroke(stroke * (1f + v)))
            }
        }
        Attention.Idle, Attention.Attending -> {
            val b = .5f + .5f * sin(t * 1.4f * PI.toFloat() / 2f)
            drawCircle(Mint.copy(alpha = .05f + .07f * b), base * (.98f + .02f * b), center, style = Stroke(stroke))
        }
        Attention.Muted -> drawCircle(Soft.copy(alpha = .12f), base, center, style = Stroke(stroke))
    }
}
