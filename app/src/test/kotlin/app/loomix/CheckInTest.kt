package app.loomix

import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class CheckInTest {
    @Test fun quietHoursUseLocalHourAtDelivery() {
        for (hour in 0..23) {
            assertEquals(hour in 8..21, CheckIn.allowed(50, 50, true, hour))
            assertTrue(CheckIn.allowed(50, 50, false, hour))
        }
    }

    @Test fun earlyAndStaleRequestsAreSkipped() {
        assertFalse(CheckIn.allowed(50, 49, false, 12))
        assertFalse(CheckIn.allowed(50, 50 + 1800000, false, 12))
        assertTrue(CheckIn.allowed(50, 51, false, 12))
    }

    @Test fun deliveryUsesTheCurrentTimeZoneAndPermission() {
        val due = Instant.parse("2026-12-28T18:00:00Z").toEpochMilli()
        assertTrue(CheckIn.canDeliver(due, due, true, ZoneId.of("UTC"), true))
        assertFalse(CheckIn.canDeliver(due, due, true, ZoneId.of("Asia/Kolkata"), true))
        assertFalse(CheckIn.canDeliver(due, due, false, ZoneId.of("UTC"), false))
    }

    @Test fun targetSurvivesRestartAndEditsButNeverFollowsReplacementOrCompletion() {
        val plan = SavedPlan.create("Trip", listOf("Pack", "Leave"))
        val topic = Topic("Travel", plan = plan)
        val target = StepTarget(topic.id, plan.id, plan.steps.last().id)
        fun reopen(saved: SavedPlan?): Profile {
            val profile = Profile(topics = listOf(Topic("Home"), topic.copy(plan = saved)))
            return Profile.decode(profile.encode())
        }
        assertEquals("Leave", target.resolve(reopen(plan))?.text)
        assertEquals("Depart", target.resolve(reopen(plan.editStep(target.step, "Depart", 1)))?.text)
        assertNull(target.resolve(reopen(plan.toggleStep(target.step, 1))))
        assertNull(target.resolve(reopen(plan.copy(id = "replacement"))))
        assertNull(target.resolve(reopen(plan.copy(steps = plan.steps.take(1)))))
        assertNull(target.resolve(reopen(null)))
        assertNull(target.resolve(Profile()))
        assertNull(target.resolve(null))
    }
}
