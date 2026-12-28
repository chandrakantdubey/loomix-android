package app.loomix

import android.util.Log
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes
import java.util.EnumMap
import java.util.Locale
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.suspendCancellableCoroutine

enum class ModelPack(val label: String, val bytes: Long, internal val checksum: String) {
    Small("Qwen 0.5B", 491400032,
        "74a4da8c9fdbcd15bd1f6d01d621410d31c6fc00986f5eb687824e7b93d7a9db"),
    Large("Qwen 1.5B", 1117320736,
        "6a1a2eb6d15622bf3c96857206351ba97e1af16c30d7a74ee38970e434e9407e");

    internal fun supportedBy(process64: Boolean) = this == Small || process64

    // Leave the system's low-memory reserve and room for per-request context and scratch buffers.
    // Avoid double-counting weights that are already resident in native memory.
    internal fun fits(available: Long, reserve: Long, resident: Boolean = false) =
        available - reserve >= if (resident) CONTEXT_HEADROOM_BYTES else bytes + CONTEXT_HEADROOM_BYTES

    fun file(directory: File) = File(directory, "${name.lowercase()}.gguf")

    internal companion object {
        internal const val CONTEXT_HEADROOM_BYTES = 192L * 1024 * 1024
    }
}

internal enum class LocalOutcome {
    COMPLETED,
    EMPTY,
    CANCELLED,
    REJECTED_MEMORY,
    PACK_UNAVAILABLE,
    FAILED,
}

internal enum class EvictReason(val label: String) {
    IDLE_TIMEOUT("idle_timeout"),
    MEMORY_PRESSURE("memory_pressure"),
    LOW_MEMORY("low_memory"),
    BACKGROUND("background"),
    PACK_SWITCHED("pack_switched"),
    PACK_REPLACED("pack_replaced"),
    PACK_REMOVED("pack_removed"),
    PROVIDER_CHANGED("provider_changed"),
    LIFECYCLE_CLEARED("lifecycle_cleared"),
    FAILED("failed"),
    INVALIDATED("invalidated"),
    MANUAL("manual"),
}

// Android ComponentCallbacks2 trim levels kept as raw ints so JVM tests stay framework-free.
private const val TRIM_RUNNING_LOW = 10 // ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW
private const val TRIM_UI_HIDDEN = 20 // ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN

internal fun trimEvictReason(level: Int): EvictReason? = when {
    level == TRIM_UI_HIDDEN -> EvictReason.BACKGROUND
    level >= TRIM_RUNNING_LOW -> EvictReason.MEMORY_PRESSURE
    else -> null
}

internal data class NativeTiming(
    val loadNs: Long? = null,
    val tokenizeNs: Long? = null,
    val contextInitNs: Long? = null,
    val promptEvalNs: Long? = null,
    val firstDecodedTokenNs: Long? = null,
    val totalNs: Long? = null,
    val promptTokens: Int? = null,
    val generatedTokens: Int? = null,
    val cancelled: Boolean = false,
    val completed: Boolean = false,
    val modelReused: Boolean? = null,
    val modelResident: Boolean? = null,
) {
    companion object {
        const val LOAD_NS = 0
        const val TOKENIZE_NS = 1
        const val CONTEXT_INIT_NS = 2
        const val PROMPT_EVAL_NS = 3
        const val FIRST_TOKEN_NS = 4
        const val NATIVE_TOTAL_NS = 5
        const val PROMPT_TOKENS = 6
        const val GENERATED_TOKENS = 7
        const val NATIVE_CANCELLED = 8
        const val NATIVE_COMPLETED = 9
        const val MODEL_REUSED = 10
        const val MODEL_RESIDENT = 11
        const val METRIC_COUNT = 12

        fun emptyArray(): LongArray = LongArray(METRIC_COUNT) { -1L }

        fun fromArray(values: LongArray): NativeTiming {
            require(values.size >= METRIC_COUNT) { "Timing buffer must have at least $METRIC_COUNT entries." }
            fun optionalLong(index: Int): Long? = values[index].takeIf { it >= 0L }
            fun optionalBool(index: Int): Boolean? = when (values[index]) {
                1L -> true
                0L -> false
                else -> null
            }
            return NativeTiming(
                loadNs = optionalLong(LOAD_NS),
                tokenizeNs = optionalLong(TOKENIZE_NS),
                contextInitNs = optionalLong(CONTEXT_INIT_NS),
                promptEvalNs = optionalLong(PROMPT_EVAL_NS),
                firstDecodedTokenNs = optionalLong(FIRST_TOKEN_NS),
                totalNs = optionalLong(NATIVE_TOTAL_NS),
                promptTokens = optionalLong(PROMPT_TOKENS)?.toInt(),
                generatedTokens = optionalLong(GENERATED_TOKENS)?.toInt(),
                cancelled = values[NATIVE_CANCELLED] == 1L,
                completed = values[NATIVE_COMPLETED] == 1L,
                modelReused = optionalBool(MODEL_REUSED),
                modelResident = optionalBool(MODEL_RESIDENT),
            )
        }
    }
}

