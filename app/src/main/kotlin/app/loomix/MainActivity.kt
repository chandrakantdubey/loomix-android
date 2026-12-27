package app.loomix

import android.app.Application
import android.app.KeyguardManager
import android.content.Intent
import androidx.compose.runtime.mutableStateOf
import android.content.ComponentCallbacks2
import android.content.res.Configuration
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
    val conversation = Conversation(viewModelScope, access, vault, vault, ::Gateway)
    private val memoryCallbacks = object : ComponentCallbacks2 {
        override fun onTrimMemory(level: Int) {
            conversation.onTrimMemory(level)
        }

        override fun onConfigurationChanged(newConfig: Configuration) = Unit

        @Suppress("OVERRIDE_DEPRECATION")
        override fun onLowMemory() {
            conversation.evictLocal(EvictReason.LOW_MEMORY)
        }
    }

    init {
        app.registerComponentCallbacks(memoryCallbacks)
        viewModelScope.launch(Dispatchers.IO) { runCatching { access.prepare() } }
    }

    override fun onCleared() {
        getApplication<Application>().unregisterComponentCallbacks(memoryCallbacks)
        conversation.evictLocal(EvictReason.LIFECYCLE_CLEARED)
        super.onCleared()
    }
}

class MainActivity : ComponentActivity() {
    private val model: CompanionModel by viewModels()
    private val reminder = mutableStateOf<StepTarget?>(null)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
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

    override fun onStart() {
        super.onStart()
        model.conversation.onForeground()
    }

    override fun onPause() {
        model.conversation.voice.end()
        super.onPause()
    }

    override fun onStop() {
        if (!isChangingConfigurations) model.conversation.onBackground()
        super.onStop()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val bars = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
        setContent { ConversationScreen(model.conversation, reminder.value) { reminder.value = null } }
    }
}
