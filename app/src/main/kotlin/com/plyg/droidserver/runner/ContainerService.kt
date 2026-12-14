package com.plyg.droidserver.runner

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import com.plyg.droidserver.runner.container.Engine

/**
 * Container çalıştığı sürece ön planda kalan hizmet: Android Runner'ı (ve PRoot süreçlerini) arka planda kapatmasın.
 * Son container durunca kendini kapatır.
 */
class ContainerService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val n = Engine.get(this).activeCount()
        if (n == 0) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        startForeground(ID, notification(n))
        return START_NOT_STICKY
    }

    private fun notification(n: Int): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.channel_containers), NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_runner)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(resources.getQuantityString(R.plurals.containers_running, n, n))
            .setContentIntent(open)
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val CHANNEL = "containers"
        private const val ID = 1

        /** Çalışan container sayısı değişti: hizmeti başlatır, günceller ya da kapatır. */
        fun update(context: Context, running: Int) {
            val intent = Intent(context, ContainerService::class.java)
            runCatching { if (running > 0) context.startForegroundService(intent) else context.startService(intent) }
        }
    }
}
