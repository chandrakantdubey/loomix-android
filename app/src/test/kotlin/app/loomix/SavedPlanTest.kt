package app.loomix

import org.junit.Assert.*
import org.junit.Test

class SavedPlanTest {
    private fun ids(vararg values: String): () -> String {
        val iterator = values.iterator()
        return { iterator.next() }
    }

    @Test fun convertsCardAndWorksheetToEquivalentSavedPlans() {
        val card = WorkspaceCard.Plan(
            title = "  Photo walk  ",
            steps = listOf(" Check light ", "Shoot reflections", "Check light"),
            completed = setOf(1),
        )
        val sheet = Worksheet(
            lines = listOf("Check light", "Shoot reflections", "Check light"),
            completed = setOf(1),
        )

        val fromCard = SavedPlan.fromCard(card, now = 100L, nextId = ids("plan-1", "s1", "s2", "s3"))
        val fromSheet = SavedPlan.fromWorksheet("Photo walk", sheet, now = 100L, nextId = ids("plan-1", "s1", "s2", "s3"))

        assertEquals(fromCard, fromSheet)
        assertEquals("plan-1", fromCard.id)
        assertEquals("Photo walk", fromCard.title)
        assertEquals(1, fromCard.revision)
        assertEquals(100L, fromCard.updated)
        assertEquals(
            listOf(
                PlanStep("s1", "Check light", done = false),
                PlanStep("s2", "Shoot reflections", done = true),
                PlanStep("s3", "Check light", done = false),
            ),
            fromCard.steps,
        )
        assertEquals(1, fromCard.completedCount)
        assertFalse(fromCard.isComplete)
        assertEquals("s1", fromCard.nextStep?.id)
    }

    @Test fun allowsManualCreationBetweenOneAndTwelveStepsAndPreservesOrder() {
        val single = SavedPlan.create("Quick check", listOf("Call Mom"), now = 50L, id = "p1", nextId = ids("s1"))
        assertEquals(1, single.steps.size)
        assertEquals("s1", single.nextStep?.id)

        val labels = (1..12).map { "Step $it" }
        val stepIds = (1..12).map { "id-$it" }.toTypedArray()
        val full = SavedPlan.create("Full plan", labels, completed = setOf(0, 11), now = 60L, id = "p12", nextId = ids(*stepIds))
        assertEquals(12, full.steps.size)
        assertEquals(labels, full.steps.map(PlanStep::text))
        assertEquals(2, full.completedCount)
        assertEquals("id-2", full.nextStep?.id)
    }

    @Test fun editPreservesIdCompletionOrderAndRepeatedLabels() {
        val start = SavedPlan.create(
            title = "Pitch",
            steps = listOf("Pause", "Deliver opening", "Pause"),
            completed = setOf(1, 2),
            now = 10L,
            nextId = ids("p1", "s1", "s2", "s3"),
        )

        val edited = start.editStep("s2", "  Deliver 30-second opening  ", expectedRevision = 1, now = 20L)
        assertEquals(2, edited.revision)
        assertEquals(20L, edited.updated)
        assertEquals(PlanStep("s2", "Deliver 30-second opening", done = true), edited.steps[1])
        assertEquals("s1", edited.steps[0].id)
        assertEquals("s3", edited.steps[2].id)
        assertEquals("Pause", edited.steps[0].text)
        assertEquals("Pause", edited.steps[2].text)
        assertFalse(edited.steps[0].done)
        assertTrue(edited.steps[2].done)
        // Original immutable snapshot is untouched.
        assertEquals("Deliver opening", start.steps[1].text)
        assertEquals(1, start.revision)
    }

    @Test fun removingEarlierStepPreservesLaterCheckmarksAndIds() {
        val start = SavedPlan.create(
            title = "Errands",
            steps = listOf("First", "Second", "Third"),
            completed = setOf(1, 2),
            now = 10L,
            nextId = ids("p1", "s1", "s2", "s3"),
        )

        val removed = start.removeStep("s1", expectedRevision = 1, now = 25L)
        assertEquals(2, removed.revision)
        assertEquals(25L, removed.updated)
        assertEquals(
            listOf(
                PlanStep("s2", "Second", done = true),
                PlanStep("s3", "Third", done = true),
            ),
            removed.steps,
        )
        assertEquals(2, removed.completedCount)
        assertTrue(removed.isComplete)
        assertNull(removed.nextStep)
    }

