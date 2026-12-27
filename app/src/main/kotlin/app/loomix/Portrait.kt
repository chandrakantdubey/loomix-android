package app.loomix

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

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
    Character(state, modifier, down, voice, still)
}
