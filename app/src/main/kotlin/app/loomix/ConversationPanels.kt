package app.loomix

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler

internal enum class PanelType { Name, Workspace, Plan, Compare, Voice, Listen, Settings, Reply, SavedPlan, CreatePlan, Key, Custom, History, SearchKey, Library, Welcome }

@Composable
internal fun ConversationPanel(
    panel: PanelType, state: ConversationState, conversation: Conversation,
    reminder: StepTarget?, startVoice: () -> Unit, open: (PanelType) -> Unit, close: () -> Unit,
) {
    when (panel) {
        PanelType.Workspace -> Panel("Workspace", close) { WorkspaceActions(state, open) }
        PanelType.SavedPlan -> {
            val session = remember(state.topic.id, state.confirmed.topic.id, state.confirmed.topic.plan?.id, reminder) {
                SavedPlanSession.open(conversation, state)?.apply { reminder?.let { select(it.step) } }
            }
            if (session == null) {
                Panel("Saved plan", close) {
                    Label("There is no saved plan.")
                    Action("Close", onClick = close)
                }
            } else SavedPlanPanel(state, session, reminder, {}, close)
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
        PanelType.Reply -> ReplyPanel(state, conversation, close)
        PanelType.Settings -> PreferencesPanel(conversation, state.preferences, open, close)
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
            Label("Speech clips go to Saaras, text goes to Sarvam 105B and replies go to Bulbul for playback. Voice uses your Sarvam credits.")
            Label("Speak over a reply to interrupt. Mute pauses the microphone. Leaving the app ends the session.", color = Soft)
            state.rehearsal?.let { Label("Rehearsing · $it. Say hello and your companion starts. Tap End for coaching.", color = Mint) }
            if (state.direct) {
                Label("Your companion’s name and up to ${if (state.rehearsal != null) "twelve" else "three"} recent exchanges go with each message.", color = Soft)
                if (state.toolsEnabled) Label("Tools are on. An excerpt of your transcript may go to Sarvam Translate.", color = Mint)
                Action("Start talking", Modifier.fillMaxWidth(), primary = true, onClick = startVoice)
            } else {
                Label("Voice needs your own Sarvam API key.", color = Soft)
                Action("Add your Sarvam key", Modifier.fillMaxWidth(), primary = true) { open(PanelType.Key) }
            }
        }
        PanelType.Library -> LibraryPanel(conversation, open, close)
        PanelType.Welcome -> {
            val done = { conversation.configure(state.preferences.copy(welcomed = true)) }
            Panel("Welcome to Loomix", { done(); close() }) {
                Label("A voice companion for rehearsing what matters and getting small things done.")
                Label("1. Add your own Sarvam key. It stays encrypted on this phone, and usage is billed to your Sarvam account.", color = Soft)
                Label("2. Name your companion and tap the microphone, or pick a rehearsal such as Interview.", color = Soft)
                Label("3. Ask about the weather, news or anything current, and say \"save this\" to keep it in your Library.", color = Soft)
                if (conversation.access?.available() != true) {
                    Action("Add my Sarvam key", Modifier.fillMaxWidth(), primary = true) { done(); open(PanelType.Key) }
                } else Action("Get started", Modifier.fillMaxWidth(), primary = true) { done(); close() }
            }
        }
        PanelType.SearchKey -> Panel("Add a web search key", close) {
            val links = LocalUriHandler.current
            var key by remember { mutableStateOf("") }
            var busy by remember { mutableStateOf(false) }
            var problem by remember { mutableStateOf<String?>(null) }
            Label("Live web search uses Tavily, which has a free tier. Search questions are sent to Tavily.")
            Label("Without a key, Loomix still answers from Wikipedia, news and weather, but not live web pages.", color = Soft)
            Field(key, { key = it.take(190); problem = null }, "Paste your Tavily key", maxLines = 1, secret = true)
            problem?.let { Label(it, color = Apricot) }
            Action(if (busy) "Checking…" else "Save search key", Modifier.fillMaxWidth(), primary = true,
                enabled = key.isNotBlank() && !busy) {
                busy = true
                conversation.connectSearchKey(key) { error ->
                    busy = false
                    if (error == null) { key = ""; close() } else problem = error
                }
            }
            if (conversation.access?.hasSearchKey() == true) {
                Action("Remove search key", Modifier.fillMaxWidth()) { conversation.removeSearchKey(); close() }
            }
            Action("Get a free Tavily key", Modifier.fillMaxWidth()) { links.openUri("https://app.tavily.com/home") }
        }
        PanelType.Custom -> Panel("Rehearse something specific", close) {
            var goal by remember { mutableStateOf("") }
            Label("Say what you want to practise and your companion will pick the role.", color = Soft)
            Field(goal, { if (it.length <= 240) goal = it }, "For example: asking my manager for a raise", maxLines = 4)
            Action("Start rehearsal", Modifier.fillMaxWidth(), primary = true, enabled = goal.isNotBlank()) {
                conversation.beginRehearsal("Your own", customBrief(goal))
                open(PanelType.Voice)
            }
        }
        PanelType.History -> Panel("Past rehearsals", close) {
            val formatter = remember { java.time.format.DateTimeFormatter.ofPattern("d MMM, HH:mm") }
            if (state.profile.rehearsals.isEmpty()) Label("Finished rehearsals appear here with their coaching.", color = Soft)
            trendLine(state.profile.rehearsals, { it.wpm })?.let { Label("Pace, words per minute: $it", color = Mint, size = 14) }
            trendLine(state.profile.rehearsals, { it.fillers }, keepZero = true)?.let {
                Label("Filler words per session: $it", color = Mint, size = 14)
            }
            state.profile.rehearsals.take(10).forEach { record ->
                val whenText = java.time.Instant.ofEpochMilli(record.startedAt)
                    .atZone(java.time.ZoneId.systemDefault()).format(formatter)
                Label("${record.title} · $whenText", bold = true)
                Label(buildList {
                    add("${record.seconds / 60} min")
                    if (record.answers > 0) {
                        add("${record.answers} spoken answers")
                        if (record.wpm > 0) add("${record.wpm} words per minute")
                        add("${record.fillers} fillers")
                    } else add("typed")
                }.joinToString(" · "), color = Mint, size = 14)
                if (record.coaching.isNotBlank()) Label(record.coaching, color = Soft, size = 15, lines = 6)
                Action("Try again", Modifier.fillMaxWidth(), enabled = state.direct) {
                    conversation.beginRehearsal(record.title, record.brief)
                    open(PanelType.Voice)
                }
            }
            if (state.profile.rehearsals.isNotEmpty()) {
                Action("Delete all rehearsal history", Modifier.fillMaxWidth(), tint = Apricot) {
                    conversation.clearRehearsals()
                    close()
                }
            }
        }
        PanelType.Key -> Panel("Connect your Sarvam key", close) {
            val links = LocalUriHandler.current
            var key by remember { mutableStateOf("") }
            var busy by remember { mutableStateOf(false) }
            var problem by remember { mutableStateOf<String?>(null) }
            Label("Loomix runs on your own Sarvam account, so conversations are billed to you and nobody else.")
            Label("The key is checked with Sarvam, then encrypted with a key that stays in this phone's secure hardware. It is never sent anywhere except Sarvam.", color = Soft)
            Field(key, { key = it.take(190); problem = null }, "Paste your Sarvam API key", maxLines = 1, secret = true)
            problem?.let { Label(it, color = Apricot) }
            Action(if (busy) "Checking…" else "Save and connect", Modifier.fillMaxWidth(), primary = true,
                enabled = key.isNotBlank() && !busy) {
                busy = true
                conversation.connectKey(key) { error ->
                    busy = false
                    if (error == null) { key = ""; close() } else problem = error
                }
            }
            Action("Get a key from Sarvam", Modifier.fillMaxWidth()) {
                links.openUri("https://indus.sarvam.ai/key-management")
            }
        }
        PanelType.Name -> Panel("What should I answer to?", close) {
            var name by remember { mutableStateOf(state.name) }
            var sound by remember { mutableStateOf(state.profile.pronunciation) }
            Label("I’m an AI companion. Your chosen name is saved on this phone. You can change it anytime.", color = Soft)
            Field(name, { if (it.length <= 32) name = it }, "Companion name", maxLines = 1)
            if (conversation.access?.available() == true) {
                Field(sound, { if (it.length <= 48) sound = it }, "Pronunciation (optional)", maxLines = 1)
                Label("When a reply includes my name, voice reads this spelling instead. It goes to Bulbul with the spoken text.", color = Soft)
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

@Composable
internal fun ColumnScope.WorkspaceActions(state: ConversationState, open: (PanelType) -> Unit) {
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
    Label("Your own plan stays on this phone.", color = Soft)
}
