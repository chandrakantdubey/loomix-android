package app.loomix

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Entity
internal data class SavedProfile(@PrimaryKey val slot: Int, val sealedData: ByteArray)

@Dao
internal interface ProfileDao {
    @Query("SELECT * FROM SavedProfile WHERE slot = 1")
    fun read(): SavedProfile?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun write(data: SavedProfile)
}

@Entity
internal data class SavedArchive(@PrimaryKey val topicId: String, val sealedData: ByteArray)

@Dao
internal interface ArchiveDao {
    @Query("SELECT * FROM SavedArchive WHERE topicId = :topicId")
    fun read(topicId: String): SavedArchive?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun write(data: SavedArchive)

    @Query("DELETE FROM SavedArchive WHERE topicId = :topicId")
    fun delete(topicId: String)

    @Query("SELECT topicId FROM SavedArchive")
    fun topics(): List<String>
}

internal val MIGRATION_1_2 = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `SavedArchive` (`topicId` TEXT NOT NULL, `sealedData` BLOB NOT NULL, PRIMARY KEY(`topicId`))",
        )
    }
}

@Database(entities = [SavedProfile::class, SavedArchive::class], version = 2, exportSchema = false)
internal abstract class PrivateDatabase : RoomDatabase() {
    abstract fun profiles(): ProfileDao
    abstract fun archives(): ArchiveDao
}

internal class Vault(private val db: PrivateDatabase, private val alias: String, private val context: Context? = null) : Memory, ArchiveStore {
    constructor(context: Context) : this(
        Room.databaseBuilder(context, PrivateDatabase::class.java, "private.db")
            .addMigrations(MIGRATION_1_2)
            .build(),
        "loomix.memory.v1", context.applicationContext,
    )

    fun close() = db.close()

    private fun key(create: Boolean): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        check(create)
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(alias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256).build())
        return generator.generateKey()
    }

    override suspend fun read(): Profile? = withContext(Dispatchers.IO) {
        val data = db.profiles().read()?.sealedData ?: return@withContext null
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(false), GCMParameterSpec(128, data, 0, 12))
        Profile.decode(cipher.doFinal(data, 12, data.size - 12))
    }

    override suspend fun write(profile: Profile) = withContext(Dispatchers.IO) {
        val bytes = profile.encode()
        // Keep the single encrypted row well below the cursor window limit.
        require(bytes.size <= 1024 * 1024) { "Profile exceeds the storage limit." }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key(true))
        check(cipher.iv.size == 12)
        db.profiles().write(SavedProfile(1, cipher.iv + cipher.doFinal(bytes)))
        if (context != null) CheckIn.reconcile(context, profile)
    }

    override suspend fun read(topicId: String): ArchiveThread? = withContext(Dispatchers.IO) {
        val data = db.archives().read(topicId)?.sealedData ?: return@withContext null
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(false), GCMParameterSpec(128, data, 0, 12))
        ArchiveThread.decode(cipher.doFinal(data, 12, data.size - 12))
    }

    override suspend fun write(thread: ArchiveThread) = withContext(Dispatchers.IO) {
        val bytes = thread.encode()
        require(bytes.size <= 1024 * 1024) { "Archive exceeds the storage limit." }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key(true))
        check(cipher.iv.size == 12)
        db.archives().write(SavedArchive(thread.topicId, cipher.iv + cipher.doFinal(bytes)))
    }

    override suspend fun delete(topicId: String) = withContext(Dispatchers.IO) {
        db.archives().delete(topicId)
    }

    override suspend fun topics(): List<String> = withContext(Dispatchers.IO) {
        db.archives().topics()
    }
}
