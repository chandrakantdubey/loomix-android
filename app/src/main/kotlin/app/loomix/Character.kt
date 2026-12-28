package app.loomix

import android.graphics.Paint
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
    val paint = remember { Paint(Paint.FILTER_BITMAP_FLAG) }
    val face = ImageBitmap.imageResource(R.drawable.companion_face).asAndroidBitmap()
    val talk = ImageBitmap.imageResource(R.drawable.companion_face_talk).asAndroidBitmap()
    val blink = ImageBitmap.imageResource(R.drawable.companion_face_blink).asAndroidBitmap()
    val input = sceneInput(state, voice, lookingDown, still)
    val cue = state.motionCue()
    var previous by remember { mutableStateOf(cue) }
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
            ) { scene.react(Gesture.Nod, SystemClock.uptimeMillis()) },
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
