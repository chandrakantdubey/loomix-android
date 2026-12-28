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
import java.time.Duration
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit

/** An opt-in reminder at a chosen hour each day. It says nothing about what you practised. */
internal object DailyReminder {
    private const val JOB = "loomix.daily"
    private const val CHANNEL = "loomix.daily.channel"
    private const val ID = 702
    private const val HOUR = "hour"

    private fun prefs(context: Context) = context.getSharedPreferences(JOB, Context.MODE_PRIVATE)

    /** The chosen hour from 0 to 23, or -1 when the reminder is off. */
    fun hour(context: Context) = prefs(context).getInt(HOUR, -1)

    fun delayMillis(now: ZonedDateTime, hour: Int): Long {
        require(hour in 0..23)
        var next = now.withHour(hour).withMinute(0).withSecond(0).withNano(0)
        if (!next.isAfter(now)) next = next.plusDays(1)
        return Duration.between(now, next).toMillis()
    }

    fun enable(context: Context, hour: Int) {
        require(hour in 0..23)
        prefs(context).edit().putInt(HOUR, hour).apply()
        enqueue(context)
    }

    fun disable(context: Context) {
        prefs(context).edit().remove(HOUR).apply()
        WorkManager.getInstance(context).cancelUniqueWork(JOB)
        context.getSystemService(NotificationManager::class.java).cancel(ID)
    }

    private fun enqueue(context: Context) {
        val chosen = hour(context)
        if (chosen < 0) return
        val request = OneTimeWorkRequestBuilder<DailyWorker>()
            .setInitialDelay(delayMillis(ZonedDateTime.now(), chosen), TimeUnit.MILLISECONDS).build()
        WorkManager.getInstance(context).enqueueUniqueWork(JOB, ExistingWorkPolicy.REPLACE, request)
    }

    fun deliver(context: Context) {
        if (hour(context) < 0) return
        if (CheckIn.permitted(context)) {
            val manager = context.getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, "Daily rehearsal", NotificationManager.IMPORTANCE_DEFAULT))
            val open = PendingIntent.getActivity(context, ID,
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val notification = Notification.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_check_in)
                .setContentTitle("Loomix")
                .setContentText("Ready for a quick rehearsal?")
                .setContentIntent(open).setAutoCancel(true).setTimeoutAfter(6 * 3_600_000L).build()
            try {
                manager.notify(ID, notification)
            } catch (_: SecurityException) {
                // Permission was revoked after the check.
            }
        }
        enqueue(context)
    }
}

class DailyWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        DailyReminder.deliver(applicationContext)
        return Result.success()
    }
}
