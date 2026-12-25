package app.loomix

import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class GatewayTest {
    @Test fun requestUsesLoopbackAndKeepsTheCodeOutOfTheBody() {
        val request = Gateway("1234567890").request("Chai", listOf(Turn("Hi", "Hello")), "फिर?")
        assertEquals("http://127.0.0.1:8787/reply", request.url.toString())
        assertEquals("Bearer 1234567890", request.header("Authorization"))
        val buffer = Buffer()
        request.body!!.writeTo(buffer)
        val data = buffer.readUtf8()
        assertFalse(data.contains("1234567890"))
        val body = JSONObject(data)
        assertEquals(3, body.length())
        assertEquals("Chai", body.getString("name"))
        assertEquals("फिर?", body.getString("question"))
        val first = body.getJSONArray("history").getJSONObject(0)
        assertEquals("Hi", first.getString("question"))
        assertEquals("Hello", first.getString("reply"))
    }

    @Test fun readsOnlyTheReply() {
        assertEquals("Hello", readReply(200, """{"reply":" Hello ","other":"ignored"}"""))
    }

    @Test fun rejectsEmptyMalformedOrNonTextReplies() {
        for (body in listOf("", "bad json", "{}", """{"reply":" "}""", """{"reply":42}""")) {
            assertThrows(ReplyFailure::class.java) { readReply(200, body) }
        }
    }

    @Test fun failuresNeverDisplayRawServerDetails() {
        val expected = mapOf(401 to "code", 403 to "key", 429 to "limit", 504 to "timed out")
        for ((status, hint) in expected) {
            val error = assertThrows(ReplyFailure::class.java) { readReply(status, "private") }
            assertTrue(error.detail.contains(hint))
            assertFalse(error.detail.contains("private"))
        }
    }
}
