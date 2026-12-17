package ar.wss.castea.cast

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
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import ar.wss.castea.CasteaApp
import ar.wss.castea.MainActivity
import ar.wss.castea.R
import ar.wss.castea.core.DiagnosticsLog

/**
 * Keeps the phone alive while it is serving a cast stream from the local TS/HLS
 * proxy. Without this, screen off sends the app to the background, the CPU/Wi-Fi
 * can sleep, and the TV/Chromecast stops receiving data.
 *
 * The service does not own the HTTP server; it only runs in the foreground and
 * holds a partial wake lock + high-performance Wi-Fi lock for as long as the
 * proxy is active. It is only started when the local proxy is actually needed:
 * a DLNA fallback or Chromecast's local HLS proxy.
 */
class CastProxyService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopCastingFromNotification()
                return START_NOT_STICKY
            }

            else -> {
                val notifications = runCatching {
                    NotificationManagerCompat.from(this).areNotificationsEnabled()
                }.getOrDefault(false)
                val batteryOptimized = runCatching {
                    getSystemService(PowerManager::class.java)
                        .isIgnoringBatteryOptimizations(packageName)
                        .not()
                }.getOrDefault(true)
                DiagnosticsLog.add(
                    "proxy service start device=${intent?.getStringExtra(EXTRA_DEVICE) ?: "-"} " +
                        "notifications=$notifications batteryOptimized=$batteryOptimized",
                )
                startForegroundNotification(intent?.getStringExtra(EXTRA_DEVICE))
                acquireLocks()
            }
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        DiagnosticsLog.add("proxy service onDestroy")
        releaseLocks()
        super.onDestroy()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        DiagnosticsLog.add("proxy service onTaskRemoved")
        super.onTaskRemoved(rootIntent)
    }

    private fun startForegroundNotification(deviceName: String?) {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NEW_TASK
        }
        val contentIntent = PendingIntent.getActivity(
            this,
            REQUEST_OPEN,
            openIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stopIntent = PendingIntent.getService(
            this,
            REQUEST_STOP,
            Intent(this, CastProxyService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        val text = deviceName?.takeIf { it.isNotBlank() }
            ?.let { getString(R.string.cast_notification_text_device, it) }
            ?: getString(R.string.cast_notification_text)

        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(getString(R.string.cast_notification_title))
            .setContentText(text)
            .setContentIntent(contentIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                getString(R.string.cast_notification_stop),
                stopIntent,
            )
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun createNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.cast_notification_channel),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = getString(R.string.cast_notification_channel_description)
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun acquireLocks() {
        if (wakeLock == null) {
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKE_LOCK_TAG)
                .apply { setReferenceCounted(false) }
        }
        if (wakeLock?.isHeld == false) {
            wakeLock?.acquire()
        }

        if (wifiLock == null) {
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                @Suppress("DEPRECATION")
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            wifiLock = getSystemService(WifiManager::class.java)
                .createWifiLock(mode, WIFI_LOCK_TAG)
        }
        if (wifiLock?.isHeld == false) {
            wifiLock?.acquire()
        }
    }

    private fun releaseLocks() {
        if (wakeLock?.isHeld == true) {
            wakeLock?.release()
        }
        if (wifiLock?.isHeld == true) {
            wifiLock?.release()
        }
        wakeLock = null
        wifiLock = null
    }

    private fun stopCastingFromNotification() {
        DiagnosticsLog.add("proxy service stopped from notification")
        (application as? CasteaApp)?.container?.hlsProxy?.stop("service-notification")
        sendBroadcast(
            Intent(ACTION_CAST_STOPPED)
                .setPackage(packageName),
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        releaseLocks()
        stopSelf()
    }

    companion object {
        const val ACTION_CAST_STOPPED = "ar.wss.castea.action.CAST_STOPPED"

        private const val ACTION_START = "ar.wss.castea.action.CAST_PROXY_START"
        private const val ACTION_STOP = "ar.wss.castea.action.CAST_PROXY_STOP"
        private const val EXTRA_DEVICE = "device"
        private const val CHANNEL_ID = "lanzar_cast"
        private const val NOTIFICATION_ID = 41
        private const val REQUEST_OPEN = 1
        private const val REQUEST_STOP = 2
        private const val WAKE_LOCK_TAG = "CasteaTV:cast"
        private const val WIFI_LOCK_TAG = "CasteaTV:cast"

        fun start(context: Context, deviceName: String?) {
            val intent = Intent(context, CastProxyService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_DEVICE, deviceName)
            runCatching {
                ContextCompat.startForegroundService(context, intent)
            }.onFailure { error ->
                DiagnosticsLog.add(
                    "proxy service start failed: ${error.message}",
                )
                Log.w("CastProxyService", "No se pudo iniciar el servicio", error)
            }
        }

        fun stop(context: Context) {
            runCatching {
                context.stopService(Intent(context, CastProxyService::class.java))
            }
        }
    }
}
