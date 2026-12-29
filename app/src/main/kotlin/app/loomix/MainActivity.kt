package app.loomix

import android.app.Application
import android.app.KeyguardManager
import android.content.Intent
import androidx.compose.runtime.mutableStateOf
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class CompanionModel(app: Application) : AndroidViewModel(app) {
    private val access = DeviceAccess(app)
    private val vault = Vault(app)
    val conversation = Conversation(viewModelScope, access, vault)

}

internal const val FRESH_AFTER_MS = 2 * 60 * 1000L
private const val ACTION_TALK = "app.loomix.TALK"
private const val ACTION_INTERVIEW = "app.loomix.INTERVIEW"

class MainActivity : ComponentActivity() {
    private val model: CompanionModel by viewModels()
    private val reminder = mutableStateOf<StepTarget?>(null)
    private val shortcut = mutableStateOf<String?>(null)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handle(intent)
        if (hasWindowFocus()) openReminder()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) openReminder()
    }

    private fun openReminder() {
        val token = intent.getStringExtra(CheckIn.EXTRA) ?: return
        if (getSystemService(KeyguardManager::class.java).isKeyguardLocked) return
        intent.removeExtra(CheckIn.EXTRA)
        reminder.value = CheckIn.consume(this, token)
    }

    private var leftAt = 0L

    override fun onPause() {
        model.conversation.voice.end()
        super.onPause()
    }

    override fun onStop() {
        leftAt = android.os.SystemClock.elapsedRealtime()
        super.onStop()
    }

    override fun onStart() {
        super.onStart()
        // A short trip to another app keeps the conversation. A longer one starts clean.
        if (leftAt != 0L && android.os.SystemClock.elapsedRealtime() - leftAt > FRESH_AFTER_MS) {
            model.conversation.startFresh()
        }
        leftAt = 0L
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val bars = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
        registerShortcuts()
        handle(intent)
        setContent {
            ConversationScreen(model.conversation, reminder.value, shortcut.value, { shortcut.value = null }) { reminder.value = null }
        }
    }

    /** Long-pressing the icon offers Talk and Interview. */
    private fun registerShortcuts() {
        runCatching {
            val manager = getSystemService(android.content.pm.ShortcutManager::class.java)
            fun shortcut(id: String, label: String, action: String) = android.content.pm.ShortcutInfo.Builder(this, id)
                .setShortLabel(label)
                .setIcon(android.graphics.drawable.Icon.createWithResource(this, R.mipmap.ic_launcher))
                .setIntent(Intent(this, MainActivity::class.java).setAction(action)).build()
            manager.dynamicShortcuts = listOf(shortcut("talk", "Talk", ACTION_TALK), shortcut("interview", "Interview", ACTION_INTERVIEW))
        }
    }

    private fun handle(intent: Intent?) {
        when (intent?.action) {
            ACTION_TALK -> shortcut.value = "talk"
            ACTION_INTERVIEW -> shortcut.value = "interview"
            Intent.ACTION_SEND -> if (intent.type == "text/plain") {
                intent.getStringExtra(Intent.EXTRA_TEXT)?.let(model.conversation::receiveShared)
            }
        }
        // Handle each launch intent once.
        intent?.action = null
    }
}
