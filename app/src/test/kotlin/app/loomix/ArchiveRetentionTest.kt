package app.loomix

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class ArchiveRetentionTest {
    private class Store : Memory {
        var stored: Profile? = Profile()
        override suspend fun read() = stored
        override suspend fun write(profile: Profile) {
            stored = Profile.decode(profile.encode())
        }
    }

    private suspend fun ready(chat: Conversation) {
        repeat(50) {
            if (chat.state.value.ready) return
            yield()
            delay(10)
        }
        fail("Conversation did not become ready")
    }

    @Test fun privateTurnsAreNotPersistedAndApprovedThreadsReopenWithoutSending() = runBlocking {
        val profile = Store()
        val archive = MemoryArchive()
        val chat = Conversation(this, memory = profile, archive = archive) { error("No network") }
        ready(chat)
        chat.retainConversations(true)
        chat.useLocal(ModelPack.Small) { _, _, _ -> "Heard reply" }
        chat.edit("KEEP-ME")
        chat.send()
        yield()
        delay(20)
        val topicId = chat.state.value.topic.id
        val kept = archive.read(topicId)
        assertEquals("KEEP-ME", kept!!.turns.single().question)
        assertEquals("Heard reply", kept.turns.single().generated)
        assertEquals(kept.turns.single().generated.length, kept.turns.single().heardUntil)
        assertFalse(profile.stored!!.encode().decodeToString().contains("KEEP-ME"))

        chat.edit("PRIVATE-TURN")
        chat.send()
        yield()
        chat.markPrivate(chat.state.value.turns.last())
        delay(20)
        val afterPrivate = archive.read(topicId)!!
        assertFalse(afterPrivate.encode().decodeToString().contains("PRIVATE-TURN"))
        assertTrue(afterPrivate.turns.none { it.question == "PRIVATE-TURN" })

        val restarted = Conversation(this, memory = profile, archive = archive) { error("No network") }
        restarted.retainConversations(true)
        ready(restarted)
        delay(30)
        assertEquals("KEEP-ME", restarted.state.value.turns.first().question)
        restarted.useLocal(ModelPack.Small) { _, history, question ->
            assertTrue(history.isEmpty())
            assertFalse(question.contains("KEEP-ME"))
            "Next"
        }
        restarted.edit("New question")
        restarted.send()
        yield()
        assertEquals("New question", restarted.state.value.turns.last().question)
    }

    @Test fun deletionRemovesArchiveSummaryIndexGrantsAndJobs() = runBlocking {
        val archive = MemoryArchive()
        val thread = ArchiveThread(
            topicId = "topic-1",
            turns = listOf(ArchivedTurn(topicId = "topic-1", question = "Q", generated = "Generated text", heardUntil = 5)),
            summary = "SUMMARY-1",
            index = listOf("generated"),
            grants = listOf("grant-1"),
            jobs = listOf("job-1"),
        )
        archive.write(thread)
        val raw = archive.raw("topic-1")!!.decodeToString()
        assertTrue(raw.contains("SUMMARY-1"))
        assertTrue(raw.contains("grant-1"))
        assertEquals(5, ArchiveThread.decode(archive.raw("topic-1")!!).turns.single().heardUntil)
        assertEquals("Generated text", ArchiveThread.decode(archive.raw("topic-1")!!).turns.single().generated)
        archive.delete("topic-1")
        assertNull(archive.read("topic-1"))
        assertNull(archive.raw("topic-1"))
    }

    @Test fun exportStaysLocalAndDoesNotGrantProviderAccess() = runBlocking {
        val archive = MemoryArchive()
        val chat = Conversation(this, archive = archive) { error("No network") }
        chat.retainConversations(true)
        chat.useLocal(ModelPack.Small) { _, _, _ -> "Answer" }
        chat.edit("Export me")
        chat.send()
        yield()
        chat.exportArchive()
        val exported = chat.state.value.archiveExport!!
        assertTrue(exported.contains("Export me"))
        chat.edit("After export")
        val snapshot = chat.state.value.inspect()
        assertFalse(snapshot.question.contains("Export me") && snapshot.original == "After export" && snapshot.history.any { it.question == "Export me" } && chat.state.value.contextStart == 0)
        assertTrue(chat.state.value.history().isEmpty() || chat.state.value.turns.any { it.question == "Export me" })
    }

    @Test fun removingOnlyTurnDeletesTheRowAndInvalidatesExport() = runBlocking {
        val store = MemoryArchive()
        val chat = Conversation(this, archive = store) { error("Unexpected provider") }
        chat.retainConversations(true)
        chat.useLocal(ModelPack.Small) { _, _, _ -> "Reply" }
        chat.edit("Remove me")
        chat.send()
        yield()
        yield()
        val topic = chat.state.value.topic.id
        assertNotNull(store.read(topic))
        chat.exportArchive()
        chat.markPrivate(chat.state.value.turns.single())
        yield()
        assertNull(store.read(topic))
        assertNull(chat.state.value.archiveExport)
    }

    @Test fun privateTurnNeverReachesStorageExportOrFollowUp() = runBlocking {
        val store = MemoryArchive()
        val chat = Conversation(this, archive = store) { error("Unexpected provider") }
        chat.retainConversations(true)
        chat.useLocal(ModelPack.Small) { _, history, _ ->
            assertTrue(history.isEmpty())
            "Reply"
        }
        chat.privateNext(true)
        chat.edit("Private")
        chat.send()
        yield()
        yield()
        val topic = chat.state.value.topic.id
        assertNull(store.raw(topic))
        chat.edit("Public")
        chat.send()
        yield()
        yield()
        assertEquals("Public", store.read(topic)!!.turns.single().question)
        chat.exportArchive()
        assertFalse(chat.state.value.archiveExport!!.contains("Private"))
    }
}
