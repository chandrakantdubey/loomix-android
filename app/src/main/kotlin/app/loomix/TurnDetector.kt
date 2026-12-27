package app.loomix

import kotlin.math.sqrt

internal const val FRAME = 320 // 20 ms of mono PCM at 16 kHz

internal fun level(frame: ShortArray): Float =
    sqrt(frame.sumOf { it.toDouble() * it } / frame.size).toFloat()

// Retain 240 ms before speech, and at most 25 seconds for the REST endpoint.
internal class TurnDetector(private val clock: () -> Long = System::nanoTime) {
    private val lead = ShortArray(FRAME * 12)
    private val samples = ShortArray(16000 * 25)
    private var cursor = 0
    private var count = 0
    private var loud = 0
    private var quiet = 0
    private var floor = 100f
    internal var lastDetectionNs: Long? = null
        private set

    // Attenuate only while confirming a possible interruption.
    val duckPlayback get() = count == 0 && loud in 2..4

    fun reset() {
        count = 0
        loud = 0
        quiet = 0
        cursor = 0
        lastDetectionNs = null
        lead.fill(0)
        samples.fill(0)
    }

    fun accept(frame: ShortArray, playing: Boolean, started: () -> Unit): ShortArray? {
        val volume = level(frame)
        val threshold = maxOf(floor * 3, if (playing) 1500f else 480f)
        if (count == 0) {
            frame.copyInto(lead, cursor)
            cursor = (cursor + FRAME) % lead.size
            if (volume < threshold) {
                if (!playing) floor = (floor * .97f + volume * .03f).coerceIn(40f, 900f)
                loud = 0
                return null
            }
            if (++loud < if (playing) 5 else 3) return null
            lastDetectionNs = clock()
            started()
            lead.copyInto(samples, 0, cursor)
            lead.copyInto(samples, lead.size - cursor, 0, cursor)
            count = lead.size
        } else {
            frame.copyInto(samples, count)
            count += FRAME
            quiet = if (volume < threshold * .7f) quiet + 1 else 0
        }
        // Give short utterances a little more time for a hesitation.
        val speechSamples = count - lead.size - quiet * FRAME
        val silenceFrames = if (speechSamples < 16000) 30 else 24
        if (quiet < silenceFrames && count < samples.size) return null
        return samples.copyOf(count).also { reset() }
    }
}
