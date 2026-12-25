package app.loomix

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier

internal enum class PanelType { Name, Cloud, Plan, Compare, Voice, Settings, Topics, Reply }

@Composable
internal fun ConversationPanel(
    panel: PanelType, state: ConversationState, conversation: Conversation,
    startVoice: () -> Unit, close: () -> Unit,
) {
    when (panel) {
        PanelType.Reply -> ReplyPanel(state, conversation, close)
        PanelType.Topics -> TopicsPanel(state, conversation, close)
        PanelType.Settings -> PreferencesPanel(conversation, state.preferences, close)
        PanelType.Voice -> Panel("Talk with your companion", close) {
            Label("While you’re here, speech clips go to Saaras, text goes to Sarvam 105B and replies go to Bulbul for playback. Voice uses your Sarvam credits.")
            Label("Speak over a reply to interrupt. Mute pauses the microphone. Leaving the app ends the session.", color = Soft)
            Action("Start cloud voice", Modifier.fillMaxWidth(), primary = true, onClick = startVoice)
        }
        PanelType.Name -> Panel("What should I answer to?", close) {
            var name by remember { mutableStateOf(state.name) }
            Label("I’m an AI companion. Your chosen name is saved on this phone. You can change it anytime.", color = Soft)
            Field(name, { if (it.length <= 32) name = it }, "Companion name", maxLines = 1)
            Action("Save name", Modifier.fillMaxWidth(), primary = true) {
                conversation.rename(name)
                close()
            }
        }
        PanelType.Cloud -> Panel("Reply settings", close) {
            Label("On this phone")
            val device = conversation.access ?: return@Panel
            fun installed() = ModelPack.entries.filter { it.file(device.directory).length() == it.bytes }
            var packs by remember { mutableStateOf(installed()) }
            if (packs.isEmpty()) Label("Import a Qwen pack for offline replies.", color = Soft)
            packs.forEach { pack ->
                Action(pack.label, Modifier.fillMaxWidth(), primary = state.local == pack) {
                    conversation.local(pack)
                    close()
                }
            }
            if (state.local != null) Action("Stop local replies") {
                conversation.disable()
                close()
            }
            Label("Switching providers starts fresh context. Local replies stay on this phone.", color = Soft)
            ManagePacks(conversation, device) { packs = installed() }
            if (!device.debug) return@Panel
            Label("Cloud replies")
            var code by remember { mutableStateOf("") }
            Label("When you send, Sarvam 105B receives the companion’s name, your message " +
                "and up to three previous exchanges from this topic. Saved notes require separate sharing.", color = Soft)
            if (state.assisted) {
                Action("Turn off cloud", Modifier.fillMaxWidth()) {
                    conversation.disable()
                    close()
                }
            }
            if (device.available()) {
                if (!state.direct) Action("Connect directly", Modifier.fillMaxWidth(), primary = true) {
                    conversation.direct()
                    close()
                }
                Label("Your phone can contact Sarvam directly using its encrypted key.", color = Soft)
                var removing by remember { mutableStateOf(false) }
                if (removing) {
                    Label("Reconnect over USB to provision another key.", color = Apricot)
                    Action("Confirm key removal") {
                        conversation.disable()
                        if (!device.remove()) conversation.voiceError("Couldn’t remove the phone key.")
                        close()
                    }
                    Action("Cancel") { removing = false }
                } else Action("Remove key from phone") { removing = true }
            }
            Label("To use the USB gateway, enter the code from your computer.")
            Field(code, { if (it.length <= 10 && it.all { c -> c in '0'..'9' }) code = it },
                "Phone code", maxLines = 1, secret = true)
            Action(if (state.assisted) "Update code" else "Enable cloud", Modifier.fillMaxWidth(),
                primary = true, enabled = code.length == 10) {
                conversation.enable(code)
                close()
            }
        }
        PanelType.Plan, PanelType.Compare -> {
            val plan = panel == PanelType.Plan
            Panel(if (plan) "Make a plan" else "Compare options", close) {
                var topic by remember { mutableStateOf("") }
                var details by remember { mutableStateOf("") }
                Field(topic, { topic = it }, if (plan) "What’s the goal?" else "Which options are you considering?")
                Field(details, { details = it }, if (plan) "Time or budget limits (optional)"
                    else "What matters most? (optional)")
                val draft = buildString {
                    if (state.draft.isNotBlank()) appendLine(state.draft)
                    append(if (plan) "Help me plan " else "Help me compare ")
                    append(topic.trim())
                    if (details.isNotBlank()) {
                        append(if (plan) "\nConstraints: " else "\nPriorities: ")
                        append(details.trim())
                    }
                }
                val tooLong = draft.length > 1200
                Label(if (tooLong) "Shorten by ${draft.length - 1200} characters to fit your draft."
                    else "You can edit the draft before sending.", color = if (tooLong) Apricot else Soft)
                Action("Add to draft", Modifier.fillMaxWidth(), primary = true,
                    enabled = topic.isNotBlank() && !tooLong && !state.pending) {
                    conversation.edit(draft)
                    close()
                }
            }
        }
    }
}
