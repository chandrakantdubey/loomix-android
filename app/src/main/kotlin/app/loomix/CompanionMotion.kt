package app.loomix

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize

internal fun focusPoint(position: Offset, size: IntSize) = Offset(
    (2f * position.x / size.width.coerceAtLeast(1) - 1f).coerceIn(-1f, 1f),
    (2f * position.y / size.height.coerceAtLeast(1) - 1f).coerceIn(-1f, 1f),
)

internal data class CompanionMotion(
    val blink: Float,
    val mouth: Float,
    val tilt: Float,
    val lookDown: Float,
    val sway: Float,
    val glow: Float,
    val nod: Float,
)

internal fun blinkAmount(timeMs: Long, still: Boolean): Float {
    if (still) return 0f
    val cycle = timeMs % 4200L
    return when {
        cycle in 0L..70L -> cycle / 70f
        cycle in 71L..140L -> 1f - (cycle - 70L) / 70f
        else -> 0f
    }
}

internal fun mouthAmount(
    voice: VoiceState,
    replyPulse: Float,
    still: Boolean,
): Float {
    if (still) return 0f
    if (voice.phase == VoicePhase.Speaking) return voice.amplitude.coerceIn(0f, 1f)
    return replyPulse.coerceIn(0f, 1f)
}

internal fun companionMotion(
    timeMs: Long,
    state: ConversationState,
    voice: VoiceState,
    lookingDown: Boolean,
    still: Boolean,
    replyPulse: Float = 0f,
    tapPulse: Float = 0f,
): CompanionMotion {
    if (still) {
        return CompanionMotion(0f, 0f, 0f, if (lookingDown) 1f else 0f, 0f, .35f, 0f)
    }
    val t = timeMs / 1000f
    val thinking = state.pending || voice.phase in listOf(
        VoicePhase.Thinking, VoicePhase.Preparing, VoicePhase.Finalizing,
    )
    val listening = voice.phase == VoicePhase.Hearing
    val speaking = voice.phase == VoicePhase.Speaking
    return CompanionMotion(
        blink = blinkAmount(timeMs, false),
        mouth = mouthAmount(voice, replyPulse, false),
        tilt = if (thinking) 1f else 0f,
        lookDown = if (lookingDown) 1f else 0f,
        sway = kotlin.math.sin(t * .7f),
        glow = when {
            speaking -> .55f + voice.amplitude.coerceIn(0f, 1f) * .45f
            listening -> .7f
            thinking -> .6f
            else -> .4f
        },
        nod = tapPulse.coerceIn(0f, 1f),
    )
}
