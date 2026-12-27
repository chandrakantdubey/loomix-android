package app.loomix

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import kotlinx.coroutines.*

internal fun copyVerified(
    source: InputStream, target: OutputStream, size: Long, checksum: String, progress: (Int) -> Unit,
) {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(256 * 1024)
    var copied = 0L
    while (true) {
        val count = source.read(buffer)
        if (count == -1) break
        copied += count
        if (count <= 0 || copied > size) throw IOException()
        target.write(buffer, 0, count)
        digest.update(buffer, 0, count)
        progress((copied * 100 / size).toInt())
    }
    if (copied != size || digest.digest().joinToString("") { "%02x".format(it) } != checksum) {
        throw IOException()
    }
}

@Composable
internal fun ManagePacks(chat: Conversation, device: DeviceAccess, refresh: () -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<ModelPack?>(null) }
    var remove by remember { mutableStateOf<ModelPack?>(null) }
    var progress by remember { mutableIntStateOf(0) }
    var job by remember { mutableStateOf<Job?>(null) }
    var status by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current.applicationContext
    val choose = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val pack = selected
        if (uri != null && pack != null) {
            progress = 0
            status = ""
            job = scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        val folder = device.directory
                        if (folder.usableSpace < pack.bytes + 67108864L) throw IOException()
                        val partial = File.createTempFile("pack-", ".partial", context.cacheDir)
                        try {
                            val input = context.contentResolver.openInputStream(uri) ?: throw IOException()
                            input.use { data ->
                                partial.outputStream().use { out ->
                                    copyVerified(data, out, pack.bytes, pack.checksum) {
                                        ensureActive()
                                        progress = it
                                    }
                                }
                            }
                            ensureActive()
                            withContext(Dispatchers.Main) {
                                if (chat.state.value.local == pack) chat.stop()
                            }
                            LocalModel.evictPack(pack, EvictReason.PACK_REPLACED)
                            if (!partial.renameTo(pack.file(folder))) throw IOException()
                        } finally {
                            partial.delete()
                        }
                    }
                    refresh()
                    status = "Verified ${pack.label}."
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    status = "Import failed. Check free space and the exact GGUF version in the setup guide."
                } finally {
                    job = null
                }
            }
        }
    }
    Action(if (expanded) "Hide model files" else "Manage model files", Modifier.fillMaxWidth(),
        enabled = job == null) { expanded = !expanded }
    if (!expanded) return
    Label("Choose the Qwen2.5 Instruct Q4_K_M file from your phone. Keep this panel open during import.", color = Soft)
    if (job != null) {
        Label("Verifying · $progress%")
        Action("Cancel import") { job?.cancel() }
    } else {
        ModelPack.entries.forEach { pack ->
            val file = pack.file(device.directory)
            val installed = file.length() == pack.bytes
            if (installed && remove == pack) {
                Action("Delete ${pack.label} from phone", tint = Apricot) {
                    if (chat.state.value.local == pack) chat.disable()
                    LocalModel.evictPack(pack, EvictReason.PACK_REMOVED)
                    status = if (file.delete()) "Removed ${pack.label}." else "Couldn’t remove file."
                    refresh()
                    remove = null
                }
                Action("Keep file") { remove = null }
            } else if (installed) {
                Action("Remove ${pack.label}") { remove = pack }
            } else if (!device.supports(pack)) {
                Label("${pack.label} needs a 64-bit device.", color = Soft)
            } else {
                Action("Import ${pack.label} · ${pack.bytes / 1000000} MB") {
                    selected = pack
                    choose.launch(arrayOf("*/*"))
                }
            }
        }
    }
    if (status.isNotEmpty()) Label(status, color = Soft)
}
