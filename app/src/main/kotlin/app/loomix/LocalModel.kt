package app.loomix

import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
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

internal object NativeCpu {
    init { System.loadLibrary("loomix") }
    external fun generate(path: ByteArray, input: ByteArray, cancelled: AtomicBoolean): ByteArray?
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

internal class LocalModel(private val pack: ModelPack, private val access: DeviceAccess) : Generator {
    companion object {
        private val worker = Executors.newSingleThreadExecutor()
    }

    override suspend fun reply(name: String, history: List<Turn>, question: String): String =
        suspendCancellableCoroutine { result ->
            val cancelled = AtomicBoolean()
            result.invokeOnCancellation { cancelled.set(true) }
            worker.execute {
                if (!result.isActive) return@execute
                val response = try {
                    if (!access.canLoad(pack)) {
                        result.resumeWithException(ReplyFailure("Not enough memory for this pack. Close other apps or choose a smaller model."))
                        return@execute
                    }
                    val file = pack.file(access.directory)
                    if (file.length() != pack.bytes) null else {
                        val persona = access.persona()
                        fun generate(turns: List<Turn>) = NativeCpu.generate(
                            file.absolutePath.encodeToByteArray(),
                            localInput(persona, name, turns, question).encodeToByteArray(), cancelled,
                        )
                        val output = generate(history)
                        if (output != null && output.isEmpty() && history.isNotEmpty() && result.isActive)
                            generate(emptyList()) else output
                    }
                } catch (_: IOException) {
                    null
                } catch (_: LinkageError) {
                    null
                }
                if (!result.isActive) return@execute
                val text = response?.decodeToString()?.trim()
                when {
                    text == null -> result.resumeWithException(ReplyFailure("Local model unavailable. Check the installed pack."))
                    text.isEmpty() -> result.resumeWithException(ReplyFailure("No local reply. Try a shorter message."))
                    else -> result.resume(text)
                }
            }
        }
}
