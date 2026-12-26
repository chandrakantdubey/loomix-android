package app.loomix

import java.nio.ShortBuffer
import kotlin.math.sqrt

// Approximate mouth movement from the most recent 20 ms of presented mono PCM.
// A brighter signal spreads the lips. A softer low-frequency signal rounds them.
internal data class Articulation(val amplitude: Float = 0f, val spread: Float = 0f)

internal fun articulation(pcm: ShortBuffer, played: Int): Articulation {
    if (played <= 0 || played >= pcm.limit()) return Articulation()
    val first = (played - FRAME).coerceAtLeast(0)
    var energy = 0.0
    var difference = 0.0
    var previous = pcm[first].toDouble()
    for (i in first until played) {
        val sample = pcm[i].toDouble()
        energy += sample * sample
        val change = sample - previous
        difference += change * change
        previous = sample
    }
    val rms = sqrt(energy / (played - first))
    if (rms < 100.0) return Articulation()
    // A soft knee preserves motion across loud syllables without pinning the jaw open.
    val amplitude = (rms / (rms + 4200.0)).toFloat()
    val brightness = sqrt(difference / energy)
    val spread = ((brightness - .36) * 3.0).coerceIn(-1.0, 1.0).toFloat()
    return Articulation(amplitude, spread * amplitude)
}
