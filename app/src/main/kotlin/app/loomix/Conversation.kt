package app.loomix

import java.io.IOException
import java.io.InterruptedIOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class Turn(val question: String, val reply: String)

data class ConversationState(
    val name: String = "",
    val turns: List<Turn> = emptyList(),
    val draft: String = "",
    val assisted: Boolean = false,
    val pending: Boolean = false,
    val error: String? = null,
)

fun interface Generator {
    suspend fun reply(name: String, history: List<Turn>, question: String): String
}

class ReplyFailure(val detail: String) : IOException(detail)

// UI actions and reply delivery run on the same dispatcher.
class Conversation(
    private val scope: CoroutineScope,
    private val connect: (String) -> Generator,
) {
    private val current = MutableStateFlow(ConversationState())
    val state = current.asStateFlow()
    private var generator: Generator? = null
    private var request: Job? = null

    fun rename(name: String) {
        if (name.length <= 32) current.value = current.value.copy(name = name.trim())
    }

    fun edit(text: String) {
        val old = current.value
        if (!old.pending && text.length <= 1200) {
            current.value = old.copy(draft = text, error = null)
        }
    }

    fun enable(code: String) {
        if (!code.matches(Regex("[0-9]{10}"))) return
        stop()
        generator = connect(code)
        current.value = current.value.copy(assisted = true, error = null)
    }

    fun disable() {
        stop()
        generator = null
        current.value = current.value.copy(assisted = false, error = null)
    }

    fun stop() {
        request?.cancel()
        request = null
        current.value = current.value.copy(pending = false)
    }

    fun send() {
        val provider = generator ?: return
        val old = current.value
        val question = old.draft.trim()
        if (old.pending || question.isEmpty()) return
        current.value = old.copy(pending = true, error = null)
        request = scope.launch {
            try {
                val reply = provider.reply(old.name, old.turns.takeLast(3), question)
                ensureActive()
                current.value = current.value.copy(
                    turns = old.turns + Turn(question, reply),
                    draft = "",
                    pending = false,
                )
            } catch (failure: IOException) {
                ensureActive()
                val message = when (failure) {
                    is ReplyFailure -> failure.detail
                    is InterruptedIOException -> "The reply timed out. Try again."
                    else -> "Can’t reach the gateway. Check the USB connection."
                }
                current.value = current.value.copy(pending = false, error = message)
            }
        }
    }
}
