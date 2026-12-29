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
    val privateTurn: Boolean = false,
    val usedStep: Boolean = false,
) {
    init { require(playedUntil in 0..reply.length) }

    // Keep generated text available to the reader without treating queued speech as played.
    internal fun forContext(): Turn? = if (privateTurn || usedStep) null else when (playedUntil) {
        0 -> null
        reply.length -> if (workspace == null) this else copy(workspace = null)
        else -> Turn(question, reply.take(playedUntil))
    }
}

enum class PlanStatus { Idle, Saving, Saved, Failed }

data class ConversationState(
    val profile: Profile = Profile(),
    val confirmed: Profile = profile,
    val ready: Boolean = true,
    val saving: Boolean = false,
    val writeFailed: Boolean = false,
    val pendingPlan: SavedPlan? = null,
    val planStatus: PlanStatus = PlanStatus.Idle,
    val turns: List<Turn> = emptyList(),
    val preferences: Preferences = Preferences(),
    val draft: String = "",
    val assisted: Boolean = false,
    val direct: Boolean = false,
    val toolsEnabled: Boolean = false,
    val toolActivity: String? = null,
    val contextStart: Int = 0,
    val pending: Boolean = false,
    val partialReply: String = "",
    val error: String? = null,
    val stepGrant: StepGrant? = null,
    val submittedEdit: SavedPlan? = null,
    val privateNext: Boolean = false,
    val rehearsal: String? = null,
    /** The name of a document the user shared for this chat, if any. */
    val document: String? = null,
) {
    // Reconnecting, changing providers or revoking shared context fences off earlier replies.
    val canReadAloud get() = direct && !pending && turns.size > contextStart &&
        topic.valid(System.currentTimeMillis()) &&
        turns.lastOrNull()?.let { it.reply.isNotBlank() && it.playedUntil == it.reply.length } == true
    val name get() = profile.name
    val topic get() = profile.topic
    fun history(now: Long = System.currentTimeMillis()) = assembledHistory(now)
    fun input(question: String, now: Long = System.currentTimeMillis()) = assembledInput(question, now)
    fun inspect(now: Long = System.currentTimeMillis()) = ContextAssembler.inspect(this, now)
}

fun interface Generator {
    suspend fun reply(name: String, history: List<Turn>, question: String): String

    fun chunks(name: String, history: List<Turn>, question: String): Flow<String> =
        flow { emit(reply(name, history, question)) }
}

class ReplyFailure(val detail: String, val fatal: Boolean = false) : IOException(detail)

