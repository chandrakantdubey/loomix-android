package app.loomix

import org.junit.Assert.*
import org.junit.Test

class WorkspaceTest {
    @Test fun extractsBoundedStepsAndExactEmphasis() {
        val tools = proposals("1. Start with **why**\n2. Pause here")
        assertEquals(Proposal.Plan(listOf("Start with why", "Pause here")), tools.first())
        assertEquals(Proposal.Highlight("why"), tools.last())
        assertTrue(proposals("- One").isEmpty())
        assertTrue(proposals("- Line\n".repeat(13)).isEmpty())
    }

    @Test fun editsKeepOriginalAndRejectInvalidSteps() {
        val start = Worksheet(listOf("Friday", "Practice"))
        val revised = start.edit(0, "Tuesday").toggle(1)
        assertEquals("• Tuesday\n✓ Practice", revised.summary())
        assertEquals("Friday", start.lines.first())
        assertEquals(revised, revised.toggle(3).edit(-1, "Invalid").edit(0, "x".repeat(241)))
    }

    @Test fun rejectsUnsafeAndDuplicateLinks() {
        val tools = proposals("http://example.org https://user@example.org https://localhost " +
            "https://127.0.0.1 https://example.org/report. https://example.org/report")
        assertEquals(listOf(Proposal.Source("https://example.org/report")), tools)
    }
}