// Durations belong to separate monotonic clock domains:
// - jvm_* fields use the JVM clock (System.nanoTime()).
// - native_* fields use the C++ clock (std::chrono::steady_clock).
// firstDecodedTokenNs measures native time to the first decoded token, not first visible UI text.
internal data class LocalTiming(
    val pack: String,
    val attempt: Int,
    val retriedWithoutHistory: Boolean,
    val queueDelayNs: Long,
    val callElapsedNs: Long,
    val native: NativeTiming,
    val outcome: LocalOutcome,
    val cancelled: Boolean,
) {
    // Strictly content-free: never includes prompt text, history, persona, file path, or output bytes.
    fun summary(): String {
        fun ms(ns: Long?) = if (ns == null) "na" else String.format(Locale.US, "%.2fms", ns / 1_000_000.0)
        fun count(value: Int?) = value?.toString() ?: "na"
        fun flag(value: Boolean?) = value?.toString() ?: "na"
        return buildString {
            append("pack=").append(pack)
            append(" attempt=").append(attempt)
            append(" retry_no_history=").append(retriedWithoutHistory)
            append(" model_reused=").append(flag(native.modelReused))
            append(" model_resident=").append(flag(native.modelResident))
            append(" outcome=").append(outcome.name.lowercase(Locale.US))
            append(" cancelled=").append(cancelled)
            append(" jvm_queue=").append(ms(queueDelayNs))
            append(" jvm_elapsed=").append(ms(callElapsedNs))
            append(" native_load=").append(ms(native.loadNs))
            append(" native_tokenize=").append(ms(native.tokenizeNs))
            append(" native_ctx=").append(ms(native.contextInitNs))
            append(" native_prompt_eval=").append(ms(native.promptEvalNs))
            append(" native_first_decoded_token=").append(ms(native.firstDecodedTokenNs))
            append(" native_total=").append(ms(native.totalNs))
            append(" prompt_tokens=").append(count(native.promptTokens))
            append(" generated_tokens=").append(count(native.generatedTokens))
            append(" native_completed=").append(native.completed)
            append(" native_cancelled=").append(native.cancelled)
        }
    }
}

private fun logLocalTiming(timing: LocalTiming) {
    Log.d("LocalModel", timing.summary())
}

// Strictly content-free eviction event for physical device checks.
private fun logLocalEviction(pack: ModelPack?, reason: EvictReason) {
    Log.d("LocalModel", "event=evict pack=${pack?.name ?: "none"} reason=${reason.label}")
}

internal fun interface TokenSink {
    fun accept(piece: ByteArray)
}

