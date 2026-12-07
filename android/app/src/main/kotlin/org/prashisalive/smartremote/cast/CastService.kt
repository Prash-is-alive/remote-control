package org.prashisalive.smartremote.cast

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.prashisalive.smartremote.R
import org.prashisalive.smartremote.app.MainActivity
import org.prashisalive.smartremote.app.SmartRemoteApp
import org.prashisalive.tvkit.media.CastPhase
import org.prashisalive.tvkit.media.CastState
import org.prashisalive.tvkit.media.DlnaTime

/**
 * Keeps the phone serving the video while it plays on the TV (like BubbleUPnP): a media-playback foreground
 * service with a Wi-Fi lock and a CPU wake lock, so neither the screen turning off nor Doze cuts the TV's stream.
 * The notification shows what's playing, with Pause/Play and Stop.
 */
class CastService : Service() {
    private val scope = MainScope()
    private var wifiLock: WifiManager.WifiLock? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var shown: Pair<CastPhase, String?>? = null

    private val cast get() = (application as SmartRemoteApp).model.cast

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel(this)
        ServiceCompat.startForeground(
            this, NOTIFICATION_ID, notification(cast.state),
            if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0,
        )
        val wifi = applicationContext.getSystemService(WifiManager::class.java)
        @Suppress("DEPRECATION") // FULL_HIGH_PERF is what keeps the radio awake for a stream on older phones
        val mode = if (Build.VERSION.SDK_INT >= 29) WifiManager.WIFI_MODE_FULL_LOW_LATENCY else WifiManager.WIFI_MODE_FULL_HIGH_PERF
        wifiLock = wifi.createWifiLock(mode, "SmartRemote:cast").apply { setReferenceCounted(false); acquire() }
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SmartRemote:cast").apply { setReferenceCounted(false); acquire(6 * 60 * 60 * 1000L) }
        scope.launch {
            cast.session.state.collect { state ->
                val key = state.phase to state.title
                if (key != shown) {
                    shown = key
                    getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(state))
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_TOGGLE -> cast.togglePause()
            ACTION_STOP -> cast.stop()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        runCatching { wifiLock?.release() }
        runCatching { wakeLock?.release() }
        super.onDestroy()
    }

    private fun notification(state: CastState) = NotificationCompat.Builder(this, CHANNEL)
        .setSmallIcon(R.drawable.ic_notification)
        .setContentTitle(state.title ?: "Playing on TV")
        .setContentText(
            when (state.phase) {
                CastPhase.Connecting -> "Finding the TV…"
                CastPhase.Loading -> "Loading on the TV…"
                CastPhase.Buffering -> "Buffering on the TV…"
                CastPhase.Paused -> "Paused on the TV"
                else -> "Playing on the TV" + (state.durationMillis?.let { " · ${DlnaTime.short(it)}" } ?: "")
            },
        )
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setSilent(true)
        .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
        .addAction(0, if (state.phase == CastPhase.Paused) "Play" else "Pause", action(ACTION_TOGGLE, 1))
        .addAction(0, "Stop", action(ACTION_STOP, 2))
        .build()

    private fun action(name: String, code: Int): PendingIntent = PendingIntent.getService(
        this, code, Intent(this, CastService::class.java).setAction(name), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    companion object {
        private const val CHANNEL = "cast"
        private const val NOTIFICATION_ID = 4201
        private const val ACTION_TOGGLE = "toggle"
        private const val ACTION_STOP = "stop"

        private fun ensureChannel(context: Context) {
            val manager = context.getSystemService(NotificationManager::class.java)
            if (manager.getNotificationChannel(CHANNEL) == null) {
                manager.createNotificationChannel(NotificationChannel(CHANNEL, "Playing on TV", NotificationManager.IMPORTANCE_LOW))
            }
        }

        fun start(context: Context) {
            runCatching { ContextCompat.startForegroundService(context, Intent(context, CastService::class.java)) }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, CastService::class.java))
        }
    }
}
