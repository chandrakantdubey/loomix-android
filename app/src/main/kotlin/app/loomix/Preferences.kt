package app.loomix

import android.content.Context
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.first

data class Preferences(
    val detail: Detail = Detail.Auto,
    val portrait: Boolean = true,
    val still: Boolean = false,
    val speed: Int = 100,
    val language: String = "auto",
    val largerText: Boolean = false,
    val skipNaming: Boolean = false,
    val difficulty: String = "realistic",
    val internet: Boolean = true,
    val city: String = "",
    val recentChats: Boolean = true,
    /** Chosen voice for each language, as JSON. */
    val voices: String = "",
    /** The pronunciation dictionary for the companion's name, and what it was made from. */
    val dictId: String = "",
    val dictHash: String = "",
    val welcomed: Boolean = false,
    /** True once the saved settings have been read, so first-run screens do not flash. */
    val loaded: Boolean = false,
)

private val Context.settings by preferencesDataStore("preferences")

internal class Settings(private val context: Context) {
    private val detail = stringPreferencesKey("surfaceDetail")
    private val portrait = booleanPreferencesKey("portrait")
    private val still = booleanPreferencesKey("still")
    private val speed = intPreferencesKey("pace")
    private val language = stringPreferencesKey("playbackLocale")
    private val larger = booleanPreferencesKey("largerText")
    private val skipNaming = booleanPreferencesKey("skipNaming")
    private val difficulty = stringPreferencesKey("difficulty")
    private val internet = booleanPreferencesKey("internet")
    private val city = stringPreferencesKey("homeCity")
    private val recentChats = booleanPreferencesKey("recentChats")
    private val voices = stringPreferencesKey("voices")
    private val dictId = stringPreferencesKey("dictId")
    private val dictHash = stringPreferencesKey("dictHash")
    private val welcomed = booleanPreferencesKey("welcomed")

    suspend fun load(): Preferences {
        val values = context.settings.data.first()
        return Preferences(Detail.entries.find { it.name == values[detail] } ?: Detail.Auto,
            values[portrait] ?: true, values[still] ?: false,
            values[speed] ?: 100, values[language] ?: "auto", values[larger] ?: false, values[skipNaming] ?: false,
            values[difficulty] ?: "realistic", values[internet] ?: true, values[city] ?: "", values[recentChats] ?: true,
            values[voices] ?: "", values[dictId] ?: "", values[dictHash] ?: "", values[welcomed] ?: false, loaded = true)
    }

    suspend fun save(value: Preferences) {
        context.settings.edit {
            it[detail] = value.detail.name
            it[portrait] = value.portrait
            it[still] = value.still
            it[speed] = value.speed
            it[language] = value.language
            it[larger] = value.largerText
            it[skipNaming] = value.skipNaming
            it[difficulty] = value.difficulty
            it[internet] = value.internet
            it[city] = value.city
            it[recentChats] = value.recentChats
            it[voices] = value.voices
            it[dictId] = value.dictId
            it[dictHash] = value.dictHash
            it[welcomed] = value.welcomed
        }
    }
}

@Composable
internal fun Choices(vararg labels: Pair<String, Boolean>, select: (Int) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        labels.forEachIndexed { index, (label, selected) ->
            Action(label, primary = selected) { select(index) }
        }
    }
}

