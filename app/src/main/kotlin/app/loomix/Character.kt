package app.loomix

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform

@Composable
fun Character(thinking: Boolean, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val scale = size.minDimension / 120f
        val fur = Color(0xFFECA955)
        val ink = Color(0xFF382735)
        val scarf = Color(0xFFD94835)
        withTransform({
            scale(scale, scale, Offset.Zero)
            if (thinking) rotate(-7f, Offset(60f, 60f))
        }) {
            drawCircle(Color(0xFFFCE9D1), 56f, Offset(60f, 60f))
            drawOval(fur, Offset(29f, 78f), Size(62f, 38f))
            drawPath(Path().apply {
                moveTo(79f, 90f)
                lineTo(106f, 102f)
                lineTo(98f, 115f)
                lineTo(70f, 96f)
                close()
            }, Color(0xFFAA3529))
            drawOval(scarf, Offset(23f, 74f), Size(74f, 27f))

            // Upright left ear and folded right ear.
            drawPath(Path().apply {
                moveTo(17f, 54f)
                quadraticTo(10f, -8f, 49f, 27f)
                lineTo(73f, 27f)
                quadraticTo(102f, 0f, 103f, 54f)
                close()
            }, fur)
            drawOval(fur, Offset(14f, 22f), Size(92f, 71f))
            drawPath(Path().apply {
                moveTo(78f, 23f)
                quadraticTo(102f, 7f, 110f, 37f)
                quadraticTo(90f, 42f, 78f, 23f)
            }, Color(0xFFC57737))
            drawOval(Color(0xFFFFE7BA), Offset(30f, 57f), Size(60f, 33f))
            for (side in listOf(-1, 1)) {
                val x = 60f + side * 21f
                val y = if (thinking) 50f else 55f
                drawCircle(ink, 5f, Offset(x, y))
                drawCircle(Color.White, 1.6f, Offset(x + 1f, y - 2f))
                drawLine(ink, Offset(x - 5f, y - 12f),
                    Offset(x + 5f, y - if (thinking) 15f else 12f), 3f, StrokeCap.Round)
                drawOval(Color(0xFFEC875C), Offset(x + side * 9f - 6f, 64f), Size(12f, 6f))
            }
            drawOval(ink, Offset(55f, 62f), Size(10f, 7f))
            if (thinking) {
                drawCircle(ink, 3f, Offset(64f, 77f))
            } else {
                drawArc(ink, 15f, 150f, false, Offset(51f, 65f), Size(18f, 14f),
                    style = Stroke(2.5f, cap = StrokeCap.Round))
            }
        }
    }
}
