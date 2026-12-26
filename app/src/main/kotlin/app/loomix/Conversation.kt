package app.loomix

import java.io.IOException
import java.io.InterruptedIOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class Turn(
    val question: String, val reply: String, val playedUntil: Int = reply.length,
    val workspace: WorkspaceCard? = null,
) {
    init { require(playedUntil in 0..reply.length) }

    // Keep generated text available to the reader without treating queued speech as played.
    internal fun forContext(): Turn? = when (playedUntil) {
        0 -> null
        reply.length -> if (workspace == null) this else copy(workspace = null)
        else -> Turn(question, reply.take(playedUntil))
    }
}

data class ConversationState(
    val profile: Profile = Profile(),
    val ready: Boolean = true,
    val saving: Boolean = false,
    val shareNote: Boolean = false,
    val turns: List<Turn> = emptyList(),
    val preferences: Preferences = Preferences(),
    val draft: String = "",
    val assisted: Boolean = false,
    val direct: Boolean = false,
    val toolsEnabled: Boolean = false,
    val toolActivity: String? = null,
    val local: ModelPack? = null,
    val contextStart: Int = 0,
    val pending: Boolean = false,
    val partialReply: String = "",
    val error: String? = null,
) {
    // Reconnecting, changing providers or revoking shared context fences off earlier replies.
    val canReadAloud get() = direct && !pending && turns.size > contextStart &&
        topic.valid(System.currentTimeMillis()) &&
        turns.lastOrNull()?.let { it.reply.isNotBlank() && it.playedUntil == it.reply.length } == true
    val name get() = profile.name
    val topic get() = profile.topic
    fun history(now: Long = System.currentTimeMillis()) =
        if (topic.valid(now)) turns.drop(contextStart).takeLast(3).mapNotNull(Turn::forContext)
        else emptyList()
    fun input(question: String, now: Long = System.currentTimeMillis()): String {
        if (topic.note.isBlank() || !topic.valid(now) || (local == null && !shareNote)) return question
        val message = "Saved note — ${topic.note}\n\n$question"
        if (message.length > 1200) throw ReplyFailure("Shorten your message or turn off the saved note.")
        return message
    }
}

fun interface Generator {
    suspend fun reply(name: String, history: List<Turn>, question: String): String

    fun chunks(name: String, history: List<Turn>, question: String): Flow<String> =
        flow { emit(reply(name, history, question)) }
}

class ReplyFailure(val detail: String) : IOException(detail)