internal fun interface NativeRunner {
    fun generate(
        path: ByteArray,
        input: ByteArray,
        cancelled: AtomicBoolean,
        timings: LongArray?,
        sink: TokenSink?,
    ): ByteArray?

    fun release() {}
}

internal object NativeCpu : NativeRunner {
    init { System.loadLibrary("loomix") }
    external override fun generate(
        path: ByteArray,
        input: ByteArray,
        cancelled: AtomicBoolean,
        timings: LongArray?,
        sink: TokenSink?,
    ): ByteArray?

    external override fun release()
}

// Defers loading libloomix.so until generation or release of a previously loaded model is needed.
private object LazyNativeRunner : NativeRunner {
    override fun generate(
        path: ByteArray,
        input: ByteArray,
        cancelled: AtomicBoolean,
        timings: LongArray?,
        sink: TokenSink?,
    ): ByteArray? = NativeCpu.generate(path, input, cancelled, timings, sink)

    override fun release() {
        try {
            NativeCpu.release()
        } catch (_: LinkageError) {
            // No native model to release if the library could not be loaded.
        }
    }
}

internal data class FileFingerprint(
    val canonicalPath: String,
    val length: Long,
    val modifiedEpochSecond: Long,
    val modifiedNano: Int,
    val fileKey: String?,
) {
    companion object {
        fun of(file: File): FileFingerprint? {
            if (!file.isFile) return null
            return try {
                val attrs = Files.readAttributes(file.toPath(), BasicFileAttributes::class.java)
                if (!attrs.isRegularFile) return null
                val modified = attrs.lastModifiedTime().toInstant()
                FileFingerprint(
                    canonicalPath = file.canonicalPath,
                    length = attrs.size(),
                    modifiedEpochSecond = modified.epochSecond,
                    modifiedNano = modified.nano,
                    fileKey = attrs.fileKey()?.toString(),
                )
            } catch (_: IOException) {
                null
            }
        }
    }
}

internal fun interface IdleScheduler {
    fun schedule(delayNs: Long, task: () -> Unit): () -> Unit
}

private object DaemonIdleScheduler : IdleScheduler {
    private val executor: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { task ->
        Thread(task, "loomix-model-idle").apply { isDaemon = true }
    }

    override fun schedule(delayNs: Long, task: () -> Unit): () -> Unit {
        val future = executor.schedule(task, delayNs, TimeUnit.NANOSECONDS)
        return { future.cancel(false) }
    }
}

