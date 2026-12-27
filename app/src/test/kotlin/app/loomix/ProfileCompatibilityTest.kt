package app.loomix

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ProfileCompatibilityTest {
    private val legacy = """
        {"version":1,"id":"owner","name":"Mira","pronunciation":"Meera","active":"b","topics":[
          {"title":"Home","id":"a","note":"","expires":0,"updated":1},
          {"title":"Pitch","id":"b","note":"Friday","expires":2000000000000,"updated":2}
        ]}
    """.trimIndent().encodeToByteArray()

    @Test fun readsOriginalFieldsAndUpgradesOnWrite() {
        val profile = Profile.decode(legacy)
        assertEquals(Profile("owner", "Mira", "Meera", listOf(
            Topic("Home", "a", "", 0, 1),
            Topic("Pitch", "b", "Friday", 2000000000000, 2),
        ), "b"), profile)
        assertEquals(2, JSONObject(profile.encode().decodeToString()).getInt("version"))
        assertEquals(profile, Profile.decode(profile.encode()))
    }

    private fun withPlans(): Profile {
        val profile = Profile.decode(legacy)
        return profile.copy(topics = profile.topics.map { topic ->
            val plan = SavedPlan.create(topic.title, listOf("पहला", "Review", "Review"), setOf(1))
            topic.copy(plan = plan.toggleStep(plan.steps.first().id, 1))
        })
    }

    @Test fun independentPlansSurviveNoteExpiryAndRemoval() {
        val original = withPlans()
        val restored = Profile.decode(original.encode())
        assertEquals(original, restored)
        assertNotEquals(restored.topics.first().plan, restored.topic.plan)
        assertEquals(restored.topic.plan, restored.purge(Long.MAX_VALUE).topic.plan)
        val cleared = restored.copy(topics = restored.topics.map {
            if (it.id == restored.active) it.copy(plan = null) else it
        })
        assertEquals(cleared, Profile.decode(cleared.encode()))
        assertNotNull(cleared.topics.first().plan)
    }

    @Test fun rejectsMalformedPlansInsteadOfDiscardingSteps() {
        fun rejects(change: (JSONObject) -> Unit) {
            val json = JSONObject(withPlans().encode().decodeToString())
            change(json.getJSONArray("topics").getJSONObject(0).getJSONObject("plan"))
            assertTrue(runCatching { Profile.decode(json.toString().encodeToByteArray()) }.isFailure)
        }
        rejects { it.put("steps", JSONArray()) }
        for (value in listOf(0, -1, 1.5, "1", 4294967297L)) rejects { it.put("revision", value) }
        rejects { it.getJSONArray("steps").getJSONObject(0).put("done", "true") }
    }

    @Test fun failedRestoreDisablesWrites() = runBlocking {
        for (bytes in listOf(legacy.decodeToString().replace("\"version\":1", "\"version\":3")
            .encodeToByteArray(), byteArrayOf(-1))) {
            var writes = 0
            val store = object : Memory {
                override suspend fun read() = Profile.decode(bytes)
                override suspend fun write(profile: Profile) { writes++ }
            }
            val chat = Conversation(this, memory = store) { error("Unexpected request") }
            yield()
            assertNotNull(chat.state.value.error)
            chat.rename("Replacement")
            yield()
            assertEquals(0, writes)
        }
    }
}