// UI actions and reply delivery run on the same dispatcher.
class Conversation(
    private val scope: CoroutineScope,
    val access: DeviceAccess? = null,
    private val memory: Memory? = null,
    private val connect: (String) -> Generator,
) {
    private val current = MutableStateFlow(ConversationState(ready = memory == null))
    val state = current.asStateFlow()
    internal var generator: Generator? = null
        private set
    private var request: Job? = null
    val voice = VoiceSession(scope, this)

    private data class Session(val turns: List<Turn>, val draft: String, val contextStart: Int)
    private val parked = mutableMapOf<String, Session>()
    private val writes = Mutex()
    private var revision = 0
    private var canWrite = true

    init {
        if (memory != null) scope.launch {
            runCatching { memory.read() }.onSuccess { saved ->
                val profile = saved?.purge(System.currentTimeMillis()) ?: Profile()
                current.value = current.value.copy(profile = profile, ready = true)
                if (profile != saved) persist(profile)
            }.onFailure {
                canWrite = false
                current.value = current.value.copy(ready = true,
                    error = "Saved topics unavailable. Changes will last for this session only.")
            }
        }
        access?.let { device ->
            scope.launch {
                runCatching { device.settings.load() }.onSuccess {
                    current.value = current.value.copy(preferences = it)
                }.onFailure { voiceError("Settings unavailable. Using defaults.") }
            }
        }
    }

    private fun persist(profile: Profile) {
        current.value = current.value.copy(profile = profile)
        val store = memory ?: return
        if (!canWrite) return voiceError("Storage unavailable. Changes are temporary.")
        val version = ++revision
        current.value = current.value.copy(saving = true)
        scope.launch {
            val saved = runCatching { writes.withLock { store.write(profile) } }
            if (version == revision) {
                current.value = current.value.copy(saving = false)
                if (saved.isFailure) voiceError("Changes were not saved. The previous version may return.")
            }
        }
    }

    fun newTopic(title: String) {
        val clean = title.trim()
        if (clean.length !in 1..48) return
        val profile = current.value.profile
        val topic = Topic(clean)
        select(profile.copy(topics = profile.topics + topic, active = topic.id))
    }

    fun switchTopic(id: String) {
        val profile = current.value.profile
        if (id != profile.active && profile.topics.any { it.id == id }) select(profile.copy(active = id))
    }

    private fun select(next: Profile, forget: Boolean = false) {
        stop()
        val old = current.value
        if (!forget) parked[old.topic.id] = Session(old.turns, old.draft, old.contextStart)
        val session = parked.remove(next.active)
        val expired = !next.topic.valid(System.currentTimeMillis())
        current.value = old.copy(turns = session?.turns.orEmpty(), draft = session?.draft.orEmpty(),
            contextStart = if (expired) session?.turns?.size ?: 0 else session?.contextStart ?: 0, shareNote = false, error = null)
        persist(if (expired) next.revise("") else next)
    }

    fun deleteTopic() {
        val profile = current.value.profile
        val others = profile.topics.filterNot { it.id == profile.active }.ifEmpty { listOf(Topic("Home")) }
        select(profile.copy(topics = others, active = others.first().id), forget = true)
    }

    fun clearTurns() {
        stop()
        current.value = current.value.copy(turns = emptyList(), contextStart = 0,
            draft = "", shareNote = false, error = null)
    }

    fun saveNote(note: String, expires: Long = 0) {
        if (note.length > 400) return
        stop()
        val old = current.value
        current.value = old.copy(shareNote = false, contextStart = old.turns.size)
        persist(old.profile.revise(note, expires))
    }

    fun shareNote(allow: Boolean) {
        if (!current.value.assisted) return
        stop()
        current.value = current.value.copy(shareNote = allow, contextStart = current.value.turns.size)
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

    internal fun clearToolActivity() {
        if (current.value.toolActivity != null) current.value = current.value.copy(toolActivity = null)
    }

    // A run belongs to its originating request. Only direct, opted-in turns have capabilities.
    private inner class ResponseRun(val origin: ConversationState, val question: String) {
        var card: WorkspaceCard? = null
            private set

        suspend fun collect(provider: Generator, output: suspend (String) -> Unit) {
            val text = origin.input(question)
            val history = origin.history()
            if (!origin.direct || !origin.toolsEnabled || provider !is ToolGenerator) {
                provider.chunks(origin.name, history, text).collect { output(it) }
                return
            }
            provider.withTools(origin.name, history, text, question).collect { piece ->
                currentCoroutineContext().ensureActive()
                val state = current.value
                check(state.topic.id == origin.topic.id && state.toolsEnabled && provider === generator)
                when (piece) {
                    is ReplyPiece.Text -> output(piece.value)
                    is ReplyPiece.Working -> current.value = state.copy(toolActivity = piece.label)
                    is ReplyPiece.Result -> {
                        card = piece.card
                        clearToolActivity()
                    }
                }
            }
        }
    }

    fun updatePlan(turn: Turn, steps: List<String>, completed: Set<Int>) {
        val state = current.value
        val plan = turn.workspace as? WorkspaceCard.Plan ?: return
        if (state.pending || voice.state.value.active || state.turns.lastOrNull() !== turn ||
            steps.size != plan.steps.size || steps.any { it.isBlank() || it.length > 240 } ||
            completed.any { it !in steps.indices }) return
        val updated = plan.copy(steps = steps.map(String::trim), completed = completed.toSet())
        current.value = state.copy(turns = state.turns.dropLast(1) + turn.copy(workspace = updated))
    }

    // Producer and playback run on the conversation dispatcher. Each response owns
    // one immutable transcript entry whose generated and played ranges advance separately.
    internal inner class SpokenReply(question: String) {
        private val initial = current.value
        private val prompt = question.take(1200)
        private var entry: Turn? = null

        suspend fun generate(enqueue: suspend (String) -> Unit) {
            val provider = generator ?: throw ReplyFailure("Choose a reply provider.")
            var queued = 0
            val answer = StringBuilder()
            suspend fun split(final: Boolean) {
                for (part in speechSegments(answer.substring(queued), final)) {
                    queued = answer.indexOf(part, queued) + part.length
                    enqueue(part)
                }
            }
            val run = ResponseRun(initial, prompt)
            run.collect(provider) { text ->
                currentCoroutineContext().ensureActive()
                if (text.isEmpty()) return@collect
                answer.append(text)
                if (answer.isNotBlank()) {
                    publish(Turn(prompt, answer.toString(), entry?.playedUntil ?: 0, run.card))
                    split(false)
                }
            }
            if (entry == null) throw ReplyFailure("No reply was returned.")
            split(true)
        }

        private fun publish(updated: Turn) {
            val state = current.value
            check(state.topic.id == initial.topic.id)
            val turns = if (entry == null) state.turns else {
                check(state.turns.lastOrNull() === entry)
                state.turns.dropLast(1)
            }
            current.value = state.copy(turns = turns + updated, error = null)
            entry = updated
        }

        fun played(part: String) {
            val turn = checkNotNull(entry)
            val start = turn.reply.indexOf(part, turn.playedUntil)
            require(start >= 0 && turn.reply.substring(turn.playedUntil, start).isBlank())
            publish(turn.copy(playedUntil = start + part.length))
        }
    }

    fun rename(name: String, pronunciation: String = "") {
        if (name.length > 32 || pronunciation.length > 48) return
        persist(current.value.profile.copy(name = name.trim(),
            pronunciation = if (name.isBlank()) "" else pronunciation.trim()))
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

    fun direct(tools: Boolean = false) {
        val device = access ?: return
        disable()
        request = scope.launch {
            val provider = withContext(Dispatchers.IO) { runCatching { device.open() }.getOrNull() }
            if (provider == null) {
                current.value = current.value.copy(error = "Provision the phone key again.")
                return@launch
            }
            useDirect(provider, tools)
        }
    }

    internal fun useDirect(provider: ToolGenerator, tools: Boolean) {
        check(generator == null)
        generator = provider
        current.value = current.value.copy(assisted = true, direct = true, toolsEnabled = tools)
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
        parked.replaceAll { _, session -> session.copy(contextStart = session.turns.size) }
        current.value = current.value.copy(assisted = false, direct = false, toolsEnabled = false, local = null, shareNote = false,
            contextStart = current.value.turns.size, error = null)
    }

    fun stop() {
        voice.end()
        cancelText()
    }

    internal fun cancelText() {
        request?.cancel()
        request = null
        current.value = current.value.copy(pending = false, partialReply = "", toolActivity = null)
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
                val answer = StringBuilder()
                val run = ResponseRun(old, question)
                run.collect(provider) {
                    ensureActive()
                    answer.append(it)
                    current.value = current.value.copy(partialReply = answer.toString())
                }
                val reply = answer.toString().trim()
                if (reply.isEmpty()) throw ReplyFailure("No reply was returned.")
                ensureActive()
                current.value = current.value.copy(
                    turns = old.turns + Turn(question, reply, workspace = run.card),
                    draft = "",
                    pending = false,
                    partialReply = "",
                    toolActivity = null,
                )
            } catch (failure: IOException) {
                ensureActive()
                val message = when (failure) {
                    is ReplyFailure -> failure.detail
                    is InterruptedIOException -> "The reply timed out. Try again."
                    else -> if (old.direct) "Can’t reach Sarvam. Check your connection."
                        else "Can’t reach the gateway. Check the USB connection."
                }
                current.value = current.value.copy(pending = false, partialReply = "", toolActivity = null, error = message)
            }
        }
    }
}