    @Test fun completingAllYieldsNoNextStepAndReopeningSelectsIt() {
        val start = SavedPlan.create(
            title = "Dinner",
            steps = listOf("Chop", "Cook"),
            completed = setOf(0),
            now = 10L,
            nextId = ids("p1", "s1", "s2"),
        )
        assertEquals("s2", start.nextStep?.id)

        val done = start.toggleStep("s2", expectedRevision = 1, now = 20L)
        assertTrue(done.isComplete)
        assertEquals(2, done.completedCount)
        assertNull(done.nextStep)

        val reopened = done.toggleStep("s1", expectedRevision = 2, now = 30L)
        assertFalse(reopened.isComplete)
        assertEquals(1, reopened.completedCount)
        assertEquals("s1", reopened.nextStep?.id)
        assertEquals(3, reopened.revision)
    }

    @Test fun addStepInsertsAtIndexOrEndAndRenameUpdatesTitle() {
        val start = SavedPlan.create(
            title = "Draft",
            steps = listOf("One", "Three"),
            completed = setOf(1),
            now = 10L,
            nextId = ids("p1", "s1", "s3"),
        )

        val inserted = start.addStep("  Two  ", expectedRevision = 1, index = 1, now = 20L, stepId = "s2")
        assertEquals(listOf("s1", "s2", "s3"), inserted.steps.map(PlanStep::id))
        assertEquals(listOf("One", "Two", "Three"), inserted.steps.map(PlanStep::text))
        assertFalse(inserted.steps[1].done)
        assertTrue(inserted.steps[2].done)

        val appended = inserted.addStep("Four", expectedRevision = 2, now = 30L, stepId = "s4")
        assertEquals(listOf("s1", "s2", "s3", "s4"), appended.steps.map(PlanStep::id))
        assertEquals("Four", appended.steps.last().text)

        val renamed = appended.rename("  Final draft  ", expectedRevision = 3, now = 40L)
        assertEquals("Final draft", renamed.title)
        assertEquals(4, renamed.revision)
        assertEquals(40L, renamed.updated)
    }

