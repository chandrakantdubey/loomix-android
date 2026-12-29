package app.loomix

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.util.UUID
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONObject

/** Reminders and timers the user asks for in their own words. They show on the lock screen only as "Reminder". */
internal object Reminders {
    data class Reminder(val id: String, val dueAt: Long, val text: String)

    private const val STORE = "loomix.reminders"
    private const val CHANNEL = "loomix.reminders.channel"
    private const val MAX_PENDING = 20
    const val MAX_MINUTES = 60 * 24 * 30

    private fun prefs(context: Context) = context.getSharedPreferences(STORE, Context.MODE_PRIVATE)

    @Synchronized
    fun list(context: Context, now: Long = System.currentTimeMillis()): List<Reminder> {
        val raw = prefs(context).getString("items", "[]") ?: "[]"
        val array = runCatching { JSONArray(raw) }.getOrDefault(JSONArray())
        return List(array.length()) { array.getJSONObject(it) }
            .map { Reminder(it.getString("id"), it.getLong("dueAt"), it.getString("text")) }
            .filter { it.dueAt > now - 60_000 }.sortedBy { it.dueAt }
    }

    private fun save(context: Context, items: List<Reminder>) {
        prefs(context).edit().putString("items", JSONArray(items.map {
            JSONObject().put("id", it.id).put("dueAt", it.dueAt).put("text", it.text)
        }).toString()).apply()
    }

    @Synchronized
    fun schedule(context: Context, minutes: Int, text: String): Reminder {
        if (minutes !in 1..MAX_MINUTES) throw ReplyFailure("I can set reminders from one minute to thirty days ahead.")
        val clean = text.trim().take(160)
        if (clean.isEmpty()) throw ReplyFailure("I need to know what to remind you about.")
        if (!CheckIn.permitted(context)) throw ReplyFailure("Notifications are off for Loomix. Turn them on in Android settings, then ask again.")
        val pending = list(context)
        if (pending.size >= MAX_PENDING) throw ReplyFailure("You already have $MAX_PENDING reminders. Cancel one first.")
        val item = Reminder(UUID.randomUUID().toString(), System.currentTimeMillis() + minutes * 60_000L, clean)
        save(context, pending + item)
        val request = OneTimeWorkRequestBuilder<ReminderWorker>().setInitialDelay(minutes.toLong(), TimeUnit.MINUTES)
            .setInputData(workDataOf("id" to item.id)).build()
        WorkManager.getInstance(context).enqueueUniqueWork("reminder." + item.id, ExistingWorkPolicy.REPLACE, request)
        return item
    }

    @Synchronized
    fun cancel(context: Context, id: String): Boolean {
        val pending = list(context)
        val target = pending.firstOrNull { it.id == id } ?: return false
        save(context, pending - target)
        WorkManager.getInstance(context).cancelUniqueWork("reminder.$id")
        return true
    }

    @Synchronized
    fun deliver(context: Context, id: String) {
        val pending = list(context, 0)
        val item = pending.firstOrNull { it.id == id } ?: return
        save(context, pending - item)
        if (!CheckIn.permitted(context)) return
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Reminders", NotificationManager.IMPORTANCE_HIGH))
        val open = PendingIntent.getActivity(context, id.hashCode(),
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val hidden = Notification.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_check_in).setContentTitle("Reminder").build()
        val notification = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_check_in).setContentTitle("Reminder").setContentText(item.text)
            .setVisibility(Notification.VISIBILITY_PRIVATE).setPublicVersion(hidden)
            .setContentIntent(open).setAutoCancel(true).build()
        try {
            manager.notify(id.hashCode(), notification)
        } catch (_: SecurityException) {
            // Permission was revoked after the check.
        }
    }
}

class ReminderWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        inputData.getString("id")?.let { Reminders.deliver(applicationContext, it) }
        return Result.success()
    }
}
