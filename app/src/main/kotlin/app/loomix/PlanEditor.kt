package app.loomix

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import java.util.UUID

internal enum class PlanEditorPhase { Editing, Preview, ConfirmReplace, Saving, Saved, Failed }

internal data class PlanSaveBinding(
    val topicId: String,
    val existingPlanId: String?,
    val existingRevision: Int?,
)

internal class PlanEditorSession(
    private val chat: Conversation,
    val binding: PlanSaveBinding,
    title: String,
    sheet: Worksheet,
    private val nextId: () -> String = { UUID.randomUUID().toString() },
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    var title: String = title
        private set
    var sheet: Worksheet = sheet
        private set
    var undo: Worksheet? = null
        private set
    var phase: PlanEditorPhase = PlanEditorPhase.Editing
        private set
    var message: String? = null
        private set
    var proposed: SavedPlan? = null
        private set
    var selected: Int = 0
        private set
    var asking: Boolean = false
        private set
    private var submitting = false

    val needsTitle: Boolean get() = title.trim().isEmpty()
    val canEdit: Boolean get() = phase == PlanEditorPhase.Editing
    val busy: Boolean get() = submitting || phase == PlanEditorPhase.Saving

    fun editTitle(value: String) {
        if (!canEdit || value.length > SavedPlan.MAX_TITLE_LENGTH) return
        title = value
        message = null
    }

    fun editStep(index: Int, value: String) {
        if (!canEdit) return
        val previous = sheet
        val next = sheet.edit(index, value)
        if (next == previous) return
        if (undo == null || undo?.lines?.getOrNull(index) == previous.lines.getOrNull(index)) undo = previous
        sheet = next
        message = null
    }

    fun toggle(index: Int) {
        if (!canEdit) return
        undo = sheet
        sheet = sheet.toggle(index)
        message = null
    }

    fun undoEdit() {
        if (!canEdit) return
        undo?.let { sheet = it }
        undo = null
    }

    fun addStep() {
        if (!canEdit || sheet.lines.size >= SavedPlan.MAX_STEPS) return
        undo = sheet
        sheet = sheet.copy(lines = sheet.lines + "")
        message = null
    }

    fun select(index: Int) {
        if (index in sheet.lines.indices) selected = index
    }

    fun beginAsk(): Boolean {
        if (!canEdit || sheet.lines.getOrNull(selected).isNullOrBlank()) return false
        val text = sheet.lines[selected].trim()
        chat.previewStep(
            ContextAssembler.DRAFT_PLAN, 0, "step-$selected", text,
            sheet.completed.size, sheet.lines.size,
        )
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
        val text = sheet.lines.getOrNull(selected)?.trim().orEmpty()
        val grant = chat.state.value.stepGrant
        if (grant == null || grant.stepText != text) {
            chat.cancelStepPreview()
            asking = false
            message = "The selected step changed. Review it again before sending."
            return false
        }
        val ok = chat.confirmStepGrant()
        asking = false
        if (ok) {
            chat.edit("Make this step easier")
            message = "The next send includes only this step. Review the draft before sending."
        }
        return ok
    }

    fun removeStep(index: Int) {
        if (!canEdit || sheet.lines.size <= SavedPlan.MIN_STEPS || index !in sheet.lines.indices) return
        undo = sheet
        val lines = sheet.lines.toMutableList().also { it.removeAt(index) }
        val completed = sheet.completed.mapNotNull { done ->
            when {
                done == index -> null
                done > index -> done - 1
                else -> done
            }
        }.toSet()
        sheet = Worksheet(lines, completed)
        message = null
    }

    fun beginSave(): Boolean {
        if (busy || phase != PlanEditorPhase.Editing) return false
        if (!boundToActiveTopic()) return false
        val plan = buildPlan() ?: return false
        proposed = plan
        chat.holdPlanEdit(plan)
        phase = if (binding.existingPlanId != null) PlanEditorPhase.ConfirmReplace else PlanEditorPhase.Preview
        message = null
        return true
    }

    fun cancelPreview() {
        if (phase != PlanEditorPhase.Preview && phase != PlanEditorPhase.ConfirmReplace) return
        chat.cancelPlanEdit()
        proposed = null
        phase = PlanEditorPhase.Editing
        message = null
    }

    fun confirmSave(): Boolean {
        if (busy) return false
        if (phase != PlanEditorPhase.Preview && phase != PlanEditorPhase.ConfirmReplace) return false
        if (!boundToActiveTopic()) return false
        val plan = proposed ?: buildPlan() ?: return false
        val existingId = binding.existingPlanId
        val existingRevision = binding.existingRevision
        if (existingId != null && existingRevision == null) return false
        submitting = true
        phase = PlanEditorPhase.Saving
        message = "Saving plan on this phone…"
        if (existingId == null) {
            chat.savePlan(binding.topicId, plan)
        } else {
            chat.replacePlan(binding.topicId, existingId, existingRevision!!, plan)
        }
        sync(chat.state.value)
        return true
    }

    fun retry(): Boolean {
        if (phase != PlanEditorPhase.Failed) return false
        if (!boundToActiveTopic()) return false
        submitting = true
        phase = PlanEditorPhase.Saving
        message = "Saving plan on this phone…"
        chat.retryWrite()
        sync(chat.state.value)
        return true
    }

    fun discardFailure() {
        if (phase != PlanEditorPhase.Failed) return
        chat.discardWrite()
        submitting = false
        phase = PlanEditorPhase.Editing
        message = if (chat.state.value.topic.id != binding.topicId) {
            "This topic changed. Open the plan again before saving."
        } else {
            "The previous saved plan is unchanged. Your edits are still here."
        }
    }

    fun close() {
        if (phase == PlanEditorPhase.Preview || phase == PlanEditorPhase.ConfirmReplace) chat.cancelPlanEdit()
        if (phase != PlanEditorPhase.Saving) {
            proposed = if (phase == PlanEditorPhase.Saved) proposed else null
        }
    }

    fun sync(state: ConversationState) {
        if (state.topic.id != binding.topicId) {
            if (phase != PlanEditorPhase.Saved) {
                submitting = false
                if (state.writeFailed) {
                    phase = PlanEditorPhase.Failed
                    message = "This topic changed. Discard the failed save before continuing."
                } else {
                    phase = PlanEditorPhase.Editing
                    message = "This topic changed. Open the plan again before saving."
                }
            }
            return
        }
        val confirmed = state.confirmed.topics.firstOrNull { it.id == binding.topicId }?.plan
        val expected = proposed
        when {
            state.planStatus == PlanStatus.Saving || state.saving && submitting -> {
                phase = PlanEditorPhase.Saving
                message = "Saving plan on this phone…"
            }
            state.planStatus == PlanStatus.Failed || state.writeFailed && submitting -> {
                submitting = false
                phase = PlanEditorPhase.Failed
                message = state.error ?: "The plan was not saved. Retry or discard the change."
            }
            expected != null && confirmed != null && confirmed.id == expected.id &&
                confirmed.steps == expected.steps && confirmed.title == expected.title &&
                state.planStatus != PlanStatus.Saving && !state.writeFailed -> {
                submitting = false
                phase = PlanEditorPhase.Saved
                message = "Saved on this phone."
            }
            submitting && state.planStatus == PlanStatus.Idle && !state.saving && !state.writeFailed -> {
                // A rejected bind or a no-op write must not look like success.
                if (expected != null && confirmed == expected) {
                    submitting = false
                    phase = PlanEditorPhase.Saved
                    message = "Saved on this phone."
                } else {
                    submitting = false
                    phase = PlanEditorPhase.Editing
                    message = "The plan was not saved. Check the topic and try again."
                }
            }
        }
    }

    fun previewLines(): List<String> {
        val plan = proposed ?: return emptyList()
        return listOf(plan.title) + plan.steps.mapIndexed { index, step ->
            (if (step.done) "✓ " else "${index + 1}. ") + step.text
        }
    }

    private fun boundToActiveTopic(): Boolean {
        val state = chat.state.value
        if (state.topic.id != binding.topicId) {
            message = "This topic changed. Open the plan again before saving."
            return false
        }
        val confirmed = state.confirmed.topics.firstOrNull { it.id == binding.topicId }?.plan
        if (binding.existingPlanId == null) {
            if (confirmed != null) {
                message = "This topic already has a saved plan. Review replacement before saving."
                return false
            }
        } else if (confirmed?.id != binding.existingPlanId || confirmed.revision != binding.existingRevision) {
            message = "The saved plan changed. Open it again before replacing."
            return false
        }
        return true
    }

    private fun buildPlan(): SavedPlan? {
        val cleanTitle = title.trim()
        if (cleanTitle.isEmpty()) {
            message = "Add a title before saving this plan."
            return null
        }
        if (cleanTitle.length > SavedPlan.MAX_TITLE_LENGTH || cleanTitle.any(Char::isISOControl)) {
            message = "Use a title of 1 to ${SavedPlan.MAX_TITLE_LENGTH} characters."
            return null
        }
        if (sheet.lines.size !in SavedPlan.MIN_STEPS..SavedPlan.MAX_STEPS) {
            message = "A saved plan needs 1 to ${SavedPlan.MAX_STEPS} steps."
            return null
        }
        if (sheet.lines.any { it.trim().isEmpty() || it.trim().length > SavedPlan.MAX_STEP_LENGTH }) {
            message = "Each step needs 1 to ${SavedPlan.MAX_STEP_LENGTH} characters."
            return null
        }
        return runCatching {
            SavedPlan.fromWorksheet(cleanTitle, sheet.copy(lines = sheet.lines.map(String::trim)), clock(), nextId)
        }.getOrElse {
            message = "This checklist cannot be saved yet."
            null
        }
    }

    companion object {
        fun capture(
            chat: Conversation,
            state: ConversationState,
            title: String,
            sheet: Worksheet,
            nextId: () -> String = { UUID.randomUUID().toString() },
            clock: () -> Long = { System.currentTimeMillis() },
        ): PlanEditorSession {
            val confirmed = state.confirmed.topics.firstOrNull { it.id == state.topic.id }?.plan
            return PlanEditorSession(
                chat = chat,
                binding = PlanSaveBinding(state.topic.id, confirmed?.id, confirmed?.revision),
                title = title,
                sheet = sheet,
                nextId = nextId,
                clock = clock,
            )
        }
    }
}

