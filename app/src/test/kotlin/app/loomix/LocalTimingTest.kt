package app.loomix

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class LocalTimingTest {
    private fun fakePackFile(pack: ModelPack): Pair<File, File> {
        val dir = Files.createTempDirectory("loomix-timing").toFile()
        val file = pack.file(dir)
        RandomAccessFile(file, "rw").use { it.setLength(pack.bytes) }
        return dir to file
    }

    private fun fillNative(
        buffer: LongArray?,
        loadNs: Long = 100_000_000L,
        tokenizeNs: Long = 2_000_000L,
        contextInitNs: Long = 15_000_000L,
        promptEvalNs: Long = 30_000_000L,
        firstTokenNs: Long = 150_000_000L,
        totalNs: Long = 400_000_000L,
        promptTokens: Long = 24L,
        generatedTokens: Long = 8L,
        cancelled: Long = 0L,
        completed: Long = 1L,
    ) {
        if (buffer == null) return
        buffer[NativeTiming.LOAD_NS] = loadNs
        buffer[NativeTiming.TOKENIZE_NS] = tokenizeNs
        buffer[NativeTiming.CONTEXT_INIT_NS] = contextInitNs
        buffer[NativeTiming.PROMPT_EVAL_NS] = promptEvalNs
        buffer[NativeTiming.FIRST_TOKEN_NS] = firstTokenNs
        buffer[NativeTiming.NATIVE_TOTAL_NS] = totalNs
        buffer[NativeTiming.PROMPT_TOKENS] = promptTokens
        buffer[NativeTiming.GENERATED_TOKENS] = generatedTokens
        buffer[NativeTiming.NATIVE_CANCELLED] = cancelled
        buffer[NativeTiming.NATIVE_COMPLETED] = completed
    }

    @Test fun recordsDebugTimingsAcrossSeparateClockDomainsWithoutContent() = runBlocking {
        val (dir, _) = fakePackFile(ModelPack.Small)
        try {
            val now = AtomicLong(1_000_000L)
            val queuedTasks = mutableListOf<Runnable>()
            val recorded = mutableListOf<LocalTiming>()
            val secretPrompt = "PRIVATE-PROMPT-MARKER-99"
            val secretPersona = "PRIVATE-PERSONA-MARKER-88"
            val secretReply = "PRIVATE-REPLY-MARKER-77"
            val model = LocalModel(
                pack = ModelPack.Small,
                directory = { dir },
                canLoad = { true },
                persona = { secretPersona },
                debug = { true },
                executor = Executor { queuedTasks.add(it) },
                clock = { now.get() },
                runner = NativeRunner { path, input, _, timings, _ ->
                    assertTrue(path.decodeToString().endsWith("small.gguf"))
                    assertTrue(input.decodeToString().contains(secretPrompt))
                    now.addAndGet(500_000_000L)
                    fillNative(timings)
                    secretReply.encodeToByteArray()
                },
                record = { recorded.add(it) },
            )

            val pending = async(start = CoroutineStart.UNDISPATCHED) {
                model.reply("Chai", emptyList(), secretPrompt)
            }
            assertEquals(1, queuedTasks.size)
            // Simulate 42 ms waiting in the single-threaded executor queue.
            now.addAndGet(42_000_000L)
            queuedTasks.single().run()

            assertEquals(secretReply, pending.await())
            val timing = recorded.single()
            assertEquals("Small", timing.pack)
            assertEquals(1, timing.attempt)
            assertFalse(timing.retriedWithoutHistory)
            assertEquals(LocalOutcome.COMPLETED, timing.outcome)
            assertFalse(timing.cancelled)
            assertEquals(42_000_000L, timing.queueDelayNs)
            assertEquals(542_000_000L, timing.callElapsedNs)
            assertEquals(100_000_000L, timing.native.loadNs)
            assertEquals(2_000_000L, timing.native.tokenizeNs)
            assertEquals(15_000_000L, timing.native.contextInitNs)
            assertEquals(30_000_000L, timing.native.promptEvalNs)
            assertEquals(150_000_000L, timing.native.firstDecodedTokenNs)
            assertEquals(400_000_000L, timing.native.totalNs)
            assertEquals(24, timing.native.promptTokens)
            assertEquals(8, timing.native.generatedTokens)
            assertTrue(timing.native.completed)
            assertFalse(timing.native.cancelled)

            val line = timing.summary()
            assertTrue(line.contains("jvm_queue=42.00ms"))
            assertTrue(line.contains("native_load=100.00ms"))
            assertTrue(line.contains("native_first_decoded_token=150.00ms"))
            assertTrue(line.contains("generated_tokens=8"))
            assertFalse(line.contains(secretPrompt))
            assertFalse(line.contains(secretPersona))
            assertFalse(line.contains(secretReply))
            assertFalse(line.contains("Chai"))
            assertFalse(line.contains(dir.absolutePath))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun skipsTimingBufferAndRecordingWhenDebugDisabled() = runBlocking {
        val (dir, _) = fakePackFile(ModelPack.Small)
        try {
            val recorded = mutableListOf<LocalTiming>()
            var sawBuffer: LongArray? = LongArray(1)
            val model = LocalModel(
                pack = ModelPack.Small,
                directory = { dir },
                canLoad = { true },
                persona = { "" },
                debug = { false },
                executor = Executor { it.run() },
                clock = { error("Clock should not be called when debug timing is disabled") },
                runner = NativeRunner { _, _, _, timings, _ ->
                    sawBuffer = timings
                    "ok".encodeToByteArray()
                },
                record = { recorded.add(it) },
            )

            assertEquals("ok", model.reply("", emptyList(), "Hi"))
            assertNull(sawBuffer)
            assertTrue(recorded.isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun recordsCancellationBeforeExecutionAndDuringNativeRun() = runBlocking {
        val (dir, _) = fakePackFile(ModelPack.Small)
        try {
            val now = AtomicLong(0L)
            val queued = mutableListOf<Runnable>()
            val recorded = mutableListOf<LocalTiming>()
            var nativeCalls = 0
            val model = LocalModel(
                pack = ModelPack.Small,
                directory = { dir },
                canLoad = { true },
                persona = { "" },
                debug = { true },
                executor = Executor { queued.add(it) },
                clock = { now.get() },
                runner = NativeRunner { _, _, cancelled, timings, _ ->
                    nativeCalls++
                    now.addAndGet(80_000_000L)
                    assertTrue(cancelled.get())
                    fillNative(timings, firstTokenNs = -1L, generatedTokens = 0L, cancelled = 1L, completed = 0L)
                    null
                },
                record = { recorded.add(it) },
            )

            // Cancelled while still queued.
            val first = launch(start = CoroutineStart.UNDISPATCHED) { model.reply("", emptyList(), "Queued") }
            now.addAndGet(10_000_000L)
            first.cancelAndJoin()
            queued.removeAt(0).run()
            assertEquals(0, nativeCalls)
            assertEquals(LocalOutcome.CANCELLED, recorded.single().outcome)
            assertTrue(recorded.single().cancelled)
            assertEquals(10_000_000L, recorded.single().queueDelayNs)
            assertNull(recorded.single().native.loadNs)

            // Cancelled while native generation is running.
            recorded.clear()
            queued.clear()
            var jobToCancel: kotlinx.coroutines.Job? = null
            val activeModel = LocalModel(
                pack = ModelPack.Small,
                directory = { dir },
                canLoad = { true },
                persona = { "" },
                debug = { true },
                executor = Executor { queued.add(it) },
                clock = { now.get() },
                runner = NativeRunner { _, _, cancelled, timings, _ ->
                    jobToCancel?.cancel()
                    assertTrue(cancelled.get())
                    now.addAndGet(25_000_000L)
                    fillNative(timings, firstTokenNs = -1L, generatedTokens = 0L, cancelled = 1L, completed = 0L)
                    null
                },
                record = { recorded.add(it) },
            )
            jobToCancel = launch(start = CoroutineStart.UNDISPATCHED) {
                activeModel.reply("", emptyList(), "Active")
            }
            queued.single().run()
            jobToCancel.join()
            val cancelledRun = recorded.single()
            assertEquals(LocalOutcome.CANCELLED, cancelledRun.outcome)
            assertTrue(cancelledRun.cancelled)
            assertTrue(cancelledRun.native.cancelled)
            assertFalse(cancelledRun.native.completed)
            assertNull(cancelledRun.native.firstDecodedTokenNs)
            assertEquals(0, cancelledRun.native.generatedTokens)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun recordsBothAttemptsWhenEmptyFirstOutputRetriesWithoutHistory() = runBlocking {
        val (dir, _) = fakePackFile(ModelPack.Large)
        try {
            val now = AtomicLong(0L)
            val recorded = mutableListOf<LocalTiming>()
            var calls = 0
            val model = LocalModel(
                pack = ModelPack.Large,
                directory = { dir },
                canLoad = { true },
                persona = { "" },
                debug = { true },
                executor = Executor { it.run() },
                clock = { now.get() },
                runner = NativeRunner { _, _, _, timings, _ ->
                    calls++
                    if (calls == 1) {
                        now.addAndGet(20_000_000L)
                        fillNative(timings, promptTokens = 1900L, generatedTokens = 0L, firstTokenNs = -1L, completed = 0L)
                        ByteArray(0)
                    } else {
                        now.addAndGet(60_000_000L)
                        fillNative(timings, promptTokens = 30L, generatedTokens = 3L, firstTokenNs = 40_000_000L, completed = 1L)
                        "Four".encodeToByteArray()
                    }
                },
                record = { recorded.add(it) },
            )

            val history = listOf(Turn("One", "Two"))
            assertEquals("Four", model.reply("", history, "2+2"))
            assertEquals(2, recorded.size)
            assertEquals(1, recorded[0].attempt)
            assertFalse(recorded[0].retriedWithoutHistory)
            assertEquals(LocalOutcome.EMPTY, recorded[0].outcome)
            assertEquals(2, recorded[1].attempt)
            assertTrue(recorded[1].retriedWithoutHistory)
            assertEquals(0L, recorded[1].queueDelayNs)
            assertEquals(LocalOutcome.COMPLETED, recorded[1].outcome)
            assertEquals(3, recorded[1].native.generatedTokens)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun recordsMemoryRejectionUnavailablePackAndFailures() = runBlocking {
        val dir = Files.createTempDirectory("loomix-missing").toFile()
        try {
            val recorded = mutableListOf<LocalTiming>()
            val lowMemory = LocalModel(
                pack = ModelPack.Large,
                directory = { dir },
                canLoad = { false },
                persona = { "" },
                debug = { true },
                executor = Executor { it.run() },
                clock = { 100L },
                runner = NativeRunner { _, _, _, _, _ -> error("Should not run") },
                record = { recorded.add(it) },
            )
            assertThrows(ReplyFailure::class.java) { runBlocking { lowMemory.reply("", emptyList(), "Hi") } }
            assertEquals(LocalOutcome.REJECTED_MEMORY, recorded.last().outcome)

            val missingPack = LocalModel(
                pack = ModelPack.Small,
                directory = { dir },
                canLoad = { true },
                persona = { "" },
                debug = { true },
                executor = Executor { it.run() },
                clock = { 100L },
                runner = NativeRunner { _, _, _, _, _ -> error("Should not run") },
                record = { recorded.add(it) },
            )
            assertThrows(ReplyFailure::class.java) { runBlocking { missingPack.reply("", emptyList(), "Hi") } }
            assertEquals(LocalOutcome.PACK_UNAVAILABLE, recorded.last().outcome)

            val (validDir, _) = fakePackFile(ModelPack.Small)
            try {
                val failing = LocalModel(
                    pack = ModelPack.Small,
                    directory = { validDir },
                    canLoad = { true },
                    persona = { "" },
                    debug = { true },
                    executor = Executor { it.run() },
                    clock = { 100L },
                    runner = NativeRunner { _, _, _, _, _ -> throw IOException("boom") },
                    record = { recorded.add(it) },
                )
                assertThrows(ReplyFailure::class.java) { runBlocking { failing.reply("", emptyList(), "Hi") } }
                assertEquals(LocalOutcome.FAILED, recorded.last().outcome)
            } finally {
                validDir.deleteRecursively()
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun clampsNonMonotonicClockAndRejectsShortTimingBuffer() {
        assertThrows(IllegalArgumentException::class.java) { NativeTiming.fromArray(LongArray(3)) }
        val timing = NativeTiming.fromArray(NativeTiming.emptyArray())
        assertNull(timing.loadNs)
        assertNull(timing.firstDecodedTokenNs)
        assertNull(timing.generatedTokens)
        assertFalse(timing.completed)
        assertFalse(timing.cancelled)

        val (dir, _) = fakePackFile(ModelPack.Small)
        try {
            val ticks = ArrayDeque(listOf(500L, 400L, 300L))
            val recorded = mutableListOf<LocalTiming>()
            val model = LocalModel(
                pack = ModelPack.Small,
                directory = { dir },
                canLoad = { true },
                persona = { "" },
                debug = { true },
                executor = Executor { it.run() },
                clock = { ticks.removeFirst() },
                runner = NativeRunner { _, _, _, _, _ -> "Hi".encodeToByteArray() },
                record = { recorded.add(it) },
            )
            assertEquals("Hi", runBlocking { model.reply("", emptyList(), "Hi") })
            assertEquals(0L, recorded.single().queueDelayNs)
            assertEquals(0L, recorded.single().callElapsedNs)
        } finally {
            dir.deleteRecursively()
        }
    }
}
