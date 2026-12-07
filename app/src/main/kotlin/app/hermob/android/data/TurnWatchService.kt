package app.hermob.android.data

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import app.hermob.android.MainActivity
import app.hermob.android.R

/**
 * Keeps the app's connection alive while a turn the user started from this phone is still
 * running, so the result can be announced when the app is not on screen. Without it Android
 * freezes the process a few seconds after it leaves the screen (seen on the emulator, API 37)
 * and the socket goes silent.
 *
 * It only runs when the user turned notifications on, shows an ongoing notification for as long
 * as it runs, and stops when the turn ends or after [MAX_RUN_MS], whichever is first. The turn
 * itself runs on the computer either way.
 */
class TurnWatchService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private val giveUp = Runnable { stopSelf() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.channel_waiting), NotificationManager.IMPORTANCE_LOW)
        )
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(getString(R.string.notify_waiting))
            .setContentIntent(open)
            .setOngoing(true)
            .build()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (e: RuntimeException) {
            // Android refused (started too late, or the daily allowance is used up). Not fatal:
            // the result is simply seen when the app is opened again.
            stopSelf()
            return START_NOT_STICKY
        }
        handler.removeCallbacks(giveUp)
        handler.postDelayed(giveUp, MAX_RUN_MS)
        started = this
        // The turn may have ended between the start request and this point.
        if (!wanted) stopNow()
        return START_NOT_STICKY
    }

    private fun stopNow() {
        started = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        stopSelf()
    }

    override fun onDestroy() {
        if (started === this) started = null
        handler.removeCallbacks(giveUp)
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "waiting"
        private const val NOTIFICATION_ID = 2
        const val MAX_RUN_MS = 15 * 60 * 1000L

        @Volatile private var wanted = false
        @Volatile private var started: TurnWatchService? = null

        fun start(context: Context) {
            wanted = true
            try {
                context.startForegroundService(Intent(context, TurnWatchService::class.java))
            } catch (e: RuntimeException) {
                // Not allowed from the background. The turn still runs on the computer.
                wanted = false
            }
        }

        /**
         * Never `stopService` here: Android kills the app if a service asked to run in the
         * foreground is stopped before it got there. A service that has not started yet sees
         * [wanted] and stops itself right after it has.
         */
        fun stop() {
            wanted = false
            val service = started ?: return
            Handler(Looper.getMainLooper()).post { if (!wanted) service.stopNow() }
        }
    }
}
