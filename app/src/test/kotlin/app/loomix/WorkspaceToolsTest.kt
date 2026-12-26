package app.loomix

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import okio.Buffer
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class WorkspaceToolsTest {
    private fun event(delta: String, end: String = "null") =
        """data: {"choices":[{"delta":$delta,"finish_reason":$end}]}""" + "\n\n"

    private val start = event("""{"tool_calls":[{"index":0,"id":"call-1","type":"function","function":{"name":"calculate","arguments":"{"}}]}""")
    private val last = event("""{"tool_calls":[{"index":0,"function":{"arguments":"}"}}]}""", "\"tool_calls\"")

    @Test fun onlyCompleteCallsAreReturnedAndArgumentsAreNeverDisplayed() {
        val stream = start + last + "data: [DONE]\n"
        val call = readChatStream(Buffer().writeUtf8(stream), true) { error("Exposed arguments") }
        assertEquals(ChatPiece.Call("call-1", "calculate", "{}"), call)
        for (data in listOf(start + last, stream.replace("call-1", " "), start + stream,
            stream.replace("\"index\":0", "\"index\":1"), stream.replace("\"tool_calls\"}", "\"stop\"}"))) {
            assertThrows(ReplyFailure::class.java) { readChatStream(Buffer().writeUtf8(data), true) { true } }
        }
        assertThrows(ReplyFailure::class.java) { readChatStream(Buffer().writeUtf8(stream)) { true } }
    }

    private val calc = ChatPiece.Call("one", "calculate", """{"operation":"multiply","left":"2.4","right":"3"}""")
    private val translation = ChatPiece.Call("two", "translate_text", """{"source":"en-IN","target":"hi-IN","text":"A train"}""")

    @Test fun resultGoesBackOnceAndFollowUpCannotCallTools() = runBlocking {
        val flags = mutableListOf<Boolean>()
        val output = toolConversation(JSONArray(), "Multiply", { messages, tools ->
            flags.add(tools)
            if (tools) flowOf(ChatPiece.Text("Wrong guess."), calc) else {
                assertEquals("assistant", messages.getJSONObject(0).getString("role"))
                val result = messages.getJSONObject(1)
                assertEquals("tool", result.getString("role"))
                assertEquals("one", result.getString("tool_call_id"))
                assertTrue(result.getString("content").contains("7.2"))
                flowOf(ChatPiece.Text("It is 7.2"))
            }
        }) { error("Unexpected translation") }.toList()
        assertEquals(listOf(true, false), flags)
        assertEquals(ReplyPiece.Result(WorkspaceCard.Calculation("2.4 × 3", "7.2")), output[1])
        assertEquals(ReplyPiece.Text("It is 7.2"), output.last())
        val failure = runCatching {
            toolConversation(JSONArray(), "Multiply", { _, _ -> flowOf(calc) }) { error("Unexpected") }.toList()
        }.exceptionOrNull()
        assertTrue(failure is ReplyFailure)
    }

    @Test fun onlyTheVerbatimTranslationReachesSpeechWithoutAnotherChatRequest() = runBlocking {
        val output = toolConversation(JSONArray(), "Translate A train", { _, tools ->
            check(tools)
            flowOf(ChatPiece.Text("An early guess."), translation)
        }) { "एक ट्रेन" }.toList()
        assertEquals(listOf(ReplyPiece.Text("एक ट्रेन")), output.filterIsInstance<ReplyPiece.Text>())
        val card = output.filterIsInstance<ReplyPiece.Result>().single().card
        assertEquals("एक ट्रेन", (card as WorkspaceCard.Translation).translated)
    }

    @Test fun ordinaryAnswerMakesOnlyOneRequest() = runBlocking {
        var count = 0
        val result = toolConversation(JSONArray(), "Hi", { _, _ ->
            count++
            flowOf(ChatPiece.Text("Hello"))
        }) { error("Unexpected") }.toList()
        assertEquals(1, count)
        assertEquals(listOf(ReplyPiece.Text("Hello")), result)
    }

    @Test fun validationPrecedesAnyTranslationOrSideEffect() = runBlocking {
        val invalid = listOf(calc.copy(arguments = "[".repeat(4096)), calc.copy(name = "run_command"), calc.copy(arguments = "{}"),
            calc.copy(arguments = calc.arguments.replace("2.4", "1e300")),
            calc.copy(arguments = calc.arguments.replace("multiply", "divide").replace("3", "0")),
            calc.copy(arguments = calc.arguments.dropLast(1) + ",\"extra\":true}"),
            calc.copy(name = "create_plan", arguments = """{"title":"A","steps":["one","one"]}"""),
            translation.copy(arguments = translation.arguments.replace("hi-IN", "zz-ZZ")),
            translation.copy(arguments = translation.arguments.replace("A train", "private note")))
        for (call in invalid) {
            assertTrue(runCatching { runTool(call, "A train") { error("Leaked") } }.exceptionOrNull() is ReplyFailure)
        }
        val card = runTool(translation, "Translate A train") {
            assertEquals("sarvam-translate:v1", it.getString("model"))
            assertEquals("A train", it.getString("input"))
            "एक ट्रेन"
        }
        assertEquals("एक ट्रेन", (card as WorkspaceCard.Translation).translated)
    }

    private val plan = WorkspaceCard.Plan("Practice", listOf("Read", "Rehearse"))

    private inner class Provider : ToolGenerator {
        var called = 0
        override suspend fun reply(name: String, history: List<Turn>, question: String) = "Plain"
        override fun withTools(name: String, history: List<Turn>, question: String, original: String) = flow {
            called++
            assertFalse(original.contains("Saved note"))
            emit(ReplyPiece.Working("Preparing"))
            if (original == "Wait") awaitCancellation()
            if (original == "Plain") return@flow emit(ReplyPiece.Text("Plain answer"))
            emit(ReplyPiece.Result(plan))
            emit(ReplyPiece.Text("Here is the plan."))
        }
    }

    @Test fun plainReplyClearsProgressEvenWithoutACard() = runBlocking {
        val provider = Provider()
        val chat = Conversation(this) { provider }
        chat.useDirect(provider, true)
        chat.edit("Plain")
        chat.send()
        yield()
        assertNull(chat.state.value.toolActivity)
        assertEquals("Plain answer", chat.state.value.turns.single().reply)
    }

    @Test fun requiresDirectOptInAndDropsToolsOnDisconnect() = runBlocking {
        val provider = Provider()
        val chat = Conversation(this) { provider }
        chat.useDirect(provider, false)
        chat.edit("Plan")
        chat.send()
        yield()
        chat.disable()
        chat.useLocal(ModelPack.Small, provider)
        chat.edit("Plan")
        chat.send()
        yield()
        assertEquals(0, provider.called)
        chat.disable()
        chat.useDirect(provider, true)
        chat.edit("Plan")
        chat.send()
        yield()
        val turn = chat.state.value.turns.last()
        assertEquals(plan, turn.workspace)
        chat.updatePlan(turn, listOf("Speak", "Rehearse"), setOf(1))
        val edited = chat.state.value.turns.last().workspace as WorkspaceCard.Plan
        assertEquals("Speak", edited.steps.first())
        assertEquals(setOf(1), edited.completed)
        assertNull(chat.state.value.history().last().workspace)
        chat.disable()
        assertFalse(chat.state.value.toolsEnabled)
    }

    @Test fun voiceSpeaksOnlyTheAnswerAndInterruptCancelsToolWork() = runBlocking {
        val chat = Conversation(this) { Provider() }
        chat.useDirect(Provider(), true)
        var prompt = "Wait"
        val spoken = mutableListOf<String>()
        val speech = object : Speech {
            override suspend fun transcribe(audio: ShortArray) = prompt
            override suspend fun synthesize(text: String, language: String, speed: Double): ByteArray {
                spoken.add(text)
                return ByteArray(2)
            }
        }
        chat.voice.process(ShortArray(1), speech) { _, _ -> fail("Stale audio") }
        yield()
        assertNotNull(chat.state.value.toolActivity)
        chat.voice.interrupt()
        assertNull(chat.state.value.toolActivity)
        assertTrue(chat.state.value.turns.isEmpty())
        prompt = "Plan"
        chat.voice.process(ShortArray(1), speech) { _, _ -> }
        withTimeout(2000) { chat.state.first { (it.turns.singleOrNull()?.playedUntil ?: 0) > 0 } }
        assertEquals(listOf("Here is the plan."), spoken)
        assertEquals(plan, chat.state.value.turns.single().workspace)
        chat.voice.end()
    }

    @Test fun switchingTopicsCancelsPendingToolsAndRejectsStaleEdits() = runBlocking {
        val provider = Provider()
        val chat = Conversation(this) { provider }
        chat.useDirect(provider, true)
        chat.edit("Wait")
        chat.send()
        yield()
        assertNotNull(chat.state.value.toolActivity)
        chat.newTopic("Another topic")
        yield()
        assertNull(chat.state.value.toolActivity)
        assertTrue(chat.state.value.turns.isEmpty())
        chat.updatePlan(Turn("Old", "Old", workspace = plan), plan.steps, setOf(0))
        assertTrue(chat.state.value.turns.isEmpty())
    }
}