@Composable
internal fun PreferencesPanel(chat: Conversation, prefs: Preferences, open: (PanelType) -> Unit, close: () -> Unit) {
    Panel("Settings", close) {
        val state = chat.state.collectAsState().value
        Label("Workspace")
        WorkspaceActions(state, open)
        if (state.profile.rehearsals.isNotEmpty()) {
            Label("Rehearsals")
            Action("Past rehearsals and coaching", Modifier.fillMaxWidth()) { open(PanelType.History) }
        }
        Label("Lookups")
        Label("Weather, news, web search and facts use the internet. Your question is sent to the service that answers it.", color = Soft)
        Choices("Internet on" to prefs.internet, "Internet off" to !prefs.internet) {
            chat.configure(prefs.copy(internet = it == 0))
        }
        var city by remember(prefs.city) { mutableStateOf(prefs.city) }
        Field(city, { if (it.length <= 60) city = it }, "Home city (for weather and time)", maxLines = 1)
        if (city.trim() != prefs.city) Action("Save home city") { chat.configure(prefs.copy(city = city.trim())) }
        val hasSearch = chat.access?.hasSearchKey() == true
        Label(if (hasSearch) "Live web search is on." else "Web search is limited to encyclopedia answers. Add a free Tavily key for live results.",
            color = if (hasSearch) Mint else Soft)
        Action(if (hasSearch) "Replace search key" else "Add search key") { open(PanelType.SearchKey) }
        if (chat.access?.available() == true) VoicePicker(chat, prefs)
        Label("Rehearsal difficulty")
        Label("How hard your companion pushes in a role play.", color = Soft)
        val levels = listOf("friendly", "realistic", "tough")
        Choices("Friendly" to (prefs.difficulty == "friendly"), "Realistic" to (prefs.difficulty == "realistic"),
            "Tough" to (prefs.difficulty == "tough")) {
            chat.configure(prefs.copy(difficulty = levels[it]))
        }
        Label("Appearance")
        Choices("Hologram" to prefs.portrait, "Illustrated" to !prefs.portrait) {
            chat.configure(prefs.copy(portrait = it == 0))
        }
        Choices("Animated" to !prefs.still, "Still" to prefs.still) {
            chat.configure(prefs.copy(still = it == 1))
        }
        Label("Hologram and Illustrated show the same companion.", color = Soft)
        Label("Conversation text")
        Choices("Standard" to !prefs.largerText, "Larger" to prefs.largerText) {
            chat.configure(prefs.copy(largerText = it == 1))
        }
        if (chat.access?.available() == true) {
            Label("Language")
            Label("Auto answers in the language you speak. Or pick one for replies and the voice.", color = Soft)
            val languages = listOf("auto") + Tongue.entries.map { it.code }
            Choices(*(listOf("Auto" to (prefs.language == "auto")) +
                Tongue.entries.map { it.label to (prefs.language == it.code) }).toTypedArray()) {
                chat.configure(prefs.copy(language = languages[it]))
            }
            Label("Voice speed")
            val rates = listOf(85, 100, 115)
            Choices("0.85×" to (prefs.speed == 85), "1×" to (prefs.speed == 100), "1.15×" to (prefs.speed == 115)) {
                chat.configure(prefs.copy(speed = rates[it]))
            }
        }
        DailyReminderPanel()
        CheckInPanel()
        Label("Privacy")
        Label("Spoken turns go to Sarvam. Voice ends when you leave Loomix.", color = Soft)
        val device = chat.access
        Action(if (device?.available() == true) "Replace Sarvam key" else "Add your Sarvam key") { open(PanelType.Key) }
        if (device?.available() == true) {
            val tools = state.toolsEnabled
            Action(if (tools) "Turn off tools" else "Enable tools") {
                chat.direct(tools = !tools)
            }
            Action("Remove my key from this phone") {
                chat.disable()
                if (!device.remove()) chat.voiceError("Couldn’t remove the phone key.")
                close()
            }
        }
    }
}

@Composable
internal fun DailyReminderPanel() {
    val context = androidx.compose.ui.platform.LocalContext.current.applicationContext
    var hour by remember { mutableIntStateOf(DailyReminder.hour(context)) }
    var chosen by remember { mutableIntStateOf(if (hour >= 0) hour else 18) }
    var error by remember { mutableStateOf<String?>(null) }
    fun turnOn() {
        DailyReminder.enable(context, chosen)
        hour = chosen
        error = null
    }
    val permission = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) {
        if (it) turnOn() else error = "Notifications are off. No daily reminder was added."
    }
    Label("Daily rehearsal reminder")
    Label("A private nudge at the same hour each day. It never says what you practised.", color = Soft)
    val hours = listOf(8, 13, 18, 21)
    Choices(*hours.map { (if (it < 12) "$it am" else if (it == 12) "12 pm" else "${it - 12} pm") to (chosen == it) }
        .toTypedArray()) {
        chosen = hours[it]
        if (hour >= 0) turnOn()
    }
    if (hour >= 0) {
        Label("On every day at ${if (hour < 12) "$hour am" else if (hour == 12) "12 pm" else "${hour - 12} pm"}.", color = Mint)
        Action("Turn off daily reminder") {
            DailyReminder.disable(context)
            hour = -1
        }
    } else {
        Action("Turn on daily reminder") {
            if (android.os.Build.VERSION.SDK_INT >= 33 && !CheckIn.permitted(context)) {
                permission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
            } else turnOn()
        }
    }
    error?.let { Label(it, color = Apricot) }
}

/** Hear and choose the voice Bulbul uses for each language. */
@Composable
private fun VoicePicker(chat: Conversation, prefs: Preferences) {
    var language by remember { mutableStateOf(Tongue.of(prefs.language) ?: Tongue.English) }
    val saved = parseVoices(prefs.voices)
    val chosen = saved[language.code] ?: language.speaker
    Label("Voice")
    Label("Choose a language, hear each voice, then pick one.", color = Soft)
    Choices(*Tongue.entries.map { it.label to (it == language) }.toTypedArray()) { language = Tongue.entries[it] }
    voiceOptions[language.code].orEmpty().forEach { voice ->
        androidx.compose.foundation.layout.Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Label(voiceLabel(voice), Modifier.weight(1f), if (voice == chosen) Mint else Bright, size = 16)
            Action("Hear") { chat.previewVoice(language.code, voice) }
            Action(if (voice == chosen) "Using" else "Use", primary = voice == chosen, enabled = voice != chosen) {
                chat.configure(prefs.copy(voices = voicesJson(saved + (language.code to voice))))
            }
        }
    }
}
