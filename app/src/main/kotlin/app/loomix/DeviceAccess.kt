package app.loomix

import android.content.Context
import android.content.pm.ApplicationInfo
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Holds the user's own Sarvam key, encrypted with an Android Keystore key that never leaves the phone. */
class DeviceAccess(context: Context) {
    internal val settings = Settings(context.applicationContext)
    internal val directory = context.filesDir
    internal val debug = context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0

    private val token = File(directory, "sarvam.key")
    private val alias = "loomix.sarvam.key"
    private fun store() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    private fun secret(): SecretKey {
        (store().getKey(alias, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build())
            generateKey()
        }
    }

    fun available() = token.length() > 28

    private fun cleanKey(key: String): String {
        val clean = key.trim()
        require(clean.length in 8..190 && clean.none { it.isWhitespace() || it.code > 126 })
        return clean
    }

    private fun seal(target: File, value: String) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, secret()) }
        val temporary = File(directory, target.name + ".new")
        temporary.writeBytes(cipher.iv + cipher.doFinal(value.toByteArray()))
        check(temporary.renameTo(target))
    }

    private fun unseal(source: File): String {
        val bytes = source.readBytes()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            .apply { init(Cipher.DECRYPT_MODE, secret(), GCMParameterSpec(128, bytes, 0, 12)) }
        return cipher.doFinal(bytes, 12, bytes.size - 12).decodeToString()
    }

    fun save(key: String) = seal(token, cleanKey(key))

    internal val appContext: Context = context.applicationContext

    /** Encrypted private files, such as the library. */
    fun writeBlob(name: String, bytes: ByteArray) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, secret()) }
        val target = File(directory, name)
        val temporary = File(directory, "$name.new")
        temporary.writeBytes(cipher.iv + cipher.doFinal(bytes))
        check(temporary.renameTo(target))
    }

    fun readBlob(name: String): ByteArray? {
        val source = File(directory, name)
        if (source.length() <= 28) return null
        val bytes = source.readBytes()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            .apply { init(Cipher.DECRYPT_MODE, secret(), GCMParameterSpec(128, bytes, 0, 12)) }
        return cipher.doFinal(bytes, 12, bytes.size - 12)
    }

    fun open(): Sarvam {
        check(available())
        return Sarvam(unseal(token), DEFAULT_PERSONA).also { it.searchKey = searchKey() }
    }

    fun remove() = !token.exists() || token.delete()

    private val searchFile = File(directory, "search.key")
    fun hasSearchKey() = searchFile.length() > 28
    fun searchKey(): String? = if (hasSearchKey()) runCatching { unseal(searchFile) }.getOrNull() else null
    fun saveSearchKey(key: String) = seal(searchFile, cleanKey(key))
    fun removeSearchKey() = !searchFile.exists() || searchFile.delete()
}