    @Test fun rejectsBlanksOverlongTextControlCharsAndInvalidStepCounts() {
        assertThrows(IllegalArgumentException::class.java) {
            SavedPlan.create("   ", listOf("Valid"), now = 1L, nextId = ids("p1", "s1"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            SavedPlan.create("Title", listOf("  "), now = 1L, nextId = ids("p1", "s1"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            SavedPlan.create("a".repeat(73), listOf("Valid"), now = 1L, nextId = ids("p1", "s1"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            SavedPlan.create("Title", listOf("x".repeat(241)), now = 1L, nextId = ids("p1", "s1"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            SavedPlan.create("Title\nLine", listOf("Valid"), now = 1L, nextId = ids("p1", "s1"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            SavedPlan.create("Title", listOf("Bad\u0000step"), now = 1L, nextId = ids("p1", "s1"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            SavedPlan.create("Title", emptyList(), now = 1L, nextId = ids("p1"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            SavedPlan.create(
                "Title",
                List(13) { "Step $it" },
                now = 1L,
                id = "p1",
                nextId = ids(*(1..13).map { "s$it" }.toTypedArray()),
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            SavedPlan(id = " ", title = "Title", steps = listOf(PlanStep("s1", "One")))
        }
        assertThrows(IllegalArgumentException::class.java) {
            PlanStep(id = " s1 ", text = "One")
        }
    }

    @Test fun rejectsOutOfRangeIndexesDuplicateIdsAndInvalidRemovals() {
        assertThrows(IllegalArgumentException::class.java) {
            SavedPlan.create("Title", listOf("One", "Two"), completed = setOf(2), now = 1L, nextId = ids("p1", "s1", "s2"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            SavedPlan.create("Title", listOf("One", "Two"), completed = setOf(-1), now = 1L, nextId = ids("p1", "s1", "s2"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            SavedPlan.create("Title", listOf("One", "Two"), now = 1L, nextId = ids("p1", "dup", "dup"))
        }
        assertThrows(IllegalArgumentException::class.java) {
            SavedPlan.fromWorksheet(
                "Title",
                Worksheet(listOf("One"), completed = setOf(1)),
                now = 1L,
                nextId = ids("p1", "s1"),
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            SavedPlan.fromCard(
                WorkspaceCard.Plan("Title", listOf("One", "Two"), completed = setOf(5)),
                now = 1L,
                nextId = ids("p1", "s1", "s2"),
            )
        }

        val oneStep = SavedPlan.create("Title", listOf("Only"), now = 1L, nextId = ids("p1", "s1"))
        assertThrows(IllegalArgumentException::class.java) {
            oneStep.removeStep("s1", expectedRevision = 1, now = 2L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            oneStep.addStep("Bad index", expectedRevision = 1, index = -1, now = 2L, stepId = "s2")
        }
        assertThrows(IllegalArgumentException::class.java) {
            oneStep.addStep("Bad index", expectedRevision = 1, index = 2, now = 2L, stepId = "s2")
        }
        assertThrows(IllegalArgumentException::class.java) {
            oneStep.addStep("Duplicate", expectedRevision = 1, now = 2L, stepId = "s1")
        }
        assertThrows(IllegalArgumentException::class.java) {
            oneStep.editStep("missing", "Text", expectedRevision = 1, now = 2L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            oneStep.toggleStep("missing", expectedRevision = 1, now = 2L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            oneStep.removeStep("missing", expectedRevision = 1, now = 2L)
        }

        val maxSteps = SavedPlan.create(
            "Max",
            List(12) { "Step $it" },
            now = 1L,
            id = "p1",
            nextId = ids(*(1..12).map { "s$it" }.toTypedArray()),
        )
        assertThrows(IllegalArgumentException::class.java) {
            maxSteps.addStep("Too many", expectedRevision = 1, now = 2L, stepId = "s13")
        }
    }

    @Test fun rejectsStaleRevisionsAndInvalidRevisionOrTimestamp() {
        val start = SavedPlan.create("Pitch", listOf("One", "Two"), now = 10L, nextId = ids("p1", "s1", "s2"))
        val next = start.toggleStep("s1", expectedRevision = 1, now = 20L)

        assertThrows(IllegalStateException::class.java) {
            next.rename("Updated", expectedRevision = 1, now = 30L)
        }
        assertThrows(IllegalStateException::class.java) {
            next.editStep("s1", "Updated", expectedRevision = 1, now = 30L)
        }
        assertThrows(IllegalStateException::class.java) {
            next.toggleStep("s2", expectedRevision = 1, now = 30L)
        }
        assertThrows(IllegalStateException::class.java) {
            next.addStep("Three", expectedRevision = 1, now = 30L, stepId = "s3")
        }
        assertThrows(IllegalStateException::class.java) {
            next.removeStep("s2", expectedRevision = 1, now = 30L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            start.copy(revision = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            start.copy(updated = -1L)
        }
    }

    @Test fun preservesModelToolLimitsUnchanged() {
        val schemas = workspaceSchemas()
        val createPlan = (0 until schemas.length())
            .map { schemas.getJSONObject(it).getJSONObject("function") }
            .single { it.getString("name") == "create_plan" }
        val properties = createPlan.getJSONObject("parameters").getJSONObject("properties")
        assertEquals(72, properties.getJSONObject("title").getInt("maxLength"))
        val stepsSchema = properties.getJSONObject("steps")
        assertEquals(2, stepsSchema.getInt("minItems"))
        assertEquals(8, stepsSchema.getInt("maxItems"))
        assertEquals(180, stepsSchema.getJSONObject("items").getInt("maxLength"))
    }
}
