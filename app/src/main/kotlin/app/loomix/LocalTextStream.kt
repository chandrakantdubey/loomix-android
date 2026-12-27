package app.loomix

import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction

// One decoder per generation. A token can end in the middle of a Unicode code point.
internal class LocalTextStream(private val publish: (String) -> Unit) : TokenSink {
    private val decoder = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPLACE)
    private var tail = byteArrayOf()
    private val pending = StringBuilder()
    var emitted = 0
        private set

    override fun accept(piece: ByteArray) {
        val bytes = ByteBuffer.wrap(tail + piece)
        val chars = CharBuffer.allocate(bytes.remaining())
        decoder.decode(bytes, chars, false)
        tail = ByteArray(bytes.remaining()).also { bytes.get(it) }
        chars.flip()
        // Match reply().trim() without dropping whitespace between tokens.
        pending.append(if (emitted == 0) chars.toString().trimStart() else chars.toString())
        val end = pending.indexOfLast { !it.isWhitespace() } + 1
        if (end == 0) return
        publish(pending.substring(0, end))
        emitted += end
        pending.delete(0, end)
    }
}
