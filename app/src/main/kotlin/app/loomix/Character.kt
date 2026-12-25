package app.loomix

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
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
    val phase = if (still) 0f else {
        val idle = rememberInfiniteTransition(label = "Hover")
        idle.animateFloat(
            0f, (2 * PI).toFloat(), infiniteRepeatable(tween(18000, easing = LinearEasing)),
            label = "Breathing and gaze",
        ).value
    }
    val tilt by animateFloatAsState(if (state.pending && !still) 1f else 0f, label = "Thinking")
    val attention by animateFloatAsState(if (lookingDown && !still) 1f else 0f, label = "Look at workspace")
    var replay by remember { mutableIntStateOf(0) }
    val expression = remember { Animatable(1f) }
    val lips = remember { Path() }
    // A brief silent expression for the greeting and each completed text reply.
    LaunchedEffect(state.turns.size, replay, still) {
        if (still) return@LaunchedEffect expression.snapTo(1f)
        val length = state.turns.lastOrNull()?.reply?.length ?: 20
        expression.snapTo(0f)
        expression.animateTo(1f, tween((length * 55).coerceIn(1400, 3600), easing = LinearEasing))
    }
    LaunchedEffect(state.pending) {
        if (state.pending) expression.snapTo(1f)
    }

    Canvas(
        modifier.semantics { contentDescription = state.name.ifBlank { "Your companion" } }
            .clickable(
                interactionSource = remember { MutableInteractionSource() }, indication = null,
                enabled = !still && !state.pending, role = Role.Button, onClickLabel = "Replay expression",
            ) { replay++ },
    ) {
        val t = phase
        val breath = sin(t * 5)
        val turn = sin(t * 2) * 2f + tilt * 5f
        val blink = minOf(1f, abs(sin(t * 5 + 1.2f)) * 14f)
        val beat = expression.value * PI.toFloat()
        val nod = sin(beat * 4) * sin(beat)
        val mouth = (sin(beat * 12) * .62f + sin(beat * 7) * .38f).let {
            abs(it) * (sin(beat) * 4).coerceIn(0f, 1f)
        }
        val unit = size.minDimension / 320f
        translate(center.x - 160f * unit, center.y - 160f * unit) {
            scale(unit, unit, Offset.Zero) {
                drawStage(breath)
                translate(top = 5f * breath + 2f * nod) {
                    drawBody(t, turn)
                    rotate(turn - 10f * tilt + nod * 3f, Offset(160f, 180f)) {
                        drawHead(turn, blink, tilt, attention, if (still) 0f else if (voice.active) voice.amplitude else mouth, lips)
                    }
                }
            }
        }
    }
}

// Light comes from above the left ear. Keep the gradients in local coordinates
// so the highlights follow the shell and the visor can move independently.
private val Ivory = Color(0xFFFFFCF0)
private val Ice = Color(0xFF8FFFF0)
private val Shell = Brush.radialGradient(
    0f to Color.White, .56f to Ivory, .81f to Color(0xFFE2E5DE),
    .95f to Color(0xFFA2B9BB), 1f to Color(0xFFD0DCDA),
    center = Offset(130f, 78f), radius = 153f,
)
private val Glass = Brush.radialGradient(
    listOf(Color(0xFF365762), Color(0xFF112F3C), Color(0xFF081822)),
    center = Offset(130f, 102f), radius = 109f,
)
private val Scarf = Brush.verticalGradient(
    listOf(Color(0xFFBA3420), Color(0xFFFF8052), Color(0xFFF95330), Color(0xFFA3231B)),
    183f, 222f,
)
private val Star = Path().apply {
    moveTo(0f, -12f)
    quadraticTo(1f, -1f, 9f, 0f)
    quadraticTo(1f, 1f, 0f, 12f)
    quadraticTo(-1f, 1f, -9f, 0f)
    quadraticTo(-1f, -1f, 0f, -12f)
}
private val Halo = Brush.radialGradient(
    0f to Color(0x8843C8BC), .52f to Color(0x46368097), 1f to Color(0x00153758),
    center = Offset(160f, 155f), radius = 225f,
)
private val Reflection = Brush.radialGradient(listOf(Color(0x774AD4C0), Color(0x00133040)),
    Offset(160f, 299f), 99f)
