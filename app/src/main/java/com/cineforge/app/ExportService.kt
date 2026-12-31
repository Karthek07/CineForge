package com.cineforge.app

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat

/**
 * Keeps Amarudu running (foreground priority + a progress notification) while a movie exports,
 * so leaving the app or turning the screen off does not stop the export.
 */
class ExportService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureChannel(this)
        val type = if (Build.VERSION.SDK_INT >= 35) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
        } else {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        }
        runCatching { ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(this, 0), type) }
            .onFailure { e -> CrashLog.log("export", e); runCatching { startForeground(NOTIFICATION_ID, notification(this, 0)) } }
        up = true
        // The export was over before Android had started this service (see [stop]).
        if (over) stopSelf()
        return START_NOT_STICKY
    }

    override fun onDestroy() { up = false; super.onDestroy() }

    /** Android allows such a service only some hours a day; it has to go when told, or the app is closed. The export itself goes on. */
    override fun onTimeout(startId: Int, fgsType: Int) { CrashLog.log("export", "background time is used up"); stopSelf() }

    companion object {
        private const val CHANNEL = "export"
        private var up = false     // main thread
        private var over = false
        private const val NOTIFICATION_ID = 42

        private fun ensureChannel(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL, "Exports", NotificationManager.IMPORTANCE_LOW)
                )
            }
        }

        private fun notification(context: Context, progress: Int, done: Boolean = false) =
            NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_fg)
                .setContentTitle(if (done) "${BuildConfigInfo.APP_NAME} · Movie saved" else "${BuildConfigInfo.APP_NAME} · Exporting movie")
                .setContentText(if (done) "Saved to Movies/${BuildConfigInfo.APP_NAME}" else "$progress%")
                .setOnlyAlertOnce(true)
                .setOngoing(!done)
                .setAutoCancel(done)
                .apply { if (!done) setProgress(100, progress, progress == 0) }
                .setContentIntent(
                    PendingIntent.getActivity(
                        context, 0,
                        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                        PendingIntent.FLAG_IMMUTABLE,
                    )
                )
                .build()

        fun start(context: Context) {
            over = false
            runCatching { ContextCompat.startForegroundService(context, Intent(context, ExportService::class.java)) }
        }

        fun update(context: Context, progress: Int) {
            if (!canNotify(context)) return
            runCatching { NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification(context, progress)) }
        }

        fun stop(context: Context, success: Boolean) {
            // Stopping it before it has shown its notification closes the whole app (an Android rule): then it stops itself.
            over = true
            if (up) context.stopService(Intent(context, ExportService::class.java))
            if (success && canNotify(context)) {
                ensureChannel(context)
                runCatching {
                    NotificationManagerCompat.from(context).notify(NOTIFICATION_ID + 1, notification(context, 100, done = true))
                }
            }
        }

        private fun canNotify(context: Context): Boolean =
            Build.VERSION.SDK_INT < 33 ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
    }
}
