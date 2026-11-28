package org.prashisalive.smartremote.app

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import org.prashisalive.smartremote.R
import org.prashisalive.smartremote.support.AppSettings
import org.prashisalive.smartremote.support.KeystorePairingStore
import org.prashisalive.tvkit.OkHttpWebSocketConnector
import org.prashisalive.tvkit.SSAPConfiguration
import org.prashisalive.tvkit.SSAPConnection
import org.prashisalive.tvkit.SleepTimer
import org.prashisalive.tvkit.TVError

/**
 * The sleep timer when the TV can't run it itself (plan section 5.4). Unlike iOS, Android can act with the app
 * closed: an inexact, Doze-tolerant alarm ([AlarmManager.setAndAllowWhileIdle], no exact-alarm permission) wakes
 * [SleepTimerReceiver], which starts an expedited job that connects with the stored pairing key and turns the TV
 * off, then posts a notification. Doze can delay it by a few minutes.
 */
object SleepTimerAlarm {
    private const val CHANNEL = "sleep-timer"
    private const val NOTIFICATION_ID = 7
    private const val WORK = "sleep-timer-turn-off"

    fun schedule(context: Context, atMillis: Long) {
        val alarms = context.getSystemService(AlarmManager::class.java)
        alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMillis, pendingIntent(context))
    }

    fun cancel(context: Context) {
        context.getSystemService(AlarmManager::class.java).cancel(pendingIntent(context))
    }

    private fun pendingIntent(context: Context): PendingIntent = PendingIntent.getBroadcast(
        context, 0, Intent(context, SleepTimerReceiver::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    internal fun enqueue(context: Context) {
        WorkManager.getInstance(context).enqueueUniqueWork(
            WORK, ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<SleepTimerWorker>()
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .build(),
        )
    }

    fun canNotify(context: Context): Boolean =
        (Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) &&
            NotificationManagerCompat.from(context).areNotificationsEnabled()

    internal fun ensureChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL) == null) {
            manager.createNotificationChannel(NotificationChannel(CHANNEL, "Sleep timer", NotificationManager.IMPORTANCE_DEFAULT))
        }
    }

    internal fun notification(context: Context, text: String) = NotificationCompat.Builder(context, CHANNEL)
        .setSmallIcon(R.drawable.ic_notification)
        .setContentTitle("Sleep timer")
        .setContentText(text)
        .setAutoCancel(true)
        .setContentIntent(
            PendingIntent.getActivity(
                context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
            ),
        )
        .build()

    @android.annotation.SuppressLint("MissingPermission") // checked by canNotify
    internal fun notify(context: Context, text: String) {
        if (!canNotify(context)) return
        ensureChannel(context)
        NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification(context, text))
    }

    internal fun foregroundInfo(context: Context): ForegroundInfo {
        ensureChannel(context)
        val notification = notification(context, "Turning the TV off…")
        return if (Build.VERSION.SDK_INT >= 29) {
            ForegroundInfo(NOTIFICATION_ID + 1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(NOTIFICATION_ID + 1, notification)
        }
    }
}

class SleepTimerReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        SleepTimerAlarm.enqueue(context)
    }
}

class SleepTimerWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun getForegroundInfo(): ForegroundInfo = SleepTimerAlarm.foregroundInfo(applicationContext)

    override suspend fun doWork(): Result {
        val settings = AppSettings(applicationContext)
        val timer = settings.sleepTimer ?: return Result.success() // cancelled, or the app already acted
        val due = timer.check(System.currentTimeMillis())
        if (due == SleepTimer.Due.NotYet) {
            SleepTimerAlarm.schedule(applicationContext, timer.endsAtMillis) // fired early: try again at the deadline
            return Result.success()
        }
        settings.sleepTimer = null
        if (due != SleepTimer.Due.TurnOff || settings.demoMode || !AppSettings.isValidIPv4(settings.tvHost)) {
            return Result.success()
        }
        val connection = SSAPConnection(
            SSAPConfiguration(settings.tvHost),
            OkHttpWebSocketConnector(),
            KeystorePairingStore(applicationContext),
        )
        val text = try {
            connection.request("system/turnOff")
            "Turned the TV off"
        } catch (e: Throwable) {
            val error = TVError.from(e)
            if (error.meansTVIsOff) "The TV was already off" else "Couldn't turn the TV off: ${error.message}"
        } finally {
            connection.shutdown()
        }
        SleepTimerAlarm.notify(applicationContext, text)
        return Result.success()
    }
}
