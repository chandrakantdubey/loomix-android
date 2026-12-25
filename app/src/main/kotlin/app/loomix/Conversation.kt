package app.loomix

import java.io.IOException
import java.io.InterruptedIOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class Turn(val question: String, val reply: String)

data class ConversationState(
    val name: String = "",
    val turns: List<Turn> = emptyList(),
    val preferences: Preferences = Preferences(),
    val draft: String = "",
    val assisted: Boolean = false,
    val direct: Boolean = false,
    val local: ModelPack? = null,
    val contextStart: Int = 0,
    val pending: Boolean = false,
    val error: String? = null,
) {
    fun history() = turns.drop(contextStart).takeLast(3)
}

fun interface Generator {
    suspend fun reply(name: String, history: List<Turn>, question: String): String
}

class ReplyFailure(val detail: String) : IOException(detail)

// UI actions and reply delivery run on the same dispatcher.
class Conversation(
    private val scope: CoroutineScope,
    val access: DeviceAccess? = null,
    private val connect: (String) -> Generator,
) {
    private val current = MutableStateFlow(ConversationState())
    val state = current.asStateFlow()
    internal var generator: Generator? = null
        private set
    private var request: Job? = null
    val voice = VoiceSession(scope, this)

    init {
        access?.let { device ->
            scope.launch {
                runCatching { device.settings.load() }.onSuccess {
                    current.value = current.value.copy(preferences = it)
                }.onFailure { voiceError("Settings unavailable. Using defaults.") }
            }
        }
    }

    fun configure(value: Preferences) {
        current.value = current.value.copy(preferences = value)
        scope.launch {
            runCatching { access?.settings?.save(value) }
                .onFailure { voiceError("Couldn’t save settings on this phone.") }
        }
    }

    fun voiceError(message: String) {
        current.value = current.value.copy(error = message)
    }

    internal suspend fun voiceReply(question: String): String {
        val provider = generator ?: throw ReplyFailure("Choose a reply provider.")
        val old = current.value
        val reply = provider.reply(old.name, old.history(), question.take(1200))
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        current.value = current.value.copy(turns = old.turns + Turn(question.take(1200), reply), error = null)
        return reply
    }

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
        disable()
        generator = connect(code)
        current.value = current.value.copy(assisted = true, direct = false, error = null)
    }

    fun direct() {
        val device = access ?: return
        disable()
        request = scope.launch {
            val provider = withContext(Dispatchers.IO) { runCatching { device.open() }.getOrNull() }
            if (provider == null) {
                current.value = current.value.copy(error = "Provision the phone key again.")
                return@launch
            }
            generator = provider
            current.value = current.value.copy(assisted = true, direct = true)
        }
    }

    fun local(pack: ModelPack) {
        val device = access ?: return
        useLocal(pack, LocalModel(pack, device))
    }

    internal fun useLocal(pack: ModelPack, provider: Generator) {
        disable()
        generator = provider
        current.value = current.value.copy(local = pack)
    }

    fun disable() {
        stop()
        generator = null
        current.value = current.value.copy(assisted = false, direct = false, local = null,
            contextStart = current.value.turns.size, error = null)
    }

    fun stop() {
        voice.end()
        cancelText()
    }

    internal fun cancelText() {
        request?.cancel()
        request = null
        current.value = current.value.copy(pending = false)
    }

    fun send() {
        val provider = generator ?: return
        val old = current.value
        val question = old.draft.trim()
        if (old.pending || question.isEmpty()) return
        voice.interrupt()
        current.value = old.copy(pending = true, error = null)
        request = scope.launch {
            try {
                val reply = provider.reply(old.name, old.history(), question)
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
                    else -> if (old.direct) "Can’t reach Sarvam. Check your connection."
                        else "Can’t reach the gateway. Check the USB connection."
                }
                current.value = current.value.copy(pending = false, error = message)
            }
        }
    }
}
