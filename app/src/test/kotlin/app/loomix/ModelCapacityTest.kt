package app.loomix

import org.junit.Assert.*
import org.junit.Test

class ModelCapacityTest {
    @Test fun restrictsLargePackTo64BitProcesses() {
        assertTrue(ModelPack.Small.supportedBy(false))
        assertFalse(ModelPack.Large.supportedBy(false))
        assertTrue(ModelPack.Large.supportedBy(true))
    }

    @Test fun protectsSystemReserveAndInferenceBuffers() {
        val reserve = 300_000_000L
        val available = 1_000_000_000L
        assertTrue(ModelPack.Small.fits(available, reserve))
        assertFalse(ModelPack.Large.fits(available, reserve))
        assertFalse(ModelPack.Small.fits(available, reserve * 2))
    }

    @Test fun avoidsDoubleCountingAlreadyResidentWeights() {
        val reserve = 300_000_000L
        val headroom = ModelPack.CONTEXT_HEADROOM_BYTES
        val available = reserve + headroom + 16L * 1024 * 1024
        // Cold load requires weights + headroom.
        assertFalse(ModelPack.Small.fits(available, reserve, resident = false))
        assertFalse(ModelPack.Large.fits(available, reserve, resident = false))
        // Resident reuse only requires headroom above the system reserve.
        assertTrue(ModelPack.Small.fits(available, reserve, resident = true))
        assertTrue(ModelPack.Large.fits(available, reserve, resident = true))
        // Below headroom must still be rejected even when weights are resident.
        assertFalse(ModelPack.Small.fits(reserve + headroom - 1L, reserve, resident = true))
    }
}