@Composable
internal fun PlanEditor(
    state: ConversationState,
    session: PlanEditorSession,
    cardTurn: Turn?,
    onChanged: () -> Unit = {},
    onSessionSave: (() -> Unit)? = null,
) {
    var title by remember(session) { mutableStateOf(session.title) }
    var sheet by remember(session) { mutableStateOf(session.sheet) }
    var undo by remember(session) { mutableStateOf(session.undo) }
    var phase by remember(session) { mutableStateOf(session.phase) }
    var message by remember(session) { mutableStateOf(session.message) }
    var selected by remember(session) { mutableIntStateOf(session.selected) }
    var asking by remember(session) { mutableStateOf(session.asking) }
    fun refresh() {
        title = session.title
        sheet = session.sheet
        undo = session.undo
        phase = session.phase
        message = session.message
        selected = session.selected
        asking = session.asking
        onChanged()
    }
    LaunchedEffect(state.topic.id, state.confirmed, state.planStatus, state.saving, state.writeFailed, state.error) {
        session.sync(state)
        refresh()
    }
    val full = Modifier.fillMaxWidth()
    val size = if (state.preferences.largerText) 21 else 16
    val confirmed = state.confirmed.topics.firstOrNull { it.id == session.binding.topicId }?.plan
    val editable = session.canEdit && state.topic.id == session.binding.topicId
    if (phase == PlanEditorPhase.Editing) {
        Label("Edits here stay temporary until you save the plan on this phone.", color = Soft, size = size)
        Field(title, {
            session.editTitle(it)
            refresh()
        }, "Plan title", maxLines = 1, readOnly = !editable)
        if (title.isBlank()) Label("Add a title for this list before saving.", color = Soft, size = size)
        Label("${sheet.completed.size} of ${sheet.lines.size} done", color = Mint, size = size)
        sheet.lines.forEachIndexed { index, line ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                val done = index in sheet.completed
                Action(
                    if (done) "✓" else (index + 1).toString(),
                    Modifier.semantics {
                        contentDescription = if (done) "Mark step ${index + 1} not done" else "Mark step ${index + 1} done"
                    },
                    enabled = editable,
                    primary = selected == index,
                ) {
                    session.toggle(index)
                    refresh()
                }
                Spacer(Modifier.width(8.dp))
                Field(line, {
                    session.select(index)
                    session.editStep(index, it)
                    refresh()
                }, "Step ${index + 1}", Modifier.weight(1f), readOnly = !editable, onFocus = {
                    session.select(index)
                    refresh()
                })
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Action("Undo", enabled = undo != null && editable) {
                session.undoEdit()
                refresh()
            }
            Spacer(Modifier.width(8.dp))
            Action("Add step", enabled = editable && sheet.lines.size < SavedPlan.MAX_STEPS) {
                session.addStep()
                refresh()
            }
        }
        if (sheet.lines.size > SavedPlan.MIN_STEPS) {
            Action("Remove last step", enabled = editable) {
                session.removeStep(sheet.lines.lastIndex)
                refresh()
            }
        }
        if (cardTurn != null && onSessionSave != null) {
            Action("Save checklist", full, enabled = editable && sheet.lines.none { it.isBlank() }) {
                onSessionSave()
            }
            Label("Save checklist keeps edits for this session only.", color = Soft, size = size)
        }
        if (!asking) {
            Action("Ask about this step", full, enabled = editable && sheet.lines.getOrNull(selected)?.isNotBlank() == true) {
                session.beginAsk()
                refresh()
            }
        } else {
            Label("This send will include only the selected step and progress.", color = Soft, size = size)
            Label(chatPreview(session), size = size)
            Action("Include this step", full, primary = true) {
                session.confirmAsk()
                refresh()
            }
            Action("Cancel step request", full) {
                session.cancelAsk()
                refresh()
            }
        }
    }
    when (phase) {
        PlanEditorPhase.Editing -> {
            Action("Save plan on device", full, primary = true, enabled = !session.busy && !state.pending && editable) {
                session.beginSave()
                refresh()
            }
        }
        PlanEditorPhase.Preview, PlanEditorPhase.ConfirmReplace -> {
            Label("This will stay on this phone", bold = true, size = size)
            session.previewLines().forEach { Label(it, size = size) }
            Label("Saving does not send a message or share this plan.", color = Soft, size = size)
            if (phase == PlanEditorPhase.ConfirmReplace) {
                Label(
                    "Replace the saved plan “${confirmed?.title ?: "current plan"}”? The old copy stays until the new one is stored.",
                    color = Apricot,
                    size = size,
                )
                Action("Replace saved plan", full, primary = true, enabled = !session.busy) {
                    session.confirmSave()
                    refresh()
                }
            } else {
                Action("Confirm save", full, primary = true, enabled = !session.busy) {
                    session.confirmSave()
                    refresh()
                }
            }
            Action("Keep editing", full, enabled = !session.busy) {
                session.cancelPreview()
                refresh()
            }
        }
        PlanEditorPhase.Saving, PlanEditorPhase.Saved, PlanEditorPhase.Failed -> Unit
    }
    message?.let {
        Label(
            it,
            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            when (phase) {
                PlanEditorPhase.Failed -> Apricot
                PlanEditorPhase.Saved -> Mint
                else -> Soft
            },
            size = size,
        )
    }
    if (phase == PlanEditorPhase.Failed) {
        Action("Retry save", full, primary = true, enabled = state.topic.id == session.binding.topicId) {
            session.retry()
            refresh()
        }
        Action("Discard failed save", full) {
            session.discardFailure()
            refresh()
        }
    }
    if (state.topic.id != session.binding.topicId) {
        Label("This topic changed. Open the plan again before saving.", color = Apricot, size = size)
    }
}

private fun chatPreview(session: PlanEditorSession): String {
    val text = session.sheet.lines.getOrNull(session.selected).orEmpty().trim()
    return "Selected step — $text\nProgress — ${session.sheet.completed.size} of ${session.sheet.lines.size} done"
}
