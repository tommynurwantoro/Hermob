package app.hermob.android.auth

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import app.hermob.android.R

/**
 * Keeps the process running while the user is in the browser signing in.
 *
 * Without it Android freezes the app about a minute after it leaves the screen (seen on the
 * emulator, API 37), the loopback redirect listener stops answering, and tapping "Sign in" on the
 * gateway's page appears to do nothing. A `shortService` runs for at most three minutes, which
 * is also the sign-in time limit.
 */
class SignInKeepAliveService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.sign_in_channel), NotificationManager.IMPORTANCE_LOW)
        )
        val notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_lock_idle_lock)
            .setContentTitle(getString(R.string.sign_in_waiting))
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int) {
        stopSelf()
    }

    companion object {
        private const val CHANNEL = "sign_in"
        private const val NOTIFICATION_ID = 1

        /** Shorter than the three minute `shortService` limit. */
        const val MAX_WAIT_MS = 170_000L

        fun start(context: Context) {
            context.startForegroundService(Intent(context, SignInKeepAliveService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, SignInKeepAliveService::class.java))
        }
    }
}
