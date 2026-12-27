package app.loomix

import android.content.Context
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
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
    val quickLocal: Boolean = false,
    val retainConversations: Boolean = false,
)

private val Context.settings by preferencesDataStore("preferences")

internal class Settings(private val context: Context) {
    private val detail = stringPreferencesKey("surfaceDetail")
    private val portrait = booleanPreferencesKey("portrait")
    private val still = booleanPreferencesKey("still")
    private val speed = intPreferencesKey("pace")
    private val language = stringPreferencesKey("playbackLocale")
    private val larger = booleanPreferencesKey("largerText")
    private val quickLocal = booleanPreferencesKey("quickLocal")
    private val skipNaming = booleanPreferencesKey("skipNaming")
    private val retainConversations = booleanPreferencesKey("retainConversations")

    suspend fun load(): Preferences {
        val values = context.settings.data.first()
        return Preferences(Detail.entries.find { it.name == values[detail] } ?: Detail.Auto,
            values[portrait] ?: true, values[still] ?: false,
            values[speed] ?: 100, values[language] ?: "auto", values[larger] ?: false, values[skipNaming] ?: false,
            values[quickLocal] ?: false, values[retainConversations] ?: false)
    }

    suspend fun save(value: Preferences) {
        context.settings.edit {
            it[detail] = value.detail.name
            it[portrait] = value.portrait
            it[still] = value.still
            it[speed] = value.speed
            it[language] = value.language
            it[larger] = value.largerText
            it[quickLocal] = value.quickLocal
            it[skipNaming] = value.skipNaming
            it[retainConversations] = value.retainConversations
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
internal fun PreferencesPanel(chat: Conversation, prefs: Preferences, close: () -> Unit) {
    Panel("Settings", close) {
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
        if (chat.access?.debug == true) {
            Label("Cloud voice")
            Label("Playback language and speed apply to the next spoken reply.", color = Soft)
            val languages = listOf("auto", "en-IN", "hi-IN")
            Choices("Auto" to (prefs.language == "auto"), "English" to (prefs.language == "en-IN"),
                "हिन्दी" to (prefs.language == "hi-IN")) {
                chat.configure(prefs.copy(language = languages[it]))
            }
            val rates = listOf(85, 100, 115)
            Choices("0.85×" to (prefs.speed == 85), "1×" to (prefs.speed == 100), "1.15×" to (prefs.speed == 115)) {
                chat.configure(prefs.copy(speed = rates[it]))
            }
        }
        CheckInPanel()
        Label("Privacy")
        Label(if (chat.access?.debug == true)
            "Choose a reply provider in the top bar. Cloud access starts off. Voice ends when you leave Loomix."
            else "This build can only generate on this phone. Manage your Qwen files in the top bar.", color = Soft)
        Action(if (prefs.retainConversations) "Stop keeping conversations" else "Keep conversations on this phone") {
            chat.retainConversations(!prefs.retainConversations)
        }
        Label("Keeping a conversation stores approved turns on this phone. Opening them later does not send them.", color = Soft)
        Action("Disconnect providers") { chat.disable(); close() }
    }
}
