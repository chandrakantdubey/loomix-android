package app.loomix

import android.content.Context
import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class CheckInRoutingTest {
    @Test fun staleDeliveryCannotClearAReplacementAndOpeningIsSingleUse() = runBlocking {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val file = "check-in-test-" + UUID.randomUUID()
        val isolated = object : ContextWrapper(base) {
            override fun getSharedPreferences(name: String, mode: Int) =
                base.getSharedPreferences(file, Context.MODE_PRIVATE)
        }
        val prefs = base.getSharedPreferences(file, Context.MODE_PRIVATE)
        try {
            val now = System.currentTimeMillis()
            check(prefs.edit().putString("token", "replacement").putLong("due", now)
                .putString("topic", "t").putString("plan", "p").putString("step", "s").commit())
            CheckIn.deliver(isolated, "obsolete", now)
            assertEquals(now, CheckIn.due(isolated))
            check(prefs.edit().remove("token").remove("due")
                .putString("open", "replacement").putLong("posted", now).commit())
            assertNull(CheckIn.consume(isolated, "obsolete"))
            assertEquals(StepTarget("t", "p", "s"), CheckIn.consume(isolated, "replacement"))
            assertNull(CheckIn.consume(isolated, "replacement"))
            assertNull(CheckIn.target(isolated))
        } finally {
            base.deleteSharedPreferences(file)
        }
        Unit
    }
}
