package app.loomix

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext

internal enum class PanelType { Name, Cloud, Workspace, Plan, Compare, Voice, Listen, Settings, Topics, Reply, Resume, Recall, SavedPlan, CreatePlan }

@Composable
internal fun ConversationPanel(
    panel: PanelType, state: ConversationState, conversation: Conversation,
    reminder: StepTarget?, review: Recall?, startVoice: () -> Unit, open: (PanelType) -> Unit, close: () -> Unit,
) {
    when (panel) {
        PanelType.Recall -> Panel("Continue from here", close) {
            when {
                review == null -> Label("Open the exchange again to continue.")
                review.route == RequestRoute.Off -> {
                    Label("Choose where replies happen, then select this exchange again. Nothing has been sent.")
                    Action("Reply settings", Modifier.fillMaxWidth(), primary = true) { open(PanelType.Cloud) }
                }
                state.stepGrant?.confirmed == true -> Label("Remove the selected plan step before continuing a conversation.")
                !review.valid(state, System.currentTimeMillis()) -> Label("This exchange is no longer available.")
                else -> {
                    val destination = when (review.route) {
                        RequestRoute.Local -> "Stay on this phone"
                        RequestRoute.Direct -> "Send to Sarvam"
                        RequestRoute.Gateway -> "Send through the gateway"
                        RequestRoute.Off -> error("No provider")
                    }
                    Label(destination, color = Mint, bold = true)
                    Label("This excerpt replaces recent conversation for your next question only. Your name, reply preferences and any shared note still apply.", color = Soft)
                    Label("You", color = Mint, bold = true)
                    Label(review.exchange.question)
                    Label(state.name.ifBlank { "Companion" }, color = Mint, bold = true)
                    Label(review.exchange.reply)
                    Action("Use for next question", Modifier.fillMaxWidth(), primary = true) {
                        if (conversation.attachExchange(review)) close()
                    }
                }
            }
        }
        PanelType.Workspace -> Panel("Workspace", close) {
            Label(state.topic.title, color = Mint, bold = true)
            if (state.turns.isNotEmpty()) {
                Action("Work with the latest reply", Modifier.fillMaxWidth(), enabled = !state.pending) {
                    open(PanelType.Reply)
                }
            }
            if (resumePlan(state) != null) {
                Action("Open saved plan", Modifier.fillMaxWidth(), primary = true) { open(PanelType.SavedPlan) }
            }
            Action("Write my own plan", Modifier.fillMaxWidth()) { open(PanelType.CreatePlan) }
            Action("Ask for a plan", Modifier.fillMaxWidth()) { open(PanelType.Plan) }
            Action("Compare options", Modifier.fillMaxWidth()) { open(PanelType.Compare) }
            Label("Your own plan stays on this phone. You can review a request before sending it.", color = Soft)
        }
        PanelType.SavedPlan -> {
            val session = remember(state.topic.id, state.confirmed.topic.id, state.confirmed.topic.plan?.id, reminder) {
                SavedPlanSession.open(conversation, state)?.apply { reminder?.let { select(it.step) } }
            }
            if (session == null) {
                Panel("Saved plan", close) {
                    Label("This topic has no saved plan.")
                    Action("Close", onClick = close)
                }
            } else SavedPlanPanel(state, session, reminder, { open(PanelType.Cloud) }, close)
        }
        PanelType.CreatePlan -> {
            val session = remember(state.topic.id) {
                PlanEditorSession.capture(
                    conversation,
                    state,
                    title = "",
                    sheet = Worksheet(listOf("", "", "")),
                )
            }
            DisposableEffect(session) { onDispose { session.close() } }
            Panel("Write my own plan", close) {
                Label("This checklist stays on this phone. It does not send a message.", color = Soft)
                PlanEditor(state, session, cardTurn = null)
            }
        }
        PanelType.Resume -> Panel("Pick up where you left off", close) {
            val item = state.topic
            Label(item.title, color = Mint, bold = true)
            if (item.valid(System.currentTimeMillis()) && item.note.isNotBlank()) {
                Label(item.note)
                Label("You saved this note for this topic. You can review and change it in Topics & memory.", color = Soft)
                val draft = listOf(state.draft, item.note).filter { it.isNotBlank() }.joinToString("\n")
                Action("Add note to draft", Modifier.fillMaxWidth(), primary = true, enabled = draft.length <= 1200) {
                    conversation.edit(draft)
                    close()
                }
                Label("Adding a note to a draft makes it part of your message. Review it before sending.", color = Soft)
            } else Label("There’s no current note for this topic.")
            Action("Keep browsing", onClick = close)
        }
        PanelType.Reply -> ReplyPanel(state, conversation, close)
        PanelType.Topics -> TopicsPanel(state, conversation, close)
        PanelType.Settings -> PreferencesPanel(conversation, state.preferences, close)
        PanelType.Listen -> Panel("Hear this reply", close) {
            val context = LocalContext.current
            val turn = state.turns.lastOrNull()
            val provider = conversation.generator as? Sarvam
            Label("Bulbul will receive the reply text with your chosen pronunciation. Playback uses Sarvam credits. The microphone stays off.")
            if (state.canReadAloud && turn != null && provider != null) {
                Label(turn.reply, color = Soft, lines = 4)
                Action("Play with Bulbul", Modifier.fillMaxWidth(), primary = true) {
                    close()
                    conversation.voice.readAloud(context, turn, SarvamSpeech(provider))
                }
            } else Label("This reply is no longer available for playback.", color = Soft)
        }
        PanelType.Voice -> Panel("Talk with your companion", close) {
            Label("While you’re here, speech clips go to Saaras, text goes to Sarvam 105B and replies go to Bulbul for playback. Voice uses your Sarvam credits.")
            Label("Speak over a reply to interrupt. Mute pauses the microphone. Leaving the app ends the session.", color = Soft)
            if (state.direct) {
                Label(if (state.recall != null) "Your next spoken question includes the selected exchange."
                    else "Your companion’s name and up to three recent exchanges go with each message.", color = Soft)
                if (state.shareNote) Label("Your saved note is included.", color = Apricot)
                if (state.toolsEnabled) Label("Tools are on. An excerpt of your transcript may go to Sarvam Translate.", color = Mint)
                Action("Start cloud voice", Modifier.fillMaxWidth(), primary = true, onClick = startVoice)
            } else {
                if (conversation.access?.available() == true) {
                    Label("Connect to Sarvam with your phone key. This starts fresh cloud context. You’ll choose when to start the microphone.", color = Soft)
                    state.error?.let { Label(it, color = Apricot) }
                    Action("Connect directly", Modifier.fillMaxWidth(), primary = true, enabled = !state.pending) {
                        conversation.direct()
                    }
                } else {
                    Label("Voice needs a personal Sarvam key on this phone. Follow the USB setup in the README.")
                }
                Action("Reply settings", Modifier.fillMaxWidth()) { open(PanelType.Cloud) }
            }
        }
        PanelType.Name -> Panel("What should I answer to?", close) {
            var name by remember { mutableStateOf(state.name) }
            var sound by remember { mutableStateOf(state.profile.pronunciation) }
            Label("I’m an AI companion. Your chosen name is saved on this phone. You can change it anytime.", color = Soft)
            Field(name, { if (it.length <= 32) name = it }, "Companion name", maxLines = 1)
            if (conversation.access?.debug == true) {
                Field(sound, { if (it.length <= 48) sound = it }, "Pronunciation (optional)", maxLines = 1)
                Label("When a reply includes my name, cloud voice reads this spelling instead. It goes to Bulbul with the spoken text.", color = Soft)
            }
            Action("Save name", Modifier.fillMaxWidth(), primary = true) {
                conversation.rename(name, sound)
                close()
            }
            if (state.name.isBlank() && !state.preferences.skipNaming) {
                Action("Skip for now", Modifier.fillMaxWidth()) {
                    conversation.configure(state.preferences.copy(skipNaming = true))
                    close()
                }
                Label("Tap Loomix at the top to choose a name later.", color = Soft)
            }
        }
        PanelType.Cloud -> Panel("Reply settings", close) {
            Label("On this phone")
            val device = conversation.access ?: return@Panel
            fun installed() = ModelPack.entries.filter {
                device.supports(it) && it.file(device.directory).length() == it.bytes
            }
            var packs by remember { mutableStateOf(installed()) }
            if (packs.isEmpty()) Label("Import a Qwen pack for offline replies.", color = Soft)
            val custom = device.hasPersona()
            val quick = custom && state.preferences.quickLocal
            if (packs.isNotEmpty() && custom) {
                Choices("Personal" to !quick, "Quick" to quick) {
                    conversation.configure(state.preferences.copy(quickLocal = it == 1))
                }
                Label(if (quick) "Choose a model below to use shorter instructions instead of your custom style. Your name, note and recent context stay available."
                    else "Choose a model below to use your personal instructions.", color = Soft)
            }
            packs.forEach { pack ->
                Action(pack.label, Modifier.fillMaxWidth(), primary = state.local == pack) {
                    if (quick) conversation.useLocal(pack, LocalModel(pack, device, quick = true))
                    else conversation.local(pack)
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
                Label("Workspace tools", bold = true)
                Label("Allow one calculation, checklist, translation or suggested step change per turn. Changes require your approval. Sarvam Translate can receive an " +
                    "exact excerpt of your latest message. Calculations and checklists go back to 105B for a reply. " +
                    "Extra requests use your credits. Access ends when you disconnect.", color = Soft)
                if (!state.toolsEnabled) Action(if (state.direct) "Enable tools" else "Connect with tools",
                    Modifier.fillMaxWidth(), primary = true) {
                    conversation.direct(tools = true)
                    close()
                }
                if (!state.direct || state.toolsEnabled) Action(if (state.toolsEnabled) "Turn off tools" else "Connect directly",
                    Modifier.fillMaxWidth()) {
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
            Panel(if (plan) "Ask for a plan" else "Compare options", close) {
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
