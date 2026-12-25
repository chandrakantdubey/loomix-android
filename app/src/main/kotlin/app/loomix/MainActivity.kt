package app.loomix

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class CompanionModel(app: Application) : AndroidViewModel(app) {
    private val access = DeviceAccess(app)
    val conversation = Conversation(viewModelScope, access, Vault(app), ::Gateway)
    init {
        viewModelScope.launch(Dispatchers.IO) { runCatching { access.prepare() } }
    }
}

class MainActivity : ComponentActivity() {
    private val model: CompanionModel by viewModels()

    override fun onPause() {
        model.conversation.voice.end()
        super.onPause()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val bars = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
        setContent { ConversationScreen(model.conversation) }
    }
}
