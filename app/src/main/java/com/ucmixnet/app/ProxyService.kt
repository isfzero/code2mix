package com.ucmixnet.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.widget.Toast

/**
 * سرویس پیش‌زمینه: شبکه‌ها را زنده نگه می‌دارد و پروکسی SOCKS5 را اجرا می‌کند.
 */
class ProxyService : Service() {

    companion object {
        const val ACTION_START = "com.ucmixnet.app.START"
        const val ACTION_STOP = "com.ucmixnet.app.STOP"
        const val PREFS = "mixnet"
        private const val CHANNEL_ID = "proxy"
        private const val NOTIF_ID = 1

        // وضعیت مشترک بین سرویس و صفحه اصلی (هر دو در یک پروسه‌اند)
        @Volatile var running = false
        @Volatile var manager: NetworkManager? = null
        @Volatile var port = 1080
        @Volatile var host = "127.0.0.1"

        /** بررسی ساده آدرس IPv4 (مثلاً 127.0.0.1 یا 0.0.0.0) */
        fun isValidIpv4(s: String): Boolean {
            val parts = s.split(".")
            if (parts.size != 4) return false
            return parts.all { p ->
                p.isNotEmpty() && p.length <= 3 && p.all { it.isDigit() } && p.toInt() in 0..255
            }
        }
    }

    private var server: Socks5Server? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopProxy()
            return START_NOT_STICKY
        }
        if (running) return START_NOT_STICKY

        val prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        port = prefs.getInt("port", 1080)
        val savedHost = prefs.getString("host", "127.0.0.1") ?: "127.0.0.1"
        host = if (isValidIpv4(savedHost)) savedHost else "127.0.0.1"

        // باید سریع startForeground صدا زده شود
        startForegroundCompat()

        val nm = NetworkManager(this)
        // همیشه از هر دو شبکه استفاده می‌شود
        nm.mode = Mode.BOTH
        nm.start()

        val srv = Socks5Server(host, port, nm)
        try {
            srv.start()
        } catch (e: Exception) {
            nm.stop()
            Toast.makeText(this, R.string.err_bind, Toast.LENGTH_LONG).show()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        server = srv
        manager = nm
        running = true
        acquireWakeLock()
        return START_NOT_STICKY
    }

    private fun startForegroundCompat() {
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.channel_name),
                NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
        val n = buildNotification()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIF_ID, n)
        }
    }

    @Suppress("DEPRECATION")
    private fun buildNotification(): Notification {
        val openPi = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopPi = PendingIntent.getService(
            this, 1, Intent(this, ProxyService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val builder = if (Build.VERSION.SDK_INT >= 26) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            Notification.Builder(this)
        }
        val stopAction = Notification.Action.Builder(
            Icon.createWithResource(this, R.drawable.ic_stat_mix),
            getString(R.string.notif_stop),
            stopPi
        ).build()

        return builder
            .setSmallIcon(R.drawable.ic_stat_mix)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(R.string.notif_text, "$host:$port"))
            .setContentIntent(openPi)
            .setOngoing(true)
            .addAction(stopAction)
            .build()
    }

    private fun acquireWakeLock() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "UCMixNet::proxy")
        wl.setReferenceCounted(false)
        wl.acquire()
        wakeLock = wl
    }

    private fun cleanup() {
        server?.stop()
        server = null
        manager?.stop()
        manager = null
        running = false
        try {
            wakeLock?.let { if (it.isHeld) it.release() }
        } catch (_: Exception) {
        }
        wakeLock = null
    }

    private fun stopProxy() {
        cleanup()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        cleanup()
        super.onDestroy()
    }
}
