package app.loomix

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle

private val Paper = Color(0xFFFFFAF1)
private val Ink = Color(0xFF212E2D)
private val Pine = Color(0xFF13594F)
private val Mint = Color(0xFFDFF1E9)
private val Muted = Color(0xFF596963)
private val Corners = RoundedCornerShape(20.dp)

@Composable
fun ConversationScreen(conversation: Conversation) {
    val state by conversation.state.collectAsStateWithLifecycle()
    var naming by remember { mutableStateOf(false) }
    var pairing by remember { mutableStateOf(false) }
    val name = state.name.ifEmpty { "Companion" }
    val list = rememberLazyListState()

    Column(
        Modifier.fillMaxSize().background(Brush.verticalGradient(
            listOf(Color(0xFFE4F3EC), Color(0xFFF2F8F1), Paper),
        )).safeDrawingPadding().imePadding().padding(horizontal = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Label("Loomix", Modifier.weight(1f), size = 24, bold = true)
            Box(Modifier.background(Color.White.copy(alpha = .65f), Corners)) {
                Action(if (state.assisted) "Sarvam 105B · Cloud" else "Cloud off", primary = false) {
                    pairing = true
                }
            }
        }
        BoxWithConstraints(Modifier.weight(1f).widthIn(max = 640.dp).fillMaxWidth()) {
            val home = state.turns.isEmpty()
            val compact = maxHeight < 360.dp
            val side = minOf(maxWidth, if (home) minOf(maxHeight * .61f, 380.dp)
                else minOf(maxHeight * .38f, 250.dp))
            Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center) {
                Character(state, Modifier.size(side))
                if (state.pending) {
                    Label("Thinking…", Modifier.live().padding(10.dp), Pine, bold = true)
                } else {
                    if (home && !compact) {
                        Label("What’s on your mind?", Modifier.padding(vertical = 10.dp),
                            size = 26, bold = true, align = TextAlign.Center)
                    }
                    Action(if (state.name.isEmpty()) "Name your companion" else name,
                        primary = false) { naming = true }
                }
                if (!home) {
                    LazyColumn(
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                        state = list,
                        contentPadding = PaddingValues(vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {
                        items(state.turns) { turn ->
                            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Label(turn.question, Modifier.align(Alignment.End).padding(start = 28.dp)
                                    .background(Mint, Corners).padding(14.dp))
                                Label(name, color = Pine, size = 14, bold = true)
                                Label(turn.reply, Modifier.padding(end = 12.dp))
                            }
                        }
                    }
                }
            }
        }
        state.error?.let { Label(it, Modifier.live(), Color(0xFF9D382A)) }
        if (!state.assisted) {
            Label("You can draft here. Enable cloud replies to send.", color = Muted, size = 14)
        }
        Row(Modifier.widthIn(max = 640.dp).padding(vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Field(state.draft, conversation::edit, "Message", Modifier.weight(1f),
                readOnly = state.pending)
            Spacer(Modifier.width(8.dp))
            when {
                state.pending -> Action("Stop", onClick = conversation::stop)
                !state.assisted -> Action("Set up") { pairing = true }
                else -> Action("Send", enabled = state.draft.isNotBlank(), onClick = conversation::send)
            }
        }
    }
    LaunchedEffect(state.turns.size) {
        if (state.turns.isNotEmpty()) list.scrollToItem(state.turns.lastIndex)
    }

    if (naming) {
        var input by remember { mutableStateOf(state.name) }
        Sheet("What should I answer to?", { naming = false }) {
            Label("I’m an AI companion. You can change my name anytime this session.")
            Field(input, { if (it.length <= 32) input = it }, "Name", single = true)
            Action("Save") {
                conversation.rename(input)
                naming = false
            }
        }
    }
    if (pairing) {
        var code by remember { mutableStateOf("") }
        Sheet("Cloud replies", { pairing = false }) {
            Label("Each send shares your companion’s name, your message and up to three " +
                "previous exchanges with Sarvam 105B through your computer.")
            if (state.assisted) {
                Action("Turn off cloud") {
                    conversation.disable()
                    pairing = false
                }
            }
            Label("Start the gateway on your computer and enter your Sarvam key there. Type the 10-digit phone code here.")
            Field(code, { if (it.length <= 10 && it.all { c -> c in '0'..'9' }) code = it },
                "Phone code", single = true, secret = true)
            Action("Enable cloud", enabled = code.length == 10) {
                conversation.enable(code)
                pairing = false
            }
        }
    }
}

private fun Modifier.live() = semantics { liveRegion = LiveRegionMode.Polite }

@Composable
private fun Sheet(title: String, dismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Dialog(onDismissRequest = dismiss) {
        Column(Modifier.background(Paper, Corners).verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Label(title, size = 22, bold = true)
            content()
            Action("Cancel", primary = false, onClick = dismiss)
        }
    }
}

@Composable
private fun Label(
    text: String, modifier: Modifier = Modifier, color: Color = Ink, size: Int = 17,
    bold: Boolean = false, align: TextAlign = TextAlign.Start,
) {
    BasicText(text, modifier, style = TextStyle(
        color = color, fontSize = size.sp, lineHeight = (size + 7).sp, textAlign = align,
        fontWeight = if (bold) FontWeight.SemiBold else FontWeight.Normal,
    ))
}

@Composable
private fun Action(
    text: String, primary: Boolean = true, enabled: Boolean = true, onClick: () -> Unit,
) {
    val fill = if (!enabled) Mint else if (primary) Pine else Color.Transparent
    Box(
        Modifier.heightIn(min = 48.dp).clip(Corners).background(fill)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Label(text, color = if (primary && enabled) Color.White else Pine, size = 15, bold = true)
    }
}

@Composable
private fun Field(
    value: String, change: (String) -> Unit, hint: String, modifier: Modifier = Modifier,
    single: Boolean = false, secret: Boolean = false, readOnly: Boolean = false,
) {
    BasicTextField(
        value, change,
        modifier.fillMaxWidth().background(Color.White, Corners)
            .semantics { contentDescription = hint }.padding(14.dp),
        readOnly = readOnly, singleLine = single, maxLines = if (single) 1 else 4,
        textStyle = TextStyle(fontSize = 17.sp, color = Ink),
        cursorBrush = SolidColor(Pine),
        keyboardOptions = if (secret) KeyboardOptions(keyboardType = KeyboardType.NumberPassword)
            else KeyboardOptions.Default,
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        decorationBox = { inner ->
            Box {
                if (value.isEmpty()) Label(hint, color = Muted)
                inner()
            }
        },
    )
}
