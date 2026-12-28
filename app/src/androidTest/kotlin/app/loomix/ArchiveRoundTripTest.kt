package app.loomix

import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import java.security.KeyStore
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ArchiveRoundTripTest {
    @Test fun upgradingVersionOnePreservesProfileBytes() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = "upgrade-" + UUID.randomUUID() + ".db"
        val marker = byteArrayOf(2, 7, 1, 8)
        try {
            context.openOrCreateDatabase(file, 0, null).use { old ->
                old.execSQL("CREATE TABLE SavedProfile (slot INTEGER NOT NULL PRIMARY KEY, sealedData BLOB NOT NULL)")
                old.execSQL("INSERT INTO SavedProfile VALUES (1, ?)", arrayOf(marker))
                old.version = 1
            }
            val db = Room.databaseBuilder(context, PrivateDatabase::class.java, file)
                .addMigrations(MIGRATION_1_2).build()
            try {
                assertArrayEquals(marker, db.profiles().read()!!.sealedData)
                assertTrue(db.archives().topics().isEmpty())
            } finally {
                db.close()
            }
        } finally {
            context.deleteDatabase(file)
        }
    }

    @Test fun encryptedArchiveSurvivesReopenWithoutTouchingTheProfile() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val alias = "archive-test-" + UUID.randomUUID()
        val file = "$alias.db"
        fun open() = Room.databaseBuilder(context, PrivateDatabase::class.java, file)
            .addMigrations(MIGRATION_1_2)
            .build()
        val marker = "ARCHIVE-MARKER-" + UUID.randomUUID()
        val profile = Profile(name = "Mira", topics = listOf(Topic("Pitch", note = "Keep Friday")))
        val topicId = profile.topic.id
        val thread = ArchiveThread.fromTurns(topicId, listOf(
            Turn(marker, "Heard reply", 5, usedRecall = true),
            Turn("ExcludedQuestion", "ExcludedAnswer", privateTurn = true),
        ))
        try {
            val first = open()
            try {
                val vault = Vault(first, alias)
                vault.write(profile)
                vault.write(thread)
                val row = requireNotNull(first.archives().read(topicId)).sealedData
                assertFalse(row.decodeToString().contains(marker))
                assertEquals(profile, vault.read())
            } finally {
                first.close()
            }
            val second = open()
            try {
                val vault = Vault(second, alias)
                assertEquals(profile, vault.read())
                val restored = requireNotNull(vault.read(topicId))
                assertEquals(marker, restored.turns.single().question)
                assertEquals(5, restored.turns.single().heardUntil)
                assertTrue(restored.turns.single().toTurn().usedRecall)
                assertFalse(restored.index.any { it.startsWith("excluded") })
                vault.delete(topicId)
                assertNull(vault.read(topicId))
                assertEquals(profile, vault.read())
            } finally {
                second.close()
            }
        } finally {
            context.deleteDatabase(file)
            KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(alias)
        }
    }
}