// UI actions and reply delivery run on the same dispatcher.
class Conversation(
    private val scope: CoroutineScope,
    val access: DeviceAccess? = null,
    private val memory: Memory? = null,
) {
    constructor(scope: CoroutineScope, connect: () -> Generator) : this(scope) {
        factory = connect
    }

    constructor(scope: CoroutineScope, memory: Memory?, connect: () -> Generator) : this(scope, null, memory) {
        factory = connect
    }

    private val clock: () -> Long = { System.currentTimeMillis() }
    private val current = MutableStateFlow(ConversationState(ready = memory == null))
    val state = current.asStateFlow()
    internal var generator: Generator? = null
        private set
    private var factory: (() -> Generator)? = null
    private var request: Job? = null
    val voice = VoiceSession(scope, this)
    internal val book = LibraryBook(scope, access?.let { SealedLibraryStorage(it) })
    private var sessionId = java.util.UUID.randomUUID().toString()
    private var sessionTurns = 0

    private fun chatPairs(turns: List<Turn>) = turns.filter { !it.privateTurn && it.reply.isNotBlank() }
        .map { it.question to it.reply }

    private val localActions = object : LocalActions {
        override fun saveNote(title: String, text: String) = book.add(ItemKind.NOTE, title, text)
        override fun savePlan(title: String, steps: List<String>) =
            book.add(ItemKind.PLAN, title, steps.mapIndexed { i, s -> "${i + 1}. $s" }.joinToString("\n"))
        override fun saveChat(title: String): LibraryItem {
            val pairs = chatPairs(current.value.turns)
            if (pairs.isEmpty()) throw ReplyFailure("There's nothing to save from this chat yet.")
            book.upsertChat(sessionId, title, pairs)
            book.keep(sessionId)
            book.rename(sessionId, title)
            return book.get(sessionId)!!
        }
        override fun remember(fact: String): LibraryItem {
            val facts = book.items.value.filter { it.kind == ItemKind.FACT }
            facts.firstOrNull { it.body.equals(fact, ignoreCase = true) }?.let { return it }
            if (facts.size >= LibraryLimits.FACTS) throw ReplyFailure("I'm already remembering ${LibraryLimits.FACTS} things. Remove one in Library first.")
            return book.add(ItemKind.FACT, fact.take(40), fact)
        }
        override fun search(query: String) = book.search(query)
        override fun find(text: String) = book.findByTitle(text)
        override fun remind(minutes: Int, text: String): Reminders.Reminder {
            val device = access ?: throw ReplyFailure("Reminders aren't available here.")
            return Reminders.schedule(device.appContext, minutes, text)
        }
        override fun reminders(): List<Reminders.Reminder> = access?.let { Reminders.list(it.appContext) } ?: emptyList()
        override fun cancelReminder(id: String) = access?.let { Reminders.cancel(it.appContext, id) } ?: false
    }

    init {
        book.onChange = {
            (generator as? Sarvam)?.facts = book.facts()
            refreshKeyterms()
        }
    }

    /** Gives Saaras the companion's name and the user's saved titles so it spells them right. */
    private fun refreshKeyterms() {
        val titles = book.items.value.filter { !it.auto && (it.kind == ItemKind.NOTE || it.kind == ItemKind.PLAN) }.map { it.title }
        (generator as? Sarvam)?.keyterms = (listOf(current.value.name) + titles)
            .map { it.trim().take(64) }.filter { it.isNotEmpty() }.distinct().take(30)
    }

    private var lastNoted: List<Pair<String, String>> = emptyList()

    /** Keeps a copy of the conversation in the library so the user can come back to it, unless they turned that off. */
    private fun noteTurns() {
        val state = current.value
        val turns = state.turns
        if (turns.isEmpty() || turns.size < sessionTurns) sessionId = java.util.UUID.randomUUID().toString()
        sessionTurns = turns.size
        val pairs = chatPairs(turns)
        if (pairs.isEmpty() || !state.preferences.recentChats || state.pending || pairs == lastNoted) return
        lastNoted = pairs
        book.upsertChat(sessionId, pairs.first().first.lineSequence().first().take(60), pairs)
    }

    private data class Session(val turns: List<Turn>, val draft: String, val contextStart: Int)
    private val parked = mutableMapOf<String, Session>()
    private val writes = Mutex()
    private var revision = 0
    private var canWrite = true
    private val confirmed get() = current.value.confirmed
    private val intended get() = current.value.profile
    private var failedWrite: Profile? = null
    private var failedPlanWrite = false

    init {
        if (memory != null) scope.launch {
            runCatching { memory.read() }.onSuccess { saved ->
                val profile = saved?.purge(clock()) ?: Profile()
                current.value = current.value.copy(profile = profile, confirmed = profile, ready = true)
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
            if (device.available()) direct(tools = true)
        }
    }

    private fun persist(profile: Profile, planWrite: Boolean = false) {
        val old = current.value
        val savingPlan = planWrite || (old.planStatus == PlanStatus.Saving && old.profile.active == profile.active)
        failedWrite = null
        val store = memory
        if (store == null || !canWrite) {
            current.value = old.copy(
                profile = profile, confirmed = if (store == null) profile else confirmed,
                planStatus = PlanStatus.Idle,
                error = if (canWrite) old.error else "Storage unavailable. Changes are temporary.",
            )
            return
        }
        val version = ++revision
        current.value = old.copy(
            profile = profile, saving = true, writeFailed = false,
            planStatus = if (savingPlan) PlanStatus.Saving else PlanStatus.Idle,
            error = if (old.writeFailed) null else old.error,
        )
        scope.launch {
            val saved = runCatching { writes.withLock { store.write(profile) } }
            if (saved.isSuccess) {
                current.value = if (version != revision) current.value.copy(confirmed = profile)
                else current.value.copy(
                    confirmed = profile, saving = false,
                    planStatus = if (savingPlan) PlanStatus.Saved else PlanStatus.Idle,
                )
            } else if (version == revision) {
                failedWrite = profile
                failedPlanWrite = savingPlan
                // Rolling back the active topic alone would pair it with another topic's session.
                // Preserve session-only edits and restore durable plans and reply styles.
                val savedTopics = confirmed.topics.associateBy { it.id }
                current.value = current.value.copy(
                    profile = profile.copy(topics = profile.topics.map {
                        val savedTopic = savedTopics[it.id]
                        it.copy(plan = savedTopic?.plan, replyStyle = savedTopic?.replyStyle ?: ReplyStyle.Default)
                    }),
                    saving = false, writeFailed = true,
                    planStatus = if (savingPlan) PlanStatus.Failed else PlanStatus.Idle,
                    error = if (savingPlan) "The plan was not saved. Retry or discard the change."
                    else "Changes were not saved. The previous version may return.",
                )
            }
        }
    }

    private fun topic(topicId: String) = intended.topic.takeIf { it.id == topicId && canWrite }

    private fun withPlan(topicId: String, plan: SavedPlan?) =
        intended.copy(topics = intended.topics.map { if (it.id == topicId) it.copy(plan = plan) else it })

    private fun boundPlan(topicId: String, planId: String, expectedRevision: Int): SavedPlan? {
        val plan = topic(topicId)?.plan ?: return null
        return plan.takeIf { it.id == planId && it.revision == expectedRevision }
    }

    fun holdPlanEdit(plan: SavedPlan) {
        if (!current.value.ready) return
        current.value = current.value.copy(pendingPlan = plan)
    }

    fun cancelPlanEdit() {
        current.value = current.value.copy(pendingPlan = null)
    }

    fun savePlan(topicId: String, plan: SavedPlan) {
        if (!current.value.ready) return
        val owner = topic(topicId) ?: return
        if (owner.plan != null) return
        current.value = current.value.copy(pendingPlan = null, error = null)
        persist(withPlan(topicId, plan), planWrite = true)
    }

    fun replacePlan(topicId: String, expectedPlanId: String, expectedRevision: Int, plan: SavedPlan) {
        if (!current.value.ready) return
        boundPlan(topicId, expectedPlanId, expectedRevision) ?: return
        current.value = current.value.copy(pendingPlan = null, error = null)
        persist(withPlan(topicId, plan), planWrite = true)
    }

    fun updateSavedPlan(topicId: String, planId: String, expectedRevision: Int, plan: SavedPlan) {
        if (!current.value.ready) return
        boundPlan(topicId, planId, expectedRevision) ?: return
        if (plan.id != planId || plan.revision != expectedRevision + 1) return
        current.value = current.value.copy(pendingPlan = null, error = null)
        persist(withPlan(topicId, plan), planWrite = true)
    }

    fun toggleSavedStep(topicId: String, planId: String, stepId: String, expectedRevision: Int) {
        val plan = boundPlan(topicId, planId, expectedRevision) ?: return
        val updated = runCatching { plan.toggleStep(stepId, expectedRevision, clock()) }.getOrNull() ?: return
        updateSavedPlan(topicId, planId, expectedRevision, updated)
    }

    fun deleteSavedPlan(topicId: String, planId: String, expectedRevision: Int) {
        if (!current.value.ready) return
        val intendedPlan = (topic(topicId) ?: return).plan
        val confirmedPlan = confirmed.topics.firstOrNull { it.id == topicId }?.plan
        val matches = listOfNotNull(intendedPlan, confirmedPlan).any {
            it.id == planId && it.revision == expectedRevision
        }
        if (!matches || (intendedPlan?.id == planId && intendedPlan.revision != expectedRevision)) return
        current.value = current.value.copy(pendingPlan = null, error = null)
        persist(withPlan(topicId, null), planWrite = true)
        clearGrant()
    }

    fun retryWrite() {
        val pending = failedWrite ?: return
        persist(pending, planWrite = failedPlanWrite)
    }

    fun discardWrite() {
        if (failedWrite == null) return
        failedWrite = null
        val state = current.value
        val grant = (state.turns.lastOrNull()?.workspace as? WorkspaceCard.StepEdit)?.grant
        val restoringUndo = grant != null && state.submittedEdit?.revision == grant.revision + 2
        current.value = state.copy(
            submittedEdit = if (restoringUndo) state.confirmed.topic.plan else null,
            saving = false,
            writeFailed = false,
            pendingPlan = null,
            planStatus = PlanStatus.Idle,
            error = null,
        )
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
        current.value = old.copy(pendingPlan = null, turns = session?.turns.orEmpty(), draft = session?.draft.orEmpty(),
            contextStart = if (expired) session?.turns?.size ?: 0 else session?.contextStart ?: 0,
            error = null, stepGrant = null)
        persist(if (expired) next.revise("") else next)
    }

    fun deleteTopic() {
        val profile = current.value.profile
        val others = profile.topics.filterNot { it.id == profile.active }.ifEmpty { listOf(Topic("Home")) }
        select(profile.copy(topics = others, active = others.first().id), forget = true)
    }

    /**
     * Returning to the app after a while shows the home screen, not the last conversation.
     * The conversation is already in the library, and a rehearsal in progress is left alone.
     */
    fun startFresh() {
        val state = current.value
        if (state.pending || state.turns.isEmpty() || state.rehearsal != null || voice.state.value.active) return
        clearTurns()
    }

    /** Reads a shared CV or other document with Sarvam Vision, then uses it as context for this chat. */
    fun addDocument(name: String, mime: String, bytes: ByteArray) {
        val api = generator as? Sarvam
        if (api == null) { voiceError("Connect Sarvam first."); return }
        val shown = DocumentAi.cleanName(name)
        current.value = current.value.copy(toolActivity = "Reading your document with Sarvam Vision", error = null)
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val language = current.value.preferences.language.takeIf { it != "auto" } ?: "en-IN"
                    DocumentAi(api).read(shown, mime, bytes, language)
                }
            }
            ensureActive()
            result.onSuccess { text ->
                api.document = shown to text
                current.value = current.value.copy(document = shown, toolActivity = null)
            }.onFailure { failure ->
                current.value = current.value.copy(toolActivity = null,
                    error = (failure as? ReplyFailure)?.detail ?: "I couldn't read that document.")
            }
        }
    }

    fun removeDocument() {
        (generator as? Sarvam)?.document = null
        current.value = current.value.copy(document = null)
    }

    /** Puts text shared from another app in the message box, ready to send. */
    fun receiveShared(text: String) {
        val clean = text.trim().take(1000)
        if (clean.isEmpty() || current.value.pending) return
        if (current.value.turns.isNotEmpty()) clearTurns()
        edit(if (Regex("https://\\S+").matches(clean)) "Read this page and summarise it: $clean" else "Summarise this: $clean")
    }

    /** Plays a short sample so the user can hear a voice before choosing it. */
    fun previewVoice(language: String, voice: String) {
        val api = generator as? Sarvam
        if (api == null) { voiceError("Connect Sarvam to hear voices."); return }
        scope.launch {
            val bytes = withContext(Dispatchers.IO) {
                runCatching { SarvamSpeech(api).synthesize(previewLines[language] ?: previewLines.getValue("en-IN"), language, 1.0, voice) }
            }
            ensureActive()
            bytes.onSuccess { VoicePreview.play(it) }.onFailure {
                current.value = current.value.copy(error = (it as? ReplyFailure)?.detail ?: "I couldn't play that voice.")
            }
        }
    }

    /** Keeps the pronunciation dictionary in step with the companion's name and its spoken form. */
    private fun syncPronunciation() {
        val state = current.value
        val api = generator as? Sarvam ?: return
        val name = state.profile.name
        val spoken = state.profile.pronunciation
        val prefs = state.preferences
        if (name.isBlank() || spoken.isBlank()) {
            if (prefs.dictId.isNotBlank()) configure(prefs.copy(dictId = "", dictHash = ""))
            api.dictId = ""
            return
        }
        val fingerprint = PronunciationDictionary.fingerprint(name, spoken)
        if (prefs.dictId.isNotBlank() && prefs.dictHash == fingerprint) { api.dictId = prefs.dictId; return }
        api.dictId = ""
        scope.launch {
            val id = withContext(Dispatchers.IO) { runCatching { PronunciationDictionary.sync(api, prefs.dictId, name, spoken) } }
            ensureActive()
            id.onSuccess {
                val now = current.value
                if (PronunciationDictionary.fingerprint(now.profile.name, now.profile.pronunciation) == fingerprint) {
                    api.dictId = it
                    configure(now.preferences.copy(dictId = it, dictHash = fingerprint))
                }
            }
            // If it fails, the text replacement in VoiceSession still handles the name.
        }
    }

    fun clearTurns() {
        (generator as? Sarvam)?.document = null
        stop()
        current.value = current.value.copy(turns = emptyList(), contextStart = 0,
            draft = "", error = null, stepGrant = null, document = null)
        noteTurns()
    }

    fun saveReplyStyle(topicId: String, style: ReplyStyle) {
        val state = current.value
        if (!state.ready || !canWrite || state.saving || state.writeFailed ||
            state.topic.id != topicId || state.topic.replyStyle == style) return
        stop()
        val old = current.value
        current.value = old.copy(contextStart = old.turns.size)
        persist(old.profile.copy(topics = old.profile.topics.map {
            if (it.id == topicId) it.copy(replyStyle = style) else it
        }))
    }

    fun saveNote(note: String, expires: Long = 0) {
        if (note.length > 400) return
        stop()
        val old = current.value
        current.value = old.copy(contextStart = old.turns.size)
        persist(old.profile.revise(note, expires))
    }

    fun configure(value: Preferences) {
        current.value = current.value.copy(preferences = value)
        (generator as? Sarvam)?.applyPreferences(value)
        scope.launch {
            runCatching { access?.settings?.save(value) }
                .onFailure { voiceError("Couldn’t save settings on this phone.") }
        }
    }

    fun privateNext(allow: Boolean) {
        current.value = current.value.copy(privateNext = allow)
    }

    fun previewStep(
        planId: String,
        revision: Int,
        stepId: String,
        stepText: String,
        completed: Int,
        total: Int,
    ) {
        val state = current.value
        val route = ContextAssembler.route(state)
        if (route == RequestRoute.Off || stepText.isBlank() || total <= 0) return
        current.value = state.copy(
            stepGrant = StepGrant(state.topic.id, planId, revision, stepId, stepText.trim(), completed, total, route),
        )
    }

    fun cancelStepPreview() {
        current.value = current.value.copy(stepGrant = null)
    }

    fun confirmStepGrant(): Boolean {
        val state = current.value
        val grant = state.stepGrant ?: return false
        if (grant.topicId != state.topic.id || grant.route != ContextAssembler.route(state)) {
            current.value = state.copy(stepGrant = null, error = "That step request is no longer valid.")
            return false
        }
        current.value = state.copy(stepGrant = grant.copy(confirmed = true), error = null)
        return true
    }

    private fun clearGrant() {
        if (current.value.stepGrant != null) current.value = current.value.copy(stepGrant = null)
    }

    private fun consumeGrant() {
        val grant = current.value.stepGrant ?: return
        if (grant.confirmed) current.value = current.value.copy(stepGrant = null)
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
            ContextAssembler.requireDispatch(origin, provider)
            val snapshot = ContextAssembler.assemble(origin, question)
            snapshot.overflow?.let { throw ReplyFailure(it) }
            val text = snapshot.question
            val history = snapshot.history
            if (!origin.direct || !origin.toolsEnabled || provider !is ToolGenerator) {
                provider.chunks(origin.name, history, text).collect { output(it) }
                return
            }
            val grant = origin.stepGrant?.takeIf {
                snapshot.excerpt != null && it.planId != ContextAssembler.DRAFT_PLAN
            }
            val pieces = if (grant != null) provider.withStep(origin.name, history, text, question, grant)
                else provider.withTools(origin.name, history, text, question)
            pieces.collect { piece ->
                currentCoroutineContext().ensureActive()
                val state = current.value
                check(state.topic.id == origin.topic.id && state.toolsEnabled && provider === generator)
                when (piece) {
                    is ReplyPiece.Text -> output(piece.value)
                    is ReplyPiece.Working -> current.value = state.copy(toolActivity = piece.label)
                    is ReplyPiece.Result -> {
                        val edit = piece.card as? WorkspaceCard.StepEdit
                        if (edit != null && (grant != edit.grant || !ContextAssembler.grantIsLive(state, grant))) {
                            throw ReplyFailure("The selected step changed. Review it again.")
                        }
                        card = piece.card
                        clearToolActivity()
                    }
                }
            }
        }
    }

    internal fun dismissEdit(edit: WorkspaceCard.StepEdit) {
        val state = current.value
        val last = state.turns.lastOrNull() ?: return
        if (last.workspace !== edit) return
        current.value = state.copy(turns = state.turns.dropLast(1) + last.copy(workspace = null), submittedEdit = null)
    }

    internal fun applyEdit(edit: WorkspaceCard.StepEdit, undo: Boolean = false) {
        val state = current.value
        if (state.saving || state.pending || state.writeFailed || state.turns.lastOrNull()?.workspace !== edit ||
            !state.direct || !state.toolsEnabled || !canWrite || voice.state.value.active) return
        val grant = edit.grant
        val plan = state.confirmed.topic.plan ?: return
        if (state.topic.id != grant.topicId || state.topic.plan != plan || plan.id != grant.planId) return
        if (undo) {
            if (state.submittedEdit != plan || plan.revision != grant.revision + 1 ||
                plan.steps.none { it.id == grant.stepId && it.text == edit.replacement }) return
        } else if (!ContextAssembler.grantIsLive(state, grant)) return
        val updated = plan.editStep(grant.stepId, if (undo) grant.stepText else edit.replacement, plan.revision)
        current.value = state.copy(submittedEdit = updated, stepGrant = null)
        updateSavedPlan(grant.topicId, plan.id, plan.revision, updated)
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
            val provider = generator ?: throw ReplyFailure("Connect Sarvam to send a message.")
            var queued = 0
            val answer = StringBuilder()
            suspend fun split(final: Boolean) {
                for (part in speechSegments(answer.substring(queued), final)) {
                    queued = answer.indexOf(part, queued) + part.length
                    enqueue(part)
                }
            }
            val run = ResponseRun(initial, prompt)
            consumeGrant()
            run.collect(provider) { text ->
                currentCoroutineContext().ensureActive()
                if (text.isEmpty()) return@collect
                answer.append(text)
                if (answer.isNotBlank()) {
                    publish(Turn(prompt, answer.toString(), entry?.playedUntil ?: 0, run.card, initial.privateNext,
                        usedStep = initial.stepGrant?.confirmed == true))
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
            current.value = state.copy(turns = turns + updated, error = null, privateNext = false)
            entry = updated
            noteTurns()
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
        refreshKeyterms()
        syncPronunciation()
    }

    fun edit(text: String) {
        val old = current.value
        if (!old.pending && text.length <= 1200) {
            current.value = old.copy(draft = text, error = null)
        }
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

    internal fun connect(tools: Boolean = false) {
        val provider = factory?.invoke() ?: return
        attach(provider, tools)
    }

    /** Checks a pasted key with Sarvam, stores it encrypted on this phone and connects. Reports an error or null. */
    fun connectKey(key: String, done: (String?) -> Unit) {
        val device = access ?: return done("Keys can't be stored on this device.")
        scope.launch {
            val failure = withContext(Dispatchers.IO) {
                runCatching {
                    Sarvam(key.trim(), DEFAULT_PERSONA).check()
                    device.save(key)
                }.exceptionOrNull()
            }
            ensureActive()
            if (failure == null) {
                direct(tools = true)
                done(null)
            } else done(when (failure) {
                is ReplyFailure -> failure.detail
                is IllegalArgumentException -> "That doesn't look like a Sarvam API key."
                is IOException -> "Can't reach Sarvam. Check your connection."
                else -> "Couldn't save the key on this phone."
            })
        }
    }

    /** Checks a Tavily key with one tiny search, then stores it encrypted on this phone. */
    fun connectSearchKey(key: String, done: (String?) -> Unit) {
        val device = access ?: return done("Keys can't be stored on this device.")
        scope.launch {
            val failure = withContext(Dispatchers.IO) {
                runCatching {
                    val clean = key.trim()
                    require(clean.length in 8..190 && clean.none { it.isWhitespace() || it.code > 126 })
                    InfoTools(Web(), { clean }, { "" }).search("test")
                    device.saveSearchKey(clean)
                }.exceptionOrNull()
            }
            ensureActive()
            if (failure == null) {
                (generator as? Sarvam)?.searchKey = device.searchKey()
                done(null)
            } else done(when {
                failure is ReplyFailure && failure.detail.contains("401") -> "Tavily rejected that key."
                failure is ReplyFailure && failure.detail.contains("403") -> "Tavily rejected that key."
                failure is ReplyFailure -> failure.detail
                failure is IllegalArgumentException -> "That doesn't look like a Tavily key."
                failure is IOException -> "Can't reach Tavily. Check your connection."
                else -> "Couldn't save the key on this phone."
            })
        }
    }

    fun removeSearchKey() {
        access?.removeSearchKey()
        (generator as? Sarvam)?.searchKey = null
    }

    internal fun beginRehearsal(scenario: Scenario) = beginRehearsal(scenario.title, scenario.brief)

    internal fun beginRehearsal(title: String, brief: String) {
        val api = generator as? Sarvam ?: return
        stop()
        api.stats.reset()
        api.scenario = brief + difficultyLine(current.value.preferences.difficulty)
        rehearsalBrief = brief
        rehearsalStarted = clock()
        current.value = current.value.copy(rehearsal = title, contextStart = current.value.turns.size,
            error = null, stepGrant = null)
    }

    /** Loads a saved chat back into the conversation so the user can carry on from it. */
    fun continueChat(item: LibraryItem) {
        if (item.kind != ItemKind.CHAT || item.turns.isEmpty()) return
        stop()
        sessionId = item.id
        sessionTurns = item.turns.size
        current.value = current.value.copy(turns = item.turns.map { Turn(it.first, it.second) },
            contextStart = 0, draft = "", error = null, stepGrant = null)
    }

    fun clearRehearsals() {
        persist(current.value.profile.copy(rehearsals = emptyList()))
    }

    private var rehearsalBrief = ""
    private var rehearsalStarted = 0L

    /** Leaves the role and asks for spoken coaching based on what was said and the measured pace. */
    fun finishRehearsal() {
        val api = generator as? Sarvam
        val old = current.value
        if (old.rehearsal == null) return
        if (api == null || old.turns.size <= old.contextStart) {
            api?.scenario = null
            current.value = old.copy(rehearsal = null)
            return
        }
        val title = old.rehearsal
        val brief = rehearsalBrief
        val started = rehearsalStarted
        val before = old.turns.size
        val numbers = api.stats.snapshot()
        api.scenario = coachBrief(api.stats.summary(), old.profile.rehearsals.firstOrNull { it.title == title })
        current.value = old.copy(draft = "Coach me on that rehearsal.", error = null)
        send()
        scope.launch {
            request?.join()
            api.scenario = null
            api.stats.reset()
            val now = current.value
            val coaching = now.turns.getOrNull(before)?.reply.orEmpty()
            current.value = now.copy(rehearsal = null)
            if (brief.isNotBlank()) {
                val record = RehearsalRecord(title = title, brief = brief, startedAt = started,
                    seconds = ((clock() - started) / 1000).toInt().coerceAtLeast(0), answers = numbers.answers,
                    wpm = numbers.wpm, fillers = numbers.fillers, coaching = coaching.take(1500))
                persist(now.profile.copy(rehearsals = (listOf(record) + now.profile.rehearsals).take(30)))
            }
        }
    }

    internal fun attach(provider: Generator, tools: Boolean = false) {
        stop()
        generator = provider
        (provider as? Sarvam)?.let {
            it.applyPreferences(current.value.preferences)
            it.facts = book.facts()
            it.actions = localActions
            refreshKeyterms()
            syncPronunciation()
        }
        current.value = current.value.copy(
            assisted = true,
            direct = true,
            toolsEnabled = tools && provider is ToolGenerator,
        )
    }

    internal fun useDirect(provider: ToolGenerator, tools: Boolean) {
        attach(provider, tools)
    }

    internal fun onBackground() = Unit

    internal fun onForeground() = Unit

    fun disable() {
        stop()
        generator = null
        parked.replaceAll { _, session -> session.copy(contextStart = session.turns.size) }
        current.value = current.value.copy(assisted = false, direct = false, toolsEnabled = false,
            contextStart = current.value.turns.size, error = null, stepGrant = null)
    }

    fun stop() {
        (current.value.turns.lastOrNull()?.workspace as? WorkspaceCard.StepEdit)?.let(::dismissEdit)
        voice.end()
        cancelText()
        clearGrant()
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
        val grant = old.stepGrant
        if (grant != null && grant.confirmed && !ContextAssembler.grantIsLive(old, grant)) {
            current.value = old.copy(stepGrant = null, error = "That step request is no longer valid.")
            return
        }
        current.value = old.copy(pending = true, error = null)
        val origin = old
        consumeGrant()
        request = scope.launch {
            try {
                val answer = StringBuilder()
                val run = ResponseRun(origin, question)
                run.collect(provider) {
                    ensureActive()
                    answer.append(it)
                    current.value = current.value.copy(partialReply = answer.toString())
                }
                val reply = answer.toString().trim()
                if (reply.isEmpty()) throw ReplyFailure("No reply was returned.")
                ensureActive()
                current.value = current.value.copy(
                    submittedEdit = null,
                    turns = old.turns + Turn(question, reply, workspace = run.card,
                        privateTurn = old.privateNext, usedStep = grant?.confirmed == true),
                    privateNext = false,
                    draft = "",
                    pending = false,
                    partialReply = "",
                    toolActivity = null,
                    stepGrant = null,
                )
                noteTurns()
            } catch (failure: IOException) {
                ensureActive()
                val message = when (failure) {
                    is ReplyFailure -> failure.detail
                    is InterruptedIOException -> "The reply timed out. Try again."
                    else -> "Can’t reach Sarvam. Check your connection."
                }
                current.value = current.value.copy(pending = false, partialReply = "", toolActivity = null, error = message)
            }
        }
    }
}