private val Stars = listOf(
    Offset(20f, 145f), Offset(122f, 10f), Offset(263f, 254f), Offset(309f, 119f),
    Offset(63f, 262f), Offset(188f, 19f), Offset(91f, 291f), Offset(37f, 42f),
)
private val Sides = intArrayOf(-1, 1)

private fun DrawScope.drawStage(breath: Float) {
    drawCircle(Halo, 225f, Offset(160f, 155f))
    Stars.forEachIndexed { index, point ->
        drawCircle(Ice, 1.3f, point, alpha = .45f + .25f * sin(index + breath))
    }
    scale(1f + breath * .07f, .13f, Offset(160f, 299f)) {
        drawCircle(Reflection, 99f, Offset(160f, 299f))
    }
    drawOval(Color(0x4449CCBE), Offset(74f, 289f), Size(172f, 20f), style = Stroke(.8f))
    drawOval(Color(0x2249CCBE), Offset(51f, 283f), Size(218f, 32f), style = Stroke(.6f))
    translate(35f, 81f - breath * 4f) { drawPath(Star, Color(0xFF47BCA7)) }
    translate(283f, 195f + breath * 3f) { drawPath(Star, Color(0xFFF5A247)) }
    drawCircle(Color(0xFFEBA03F), 3.5f, Offset(286f, 78f + breath * 4f))
    drawCircle(Color(0xFF67B6B1), 3f, Offset(43f, 217f - breath * 3f))
}

private val Pearl = Brush.radialGradient(
    listOf(Color.White, Ivory, Color(0xFF9DB4B9)), Offset(-5f, -10f), 38f,
)
private val TailFabric = Brush.horizontalGradient(
    listOf(Color(0xFF8A1914), Color(0xFFE83921), Color(0xFFFF8551)), 203f, 277f,
)
private val Body = Brush.radialGradient(
    listOf(Ivory, Color(0xFFE5E7DF), Color(0xFF91ABAD)), Offset(143f, 225f), 65f,
)
private val Tail = Path().apply {
    moveTo(198f, 195f)
    cubicTo(238f, 192f, 244f, 224f, 283f, 216f)
    lineTo(271f, 230f)
    lineTo(277f, 244f)
    cubicTo(237f, 249f, 234f, 218f, 194f, 218f)
    close()
}

private fun DrawScope.drawBody(t: Float, turn: Float) {
    rotate(5f * sin(t * 5 + 1f), Offset(204f, 202f)) {
        drawPath(Tail, TailFabric)
    }
    for (side in Sides) {
        translate(160f + side * 64f, 231f) {
            rotate(side * (27f + sin(t * 5 + 1f) * 5f), Offset.Zero) {
                drawOval(Pearl, Offset(-15f, -30f), Size(30f, 60f))
            }
        }
        translate(160f + side * 27f, 265f) {
            drawOval(Pearl, Offset(-21f, -14f), Size(42f, 29f))
        }
    }
    drawOval(Body, Offset(108f, 179f), Size(104f, 88f))
    translate(160f + turn, 239f) {
        drawCircle(Color(0xFFADC5C0), 12f, Offset.Zero)
        drawCircle(Color(0xFF176260), 9f, Offset.Zero)
        scale(.53f, .53f, Offset.Zero) { drawPath(Star, Ice) }
    }
    drawRoundRect(Scarf, Offset(94f, 179f), Size(132f, 43f), CornerRadius(23f))
    drawArc(Color(0xFFFFAC77), 50f, 74f, false, Offset(98f, 183f), Size(121f, 30f),
        style = Stroke(2f, cap = StrokeCap.Round))
}

