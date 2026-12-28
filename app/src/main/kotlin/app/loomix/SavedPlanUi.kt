package app.loomix

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

internal data class ResumePlan(
    val topicId: String,
    val topicTitle: String,
    val planId: String,
    val revision: Int,
    val completed: Int,
    val total: Int,
    val nextStep: String?,
    val complete: Boolean,
) {
    val label: String
        get() = if (complete) "$topicTitle · done · Resume"
        else "$topicTitle · $completed of $total done · Resume"
}

internal fun resumePlan(state: ConversationState): ResumePlan? {
    val topic = state.confirmed.topic
    if (topic.id != state.topic.id) return null
    val plan = topic.plan ?: return null
    return ResumePlan(
        topicId = topic.id,
        topicTitle = topic.title,
        planId = plan.id,
        revision = plan.revision,
        completed = plan.completedCount,
        total = plan.steps.size,
        nextStep = plan.nextStep?.text,
        complete = plan.isComplete,
    )
}

internal enum class SavedPlanPhase { Editing, ConfirmDelete, Saving, Failed }

internal class SavedPlanSession(
    private val chat: Conversation,
    val topicId: String,
    val planId: String,
    revision: Int,
    title: String,
    steps: List<PlanStep>,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    var revision: Int = revision
        private set
    var title: String = title
        private set
    var steps: List<PlanStep> = steps
        private set
    private var drafts: MutableMap<String, String> = steps.associate { it.id to it.text }.toMutableMap()
    var phase: SavedPlanPhase = SavedPlanPhase.Editing
        private set
    var message: String? = null
        private set
    var dirty: Boolean = false
        private set
    var selectedId: String? = (steps.firstOrNull { !it.done } ?: steps.firstOrNull())?.id
        private set
    var asking: Boolean = false
        private set
    private var submitting = false

    val canEdit: Boolean get() = phase == SavedPlanPhase.Editing && !submitting
    val nextStep: PlanStep? get() = steps.firstOrNull { !it.done }

    fun draftText(stepId: String): String = drafts[stepId] ?: steps.firstOrNull { it.id == stepId }?.text.orEmpty()

    fun editTitle(value: String) {
        if (!canEdit || value.length > SavedPlan.MAX_TITLE_LENGTH) return
        title = value
        dirty = true
        message = null
    }

    fun select(stepId: String) {
        if (steps.any { it.id == stepId }) selectedId = stepId
    }

    fun beginAsk(): Boolean {
        if (!canEdit || dirty) {
            message = "Save text edits before asking about a step."
            return false
        }
        if (!bound()) return false
        if (ContextAssembler.route(chat.state.value) == RequestRoute.Off) {
            message = "Choose a reply provider before asking about this step."
            return false
        }
        val step = steps.firstOrNull { it.id == selectedId } ?: return false
        if (step.text.isBlank()) return false
        chat.previewStep(planId, revision, step.id, step.text, steps.count { it.done }, steps.size)
        asking = true
        message = null
        return true
    }

    fun cancelAsk() {
        if (!asking) return
        chat.cancelStepPreview()
        asking = false
    }

    fun confirmAsk(): Boolean {
        if (!asking) return false
        val step = steps.firstOrNull { it.id == selectedId }
        val grant = chat.state.value.stepGrant
        if (step == null || grant == null || grant.stepText != step.text || grant.revision != revision ||
            grant.planId != planId || grant.stepId != step.id || grant.topicId != topicId || !bound()) {
            chat.cancelStepPreview()
            asking = false
            message = "The selected step changed. Review it again before sending."
            return false
        }
        val ok = chat.confirmStepGrant()
        asking = false
        if (ok) {
            if (chat.state.value.draft.isBlank()) chat.edit("Make this step easier")
            message = "The next send includes only this step. Review the draft before sending."
        }
        return ok
    }

    fun editStep(stepId: String, value: String) {
        if (!canEdit || value.length > SavedPlan.MAX_STEP_LENGTH) return
        if (steps.none { it.id == stepId }) return
        selectedId = stepId
        drafts[stepId] = value
        if (value.isNotBlank()) {
            steps = steps.map { if (it.id == stepId) it.copy(text = value) else it }
        }
        dirty = true
        message = null
        if (asking) cancelAsk()
    }

    fun toggle(stepId: String): Boolean {
        if (!canEdit || !bound()) return false
        if (dirty) {
            message = "Save or discard text edits before checking a step."
            return false
        }
        submitting = true
        phase = SavedPlanPhase.Saving
        message = "Saving plan on this phone…"
        chat.toggleSavedStep(topicId, planId, stepId, revision)
        sync(chat.state.value)
        return true
    }

    fun addStep() {
        if (!canEdit || steps.size >= SavedPlan.MAX_STEPS) return
        val added = PlanStep(java.util.UUID.randomUUID().toString(), "New step")
        steps = steps + added
        drafts[added.id] = added.text
        dirty = true
    }

    fun removeStep(stepId: String) {
        if (!canEdit || steps.size <= SavedPlan.MIN_STEPS) return
        steps = steps.filterNot { it.id == stepId }
        drafts.remove(stepId)
        dirty = true
    }

    fun saveEdits(): Boolean {
        if (!canEdit || !dirty || !bound()) return false
        val cleanTitle = title.trim()
        if (cleanTitle.isEmpty() || steps.any { draftText(it.id).trim().isEmpty() }) {
            message = "Each title and step needs text before saving."
            return false
        }
        val updated = runCatching {
            SavedPlan(
                id = planId,
                title = cleanTitle,
                steps = steps.map { it.copy(text = draftText(it.id).trim()) },
                revision = revision + 1,
                updated = clock(),
            )
        }.getOrElse {
            message = "This plan cannot be saved yet."
            return false
        }
        submitting = true
        phase = SavedPlanPhase.Saving
        message = "Saving plan on this phone…"
        chat.updateSavedPlan(topicId, planId, revision, updated)
        sync(chat.state.value)
        return true
    }

    fun beginDelete() {
        if (!canEdit) return
        phase = SavedPlanPhase.ConfirmDelete
        message = "Delete this saved plan? The topic note stays."
    }

    fun cancelDelete() {
        if (phase != SavedPlanPhase.ConfirmDelete) return
        phase = SavedPlanPhase.Editing
        message = null
    }

    fun confirmDelete(): Boolean {
        if (phase != SavedPlanPhase.ConfirmDelete || !bound()) return false
        submitting = true
        phase = SavedPlanPhase.Saving
        message = "Deleting plan on this phone…"
        chat.deleteSavedPlan(topicId, planId, revision)
        sync(chat.state.value)
        return true
    }

    fun retry(): Boolean {
        if (phase != SavedPlanPhase.Failed) return false
        submitting = true
        phase = SavedPlanPhase.Saving
        message = "Saving plan on this phone…"
        chat.retryWrite()
        sync(chat.state.value)
        return true
    }

    fun discardFailure() {
        if (phase != SavedPlanPhase.Failed) return
        chat.discardWrite()
        submitting = false
        phase = SavedPlanPhase.Editing
        reload(chat.state.value)
        message = "The previous saved plan is unchanged."
    }

    fun sync(state: ConversationState) {
        if (state.topic.id != topicId) {
            submitting = false
            phase = if (state.writeFailed) SavedPlanPhase.Failed else SavedPlanPhase.Editing
            message = "This topic changed. Open the plan again before editing."
            return
        }
        val confirmed = state.confirmed.topics.firstOrNull { it.id == topicId }?.plan
        when {
            state.planStatus == PlanStatus.Saving || state.saving && submitting -> {
                phase = SavedPlanPhase.Saving
            }
            state.planStatus == PlanStatus.Failed || state.writeFailed && submitting -> {
                submitting = false
                phase = SavedPlanPhase.Failed
                message = state.error ?: "The plan was not saved. Retry or discard the change."
            }
            confirmed == null && submitting -> {
                submitting = false
                phase = SavedPlanPhase.Editing
                message = "The saved plan was deleted."
            }
            confirmed != null && confirmed.id == planId && (confirmed.revision != revision || submitting) -> {
                submitting = false
                phase = SavedPlanPhase.Editing
                revision = confirmed.revision
                title = confirmed.title
                steps = confirmed.steps
                if (steps.none { it.id == selectedId && !it.done }) {
                    selectedId = (nextStep ?: steps.first()).id
                }
                drafts = confirmed.steps.associate { it.id to it.text }.toMutableMap()
                dirty = false
                message = if (state.planStatus == PlanStatus.Saved) "Saved on this phone." else message
            }
            // A finished write can leave the editor in Saving if a later state pass
            // still reports the durable acknowledgement. Re-enable once the write settled.
            confirmed != null && confirmed.id == planId && confirmed.revision == revision &&
                phase == SavedPlanPhase.Saving && !state.saving &&
                state.planStatus != PlanStatus.Saving && state.planStatus != PlanStatus.Failed -> {
                submitting = false
                phase = SavedPlanPhase.Editing
                dirty = false
                if (state.planStatus == PlanStatus.Saved) message = "Saved on this phone."
            }
            confirmed != null && confirmed.id != planId -> {
                submitting = false
                message = "The saved plan changed. Open it again before editing."
            }
        }
    }

    private fun bound(): Boolean {
        val state = chat.state.value
        if (state.topic.id != topicId) {
            message = "This topic changed. Open the plan again before editing."
            return false
        }
        val confirmed = state.confirmed.topics.firstOrNull { it.id == topicId }?.plan
        if (confirmed?.id != planId || confirmed.revision != revision) {
            message = "The saved plan changed. Open it again before editing."
            return false
        }
        return true
    }

    private fun reload(state: ConversationState) {
        val confirmed = state.confirmed.topics.firstOrNull { it.id == topicId }?.plan ?: return
        revision = confirmed.revision
        title = confirmed.title
        steps = confirmed.steps
        drafts = confirmed.steps.associate { it.id to it.text }.toMutableMap()
        dirty = false
    }

    companion object {
        fun open(chat: Conversation, state: ConversationState): SavedPlanSession? {
            if (state.topic.id != state.confirmed.active) return null
            val plan = state.confirmed.topic.plan ?: return null
            return SavedPlanSession(
                chat, state.confirmed.topic.id, plan.id, plan.revision, plan.title, plan.steps,
            )
        }
    }
}

