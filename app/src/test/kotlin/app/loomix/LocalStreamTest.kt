package app.loomix

import java.io.RandomAccessFile
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class LocalStreamTest {
    private fun withModel(runner: NativeRunner, check: suspend (LocalModel) -> Unit) {
        val pack = ModelPack.Small
        val dir = Files.createTempDirectory("local-stream").toFile()
        try {
            RandomAccessFile(pack.file(dir), "rw").use { it.setLength(pack.bytes) }
            val model = LocalModel(pack, { dir }, { true }, { LocalModel.QUICK_STYLE }, { false }, runner = runner)
            runBlocking { withTimeout(5000) { check(model) } }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun explicitHistoryIsNeverSilentlyDroppedOnRetry() {
        var calls = 0
        withModel(NativeRunner { _, _, _, _, _ -> calls++; byteArrayOf() }) { model ->
            val outcome = runCatching {
                model.chunksWithRequiredHistory("", listOf(Turn("Old", "Reply")), "Follow up").toList()
            }
            assertTrue(outcome.exceptionOrNull() is ReplyFailure)
            assertEquals(1, calls)
        }
    }

    @Test fun splitTokensMatchTheWholeReply() {
        val reply = "  नमस्ते 🌊\n  Welcome back!  "
        withModel(NativeRunner { _, _, _, _, sink ->
            reply.encodeToByteArray().also { bytes ->
                bytes.forEach { sink?.accept(byteArrayOf(it)) }
            }
        }) { model ->
            val pieces = model.chunks("", emptyList(), "hello").toList()
            assertTrue(pieces.size > 1)
            assertEquals(reply.trim(), pieces.joinToString(""))
            assertEquals(model.reply("", emptyList(), "hello"), pieces.joinToString(""))
        }
    }

    @Test fun shorterInstructionsPreserveIdentityNoteAndHistory() {
        val profile = Profile(name = "Mira").revise("Review the opening")
        val question = ConversationState(profile = profile, local = ModelPack.Small).input("Next?")
        val prompt = localInput(LocalModel.QUICK_STYLE, profile.name, listOf(Turn("Earlier", "Answer")), question)
        for (value in listOf("Mira", "Earlier", "Answer", "Review the opening", "Next?")) {
            assertTrue(prompt.contains(value))
        }
    }

    @Test fun firstPieceCancelsRunningDecodeAndAnotherTurnCanStart() {
        val finished = CountDownLatch(1)
        var calls = 0
        withModel(NativeRunner { _, _, cancelled, _, sink ->
            if (++calls == 1) {
                sink!!.accept("one".encodeToByteArray())
                val limit = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
                while (!cancelled.get() && System.nanoTime() < limit) Thread.yield()
                if (cancelled.get()) finished.countDown()
                null
            } else "next".encodeToByteArray()
        }) { model ->
            assertEquals("one", model.chunks("", emptyList(), "first").first())
            assertTrue(finished.await(3, TimeUnit.SECONDS))
            assertEquals(listOf("next"), model.chunks("", emptyList(), "second").toList())
        }
    }

    @Test fun switchingBeforeFirstTokenDropsLateText() {
        val started = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val done = CompletableDeferred<Boolean>()
        withModel(NativeRunner { _, _, cancelled, _, sink ->
            started.complete(Unit)
            release.await(3, TimeUnit.SECONDS)
            sink!!.accept("obsolete".encodeToByteArray())
            done.complete(cancelled.get())
            "obsolete".encodeToByteArray()
        }) { model ->
            coroutineScope {
                val chat = Conversation(this) { Generator { _, _, _ -> "replacement" } }
                chat.useLocal(ModelPack.Small, model)
                chat.edit("first")
                chat.send()
                started.await()
                chat.enable("1234567890")
                chat.edit("second")
                chat.send()
                release.countDown()
                assertTrue(done.await())
                // The cancelled worker and the replacement coroutine finish independently.
                chat.state.first { !it.pending }
                assertEquals("replacement", chat.state.value.turns.single().reply)
                assertTrue(chat.state.value.partialReply.isEmpty())
            }
        }
    }

    @Test fun neverRetryAfterPublishingText() {
        var calls = 0
        withModel(NativeRunner { _, _, _, _, sink ->
            calls++
            sink!!.accept("partial".encodeToByteArray())
            byteArrayOf()
        }) { model ->
            val error = runCatching {
                model.chunks("", listOf(Turn("a", "b")), "next").toList()
            }.exceptionOrNull()
            assertTrue(error is ReplyFailure)
            assertEquals(1, calls)
        }
    }
}