private val Ear = Path().apply {
    moveTo(72f, 94f)
    cubicTo(44f, 7f, 77f, -13f, 131f, 61f)
    close()
}
private val Fold = Path().apply {
    moveTo(198f, 56f)
    cubicTo(237f, -10f, 278f, 35f, 263f, 76f)
    quadraticTo(239f, 63f, 198f, 56f)
}
private val EarTip = Path().apply {
    moveTo(209f, 44f)
    quadraticTo(228f, 17f, 252f, 36f)
    quadraticTo(255f, 57f, 230f, 68f)
    quadraticTo(219f, 65f, 209f, 44f)
}
private val EarLight = Brush.linearGradient(
    listOf(Ivory, Color.White, Color(0xFFB1C9C6)), Offset(0f, 17f), Offset(0f, 68f),
)
private val Glow = Brush.radialGradient(
    listOf(Color(0x7750FFF2), Color.Transparent), Offset.Zero, 28f,
)
private val Lens = Brush.linearGradient(
    listOf(Color(0x38FFFFFF), Color(0x00FFFFFF)), Offset(106f, 81f), Offset(125f, 122f),
)

private fun DrawScope.drawHead(
    turn: Float, blink: Float, thinking: Float, attention: Float, mouth: Float, lips: Path,
) {
    drawPath(Ear, EarLight)
    rotate(-30f, Offset(89f, 53f)) {
        drawOval(Color(0xFF357E7C), Offset(76f, 30f), Size(26f, 51f))
        drawOval(Color(0xFF66D1BE), Offset(80f, 31f), Size(20f, 46f))
    }
    drawPath(Fold, EarLight)
    drawOval(Color(0xFF448883), Offset(224f, 45f), Size(40f, 25f))
    drawRoundRect(Shell, Offset(48f, 44f), Size(224f, 161f), CornerRadius(85f, 75f))
    translate(left = turn * 1.7f, top = attention * 3f) {
        drawRoundRect(Color(0xFFFAFFFB), Offset(64f, 68f), Size(192f, 124f), CornerRadius(66f))
        drawRoundRect(Color(0xFF789396), Offset(64f, 65f), Size(192f, 124f), CornerRadius(66f))
        drawRoundRect(Glass, Offset(67f, 69f), Size(186f, 118f), CornerRadius(63f))
        drawRoundRect(Lens, Offset(79f, 75f), Size(155f, 77f), CornerRadius(50f))
        for (side in Sides) {
            val lift = thinking * if (side == 1) 10f else 3f
            translate(160f + side * 38f + turn, 125f - lift + attention * 4f) {
                drawArc(Ice, 208f, 105f, false, Offset(-13f, -30f - lift * .4f), Size(26f, 16f),
                    style = Stroke(3.5f, cap = StrokeCap.Round))
                scale(1f, .11f + .89f * blink, Offset.Zero) {
                    drawCircle(Glow, 28f, Offset.Zero)
                    drawRoundRect(Ice, Offset(-9f, -16f), Size(18f, 32f), CornerRadius(10f))
                    drawCircle(Color.White, 4f, Offset(-3f, -9f))
                }
                drawOval(Color(0xFFFF9785), Offset(side * 17f - 9f, 21f), Size(18f, 6f))
            }
        }
        translate(160f + turn, 147f) {
            if (thinking > .6f) {
                drawCircle(Ice, 4f, Offset(4f, 6f))
            } else {
                drawSmile(lips, mouth)
            }
        }
    }
    drawPath(EarTip, EarLight)
}

private fun DrawScope.drawSmile(lips: Path, open: Float) {
    val width = 12f - open * 3f
    lips.rewind()
    lips.moveTo(-width, 1f)
    lips.cubicTo(-width * .6f, 10f - open * 15f, width * .6f, 10f - open * 15f, width, 1f)
    lips.cubicTo(width * .6f, 10f + open * 9f, -width * .6f, 10f + open * 9f, -width, 1f)
    lips.close()
    if (open > .1f) {
        drawPath(lips, Color(0xFF071622))
        clipPath(lips) { drawCircle(Color(0xFFFF9785), 9f, Offset(1f, 16f)) }
    }
    drawPath(lips, Ice, style = Stroke(3.5f, join = androidx.compose.ui.graphics.StrokeJoin.Round))
}