// Owns at most one resident model at a time on a serialized worker executor.
// Never releases native memory during an active decode. Never stores prompts,
// conversation history, tokens, or KV state.
internal class LocalModelCache(
    val executor: Executor,
    private val runner: NativeRunner,
    private val idleClock: () -> Long = System::nanoTime,
    private val scheduler: IdleScheduler? = null,
    private val idleTimeoutNs: Long = DEFAULT_IDLE_TIMEOUT_NS,
    private val onEvict: (ModelPack?, EvictReason) -> Unit = { _, _ -> },
) {
    companion object {
        internal const val DEFAULT_IDLE_TIMEOUT_NS = 120L * 1_000_000_000L
    }

    internal data class AttemptResult(
        val response: ByteArray?,
        val nativeTiming: NativeTiming,
        val outcome: LocalOutcome,
        val epochChanged: Boolean,
    )

    private data class ResidentModel(
        val pack: ModelPack,
        val fingerprint: FileFingerprint,
        val loadedGlobalEpoch: Long,
        val loadedPackEpoch: Long,
        val lastUsedAtNs: Long,
        val useSequence: Long,
    )

    private val stateLock = Any()
    private var resident: ResidentModel? = null
    private var everLoaded = false
    private var active = false
    private var activePack: ModelPack? = null
    private var globalEpoch = 0L
    private val packEpochs = EnumMap<ModelPack, Long>(ModelPack::class.java)
    private var useSequence = 0L
    private var idleCancel: (() -> Unit)? = null

    internal fun residentPack(): ModelPack? = synchronized(stateLock) { resident?.pack }

    private fun packEpochLocked(pack: ModelPack): Long = packEpochs[pack] ?: 0L

    private fun cancelIdleLocked() {
        idleCancel?.invoke()
        idleCancel = null
    }

    private fun scheduleIdleLocked(expectedSequence: Long) {
        cancelIdleLocked()
        val s = scheduler ?: return
        if (idleTimeoutNs <= 0L) return
        idleCancel = s.schedule(idleTimeoutNs) {
            executor.execute { evictIfIdle(expectedSequence) }
        }
    }

    private fun evictIfIdle(expectedSequence: Long) {
        val expired = synchronized(stateLock) {
            val current = resident ?: return
            current.useSequence == expectedSequence &&
                (idleClock() - current.lastUsedAtNs) >= idleTimeoutNs
        }
        if (expired) releaseNow(EvictReason.IDLE_TIMEOUT)
    }

    // Schedules safe eviction behind any active decode without blocking the caller.
    fun evict(reason: EvictReason) {
        val targetGlobalEpoch: Long
        val shouldEnqueue: Boolean
        synchronized(stateLock) {
            targetGlobalEpoch = ++globalEpoch
            cancelIdleLocked()
            shouldEnqueue = resident != null || active || everLoaded
        }
        if (!shouldEnqueue) return
        executor.execute {
            releaseIf(pack = null, targetGlobalEpoch = targetGlobalEpoch, targetPackEpoch = 0L, reason = reason)
        }
    }

    // Schedules safe eviction for one pack only, leaving a different active/resident pack untouched.
    fun evictPack(pack: ModelPack, reason: EvictReason) {
        val targetPackEpoch: Long
        val shouldEnqueue: Boolean
        synchronized(stateLock) {
            targetPackEpoch = packEpochLocked(pack) + 1L
            packEpochs[pack] = targetPackEpoch
            val relevant = resident?.pack == pack || activePack == pack
            if (relevant) cancelIdleLocked()
            shouldEnqueue = relevant
        }
        if (!shouldEnqueue) return
        executor.execute {
            releaseIf(pack = pack, targetGlobalEpoch = 0L, targetPackEpoch = targetPackEpoch, reason = reason)
        }
    }

    // Checks idle timeout and file validity on the serialized worker (e.g. after returning from background).
    fun reconcile() {
        val shouldEnqueue = synchronized(stateLock) { resident != null || everLoaded }
        if (!shouldEnqueue) return
        executor.execute {
            val snapshot = synchronized(stateLock) { resident }
            if (snapshot == null) {
                releaseIf(pack = null, targetGlobalEpoch = Long.MAX_VALUE, targetPackEpoch = 0L, reason = EvictReason.INVALIDATED)
                return@execute
            }
            if (idleTimeoutNs > 0L && (idleClock() - snapshot.lastUsedAtNs) >= idleTimeoutNs) {
                releaseNow(EvictReason.IDLE_TIMEOUT)
                return@execute
            }
            val currentFingerprint = FileFingerprint.of(File(snapshot.fingerprint.canonicalPath))
            when {
                currentFingerprint == null -> releaseNow(EvictReason.PACK_REMOVED)
                currentFingerprint != snapshot.fingerprint -> releaseNow(EvictReason.PACK_REPLACED)
            }
        }
    }

    private fun releaseIf(
        pack: ModelPack?,
        targetGlobalEpoch: Long,
        targetPackEpoch: Long,
        reason: EvictReason,
    ) {
        val (shouldRelease, releasedPack) = synchronized(stateLock) {
            if (active) return@synchronized false to null
            val current = resident
            if (current == null) {
                if (everLoaded) {
                    everLoaded = false
                    cancelIdleLocked()
                    true to null
                } else {
                    false to null
                }
            } else {
                val matches = if (pack != null) {
                    current.pack == pack && current.loadedPackEpoch < targetPackEpoch
                } else {
                    current.loadedGlobalEpoch < targetGlobalEpoch
                }
                if (matches) {
                    resident = null
                    everLoaded = false
                    cancelIdleLocked()
                    true to current.pack
                } else {
                    false to null
                }
            }
        }
        if (shouldRelease) {
            runner.release()
            if (releasedPack != null) onEvict(releasedPack, reason)
        }
    }

    private fun releaseNow(reason: EvictReason) {
        val (shouldRelease, releasedPack) = synchronized(stateLock) {
            val oldPack = resident?.pack
            val needed = resident != null || everLoaded
            resident = null
            everLoaded = false
            cancelIdleLocked()
            needed to oldPack
        }
        if (shouldRelease) {
            runner.release()
            if (releasedPack != null) onEvict(releasedPack, reason)
        }
    }

    // Must be called only on the serialized worker executor.
    internal fun runAttempt(
        pack: ModelPack,
        file: File,
        canLoadWithResident: (ModelPack, Boolean) -> Boolean,
        input: ByteArray,
        cancelled: AtomicBoolean,
        debugTiming: Boolean,
        stream: LocalTextStream?,
        isActive: () -> Boolean,
    ): AttemptResult {
        val now = idleClock()
        val (snapshot, startedGlobalEpoch, startedPackEpoch) = synchronized(stateLock) {
            active = true
            activePack = pack
            cancelIdleLocked()
            Triple(resident, globalEpoch, packEpochLocked(pack))
        }
        try {
            val fingerprint = FileFingerprint.of(file)
            var reusable = false
            if (snapshot != null) {
                val idleExpired = idleTimeoutNs > 0L && (now - snapshot.lastUsedAtNs) >= idleTimeoutNs
                val epochFresh = snapshot.loadedGlobalEpoch == startedGlobalEpoch &&
                    snapshot.loadedPackEpoch == startedPackEpoch
                val packMatches = snapshot.pack == pack
                val fileMatches = fingerprint != null && fingerprint.length == pack.bytes &&
                    snapshot.fingerprint == fingerprint
                if (packMatches && fileMatches && epochFresh && !idleExpired) {
                    reusable = true
                } else {
                    val reason = when {
                        !packMatches -> EvictReason.PACK_SWITCHED
                        fingerprint == null -> EvictReason.PACK_REMOVED
                        !fileMatches -> EvictReason.PACK_REPLACED
                        idleExpired -> EvictReason.IDLE_TIMEOUT
                        else -> EvictReason.INVALIDATED
                    }
                    // Release before checking available memory for a new model.
                    releaseNow(reason)
                }
            }

            if (!canLoadWithResident(pack, reusable)) {
                if (reusable) releaseNow(EvictReason.LOW_MEMORY)
                return AttemptResult(
                    response = null,
                    nativeTiming = NativeTiming(modelResident = false),
                    outcome = LocalOutcome.REJECTED_MEMORY,
                    epochChanged = false,
                )
            }

            if (fingerprint == null || fingerprint.length != pack.bytes) {
                if (reusable) releaseNow(EvictReason.PACK_REMOVED)
                return AttemptResult(
                    response = null,
                    nativeTiming = NativeTiming(modelResident = false),
                    outcome = LocalOutcome.PACK_UNAVAILABLE,
                    epochChanged = false,
                )
            }

            synchronized(stateLock) { everLoaded = true }
            val buffer = if (debugTiming) NativeTiming.emptyArray() else null
            var response: ByteArray? = null
            var threw = false
            var failedOutcome = LocalOutcome.FAILED
            try {
                response = runner.generate(
                    file.absolutePath.encodeToByteArray(),
                    input,
                    cancelled,
                    buffer,
                    stream,
                )
            } catch (_: IOException) {
                threw = true
                failedOutcome = LocalOutcome.FAILED
            } catch (_: LinkageError) {
                threw = true
                failedOutcome = LocalOutcome.FAILED
            }

            val nativeTiming = buffer?.let(NativeTiming::fromArray) ?: NativeTiming()
            val wasCancelled = cancelled.get() || !isActive() || nativeTiming.cancelled
            val nowResident = when {
                threw -> false
                nativeTiming.modelResident != null -> nativeTiming.modelResident
                response != null -> true
                wasCancelled && reusable -> true
                else -> false
            }
            val epochChanged = synchronized(stateLock) {
                globalEpoch != startedGlobalEpoch || packEpochLocked(pack) != startedPackEpoch
            }
            if (epochChanged) {
                releaseNow(EvictReason.INVALIDATED)
            } else if (!nowResident) {
                // Ensure native weights are dropped after any failed load/reload or context failure.
                releaseNow(EvictReason.FAILED)
            } else {
                synchronized(stateLock) {
                    val seq = ++useSequence
                    resident = ResidentModel(
                        pack = pack,
                        fingerprint = fingerprint,
                        loadedGlobalEpoch = startedGlobalEpoch,
                        loadedPackEpoch = startedPackEpoch,
                        lastUsedAtNs = idleClock(),
                        useSequence = seq,
                    )
                    scheduleIdleLocked(seq)
                }
            }
            val effectiveTiming = if (debugTiming && (epochChanged || nativeTiming.modelResident == null)) {
                nativeTiming.copy(modelResident = !epochChanged && nowResident)
            } else {
                nativeTiming
            }
            val outcome = if (threw) failedOutcome else LocalOutcome.FAILED
            return AttemptResult(
                response = response,
                nativeTiming = effectiveTiming,
                outcome = outcome,
                epochChanged = epochChanged,
            )
        } finally {
            synchronized(stateLock) {
                active = false
                activePack = null
            }
        }
    }
}

