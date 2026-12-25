package app.loomix

import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine

enum class ModelPack(val label: String, val bytes: Long) {
    Small("Qwen 0.5B", 491400032),
    Large("Qwen 1.5B", 1117320736);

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
