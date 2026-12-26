package app.loomix

import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

// Android and host tests use different implementations of org.json.
@RunWith(AndroidJUnit4::class)
class ToolProtocolTest {
    @Test fun roundTripOnAndroid() = runBlocking {
        val schema = workspaceSchemas().getJSONObject(0).getJSONObject("function")
        assertEquals("calculate", schema.getString("name"))
        val parameters = schema.getJSONObject("parameters")
        assertEquals(3, parameters.getJSONArray("required").length())
        val args = JSONObject().put("operation", "multiply").put("left", "257.25").put("right", "13")
        val function = JSONObject().put("name", "calculate").put("arguments", args.toString())
        val source = Buffer().writeUtf8(
            """data: {"choices":[{"delta":{"tool_calls":[{"index":0,"type":"function","id":"one","function":$function}]},"finish_reason":"tool_calls"}]}""" +
                "\n\ndata: [DONE]\n"
        )
        val call = checkNotNull(readChatStream(source, true) { error("Unexpected text") })
        val result = runTool(call, "Multiply") { error("Unexpected translation") }
        assertEquals(WorkspaceCard.Calculation("257.25 × 13", "3344.25"), result)
    }
}
