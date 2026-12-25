package app.loomix

import java.io.ByteArrayOutputStream
import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

class PackImportTest {
    private val sha256 = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"

    @Test fun exactBytesRequired() {
        val target = ByteArrayOutputStream()
        var progress = 0
        copyVerified("abc".byteInputStream(), target, 3, sha256) { progress = it }
        assertEquals(100, progress)
        assertEquals("abc", target.toString())
        for (invalid in listOf("ab", "abd", "abcd")) {
            assertThrows(IOException::class.java) {
                copyVerified(invalid.byteInputStream(), ByteArrayOutputStream(), 3, sha256) {}
            }
        }
    }
}
