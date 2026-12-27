package app.loomix

import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class LocalModelReuseTest {
    private class FakeNativeRunner(
        private val replyFor: (path: String, input: String, cancelled: AtomicBoolean, sink: TokenSink?) -> ByteArray? =
            { _, _, _, _ -> "ok".encodeToByteArray() },
        private val failLoadWhen: (path: String) -> Boolean = { false },
    ) : NativeRunner {
        var loadedPath: String? = null
        var loadedKey: String? = null
        var loadCount = 0
        var reuseCount = 0
        var releaseCount = 0
        val activeCalls = AtomicInteger(0)
        var maxConcurrent = 0
        var releasedDuringActiveDecode = false
        val inputs = mutableListOf<String>()
        val events = mutableListOf<String>()

        @Synchronized
        private fun fileKey(path: String): String? = FileFingerprint.of(File(path))?.let {
            "${it.canonicalPath}|${it.length}|${it.modifiedEpochSecond}|${it.modifiedNano}|${it.fileKey}"
        }

        override fun generate(
            path: ByteArray,
            input: ByteArray,
            cancelled: AtomicBoolean,
            timings: LongArray?,
            sink: TokenSink?,
        ): ByteArray? {
            val pathStr = path.decodeToString()
            val inputStr = input.decodeToString()
            val concurrent = activeCalls.incrementAndGet()
            synchronized(this) {
                if (concurrent > maxConcurrent) maxConcurrent = concurrent
                inputs.add(inputStr)
            }
            try {
                if (cancelled.get()) {
                    timings?.let {
                        it[NativeTiming.NATIVE_CANCELLED] = 1L
                        it[NativeTiming.NATIVE_COMPLETED] = 0L
                        it[NativeTiming.MODEL_RESIDENT] = if (loadedPath != null) 1L else 0L
                    }
                    return null
                }
                val currentKey = fileKey(pathStr)
                if (currentKey == null) {
                    loadedPath = null
                    loadedKey = null
                    events.add("missing:$pathStr")
                    timings?.let {
                        it[NativeTiming.MODEL_REUSED] = 0L
                        it[NativeTiming.MODEL_RESIDENT] = 0L
                    }
                    return null
                }
                val hit = loadedPath == pathStr && loadedKey == currentKey
                if (hit) {
                    reuseCount++
                    events.add("reuse:${File(pathStr).name}")
                    timings?.let {
                        it[NativeTiming.MODEL_REUSED] = 1L
                        it[NativeTiming.MODEL_RESIDENT] = 1L
                        it[NativeTiming.LOAD_NS] = -1L
                    }
                } else {
                    if (loadedPath != null) {
                        // A correct caller must release the old pack before loading a new one.
                        events.add("implicit_replace:${File(loadedPath!!).name}->${File(pathStr).name}")
                    }
                    loadCount++
                    events.add("load:${File(pathStr).name}")
                    if (failLoadWhen(pathStr)) {
                        loadedPath = null
                        loadedKey = null
                        timings?.let {
                            it[NativeTiming.MODEL_REUSED] = 0L
                            it[NativeTiming.MODEL_RESIDENT] = 0L
                            it[NativeTiming.LOAD_NS] = 5_000_000L
                        }
                        return null
                    }
                    loadedPath = pathStr
                    loadedKey = currentKey
                    timings?.let {
                        it[NativeTiming.MODEL_REUSED] = 0L
                        it[NativeTiming.MODEL_RESIDENT] = 1L
                        it[NativeTiming.LOAD_NS] = 10_000_000L
                    }
                }
                val out = replyFor(pathStr, inputStr, cancelled, sink)
                if (out != null && timings != null && !cancelled.get()) {
                    timings[NativeTiming.NATIVE_COMPLETED] = 1L
                }
                return out
            } finally {
                activeCalls.decrementAndGet()
            }
        }

        override fun release() {
            if (activeCalls.get() > 0) releasedDuringActiveDecode = true
            synchronized(this) {
                releaseCount++
                events.add("release:${loadedPath?.let { File(it).name } ?: "none"}")
                loadedPath = null
                loadedKey = null
            }
        }
    }

    private class ManualScheduler : IdleScheduler {
        data class Scheduled(val delayNs: Long, val task: () -> Unit, var cancelled: Boolean = false)
        val tasks = mutableListOf<Scheduled>()

        override fun schedule(delayNs: Long, task: () -> Unit): () -> Unit {
            val entry = Scheduled(delayNs, task)
            tasks.add(entry)
            return { entry.cancelled = true }
        }

        fun runActive() {
            val pending = tasks.filter { !it.cancelled }
            tasks.clear()
            pending.forEach { it.task() }
        }
    }

    private fun createPackFile(dir: File, pack: ModelPack, fillByte: Int = 1): File {
        val file = pack.file(dir)
        RandomAccessFile(file, "rw").use {
            it.setLength(pack.bytes)
            it.seek(0)
            it.write(fillByte)
        }
        return file
    }

    private fun replacePackFile(dir: File, pack: ModelPack, fillByte: Int) {
        val temp = File(dir, "replacement-${pack.name.lowercase()}.tmp")
        RandomAccessFile(temp, "rw").use {
            it.setLength(pack.bytes)
            it.seek(0)
            it.write(fillByte)
        }
        Files.move(temp.toPath(), pack.file(dir).toPath(), StandardCopyOption.REPLACE_EXISTING)
    }

    private fun withTempDir(block: (File) -> Unit) {
        val dir = Files.createTempDirectory("loomix-reuse").toFile()
        try {
            block(dir)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun repeatedRequestsReuseVerifiedWeightsAndReportContentFreeFlags() = withTempDir { dir ->
        createPackFile(dir, ModelPack.Small)
        val runner = FakeNativeRunner(replyFor = { _, _, _, sink ->
            val bytes = "Hello 👋".encodeToByteArray()
            bytes.forEach { sink?.accept(byteArrayOf(it)) }
            bytes
        })
        val evictions = mutableListOf<Pair<ModelPack?, EvictReason>>()
        val timings = mutableListOf<LocalTiming>()
        val cache = LocalModelCache(
            executor = Executor { it.run() },
            runner = runner,
            onEvict = { p, r -> evictions.add(p to r) },
        )
        val model = LocalModel(
            pack = ModelPack.Small,
            directory = { dir },
            canLoad = { true },
            persona = { "PRIVATE-PERSONA-9" },
            debug = { true },
            record = { timings.add(it) },
            cache = cache,
        )

        runBlocking {
            assertEquals("Hello 👋", model.reply("Lumi", emptyList(), "PRIVATE-QUESTION-1"))
            assertEquals("Hello 👋", model.chunks("Lumi", emptyList(), "PRIVATE-QUESTION-2").toList().joinToString(""))
        }

        assertEquals(1, runner.loadCount)
        assertEquals(1, runner.reuseCount)
        assertEquals(0, runner.releaseCount)
        assertTrue(evictions.isEmpty())

        assertEquals(false, timings[0].native.modelReused)
        assertEquals(true, timings[0].native.modelResident)
        assertEquals(10_000_000L, timings[0].native.loadNs)
        assertTrue(timings[0].summary().contains("model_reused=false"))
        assertTrue(timings[0].summary().contains("model_resident=true"))

        assertEquals(true, timings[1].native.modelReused)
        assertEquals(true, timings[1].native.modelResident)
        assertNull(timings[1].native.loadNs)
        assertTrue(timings[1].summary().contains("model_reused=true"))
        assertTrue(timings[1].summary().contains("native_load=na"))
        assertFalse(timings[1].summary().contains("PRIVATE-QUESTION-2"))
        assertFalse(timings[1].summary().contains("PRIVATE-PERSONA-9"))
        assertFalse(timings[1].summary().contains("Lumi"))
        assertFalse(timings[1].summary().contains(dir.absolutePath))
    }

    @Test fun quickAndPersonalShareWeightsOnSamePackWithDistinctPersonas() = withTempDir { dir ->
        createPackFile(dir, ModelPack.Small)
        val runner = FakeNativeRunner()
        val cache = LocalModelCache(executor = Executor { it.run() }, runner = runner)
        val personal = LocalModel(
            pack = ModelPack.Small,
            directory = { dir },
            canLoad = { true },
            persona = { "CUSTOM-PERSONAL-STYLE" },
            debug = { false },
            cache = cache,
        )
        val quick = LocalModel(
            pack = ModelPack.Small,
            directory = { dir },
            canLoad = { true },
            persona = { LocalModel.QUICK_STYLE },
            debug = { false },
            cache = cache,
        )

        runBlocking {
            coroutineScope {
                val chat = Conversation(this) { error("No cloud") }
                chat.useLocal(ModelPack.Small, personal)
                chat.edit("First")
                chat.send()
                withTimeout(3000) { chat.state.first { !it.pending } }
                assertEquals(1, chat.state.value.turns.size)
                chat.useLocal(ModelPack.Small, quick)
                chat.edit("Second")
                chat.send()
                withTimeout(3000) { chat.state.first { !it.pending } }
                assertEquals(2, chat.state.value.turns.size)
            }
        }

        assertEquals(1, runner.loadCount)
        assertEquals(1, runner.reuseCount)
        assertEquals(0, runner.releaseCount)
        assertTrue(runner.inputs[0].contains("CUSTOM-PERSONAL-STYLE"))
        assertFalse(runner.inputs[0].contains(LocalModel.QUICK_STYLE))
        assertTrue(runner.inputs[1].contains(LocalModel.QUICK_STYLE))
        assertFalse(runner.inputs[1].contains("CUSTOM-PERSONAL-STYLE"))
    }

    @Test fun switchingPacksReleasesOldWeightsBeforeCheckingMemoryAndLoadingNewPack() = withTempDir { dir ->
        createPackFile(dir, ModelPack.Small)
        createPackFile(dir, ModelPack.Large)
        val runner = FakeNativeRunner()
        val evictions = mutableListOf<Pair<ModelPack?, EvictReason>>()
        val memoryChecks = mutableListOf<Triple<ModelPack, Boolean, String?>>()
        val cache = LocalModelCache(
            executor = Executor { it.run() },
            runner = runner,
            onEvict = { p, r -> evictions.add(p to r) },
        )
        val small = LocalModel(
            pack = ModelPack.Small,
            directory = { dir },
            canLoad = { true },
            persona = { "" },
            debug = { false },
            canLoadWithResident = { pack, resident ->
                memoryChecks.add(Triple(pack, resident, runner.loadedPath))
                true
            },
            cache = cache,
        )
        val large = LocalModel(
            pack = ModelPack.Large,
            directory = { dir },
            canLoad = { true },
            persona = { "" },
            debug = { false },
            canLoadWithResident = { pack, resident ->
                memoryChecks.add(Triple(pack, resident, runner.loadedPath))
                true
            },
            cache = cache,
        )

        runBlocking {
            small.reply("", emptyList(), "one")
            small.reply("", emptyList(), "two")
            large.reply("", emptyList(), "three")
        }

        assertEquals(listOf("load:small.gguf", "reuse:small.gguf", "release:small.gguf", "load:large.gguf"), runner.events)
        assertEquals(ModelPack.Large, cache.residentPack())
        assertEquals(listOf(ModelPack.Small to EvictReason.PACK_SWITCHED), evictions)
        assertEquals(Triple(ModelPack.Small, false, null), memoryChecks[0])
        assertEquals(Triple(ModelPack.Small, true, ModelPack.Small.file(dir).absolutePath), memoryChecks[1])
        // Old model must be released before checking RAM for the new pack.
        assertEquals(Triple(ModelPack.Large, false, null), memoryChecks[2])
    }

    @Test fun idleTimeoutEvictsResidentWeightsAndIgnoresStaleTimerAfterNewUse() = withTempDir { dir ->
        createPackFile(dir, ModelPack.Small)
        val now = AtomicLong(0L)
        val scheduler = ManualScheduler()
        val runner = FakeNativeRunner()
        val evictions = mutableListOf<Pair<ModelPack?, EvictReason>>()
        val cache = LocalModelCache(
            executor = Executor { it.run() },
            runner = runner,
            idleClock = { now.get() },
            scheduler = scheduler,
            idleTimeoutNs = 60_000_000_000L,
            onEvict = { p, r -> evictions.add(p to r) },
        )
        val model = LocalModel(
            pack = ModelPack.Small,
            directory = { dir },
            canLoad = { true },
            persona = { "" },
            debug = { false },
            cache = cache,
        )

        runBlocking { model.reply("", emptyList(), "first") }
        val staleTimer = scheduler.tasks.single()

        // Second request refreshes the idle deadline before the first timer fires.
        now.addAndGet(30_000_000_000L)
        runBlocking { model.reply("", emptyList(), "second") }
        assertTrue(staleTimer.cancelled)
        // Even if the stale timer callback somehow runs, it must not evict the active entry.
        staleTimer.task()
        assertEquals(0, runner.releaseCount)
        assertEquals(ModelPack.Small, cache.residentPack())

        // Advance past idle timeout and fire the active timer.
        now.addAndGet(60_000_000_000L)
        scheduler.runActive()
        assertEquals(1, runner.releaseCount)
        assertNull(cache.residentPack())
        assertEquals(listOf(ModelPack.Small to EvictReason.IDLE_TIMEOUT), evictions)

        // Next request performs a fresh load.
        runBlocking { model.reply("", emptyList(), "third") }
        assertEquals(2, runner.loadCount)
        assertEquals(1, runner.reuseCount)
    }

    @Test fun memoryPressureAndLowMemoryEvictResidentWeightsWithoutDoubleCountingWarmHit() = withTempDir { dir ->
        createPackFile(dir, ModelPack.Large)
        val reserve = 300L * 1024 * 1024
        val headroom = ModelPack.CONTEXT_HEADROOM_BYTES
        val availMem = AtomicLong(reserve + ModelPack.Large.bytes + headroom + 10_000L)
        val lowMemoryFlag = AtomicBoolean(false)
        val runner = FakeNativeRunner()
        val evictions = mutableListOf<Pair<ModelPack?, EvictReason>>()
        val cache = LocalModelCache(
            executor = Executor { it.run() },
            runner = runner,
            onEvict = { p, r -> evictions.add(p to r) },
        )
        val model = LocalModel(
            pack = ModelPack.Large,
            directory = { dir },
            canLoad = { true },
            persona = { "" },
            debug = { false },
            canLoadWithResident = { pack, resident ->
                !lowMemoryFlag.get() && pack.fits(availMem.get(), reserve, resident)
            },
            cache = cache,
        )

        // Cold load succeeds with full memory.
        runBlocking { model.reply("", emptyList(), "cold") }
        assertEquals(1, runner.loadCount)

        // Drop available RAM to headroom + 1 MiB (far less than weights + headroom).
        // Warm reuse must still succeed without double-counting the resident weights.
        availMem.set(reserve + headroom + 1024L * 1024L)
        runBlocking { model.reply("", emptyList(), "warm") }
        assertEquals(1, runner.loadCount)
        assertEquals(1, runner.reuseCount)

        // System lowMemory signal rejects AND evicts resident weights.
        lowMemoryFlag.set(true)
        assertThrows(ReplyFailure::class.java) { runBlocking { model.reply("", emptyList(), "blocked") } }
        assertNull(cache.residentPack())
        assertEquals(1, runner.releaseCount)
        assertEquals(ModelPack.Large to EvictReason.LOW_MEMORY, evictions.last())

        // Verify Android trim level mapping.
        assertNull(trimEvictReason(5)) // TRIM_MEMORY_RUNNING_MODERATE
        assertEquals(EvictReason.MEMORY_PRESSURE, trimEvictReason(10)) // TRIM_MEMORY_RUNNING_LOW
        assertEquals(EvictReason.MEMORY_PRESSURE, trimEvictReason(15)) // TRIM_MEMORY_RUNNING_CRITICAL
        assertEquals(EvictReason.BACKGROUND, trimEvictReason(20)) // TRIM_MEMORY_UI_HIDDEN
        assertEquals(EvictReason.MEMORY_PRESSURE, trimEvictReason(40)) // TRIM_MEMORY_BACKGROUND
        assertEquals(EvictReason.MEMORY_PRESSURE, trimEvictReason(80)) // TRIM_MEMORY_COMPLETE
    }

    @Test fun backgroundReturnReconcilesIdleTimeoutAndMissingFile() = withTempDir { dir ->
        createPackFile(dir, ModelPack.Small)
        val now = AtomicLong(0L)
        val runner = FakeNativeRunner()
        val evictions = mutableListOf<Pair<ModelPack?, EvictReason>>()
        val cache = LocalModelCache(
            executor = Executor { it.run() },
            runner = runner,
            idleClock = { now.get() },
            idleTimeoutNs = 60_000_000_000L,
            onEvict = { p, r -> evictions.add(p to r) },
        )
        val model = LocalModel(
            pack = ModelPack.Small,
            directory = { dir },
            canLoad = { true },
            persona = { "" },
            debug = { false },
            cache = cache,
        )

        runBlocking { model.reply("", emptyList(), "one") }
        // Quick foreground return within idle timeout with unchanged file keeps weights resident.
        now.addAndGet(10_000_000_000L)
        cache.reconcile()
        assertEquals(ModelPack.Small, cache.residentPack())

        // Returning after idle timeout evicts even if no timer ran during Doze/background.
        now.addAndGet(60_000_000_000L)
        cache.reconcile()
        assertNull(cache.residentPack())
        assertEquals(EvictReason.IDLE_TIMEOUT, evictions.last().second)

        // Reload and delete file while backgrounded: return reconciles and evicts.
        runBlocking { model.reply("", emptyList(), "two") }
        assertTrue(ModelPack.Small.file(dir).delete())
        cache.reconcile()
        assertNull(cache.residentPack())
        assertEquals(EvictReason.PACK_REMOVED, evictions.last().second)
    }

    @Test fun replacingFileAtSamePathInvalidatesCachedWeightsAndForcesReload() = withTempDir { dir ->
        createPackFile(dir, ModelPack.Small, fillByte = 1)
        val runner = FakeNativeRunner()
        val evictions = mutableListOf<Pair<ModelPack?, EvictReason>>()
        val cache = LocalModelCache(
            executor = Executor { it.run() },
            runner = runner,
            onEvict = { p, r -> evictions.add(p to r) },
        )
        val model = LocalModel(
            pack = ModelPack.Small,
            directory = { dir },
            canLoad = { true },
            persona = { "" },
            debug = { false },
            cache = cache,
        )

        runBlocking { model.reply("", emptyList(), "first") }
        replacePackFile(dir, ModelPack.Small, fillByte = 2)
        runBlocking { model.reply("", emptyList(), "second") }

        assertEquals(2, runner.loadCount)
        assertEquals(0, runner.reuseCount)
        assertEquals(1, runner.releaseCount)
        assertEquals(listOf(ModelPack.Small to EvictReason.PACK_REPLACED), evictions)
    }

    @Test fun failedReloadClearsResidentStateAndNextAttemptLoadsFresh() = withTempDir { dir ->
        createPackFile(dir, ModelPack.Small, fillByte = 1)
        val shouldFail = AtomicBoolean(false)
        val runner = FakeNativeRunner(failLoadWhen = { shouldFail.get() })
        val timings = mutableListOf<LocalTiming>()
        val cache = LocalModelCache(executor = Executor { it.run() }, runner = runner)
        val model = LocalModel(
            pack = ModelPack.Small,
            directory = { dir },
            canLoad = { true },
            persona = { "" },
            debug = { true },
            record = { timings.add(it) },
            cache = cache,
        )

        runBlocking { model.reply("", emptyList(), "ok-1") }
        assertEquals(ModelPack.Small, cache.residentPack())

        // Replace file and simulate load failure on reload.
        replacePackFile(dir, ModelPack.Small, fillByte = 2)
        shouldFail.set(true)
        assertThrows(ReplyFailure::class.java) { runBlocking { model.reply("", emptyList(), "fail") } }
        assertNull(cache.residentPack())
        assertEquals(false, timings.last().native.modelReused)
        assertEquals(false, timings.last().native.modelResident)
        assertEquals(LocalOutcome.FAILED, timings.last().outcome)

        // Recovery attempt must do a fresh load, never claiming reuse.
        shouldFail.set(false)
        runBlocking { model.reply("", emptyList(), "recovered") }
        assertEquals(ModelPack.Small, cache.residentPack())
        assertEquals(false, timings.last().native.modelReused)
        assertEquals(true, timings.last().native.modelResident)
        assertEquals(3, runner.loadCount)
        assertEquals(0, runner.reuseCount)
    }

    @Test fun cancellationAndConcurrentRemovalNeverReleaseDuringActiveDecode() = withTempDir { dir ->
        val packFile = createPackFile(dir, ModelPack.Small)
        val worker = Executors.newSingleThreadExecutor()
        try {
            val started = CompletableDeferred<Unit>()
            val allowFinish = CountDownLatch(1)
            val runner = FakeNativeRunner(replyFor = { _, _, cancelled, sink ->
                started.complete(Unit)
                allowFinish.await(3, TimeUnit.SECONDS)
                sink?.accept("partial".encodeToByteArray())
                if (cancelled.get()) null else "done".encodeToByteArray()
            })
            val cache = LocalModelCache(executor = worker, runner = runner)
            val model = LocalModel(
                pack = ModelPack.Small,
                directory = { dir },
                canLoad = { true },
                persona = { "" },
                debug = { false },
                cache = cache,
            )

            runBlocking {
                withTimeout(5000) {
                    val job = launch {
                        runCatching { model.reply("", emptyList(), "long-turn") }
                    }
                    started.await()
                    // Cancel request, evict pack, and unlink file concurrently while decode is active.
                    job.cancel()
                    cache.evictPack(ModelPack.Small, EvictReason.PACK_REMOVED)
                    assertTrue(packFile.delete())
                    assertEquals(0, runner.releaseCount)
                    allowFinish.countDown()
                    job.join()

                    // Wait for any queued tasks on the serialized worker to drain.
                    val drained = CompletableDeferred<Unit>()
                    worker.execute { drained.complete(Unit) }
                    drained.await()

                    assertFalse(runner.releasedDuringActiveDecode)
                    assertEquals(1, runner.maxConcurrent)
                    assertTrue(runner.releaseCount >= 1)
                    assertNull(cache.residentPack())
                    val failure = runCatching { model.reply("", emptyList(), "after-removal") }.exceptionOrNull()
                    assertTrue(failure is ReplyFailure)
                }
            }
        } finally {
            worker.shutdownNow()
        }
    }

    @Test fun crossTopicSwitchReusesWeightsWithoutLeakingPromptNoteOrHistory() = withTempDir { dir ->
        createPackFile(dir, ModelPack.Small)
        val runner = FakeNativeRunner()
        val cache = LocalModelCache(executor = Executor { it.run() }, runner = runner)
        val model = LocalModel(
            pack = ModelPack.Small,
            directory = { dir },
            canLoad = { true },
            persona = { "BRIEF" },
            debug = { false },
            cache = cache,
        )

        runBlocking {
            coroutineScope {
                val chat = Conversation(this) { error("No cloud") }
                chat.newTopic("Pitch")
                chat.saveNote("TOPIC-A-SECRET-NOTE")
                chat.useLocal(ModelPack.Small, model)
                chat.edit("TOPIC-A-QUESTION")
                chat.send()
                withTimeout(3000) { chat.state.first { !it.pending } }
                assertEquals(1, chat.state.value.turns.size)

                chat.newTopic("Dinner")
                chat.edit("TOPIC-B-QUESTION")
                chat.send()
                withTimeout(3000) { chat.state.first { !it.pending } }
                assertEquals(1, chat.state.value.turns.size)
            }
        }

        assertEquals(1, runner.loadCount)
        assertEquals(1, runner.reuseCount)
        assertEquals(2, runner.inputs.size)
        assertTrue(runner.inputs[0].contains("TOPIC-A-SECRET-NOTE"))
        assertTrue(runner.inputs[0].contains("TOPIC-A-QUESTION"))
        assertTrue(runner.inputs[1].contains("TOPIC-B-QUESTION"))
        assertFalse(runner.inputs[1].contains("TOPIC-A-SECRET-NOTE"))
        assertFalse(runner.inputs[1].contains("TOPIC-A-QUESTION"))
    }

    @Test fun emptyOutputRetryReusesWeightsAndAbortsWhenEvictedMidCall() = withTempDir { dir ->
        createPackFile(dir, ModelPack.Small)
        val queue = ArrayDeque<Runnable>()
        val queuedExecutor = Executor { queue.addLast(it) }
        fun drain() {
            while (queue.isNotEmpty()) queue.removeFirst().run()
        }
        var calls = 0
        lateinit var cache: LocalModelCache
        val runner = FakeNativeRunner(replyFor = { _, _, _, _ ->
            calls++
            if (calls == 1) {
                cache.evict(EvictReason.MEMORY_PRESSURE)
                ByteArray(0)
            } else {
                "should-not-run".encodeToByteArray()
            }
        })
        cache = LocalModelCache(executor = queuedExecutor, runner = runner)
        val model = LocalModel(
            pack = ModelPack.Small,
            directory = { dir },
            canLoad = { true },
            persona = { "" },
            debug = { false },
            cache = cache,
        )

        runBlocking {
            val pending = launch {
                val failure = runCatching {
                    model.reply("", listOf(Turn("old", "reply")), "new")
                }.exceptionOrNull()
                assertTrue(failure is ReplyFailure)
            }
            yield()
            drain()
            pending.join()
        }
        assertEquals(1, calls)
        assertFalse(runner.releasedDuringActiveDecode)
        assertNull(cache.residentPack())
    }

    @Test fun emptyOutputRetryReusesWeightsOnSecondAttempt() = withTempDir { dir ->
        createPackFile(dir, ModelPack.Small)
        var calls = 0
        val runner = FakeNativeRunner(replyFor = { _, _, _, _ ->
            calls++
            if (calls == 1) ByteArray(0) else "recovered".encodeToByteArray()
        })
        val timings = mutableListOf<LocalTiming>()
        val cache = LocalModelCache(executor = Executor { it.run() }, runner = runner)
        val model = LocalModel(
            pack = ModelPack.Small,
            directory = { dir },
            canLoad = { true },
            persona = { "" },
            debug = { true },
            record = { timings.add(it) },
            cache = cache,
        )

        runBlocking {
            assertEquals("recovered", model.reply("", listOf(Turn("old", "reply")), "new"))
        }
        assertEquals(1, runner.loadCount)
        assertEquals(1, runner.reuseCount)
        assertEquals(2, timings.size)
        assertEquals(false, timings[0].native.modelReused)
        assertEquals(true, timings[1].native.modelReused)
        assertEquals(LocalOutcome.EMPTY, timings[0].outcome)
        assertEquals(LocalOutcome.COMPLETED, timings[1].outcome)
    }

    @Test fun disableEvictsLocalModelAndDoesNotFailForNonLocalGenerator() = withTempDir { dir ->
        createPackFile(dir, ModelPack.Small)
        val runner = FakeNativeRunner()
        val evictions = mutableListOf<Pair<ModelPack?, EvictReason>>()
        val cache = LocalModelCache(
            executor = Executor { it.run() },
            runner = runner,
            onEvict = { p, r -> evictions.add(p to r) },
        )
        val model = LocalModel(
            pack = ModelPack.Small,
            directory = { dir },
            canLoad = { true },
            persona = { "" },
            debug = { false },
            cache = cache,
        )

        runBlocking {
            coroutineScope {
                val chat = Conversation(this) { Generator { _, _, _ -> "cloud" } }
                chat.useLocal(ModelPack.Small, model)
                chat.edit("local")
                chat.send()
                withTimeout(3000) { chat.state.first { !it.pending } }
                assertEquals(ModelPack.Small, cache.residentPack())
                chat.disable()
                assertNull(cache.residentPack())
                assertEquals(listOf(ModelPack.Small to EvictReason.PROVIDER_CHANGED), evictions)
                chat.enable("1234567890")
                chat.disable()
            }
        }
    }
}
