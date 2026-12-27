package app.loomix

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class TurnDetectorTest {
    private val loud = ShortArray(FRAME) { 2300 }
    private val quiet = ShortArray(FRAME)
    private val detector = TurnDetector()

    @Test fun briefNoiseDoesNotInterruptPlayback() {
        repeat(4) { assertNull(detector.accept(loud, true) { fail() }) }
        repeat(40) { assertNull(detector.accept(quiet, true) { fail() }) }
    }

    @Test fun sustainedSpeechInterruptsOnceAndIncludesTheFirstFrame() {
        var starts = 0
        repeat(15) { assertNull(detector.accept(loud, true) { starts++ }) }
        repeat(29) { assertNull(detector.accept(quiet, false) { fail() }) }
        val input = detector.accept(quiet, false) { fail() }!!
        assertEquals(1, starts)
        assertEquals(15 * FRAME, input.count { it > 0 })
    }

    @Test fun probableInterruptionDucksBeforeConfirmationAndRecoversOnNoise() {
        detector.accept(loud, true) { fail() }
        assertFalse(detector.duckPlayback)
        detector.accept(loud, true) { fail() }
        assertTrue(detector.duckPlayback)
        detector.accept(quiet, true) { fail() }
        assertFalse(detector.duckPlayback)
    }

    @Test fun longerTurnsEndAfter480MillisecondsOfSilence() {
        repeat(65) { detector.accept(loud, false) {} }
        repeat(23) { assertNull(detector.accept(quiet, false) { fail() }) }
        assertNotNull(detector.accept(quiet, false) { fail() })
    }

    @Test fun muteDiscardsPreRoll() {
        repeat(8) { detector.accept(loud, false) {} }
        detector.reset()
        repeat(40) { assertNull(detector.accept(quiet, false) { fail() }) }
    }

    @Test fun speechDetectionRecordsAContentFreeTimestamp() {
        var now = 50L
        val timed = TurnDetector { now }
        assertNull(timed.lastDetectionNs)
        repeat(2) { timed.accept(loud, false) { fail() } }
        now = 80L
        timed.accept(loud, false) {}
        assertEquals(80L, timed.lastDetectionNs)
        timed.reset()
        assertNull(timed.lastDetectionNs)
    }

    @Test fun waveContains16kMonoSamples() {
        val data = ByteBuffer.wrap(wave(shortArrayOf(12, -65))).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(16000, data.getInt(24))
        assertEquals(1, data.getShort(22).toInt())
        assertEquals(4, data.getInt(40))
        assertEquals(-65, data.getShort(46).toInt())
    }
}
