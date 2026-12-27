package app.loomix

import org.junit.Assert.*
import org.junit.Test

class ResumePlanTest {
    private fun plan(
        doneFirst: Boolean = false,
        complete: Boolean = false,
    ) = SavedPlan(
        id = "plan-1",
        title = "Pitch",
        steps = listOf(
            PlanStep("s1", "Open", doneFirst || complete),
            PlanStep("s2", "Close", complete),
            PlanStep("s3", "Ask", complete),
        ),
        revision = 2,
        updated = 10L,
    )

    @Test fun resumeLabelUsesTheActiveTopicEvenWithNoTurns() {
        val topic = Topic("Pitch", id = "topic-1", plan = plan(doneFirst = true))
        val state = ConversationState(
            profile = Profile(topics = listOf(topic), active = topic.id),
            confirmed = Profile(topics = listOf(topic), active = topic.id),
        )
        val resume = resumePlan(state)!!
        assertEquals("Pitch · 1 of 3 done · Resume", resume.label)
        assertEquals("Close", resume.nextStep)
        assertTrue(state.turns.isEmpty())
    }

    @Test fun completedPlanOffersNoInventedNextStep() {
        val topic = Topic("Pitch", plan = plan(complete = true))
        val state = ConversationState(
            profile = Profile(topics = listOf(topic), active = topic.id),
            confirmed = Profile(topics = listOf(topic), active = topic.id),
        )
        val resume = resumePlan(state)!!
        assertEquals("Pitch · done · Resume", resume.label)
        assertNull(resume.nextStep)
        assertTrue(resume.complete)
    }

    @Test fun emptyTopicHasNoResumeAction() {
        assertNull(resumePlan(ConversationState()))
    }
}
