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

internal data class StepTarget(val topic: String, val plan: String, val step: String) {
    fun resolve(profile: Profile?): PlanStep? =
        profile?.topics?.singleOrNull { it.id == topic }?.plan?.takeIf { it.id == plan }
            ?.steps?.singleOrNull { it.id == step && !it.done }
}

internal object CheckIn {
    private const val JOB = "loomix.checkin"
    private const val ID = 701
    private const val DUE = "due"
    private const val QUIET = "quiet"
    private const val TOKEN = "token"
    private const val OPEN = "open"
    private const val POSTED = "posted"
    private const val TOPIC = "topic"
    private const val PLAN = "plan"
    private const val STEP = "step"
    const val EXTRA = "app.loomix.checkin"

    fun target(context: Context): StepTarget? {
        val data = prefs(context).all
        val topic = data[TOPIC] as? String ?: return null
        return StepTarget(topic, data[PLAN] as? String ?: "", data[STEP] as? String ?: "")
    }

    @Synchronized
    fun reconcile(context: Context, profile: Profile) {
        val linked = target(context) ?: return
        if (linked.resolve(profile) == null) cancel(context)
    }

    @Synchronized
    fun consume(context: Context, token: String): StepTarget? {
        val data = prefs(context)
        if (data.getString(OPEN, null) != token) return null
        val linked = target(context)
        val age = System.currentTimeMillis() - data.getLong(POSTED, 0)
        data.edit().clear().putBoolean(QUIET, quiet(context)).apply()
        return linked?.takeIf { age in 0L until 1_800_000L }
    }

    private suspend fun currentProfile(context: Context): Profile? {
        val vault = Vault(context)
        return try { vault.read() } finally { vault.close() }
    }

    fun permitted(context: Context) = (Build.VERSION.SDK_INT < 33 ||
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)
        && context.getSystemService(NotificationManager::class.java).areNotificationsEnabled()

    fun allowed(due: Long, now: Long, quiet: Boolean, hour: Int) =
        now >= due && now - due < 30 * 60000L && (!quiet || hour in 8..21)

    fun canDeliver(due: Long, now: Long, quiet: Boolean, zone: ZoneId, permitted: Boolean) =
        permitted && allowed(due, now, quiet, Instant.ofEpochMilli(now).atZone(zone).hour)

    private fun prefs(context: Context) = context.getSharedPreferences(JOB, Context.MODE_PRIVATE)
    fun due(context: Context) = prefs(context).getLong(DUE, 0)
    fun quiet(context: Context) = prefs(context).getBoolean(QUIET, true)

    suspend fun schedule(context: Context, minutes: Int, quiet: Boolean, linked: StepTarget? = null) = withContext(Dispatchers.IO) {
        check(permitted(context))
        require(minutes > 0)
        if (linked != null) check(linked.resolve(currentProfile(context)) != null)
        val due = System.currentTimeMillis() + minutes * 60000L
        val request = OneTimeWorkRequestBuilder<CheckInWorker>()
            .setInputData(workDataOf(DUE to due))
            .setInitialDelay(minutes.toLong(), TimeUnit.MINUTES).build()
        synchronized(this@CheckIn) {
            check(prefs(context).edit().putLong(DUE, due).putBoolean(QUIET, quiet)
                .putString(TOKEN, request.id.toString()).remove(OPEN).remove(POSTED)
                .putString(TOPIC, linked?.topic).putString(PLAN, linked?.plan)
                .putString(STEP, linked?.step).commit())
            context.getSystemService(NotificationManager::class.java).cancel(ID)
        }
        try {
            if (linked != null) check(linked.resolve(currentProfile(context)) != null)
            val operation = synchronized(this@CheckIn) {
                check(prefs(context).getString(TOKEN, null) == request.id.toString())
                WorkManager.getInstance(context).enqueueUniqueWork(JOB, ExistingWorkPolicy.REPLACE, request)
            }
            operation.result.get()
        } catch (error: Exception) {
            synchronized(this@CheckIn) {
                if (prefs(context).getString(TOKEN, null) == request.id.toString()) cancel(context)
            }
            throw error
        }
        due
    }

    @Synchronized
    fun cancel(context: Context) {
        prefs(context).edit().clear().putBoolean(QUIET, quiet(context)).apply()
        WorkManager.getInstance(context).cancelUniqueWork(JOB)
        context.getSystemService(NotificationManager::class.java).cancel(ID)
    }

    suspend fun deliver(context: Context, id: String, scheduled: Long) {
        if (prefs(context).getString(TOKEN, null) != id) return
        val linked = target(context)
        val valid = linked == null || linked.resolve(runCatching { currentProfile(context) }.getOrNull()) != null
        post(context, id, scheduled, valid)
    }

    @Synchronized
    private fun post(context: Context, id: String, scheduled: Long, valid: Boolean) {
        val data = prefs(context)
        if (data.getString(TOKEN, null) != id || due(context) != scheduled) return
        val now = System.currentTimeMillis()
        if (!valid || !canDeliver(scheduled, now, quiet(context), ZoneId.systemDefault(), permitted(context))) {
            data.edit().clear().putBoolean(QUIET, quiet(context)).apply()
            return
        }
        if (!data.edit().remove(DUE).remove(TOKEN).putString(OPEN, id).putLong(POSTED, now).commit()) return
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(JOB, "Check-ins", NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(context, ID, Intent(context, MainActivity::class.java)
            .putExtra(EXTRA, id)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_CANCEL_CURRENT)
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
