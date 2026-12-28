package app.loomix

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal val Night = Color(0xFF000000)
internal val Surface = Color(0xFF07090C)
internal val Line = Color(0xFF1A232B)
internal val Bright = Color(0xFFF2F6FC)
internal val Soft = Color(0xFFADBCCF)
internal val Mint = Color(0xFF88E5F7)
internal val Lilac = Color(0xFFB1CFFF)
internal val Apricot = Color(0xFFFFB58E)

@Composable
internal fun Label(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = Bright,
    size: Int = 16,
    bold: Boolean = false,
    center: Boolean = false,
    lines: Int = Int.MAX_VALUE,
) {
    BasicText(
        text, modifier, maxLines = lines, overflow = TextOverflow.Ellipsis,
        style = TextStyle(
            color = color, fontSize = size.sp, lineHeight = (size + 7).sp,
            fontWeight = if (bold) FontWeight.SemiBold else FontWeight.Normal,
            textAlign = if (center) TextAlign.Center else TextAlign.Start,
        ),
    )
}

@Composable
internal fun Glyph(icon: ImageVector, tint: Color, modifier: Modifier = Modifier) {
    Image(icon, null, modifier.size(20.dp), colorFilter = ColorFilter.tint(tint))
}

@Composable
internal fun Action(
    title: String, modifier: Modifier = Modifier, icon: ImageVector? = null,
    tint: Color = Mint, primary: Boolean = false, enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val fill by animateColorAsState(if (primary && enabled) Mint else Surface, label = "Action fill")
    val ink = if (primary && enabled) Night else if (enabled) Bright else Soft
    Row(
        modifier.heightIn(min = 48.dp).clip(CircleShape).background(fill)
            .border(1.dp, if (primary && enabled) Mint else Line, CircleShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) Glyph(icon, if (primary) ink else tint)
        Label(title, color = ink, size = 15, bold = true, center = true)
    }
}

@Composable
internal fun Field(
    value: String,
    update: (String) -> Unit,
    hint: String,
    modifier: Modifier = Modifier,
    maxLines: Int = 3,
    secret: Boolean = false,
    readOnly: Boolean = false,
    onFocus: (() -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    var focused by remember { mutableStateOf(false) }
    val border by animateColorAsState(if (focused) Mint else Line, label = "Input focus")
    val shape = RoundedCornerShape(if (trailing != null) 30.dp else 18.dp)
    BasicTextField(
        value, update,
        modifier.fillMaxWidth().onFocusChanged {
            focused = it.isFocused
            if (it.isFocused) onFocus?.invoke()
        }
            .background(if (trailing != null) Surface else Night, shape)
            .border(1.dp, border, shape).semantics { contentDescription = hint },
        readOnly = readOnly, singleLine = maxLines == 1, maxLines = maxLines,
        textStyle = TextStyle(fontSize = 17.sp, color = Bright, lineHeight = 23.sp),
        cursorBrush = SolidColor(Mint),
        keyboardOptions = if (secret) KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false,
            capitalization = androidx.compose.ui.text.input.KeyboardCapitalization.None)
            else KeyboardOptions.Default,
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        decorationBox = { inner ->
            Row(Modifier.padding(start = 18.dp, end = 7.dp, top = 7.dp, bottom = 7.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f).padding(vertical = 9.dp, horizontal = 2.dp)) {
                    if (value.isEmpty()) Label(hint, color = Soft, lines = 2)
                    inner()
                }
                trailing?.invoke()
            }
        },
    )
}

@Composable
internal fun Panel(title: String, close: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(28.dp)
    Column(
        Modifier.fillMaxWidth().clip(shape).background(Surface).border(1.dp, Line, shape)
            .verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Label(title, Modifier.weight(1f).semantics { heading() }, size = 22, bold = true)
            Box(Modifier.size(48.dp).clip(CircleShape).background(Line)
                .clickable(role = Role.Button, onClick = close).semantics { contentDescription = "Close" },
                contentAlignment = Alignment.Center) {
                Glyph(Icons.Rounded.Close, Bright)
            }
        }
        content()
    }
}
