package app.loomix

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
}