internal fun localInput(persona: String, name: String, turns: List<Turn>, question: String) = buildString {
    fun message(role: String, text: String) {
        append("<|im_start|>$role\n")
        append(text.replace("<|", "< |"))
        append("<|im_end|>\n")
    }
    val identity = if (name.isBlank()) "" else "Companion name: $name"
    if (persona.isNotBlank() || identity.isNotEmpty()) message("system", "$persona\n$identity".trim())
    turns.takeLast(3).forEach {
        message("user", it.question)
        message("assistant", it.reply)
    }
    message("user", question)
    append("<|im_start|>assistant\n")
}

internal class LocalModel internal constructor(
    private val pack: ModelPack,
    private val directory: () -> File,
    private val canLoad: (ModelPack) -> Boolean,
    private val persona: () -> String,
    private val debug: () -> Boolean,
    private val executor: Executor = worker,
    private val clock: () -> Long = System::nanoTime,
    private val runner: NativeRunner = LazyNativeRunner,
    private val record: (LocalTiming) -> Unit = ::logLocalTiming,
    private val canLoadWithResident: (ModelPack, Boolean) -> Boolean = { candidate, _ -> canLoad(candidate) },
    private val cache: LocalModelCache = LocalModelCache(
        executor = executor,
        runner = runner,
        onEvict = { evictedPack, reason -> if (debug()) logLocalEviction(evictedPack, reason) },
    ),
) : Generator {
    constructor(pack: ModelPack, access: DeviceAccess, quick: Boolean = false) : this(
        pack = pack,
        directory = { access.directory },
        canLoad = access::canLoad,
        persona = { if (quick) QUICK_STYLE else access.persona() },
        debug = { access.debug },
        canLoadWithResident = access::canLoad,
        cache = acquireSharedCache(access.debug),
    )

    companion object {
        internal const val QUICK_STYLE = "Be brief, warm, candid. Challenge assumptions. Match language."
        private val worker = Executors.newSingleThreadExecutor()
        @Volatile private var sharedCache: LocalModelCache? = null
        @Volatile private var sharedDebug = false
        private val sharedCacheLock = Any()

        private fun acquireSharedCache(debug: Boolean): LocalModelCache {
            if (debug) sharedDebug = true
            return sharedCache ?: synchronized(sharedCacheLock) {
                sharedCache ?: LocalModelCache(
                    executor = worker,
                    runner = LazyNativeRunner,
                    scheduler = DaemonIdleScheduler,
                    onEvict = { evictedPack, reason -> if (sharedDebug) logLocalEviction(evictedPack, reason) },
                ).also { sharedCache = it }
            }
        }

        internal fun evictAll(reason: EvictReason) {
            sharedCache?.evict(reason)
        }

        internal fun evictPack(pack: ModelPack, reason: EvictReason) {
            sharedCache?.evictPack(pack, reason)
        }

        internal fun onBackground() {
            sharedCache?.reconcile()
        }

        internal fun onForeground() {
            sharedCache?.reconcile()
        }
    }

    internal fun evict(reason: EvictReason) {
        cache.evict(reason)
    }

    override suspend fun reply(name: String, history: List<Turn>, question: String): String =
        generate(name, history, question, null)

    override fun chunks(name: String, history: List<Turn>, question: String) =
        streamReply(name, history, question, allowHistoryDrop = true)

    internal fun chunksWithRequiredHistory(name: String, history: List<Turn>, question: String) =
        streamReply(name, history, question, allowHistoryDrop = false)

    private fun streamReply(
        name: String, history: List<Turn>, question: String, allowHistoryDrop: Boolean,
    ): Flow<String> = channelFlow {
        val stream = LocalTextStream { trySendBlocking(it) }
        val answer = generate(name, history, question, stream, allowHistoryDrop)
        // Flush any final bytes held back by the UTF-8 decoder.
        if (answer.length > stream.emitted) send(answer.substring(stream.emitted))
    }

    private suspend fun generate(
        name: String, history: List<Turn>, question: String, stream: LocalTextStream?,
        allowHistoryDrop: Boolean = true,
    ): String =
        suspendCancellableCoroutine { result ->
            val cancelled = AtomicBoolean()
            result.invokeOnCancellation { cancelled.set(true) }
            val debugTiming = debug()
            val enqueuedAt = if (debugTiming) clock() else 0L
            fun emitTiming(
                attempt: Int,
                retried: Boolean,
                queueDelayNs: Long,
                startedAt: Long,
                native: NativeTiming,
                outcome: LocalOutcome,
                wasCancelled: Boolean,
            ) {
                if (!debugTiming) return
                val elapsed = (clock() - startedAt).coerceAtLeast(0L)
                record(
                    LocalTiming(
                        pack = pack.name,
                        attempt = attempt,
                        retriedWithoutHistory = retried,
                        queueDelayNs = queueDelayNs,
                        callElapsedNs = elapsed,
                        native = native,
                        outcome = outcome,
                        cancelled = wasCancelled,
                    ),
                )
            }
            cache.executor.execute {
                val dequeuedAt = if (debugTiming) clock() else 0L
                val queueDelayNs = if (debugTiming) (dequeuedAt - enqueuedAt).coerceAtLeast(0L) else 0L
                if (!result.isActive) {
                    emitTiming(
                        attempt = 1,
                        retried = false,
                        queueDelayNs = queueDelayNs,
                        startedAt = enqueuedAt,
                        native = NativeTiming(modelResident = cache.residentPack() != null),
                        outcome = LocalOutcome.CANCELLED,
                        wasCancelled = true,
                    )
                    return@execute
                }
                val file = pack.file(directory())
                val systemPersona = persona()
                val firstAttempt = cache.runAttempt(
                    pack = pack,
                    file = file,
                    canLoadWithResident = canLoadWithResident,
                    input = localInput(systemPersona, name, history, question).encodeToByteArray(),
                    cancelled = cancelled,
                    debugTiming = debugTiming,
                    stream = stream,
                    isActive = { result.isActive },
                )
                if (firstAttempt.outcome == LocalOutcome.REJECTED_MEMORY) {
                    emitTiming(
                        attempt = 1,
                        retried = false,
                        queueDelayNs = queueDelayNs,
                        startedAt = enqueuedAt,
                        native = firstAttempt.nativeTiming,
                        outcome = LocalOutcome.REJECTED_MEMORY,
                        wasCancelled = cancelled.get(),
                    )
                    if (result.isActive) {
                        result.resumeWithException(
                            ReplyFailure("Not enough memory for this pack. Close other apps or choose a smaller model."),
                        )
                    }
                    return@execute
                }

                var attempt = 1
                var retried = false
                var attemptStart = enqueuedAt
                var attemptQueueDelay = queueDelayNs
                var finalAttempt = firstAttempt

                if (allowHistoryDrop && firstAttempt.response != null && firstAttempt.response.isEmpty() &&
                    (stream?.emitted ?: 0) == 0 && history.isNotEmpty() &&
                    result.isActive && !cancelled.get() && !firstAttempt.epochChanged) {
                    emitTiming(
                        attempt = 1,
                        retried = false,
                        queueDelayNs = queueDelayNs,
                        startedAt = enqueuedAt,
                        native = firstAttempt.nativeTiming,
                        outcome = LocalOutcome.EMPTY,
                        wasCancelled = false,
                    )
                    attempt = 2
                    retried = true
                    attemptStart = if (debugTiming) clock() else 0L
                    attemptQueueDelay = 0L
                    finalAttempt = cache.runAttempt(
                        pack = pack,
                        file = file,
                        canLoadWithResident = canLoadWithResident,
                        input = localInput(systemPersona, name, emptyList(), question).encodeToByteArray(),
                        cancelled = cancelled,
                        debugTiming = debugTiming,
                        stream = stream,
                        isActive = { result.isActive },
                    )
                    if (finalAttempt.outcome == LocalOutcome.REJECTED_MEMORY) {
                        emitTiming(
                            attempt = attempt,
                            retried = retried,
                            queueDelayNs = attemptQueueDelay,
                            startedAt = attemptStart,
                            native = finalAttempt.nativeTiming,
                            outcome = LocalOutcome.REJECTED_MEMORY,
                            wasCancelled = cancelled.get(),
                        )
                        if (result.isActive) {
                            result.resumeWithException(
                                ReplyFailure("Not enough memory for this pack. Close other apps or choose a smaller model."),
                            )
                        }
                        return@execute
                    }
                }

                val wasCancelled = cancelled.get() || !result.isActive || finalAttempt.nativeTiming.cancelled
                val text = if (wasCancelled) null else finalAttempt.response?.decodeToString()?.trim()
                val finalOutcome = when {
                    wasCancelled -> LocalOutcome.CANCELLED
                    finalAttempt.outcome == LocalOutcome.PACK_UNAVAILABLE -> LocalOutcome.PACK_UNAVAILABLE
                    text == null -> LocalOutcome.FAILED
                    text.isEmpty() -> LocalOutcome.EMPTY
                    else -> LocalOutcome.COMPLETED
                }
                emitTiming(
                    attempt = attempt,
                    retried = retried,
                    queueDelayNs = attemptQueueDelay,
                    startedAt = attemptStart,
                    native = finalAttempt.nativeTiming,
                    outcome = finalOutcome,
                    wasCancelled = wasCancelled,
                )
                if (!result.isActive) return@execute
                when {
                    text == null -> result.resumeWithException(ReplyFailure("Local model unavailable. Check the installed pack."))
                    text.isEmpty() -> result.resumeWithException(ReplyFailure("No local reply. Try a shorter message."))
                    else -> result.resume(text)
                }
            }
        }
}
