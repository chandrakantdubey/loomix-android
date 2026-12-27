package app.loomix

import android.app.ActivityManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.spec.MGF1ParameterSpec
import javax.crypto.Cipher
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource

class DeviceAccess(context: Context) {
    internal val settings = Settings(context.applicationContext)
    internal val directory = context.filesDir
    internal val debug = context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
    private val manager = context.getSystemService(ActivityManager::class.java)
    internal fun supports(pack: ModelPack) = pack.supportedBy(android.os.Process.is64Bit())
    internal fun canLoad(pack: ModelPack, resident: Boolean = false): Boolean {
        val info = ActivityManager.MemoryInfo()
        manager.getMemoryInfo(info)
        return supports(pack) && !info.lowMemory && pack.fits(info.availMem, info.threshold, resident)
    }

    private val token = File(directory, "sarvam.bin")
    private val alias = "loomix.sarvam"
    private fun store() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    fun prepare() {
        if (!debug) return
        val public = store().getCertificate(alias)?.publicKey ?: KeyPairGenerator
            .getInstance(KeyProperties.KEY_ALGORITHM_RSA, "AndroidKeyStore").run {
                initialize(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_DECRYPT)
                    .setKeySize(2048)
                    .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA1)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_RSA_OAEP)
                    .build())
                generateKeyPair().public
            }
        File(directory, "device.der").writeBytes(public.encoded)
    }

    private val instructions = File(directory, "companion.txt")
    internal fun hasPersona() = instructions.length() > 0
    fun persona() = instructions.takeIf { it.isFile }?.readText().orEmpty()

    fun available() = debug && token.length() == 256L

    fun open(): Sarvam {
        check(available())
        val cipher = Cipher.getInstance("RSA/ECB/OAEPPadding")
        cipher.init(Cipher.DECRYPT_MODE, store().getKey(alias, null),
            OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA1, PSource.PSpecified.DEFAULT))
        return Sarvam(cipher.doFinal(token.readBytes()).decodeToString(), persona())
    }

    fun remove() = token.delete()
}
