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
    val usedRecall: Boolean = false,
) {
    init { require(playedUntil in 0..reply.length) }

    // Keep generated text available to the reader without treating queued speech as played.
    internal fun forContext(): Turn? = if (privateTurn || usedStep || usedRecall) null else when (playedUntil) {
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
    val stepGrant: StepGrant? = null,
    val submittedEdit: SavedPlan? = null,
    val archiveTurns: List<Turn> = emptyList(),
    val retainArchive: Boolean = false,
    val privateNext: Boolean = false,
    val archiveExport: String? = null,
    val recall: Recall? = null,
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

class ReplyFailure(val detail: String) : IOException(detail)

// UI actions and reply delivery run on the same dispatcher.
class Conversation(
    private val scope: CoroutineScope,
    val access: DeviceAccess? = null,
    private val memory: Memory? = null,
    private val archive: ArchiveStore? = null,
    private val connect: (String) -> Generator,
) {
    private val clock: () -> Long = { System.currentTimeMillis() }
    private val current = MutableStateFlow(ConversationState(ready = memory == null))
    val state = current.asStateFlow()
    internal var generator: Generator? = null
        private set
    private var request: Job? = null
    val voice = VoiceSession(scope, this)

    private data class Session(val turns: List<Turn>, val draft: String, val contextStart: Int)
    private val parked = mutableMapOf<String, Session>()
    private val archiveLock = Mutex()
    private var restoreVersion = 0L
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
                restoreArchive(profile.topic.id)
            }.onFailure {
                canWrite = false
                current.value = current.value.copy(ready = true,
                    error = "Saved topics unavailable. Changes will last for this session only.")
            }
        }
        access?.let { device ->
            scope.launch {
                runCatching { device.settings.load() }.onSuccess {
                    current.value = current.value.copy(
                        preferences = it,
                        retainArchive = it.retainConversations,
                    )
                    restoreArchive(current.value.topic.id)
                }.onFailure { voiceError("Settings unavailable. Using defaults.") }
            }
        }
    }


    private fun archiveOperation(action: suspend ArchiveStore.() -> Unit) {
        val store = archive ?: return
        scope.launch {
            try {
                archiveLock.withLock { store.action() }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                voiceError("Conversation storage failed. Check the saved conversation before leaving.")
            }
        }
    }

    private fun restoreArchive(topicId: String) {
        if (!current.value.retainArchive) return
        val version = ++restoreVersion
        archiveOperation {
            val thread = read(topicId) ?: return@archiveOperation
            require(thread.topicId == topicId && thread.turns.all { it.topicId == topicId })
            if (thread.retainUntil > 0 && clock() >= thread.retainUntil) {
                delete(topicId)
                return@archiveOperation
            }
            val state = current.value
            if (version != restoreVersion || !state.retainArchive || state.topic.id != topicId ||
                state.turns.isNotEmpty() || state.pending) return@archiveOperation
            val restored = thread.turns.filterNot { it.private }.map { it.toTurn() }
            current.value = state.copy(turns = restored, archiveTurns = restored, contextStart = restored.size)
        }
    }

    private fun persistArchive(removal: Boolean = false) {
        val state = current.value
        if (!state.retainArchive && !removal) return
        val topicId = state.topic.id
        val approved = state.turns.filter { !it.privateTurn && it.question.isNotBlank() }
        if (approved.isEmpty() && !removal) return
        archiveOperation {
            if (approved.isEmpty()) delete(topicId)
            else write(ArchiveThread.fromTurns(topicId, approved, clock()))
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
        clearArchiveGrant(topicId)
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
            contextStart = if (expired) session?.turns?.size ?: 0 else session?.contextStart ?: 0, shareNote = false,
            error = null, stepGrant = null, archiveExport = null, archiveTurns = emptyList())
        persist(if (expired) next.revise("") else next)
        if (forget) {
            archiveOperation { delete(old.topic.id) }
        }
        restoreArchive(next.active)
    }

    fun deleteTopic() {
        val profile = current.value.profile
        val others = profile.topics.filterNot { it.id == profile.active }.ifEmpty { listOf(Topic("Home")) }
        select(profile.copy(topics = others, active = others.first().id), forget = true)
    }

    fun clearTurns() {
        restoreVersion++
        stop()
        current.value = current.value.copy(turns = emptyList(), contextStart = 0,
            draft = "", shareNote = false, error = null, stepGrant = null, archiveExport = null, archiveTurns = emptyList())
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
        current.value = old.copy(shareNote = false, contextStart = old.turns.size)
        persist(old.profile.revise(note, expires))
    }

    fun shareNote(allow: Boolean) {
        if (!current.value.assisted) return
        stop()
        current.value = current.value.copy(shareNote = allow, contextStart = current.value.turns.size, stepGrant = null)
    }

    fun configure(value: Preferences) {
        val previous = current.value.preferences.retainConversations
        current.value = current.value.copy(preferences = value, retainArchive = value.retainConversations,
            recall = if (value.retainConversations == previous) current.value.recall else null)
        if (value.retainConversations && !previous) {
            if (current.value.turns.isEmpty()) restoreArchive(current.value.topic.id) else persistArchive()
        }
        scope.launch {
            runCatching { access?.settings?.save(value) }
                .onFailure { voiceError("Couldn’t save settings on this phone.") }
        }
    }

    fun retainConversations(allow: Boolean) {
        configure(current.value.preferences.copy(retainConversations = allow))
    }

    fun privateNext(allow: Boolean) {
        current.value = current.value.copy(privateNext = allow)
    }

    fun markPrivate(turn: Turn) {
        val state = current.value
        if (state.pending || voice.state.value.active || !state.retainArchive || state.turns.none { it === turn }) return
        current.value = state.copy(
            turns = state.turns.filterNot { it === turn },
            contextStart = state.turns.take(state.contextStart).count { it !== turn },
            recall = null,
            archiveTurns = state.archiveTurns.filterNot { it === turn },
            archiveExport = null,
        )
        persistArchive(removal = true)
    }

    fun exportArchive() {
        val state = current.value
        val thread = ArchiveThread.fromTurns(state.topic.id, state.turns.filterNot { it.privateTurn })
        current.value = state.copy(archiveExport = thread.exportText())
    }

    fun deleteArchive() {
        stop()
        restoreVersion++
        val topicId = current.value.topic.id
        current.value = current.value.copy(
            turns = emptyList(), archiveTurns = emptyList(), contextStart = 0,
            archiveExport = null, stepGrant = null, draft = current.value.draft,
        )
        archiveOperation { delete(topicId) }
    }

    internal fun attachExchange(selection: Recall): Boolean {
        val state = current.value
        if (state.pending || voice.state.value.active || !selection.valid(state, clock())) return false
        current.value = state.copy(recall = selection, stepGrant = null, error = null)
        return true
    }

    fun removeExchange() {
        if (current.value.recall != null) current.value = current.value.copy(recall = null)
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
            recall = null,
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

    private fun clearArchiveGrant(topicId: String) {
        archiveOperation {
            val thread = read(topicId) ?: return@archiveOperation
            write(thread.copy(grants = emptyList(), jobs = emptyList(), summary = "", index = emptyList()))
        }
    }

    private fun consumeGrant() {
        removeExchange()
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
                val chunks = if (provider is LocalModel && origin.recall != null) {
                    provider.chunksWithRequiredHistory(origin.name, history, text)
                } else provider.chunks(origin.name, history, text)
                chunks.collect { output(it) }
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
                        if (card != null) throw ReplyFailure("Only one tool result is allowed.")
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
            consumeGrant()
            run.collect(provider) { text ->
                currentCoroutineContext().ensureActive()
                if (text.isEmpty()) return@collect
                answer.append(text)
                if (answer.isNotBlank()) {
                    publish(Turn(prompt, answer.toString(), entry?.playedUntil ?: 0, run.card, initial.privateNext,
                        usedStep = initial.stepGrant?.confirmed == true, usedRecall = initial.recall != null))
                    split(false)
                }
            }
            if (entry == null) throw ReplyFailure("No reply was returned.")
            split(true)
            persistArchive()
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
        }

        fun played(part: String) {
            val turn = checkNotNull(entry)
            val start = turn.reply.indexOf(part, turn.playedUntil)
            require(start >= 0 && turn.reply.substring(turn.playedUntil, start).isBlank())
            publish(turn.copy(playedUntil = start + part.length))
            persistArchive()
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
        val oldPack = current.value.local
        val oldGenerator = generator
        stop()
        if (oldPack != null && oldPack != pack) {
            (oldGenerator as? LocalModel)?.evict(EvictReason.PACK_SWITCHED)
        }
        generator = provider
        parked.replaceAll { _, session -> session.copy(contextStart = session.turns.size) }
        current.value = current.value.copy(
            assisted = false, direct = false, toolsEnabled = false, local = pack, shareNote = false,
            contextStart = current.value.turns.size, error = null, stepGrant = null,
        )
    }

    internal fun evictLocal(reason: EvictReason) {
        val local = generator as? LocalModel
        if (local != null) local.evict(reason)
        else LocalModel.evictAll(reason)
    }

    internal fun onTrimMemory(level: Int) {
        trimEvictReason(level)?.let(::evictLocal)
    }

    internal fun onBackground() {
        removeExchange()
        LocalModel.onBackground()
    }

    internal fun onForeground() {
        LocalModel.onForeground()
    }

    fun disable() {
        stop()
        evictLocal(EvictReason.PROVIDER_CHANGED)
        generator = null
        parked.replaceAll { _, session -> session.copy(contextStart = session.turns.size) }
        current.value = current.value.copy(assisted = false, direct = false, toolsEnabled = false, local = null, shareNote = false,
            contextStart = current.value.turns.size, error = null, stepGrant = null)
    }

    fun stop() {
        removeExchange()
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
                        privateTurn = old.privateNext, usedStep = grant?.confirmed == true,
                        usedRecall = old.recall != null),
                    privateNext = false,
                    draft = "",
                    pending = false,
                    partialReply = "",
                    toolActivity = null,
                    stepGrant = null,
                )
                persistArchive()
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
