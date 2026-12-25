package app.loomix

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.viewModels
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope

class CompanionModel : ViewModel() {
    val conversation = Conversation(viewModelScope, ::Gateway)
}

class MainActivity : ComponentActivity() {
    private val model: CompanionModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(ComposeView(this).apply {
            setContent { ConversationScreen(model.conversation) }
        })
    }
}
