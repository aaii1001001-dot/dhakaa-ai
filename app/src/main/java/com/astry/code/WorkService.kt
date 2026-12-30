package com.astry.code

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.ServiceCompat

/** Keeps the connection alive while an agent works and the user is in another app. It does no work itself. */
class WorkService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(CHANNEL, "عمل الوكلاء", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_stat_astry).setContentTitle("ASTRY يعمل على طلبك").setContentText("اضغط للرجوع إلى المحادثة").setContentIntent(open).setOngoing(true).build()
        try {
            ServiceCompat.startForeground(this, 1, n, if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0)
        } catch (_: IllegalStateException) { stopSelf() } // the daily background allowance is used up
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) = stopSelf()

    companion object {
        private const val CHANNEL = "work"
        /**
         * Runs start from a tap, so the app is visible and a plain start is allowed. startForegroundService would crash
         * the app when a run ends before the service is up. If Android refuses, the run goes on without it.
         */
        fun start(c: Context) { runCatching { c.startService(Intent(c, WorkService::class.java)) } }
        fun stop(c: Context) { c.stopService(Intent(c, WorkService::class.java)) }
    }
}
