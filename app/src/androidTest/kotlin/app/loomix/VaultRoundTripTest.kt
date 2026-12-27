package app.loomix

import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import java.security.KeyStore
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class VaultRoundTripTest {
    @Test fun encryptedRowSurvivesReopenAndFailedReplacement() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val alias = "vault-test-" + UUID.randomUUID()
        val file = "$alias.db"
        fun open() = Room.databaseBuilder(context, PrivateDatabase::class.java, file)
            .addMigrations(MIGRATION_1_2)
            .build()
        val marker = "fictional-step-" + UUID.randomUUID()
        fun topic() = Topic("Practice", plan = SavedPlan.create(
            "Rehearsal", List(12) { marker.padEnd(240, 'x') }, setOf(1, 4)
        ))
        val profile = Profile(topics = List(200) { topic() })
        assertTrue(profile.encode().size in 700000..1048576)
        try {
            val first = open()
            try {
                Vault(first, alias).write(profile)
                val row = requireNotNull(first.profiles().read()).sealedData
                assertFalse(row.decodeToString().contains(marker))
                assertEquals(profile.encode().size + 28, row.size)
            } finally {
                first.close()
            }
            val second = open()
            try {
                val vault = Vault(second, alias)
                assertEquals(profile, vault.read())
                val oversized = profile.copy(topics = profile.topics + List(150) { topic() })
                val failure = runCatching { vault.write(oversized) }.exceptionOrNull()
                assertTrue(failure is IllegalArgumentException)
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
