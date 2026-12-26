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
}
