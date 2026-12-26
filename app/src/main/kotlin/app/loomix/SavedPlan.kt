package app.loomix

import java.util.UUID

data class PlanStep(
    val id: String,
    val text: String,
    val done: Boolean = false,
) {
    init {
        require(validPlanId(id)) { "Step ID must be nonblank without surrounding whitespace or control characters." }
        require(validStepText(text)) { "Step text must be 1 to ${SavedPlan.MAX_STEP_LENGTH} characters and nonblank." }
    }
}

data class SavedPlan(
    val id: String,
    val title: String,
    val steps: List<PlanStep>,
    val revision: Int = 1,
    val updated: Long = 0L,
) {
    init {
        require(validPlanId(id)) { "Plan ID must be nonblank without surrounding whitespace or control characters." }
        require(validPlanTitle(title)) { "Plan title must be 1 to $MAX_TITLE_LENGTH characters and nonblank." }
        require(steps.size in MIN_STEPS..MAX_STEPS) { "Plan must have between $MIN_STEPS and $MAX_STEPS steps." }
        require(steps.map(PlanStep::id).distinct().size == steps.size) { "Step IDs must be unique." }
        require(revision >= 1) { "Plan revision must be positive." }
        require(updated >= 0L) { "Plan update time must not be negative." }
    }

    val completedCount: Int get() = steps.count(PlanStep::done)
    val isComplete: Boolean get() = steps.all(PlanStep::done)
    val nextStep: PlanStep? get() = steps.firstOrNull { !it.done }

    fun rename(
        title: String,
        expectedRevision: Int,
        now: Long = System.currentTimeMillis(),
    ): SavedPlan {
        requireRevision(expectedRevision)
        return copy(title = title.trim(), revision = revision + 1, updated = now)
    }

    fun editStep(
        stepId: String,
        text: String,
        expectedRevision: Int,
        now: Long = System.currentTimeMillis(),
    ): SavedPlan {
        requireRevision(expectedRevision)
        requireStep(stepId)
        val clean = text.trim()
        val updatedSteps = steps.map { step ->
            if (step.id == stepId) step.copy(text = clean) else step
        }
        return copy(steps = updatedSteps, revision = revision + 1, updated = now)
    }

    fun toggleStep(
        stepId: String,
        expectedRevision: Int,
        now: Long = System.currentTimeMillis(),
    ): SavedPlan {
        requireRevision(expectedRevision)
        requireStep(stepId)
        val updatedSteps = steps.map { step ->
            if (step.id == stepId) step.copy(done = !step.done) else step
        }
        return copy(steps = updatedSteps, revision = revision + 1, updated = now)
    }

    fun addStep(
        text: String,
        expectedRevision: Int,
        index: Int = steps.size,
        now: Long = System.currentTimeMillis(),
        stepId: String = newId(),
    ): SavedPlan {
        requireRevision(expectedRevision)
        require(steps.size < MAX_STEPS) { "Plan cannot exceed $MAX_STEPS steps." }
        require(index in 0..steps.size) { "Step index out of range." }
        val step = PlanStep(id = stepId, text = text.trim(), done = false)
        val updatedSteps = steps.toMutableList().apply { add(index, step) }.toList()
        return copy(steps = updatedSteps, revision = revision + 1, updated = now)
    }

    fun removeStep(
        stepId: String,
        expectedRevision: Int,
        now: Long = System.currentTimeMillis(),
    ): SavedPlan {
        requireRevision(expectedRevision)
        requireStep(stepId)
        require(steps.size > MIN_STEPS) { "Cannot remove the last step; delete or replace the plan instead." }
        return copy(steps = steps.filterNot { it.id == stepId }, revision = revision + 1, updated = now)
    }

    private fun requireRevision(expectedRevision: Int) {
        check(revision == expectedRevision) {
            "Stale plan revision: expected $expectedRevision, current $revision."
        }
    }

    private fun requireStep(stepId: String) {
        require(steps.any { it.id == stepId }) { "Step ID not found in plan." }
    }

    companion object {
        const val MIN_STEPS = 1
        const val MAX_STEPS = 12
        const val MAX_TITLE_LENGTH = 72
        const val MAX_STEP_LENGTH = 240

        fun create(
            title: String,
            steps: List<String>,
            completed: Set<Int> = emptySet(),
            now: Long = System.currentTimeMillis(),
            nextId: () -> String = ::newId,
            id: String = nextId(),
        ): SavedPlan {
            require(completed.all { it in steps.indices }) { "Completion index out of range." }
            val items = steps.mapIndexed { index, raw ->
                PlanStep(id = nextId(), text = raw.trim(), done = index in completed)
            }
            return SavedPlan(id = id, title = title.trim(), steps = items, revision = 1, updated = now)
        }

        fun fromCard(
            card: WorkspaceCard.Plan,
            title: String = card.title,
            now: Long = System.currentTimeMillis(),
            nextId: () -> String = ::newId,
            id: String = nextId(),
        ): SavedPlan = create(
            title = title,
            steps = card.steps,
            completed = card.completed,
            now = now,
            nextId = nextId,
            id = id,
        )

        internal fun fromWorksheet(
            title: String,
            worksheet: Worksheet,
            now: Long = System.currentTimeMillis(),
            nextId: () -> String = ::newId,
            id: String = nextId(),
        ): SavedPlan = create(
            title = title,
            steps = worksheet.lines,
            completed = worksheet.completed,
            now = now,
            nextId = nextId,
            id = id,
        )

        private fun newId(): String = UUID.randomUUID().toString()
    }
}

private fun validPlanId(value: String): Boolean =
    value.isNotBlank() && value == value.trim() && value.none(Char::isISOControl)

private fun validPlanTitle(value: String): Boolean =
    value.isNotBlank() && value.length <= SavedPlan.MAX_TITLE_LENGTH && value.none(Char::isISOControl)

private fun validStepText(value: String): Boolean =
    value.isNotBlank() && value.length <= SavedPlan.MAX_STEP_LENGTH &&
        value.none { it.isISOControl() && it != '\n' }
