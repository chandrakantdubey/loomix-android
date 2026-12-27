package app.loomix

import android.util.Log
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.concurrent.Executor
import java.util.concurrent.Executors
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

    // Leave the system's low-memory reserve and room for the context and scratch buffers.
    internal fun fits(available: Long, reserve: Long) = available - reserve >= bytes + 192L * 1024 * 1024

    fun file(directory: File) = File(directory, "${name.lowercase()}.gguf")
}

internal enum class LocalOutcome {
    COMPLETED,
    EMPTY,
    CANCELLED,
    REJECTED_MEMORY,
    PACK_UNAVAILABLE,
    FAILED,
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
        const val METRIC_COUNT = 10

        fun emptyArray(): LongArray = LongArray(METRIC_COUNT) { -1L }

        fun fromArray(values: LongArray): NativeTiming {
            require(values.size >= METRIC_COUNT) { "Timing buffer must have at least $METRIC_COUNT entries." }
            fun optionalLong(index: Int): Long? = values[index].takeIf { it >= 0L }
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
        return buildString {
            append("pack=").append(pack)
            append(" attempt=").append(attempt)
            append(" retry_no_history=").append(retriedWithoutHistory)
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

internal fun interface TokenSink {
    fun accept(piece: ByteArray)
}

internal fun interface NativeRunner {
    fun generate(path: ByteArray, input: ByteArray, cancelled: AtomicBoolean, timings: LongArray?, sink: TokenSink?): ByteArray?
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
    private val runner: NativeRunner = NativeCpu,
    private val record: (LocalTiming) -> Unit = ::logLocalTiming,
) : Generator {
    constructor(pack: ModelPack, access: DeviceAccess, quick: Boolean = false) : this(
        pack = pack,
        directory = { access.directory },
        canLoad = access::canLoad,
        persona = { if (quick) QUICK_STYLE else access.persona() },
        debug = { access.debug },
    )

    companion object {
        internal const val QUICK_STYLE = "Be warm, brief and honest. Challenge weak assumptions respectfully. Reply in the user's language."
        private val worker = Executors.newSingleThreadExecutor()
    }

    override suspend fun reply(name: String, history: List<Turn>, question: String): String =
        generate(name, history, question, null)

    override fun chunks(name: String, history: List<Turn>, question: String): Flow<String> = channelFlow {
        val stream = LocalTextStream { trySendBlocking(it) }
        val answer = generate(name, history, question, stream)
        // Flush any final bytes held back by the UTF-8 decoder.
        if (answer.length > stream.emitted) send(answer.substring(stream.emitted))
    }

    private suspend fun generate(
        name: String, history: List<Turn>, question: String, stream: LocalTextStream?,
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
            executor.execute {
                val dequeuedAt = if (debugTiming) clock() else 0L
                val queueDelayNs = if (debugTiming) (dequeuedAt - enqueuedAt).coerceAtLeast(0L) else 0L
                if (!result.isActive) {
                    emitTiming(
                        attempt = 1,
                        retried = false,
                        queueDelayNs = queueDelayNs,
                        startedAt = enqueuedAt,
                        native = NativeTiming(),
                        outcome = LocalOutcome.CANCELLED,
                        wasCancelled = true,
                    )
                    return@execute
                }
                var response: ByteArray?
                var attempt = 1
                var retried = false
                var attemptStart = enqueuedAt
                var attemptQueueDelay = queueDelayNs
                var nativeTiming = NativeTiming()
                var outcome = LocalOutcome.FAILED
                try {
                    if (!canLoad(pack)) {
                        outcome = LocalOutcome.REJECTED_MEMORY
                        emitTiming(1, false, queueDelayNs, enqueuedAt, NativeTiming(), outcome, cancelled.get())
                        result.resumeWithException(ReplyFailure("Not enough memory for this pack. Close other apps or choose a smaller model."))
                        return@execute
                    }
                    val file = pack.file(directory())
                    if (file.length() != pack.bytes) {
                        outcome = LocalOutcome.PACK_UNAVAILABLE
                        response = null
                    } else {
                        val systemPersona = persona()
                        fun invoke(turns: List<Turn>, buffer: LongArray?) = runner.generate(
                            file.absolutePath.encodeToByteArray(),
                            localInput(systemPersona, name, turns, question).encodeToByteArray(),
                            cancelled,
                            buffer,
                            stream,
                        )
                        val firstBuffer = if (debugTiming) NativeTiming.emptyArray() else null
                        val firstOutput = invoke(history, firstBuffer)
                        nativeTiming = firstBuffer?.let(NativeTiming::fromArray) ?: NativeTiming()
                        if (firstOutput != null && firstOutput.isEmpty() && (stream?.emitted ?: 0) == 0 &&
                            history.isNotEmpty() && result.isActive && !cancelled.get()) {
                            emitTiming(
                                attempt = 1,
                                retried = false,
                                queueDelayNs = queueDelayNs,
                                startedAt = enqueuedAt,
                                native = nativeTiming,
                                outcome = LocalOutcome.EMPTY,
                                wasCancelled = false,
                            )
                            attempt = 2
                            retried = true
                            attemptStart = if (debugTiming) clock() else 0L
                            attemptQueueDelay = 0L
                            val secondBuffer = if (debugTiming) NativeTiming.emptyArray() else null
                            response = invoke(emptyList(), secondBuffer)
                            nativeTiming = secondBuffer?.let(NativeTiming::fromArray) ?: NativeTiming()
                        } else {
                            response = firstOutput
                        }
                    }
                } catch (_: IOException) {
                    response = null
                    outcome = LocalOutcome.FAILED
                } catch (_: LinkageError) {
                    response = null
                    outcome = LocalOutcome.FAILED
                }
                val wasCancelled = cancelled.get() || !result.isActive || nativeTiming.cancelled
                val text = if (wasCancelled) null else response?.decodeToString()?.trim()
                val finalOutcome = when {
                    wasCancelled -> LocalOutcome.CANCELLED
                    outcome == LocalOutcome.PACK_UNAVAILABLE -> LocalOutcome.PACK_UNAVAILABLE
                    text == null -> LocalOutcome.FAILED
                    text.isEmpty() -> LocalOutcome.EMPTY
                    else -> LocalOutcome.COMPLETED
                }
                emitTiming(
                    attempt = attempt,
                    retried = retried,
                    queueDelayNs = attemptQueueDelay,
                    startedAt = attemptStart,
                    native = nativeTiming,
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
