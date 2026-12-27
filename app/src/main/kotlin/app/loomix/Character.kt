package app.loomix

import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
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
import kotlin.math.PI
import kotlin.math.abs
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
    val replyPulse = remember { Animatable(0f) }
    LaunchedEffect(state.turns.lastOrNull()?.reply, still, voice.phase) {
        if (still || voice.phase == VoicePhase.Speaking) {
            replyPulse.snapTo(0f)
            return@LaunchedEffect
        }
        val reply = state.turns.lastOrNull()?.reply.orEmpty()
        if (reply.isBlank()) {
            replyPulse.snapTo(0f)
            return@LaunchedEffect
        }
        val length = reply.length.coerceIn(12, 80)
        replyPulse.snapTo(0f)
        replyPulse.animateTo(1f, tween(length * 40, easing = LinearEasing))
        replyPulse.snapTo(0f)
    }
    val tap = remember { Animatable(0f) }
    var taps by remember { mutableIntStateOf(0) }
    LaunchedEffect(taps, still) {
        if (still || taps == 0) return@LaunchedEffect
        tap.snapTo(0f)
        tap.animateTo(1f, tween(180))
        tap.animateTo(0f, tween(220))
    }
    val spoken = if (voice.phase == VoicePhase.Speaking) {
        abs(sin(now / 90.0)).toFloat() * (.35f + voice.amplitude.coerceIn(0f, 1f) * .65f)
    } else {
        abs(sin(replyPulse.value * PI.toFloat() * 8f)) * replyPulse.value
    }
    val motion = companionMotion(now, state, voice, lookingDown, still, spoken, tap.value)

    Box(
        modifier.semantics { contentDescription = state.name.ifBlank { "Your companion" } }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                enabled = !still,
                role = Role.Button,
                onClickLabel = "Acknowledge",
            ) { taps++ },
        contentAlignment = Alignment.Center,
    ) {
        val pose = Modifier.fillMaxSize().graphicsLayer {
            translationY = motion.sway * 5f + motion.lookDown * 12f + motion.nod * 10f
            rotationZ = motion.tilt * 2.6f + motion.sway * .8f
            val pulse = 1f + motion.sway * .006f + motion.mouth * .01f
            scaleX = pulse
            scaleY = pulse
        }
        Image(
            painter = painterResource(R.drawable.companion_face),
            contentDescription = null,
            contentScale = ContentScale.Fit,
            modifier = pose,
        )
        Image(
            painter = painterResource(R.drawable.companion_face_talk),
            contentDescription = null,
            contentScale = ContentScale.Fit,
            modifier = pose,
            alpha = motion.mouth,
        )
        Image(
            painter = painterResource(R.drawable.companion_face_blink),
            contentDescription = null,
            contentScale = ContentScale.Fit,
            modifier = pose,
            alpha = motion.blink,
        )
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
                    0f to Color(0x553DDCFF).copy(alpha = .18f + motion.glow * .22f),
                    1f to Color.Transparent,
                ),
                radius = size.minDimension * .48f,
                center = center,
            )
        }
    }
}
