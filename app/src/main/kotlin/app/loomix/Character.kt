package app.loomix

import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import kotlin.math.sin

@Composable
fun Character(
    state: ConversationState,
    modifier: Modifier = Modifier,
    lookingDown: Boolean = false,
    voice: VoiceState = VoiceState(),
    still: Boolean = false,
) {
    var now by remember { mutableLongStateOf(SystemClock.uptimeMillis()) }
    LaunchedEffect(still) {
        if (still) return@LaunchedEffect
        while (true) {
            withFrameMillis { now = SystemClock.uptimeMillis() }
        }
    }
    var touch by remember { mutableStateOf(Offset.Zero) }
    val focusX by animateFloatAsState(if (still) 0f else touch.x, tween(210), label = "Follow horizontally")
    val focusY by animateFloatAsState(if (still) 0f else touch.y, tween(210), label = "Follow vertically")
    val target = companionMotion(0, state, voice, lookingDown, still)
    val tilt by animateFloatAsState(target.tilt, tween(380), label = "Thinking")
    val down by animateFloatAsState(target.lookDown, tween(320), label = "Workspace")
    val lean by animateFloatAsState(if (voice.phase == VoicePhase.Hearing) 1f else 0f,
        tween(260), label = "Listening")
    val glow by animateFloatAsState(target.glow, tween(130), label = "Light")
    val tap = remember { Animatable(0f) }
    var taps by remember { mutableIntStateOf(0) }
    LaunchedEffect(taps, still) {
        if (still || taps == 0) return@LaunchedEffect
        tap.snapTo(0f)
        tap.animateTo(1f, tween(180))
        tap.animateTo(0f, tween(220))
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
                            if (change.pressed) touch = focusPoint(change.position, size)
                        } while (change.pressed)
                    } finally {
                        touch = Offset.Zero
                    }
                }
            }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                enabled = !still,
                role = Role.Button,
                onClickLabel = "Acknowledge",
            ) { taps++ },
        contentAlignment = Alignment.Center,
    ) {
        // Transform the three aligned layers together. Frame updates only invalidate drawing.
        Box(Modifier.fillMaxSize().graphicsLayer {
            if (!still) {
                val sway = sin(now / 1430.0).toFloat()
                val drift = sin(now / 2350.0).toFloat()
                val nod = tap.value
                translationX = size.width * (.008f * drift + .028f * focusX)
                translationY = size.height * (.009f * sway + .026f * down + .035f * nod + .022f * focusY)
                rotationY = focusX * 8f + drift * 1.3f
                rotationX = -focusY * 5f - down * 3f - nod * 6f
                rotationZ = tilt * 3f + sway * .8f + focusX * 1.5f
                cameraDistance = size.maxDimension * 4f
                scaleX = 1f + sway * .006f + lean * .04f
                scaleY = scaleX
            }
        }) {
            Image(painterResource(R.drawable.companion_face), null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
            Image(painterResource(R.drawable.companion_face_talk), null, Modifier.fillMaxSize().graphicsLayer {
                alpha = mouthAmount(voice, 0f, still)
            }, contentScale = ContentScale.Fit)
            Image(painterResource(R.drawable.companion_face_blink), null, Modifier.fillMaxSize().graphicsLayer {
                alpha = blinkAmount(now, still)
            }, contentScale = ContentScale.Fit)
        }
        Canvas(Modifier.fillMaxSize()) {
            drawRect(
                Brush.verticalGradient(
                    0f to Night,
                    .10f to Color.Transparent,
                    .72f to Color.Transparent,
                    1f to Night,
                ),
            )
            drawRect(
                Brush.horizontalGradient(
                    0f to Night,
                    .10f to Color.Transparent,
                    .90f to Color.Transparent,
                    1f to Night,
                ),
            )
            drawCircle(
                Brush.radialGradient(
                    0f to Color(0x553DDCFF).copy(alpha = .18f + glow * .22f),
                    1f to Color.Transparent,
                ),
                radius = size.minDimension * .48f,
                center = center,
            )
        }
    }
}
