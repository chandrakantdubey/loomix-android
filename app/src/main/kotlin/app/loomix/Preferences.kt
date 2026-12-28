package app.loomix

import android.content.Context
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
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

    suspend fun load(): Preferences {
        val values = context.settings.data.first()
        return Preferences(Detail.entries.find { it.name == values[detail] } ?: Detail.Auto,
            values[portrait] ?: true, values[still] ?: false,
            values[speed] ?: 100, values[language] ?: "auto", values[larger] ?: false, values[skipNaming] ?: false)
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