@Composable
internal fun SavedPlanPanel(
    state: ConversationState,
    session: SavedPlanSession,
    reminder: StepTarget?,
    setup: () -> Unit,
    close: () -> Unit,
) {
    var title by remember(session) { mutableStateOf(session.title) }
    var steps by remember(session) { mutableStateOf(session.steps) }
    var phase by remember(session) { mutableStateOf(session.phase) }
    var message by remember(session) { mutableStateOf(session.message) }
    var dirty by remember(session) { mutableStateOf(session.dirty) }
    var selectedId by remember(session) { mutableStateOf(session.selectedId) }
    var asking by remember(session) { mutableStateOf(session.asking) }
    var canEditNow by remember(session) { mutableStateOf(session.canEdit) }
    fun refresh() {
        title = session.title
        steps = session.steps
        phase = session.phase
        message = session.message
        dirty = session.dirty
        selectedId = session.selectedId
        asking = session.asking
        canEditNow = session.canEdit
    }
    LaunchedEffect(state.topic.id, state.confirmed, state.planStatus, state.saving, state.writeFailed, state.error) {
        session.sync(state)
        refresh()
        if (state.confirmed.topic.plan == null && phase != SavedPlanPhase.Saving) close()
    }
    val size = if (state.preferences.largerText) 21 else 16
    val editable = canEditNow && state.topic.id == session.topicId
    val done = steps.count { it.done }
    var editing by remember(session) { mutableStateOf(false) }
    Panel(title.ifBlank { "Saved plan" }, close) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Label(if (done == steps.size) "Plan complete" else "$done of ${steps.size} done",
                Modifier.weight(1f), color = Mint, size = size)
            if (editable && !asking && !dirty) {
                Action(if (editing) "View plan" else "Edit plan") { editing = !editing }
            }
        }
        PlanProgress(done, steps.size)
        reminder?.resolve(state.confirmed)?.let { Label("Reminder · ${it.text}", color = Mint, bold = true, size = size) }
        if (editing) {
            Field(title, {
                session.editTitle(it)
                refresh()
            }, "Plan title", maxLines = 1, readOnly = !editable)
        }
        steps.forEachIndexed { index, step ->
            val selected = selectedId == step.id && !editing
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                .background(if (selected) Mint.copy(alpha = .08f) else androidx.compose.ui.graphics.Color.Transparent),
                verticalAlignment = Alignment.CenterVertically) {
                Action(
                    if (step.done) "✓" else (index + 1).toString(),
                    Modifier.semantics {
                        contentDescription = if (step.done) "Mark step ${index + 1} not done" else "Mark step ${index + 1} done"
                    },
                    enabled = editable && !dirty && !asking,
                ) {
                    session.toggle(step.id)
                    refresh()
                }
                Spacer(Modifier.width(8.dp))
                if (!editing) {
                    Label(step.text, Modifier.weight(1f).heightIn(min = 48.dp)
                        .clickable(enabled = editable && !asking, role = Role.Button, onClickLabel = "Select step") {
                            session.select(step.id)
                            refresh()
                        }.padding(horizontal = 8.dp, vertical = 12.dp),
                        color = if (selected) Mint else if (step.done) Soft else Bright, size = size, bold = selected)
                } else Field(session.draftText(step.id), {
                    session.select(step.id)
                    session.editStep(step.id, it)
                    refresh()
                }, "Step ${index + 1}", Modifier.weight(1f), readOnly = !editable, onFocus = {
                    session.select(step.id)
                    refresh()
                })
            }
        }
        if (phase == SavedPlanPhase.Editing) {
            if (editing) {
                Action("Add step", Modifier.fillMaxWidth(), enabled = editable && steps.size < SavedPlan.MAX_STEPS) {
                    session.addStep()
                    refresh()
                }
                if (steps.size > SavedPlan.MIN_STEPS) {
                    Action("Remove last step", Modifier.fillMaxWidth(), enabled = editable) {
                        session.removeStep(steps.last().id)
                        refresh()
                    }
                }
                Action("Save changes", Modifier.fillMaxWidth(), primary = true, enabled = editable && dirty) {
                    session.saveEdits()
                    refresh()
                }
                Action("Delete plan", Modifier.fillMaxWidth(), enabled = editable) {
                    session.beginDelete()
                    refresh()
                }
            } else if (!asking) {
                val step = steps.firstOrNull { it.id == selectedId && !it.done }
                if (step != null && editable && !dirty && !state.saving) {
                    val target = StepTarget(session.topicId, session.planId, step.id)
                    key(target) {
                        var show by remember { mutableStateOf(false) }
                        Action(if (show) "Hide reminder" else "Remind me about this step", Modifier.fillMaxWidth()) {
                            show = !show
                        }
                        if (show) CheckInPanel(target, step.text)
                    }
                }
                if (ContextAssembler.route(state) == RequestRoute.Off) {
                    Action("Set up replies", Modifier.fillMaxWidth(), onClick = setup)
                } else Action("Ask about this step", Modifier.fillMaxWidth(), enabled = editable && !dirty) {
                    session.beginAsk()
                    refresh()
                }
            } else {
                val step = steps.firstOrNull { it.id == selectedId }
                Label("Add this step and progress to your next message? The rest of the plan stays on this phone.", color = Soft, size = size)
                Label("Selected step — ${step?.text.orEmpty()}\nProgress — $done of ${steps.size} done", size = size)
                Action("Include this step", Modifier.fillMaxWidth(), primary = true) {
                    if (session.confirmAsk()) close() else refresh()
                }
                Action("Cancel step request", Modifier.fillMaxWidth()) {
                    session.cancelAsk()
                    refresh()
                }
            }
        }
        if (phase == SavedPlanPhase.ConfirmDelete) {
            Label("Delete this saved plan? The topic note stays.", color = Apricot, size = size)
            Action("Confirm delete", Modifier.fillMaxWidth(), primary = true) {
                session.confirmDelete()
                refresh()
            }
            Action("Keep plan", Modifier.fillMaxWidth()) {
                session.cancelDelete()
                refresh()
            }
        }
        message?.let {
            Label(
                it,
                Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                if (phase == SavedPlanPhase.Failed) Apricot else Soft,
                size = size,
            )
        }
        if (phase == SavedPlanPhase.Failed) {
            Action("Retry save", Modifier.fillMaxWidth(), primary = true) {
                session.retry()
                refresh()
            }
            Action("Discard failed save", Modifier.fillMaxWidth()) {
                session.discardFailure()
                refresh()
            }
        }
        if (state.topic.id != session.topicId) {
            Label("This topic changed. Open the plan again before editing.", color = Apricot, size = size)
        }
    }
}
