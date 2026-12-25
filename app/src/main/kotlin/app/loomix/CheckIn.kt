package app.loomix

import android.Manifest
import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal object CheckIn {
    private const val JOB = "loomix.checkin"
    private const val ID = 701
    private const val DUE = "due"
    private const val QUIET = "quiet"
    private const val TOKEN = "token"

    fun permitted(context: Context) = (Build.VERSION.SDK_INT < 33 ||
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)
        && context.getSystemService(NotificationManager::class.java).areNotificationsEnabled()

    fun allowed(due: Long, now: Long, quiet: Boolean, hour: Int) =
        now >= due && now - due < 30 * 60000L && (!quiet || hour in 8..21)

    private fun prefs(context: Context) = context.getSharedPreferences(JOB, Context.MODE_PRIVATE)
    fun due(context: Context) = prefs(context).getLong(DUE, 0)
    fun quiet(context: Context) = prefs(context).getBoolean(QUIET, true)

    suspend fun schedule(context: Context, minutes: Int, quiet: Boolean) = withContext(Dispatchers.IO) {
        check(permitted(context))
        val due = System.currentTimeMillis() + minutes * 60000L
        val request = OneTimeWorkRequestBuilder<CheckInWorker>()
            .setInputData(workDataOf(DUE to due))
            .setInitialDelay(minutes.toLong(), TimeUnit.MINUTES).build()
        synchronized(this@CheckIn) {
            check(prefs(context).edit().putLong(DUE, due).putBoolean(QUIET, quiet)
                .putString(TOKEN, request.id.toString()).commit())
        }
        try {
            WorkManager.getInstance(context).enqueueUniqueWork(JOB, ExistingWorkPolicy.REPLACE, request).result.get()
        } catch (error: Exception) {
            cancel(context)
            throw error
        }
        due
    }

    @Synchronized
    fun cancel(context: Context) {
        prefs(context).edit().remove(DUE).remove(TOKEN).apply()
        WorkManager.getInstance(context).cancelUniqueWork(JOB)
        context.getSystemService(NotificationManager::class.java).cancel(ID)
    }

    @Synchronized
    fun deliver(context: Context, id: String, scheduled: Long) {
        val data = prefs(context)
        if (data.getString(TOKEN, null) != id || due(context) != scheduled) return
        if (!data.edit().remove(DUE).remove(TOKEN).commit()) return
        val now = System.currentTimeMillis()
        val hour = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).hour
        if (!allowed(scheduled, now, quiet(context), hour) || !permitted(context)) return
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(JOB, "Check-ins", NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(context, ID, Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP), PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(context, JOB)
            .setSmallIcon(R.drawable.ic_check_in)
            .setContentTitle("Loomix")
            .setContentText("Ready to pick up where you left off?")
            .setContentIntent(open).setAutoCancel(true).setTimeoutAfter(1800000L).build()
        try {
            manager.notify(ID, notification)
        } catch (_: SecurityException) {
            // Permission was revoked after the final check.
        }
    }
}

class CheckInWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork() = withContext(Dispatchers.IO) {
        CheckIn.deliver(applicationContext, id.toString(), inputData.getLong("due", 0))
        Result.success()
    }
}
