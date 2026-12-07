package app.hermob.android.data

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import app.hermob.android.MainActivity
import app.hermob.android.R
import app.hermob.core.model.ConnectionId
import app.hermob.core.protocol.EventEnvelope
import app.hermob.core.protocol.GatewayEvent
import java.util.concurrent.ConcurrentHashMap

/**
 * Local notifications for things this app saw happen on a live socket while it was not on
 * screen. There is no push: once Android freezes the app, nothing arrives until it is opened
 * again (PRD NOT-01). The text never contains message content, a command or a chat title.
 */
class Notifier(private val context: Context, private val settings: AppSettings) {
    data class Target(val connectionId: ConnectionId, val profile: String, val sessionId: String, val readOnly: Boolean)

    @Volatile var appVisible: Boolean = false

    private val manager = context.getSystemService(NotificationManager::class.java)
    private val known = ConcurrentHashMap<String, Target>()

    private fun key(connectionId: ConnectionId, profile: String, sessionId: String) = "${connectionId.value}\u0000$profile\u0000$sessionId"

    /** Chats the user opened in this run of the app. Only those can produce a notification. */
    fun track(target: Target) {
        known[key(target.connectionId, target.profile, target.sessionId)] = target
    }

    fun forget(connectionId: ConnectionId) {
        known.keys.removeAll { it.startsWith(connectionId.value + "\u0000") }
        running.removeAll { it.startsWith(connectionId.value + "\u0000") }
        if (running.isEmpty()) TurnWatchService.stop()
    }

    private val running = ConcurrentHashMap.newKeySet<String>()

    /**
     * The user just sent a message in this chat. While its turn runs, and only if notifications
     * are on, a foreground service keeps the connection alive so the result can be announced.
     */
    fun turnStarted(connectionId: ConnectionId, profile: String, sessionId: String) {
        if (!settings.notifications.value || !manager.areNotificationsEnabled()) return
        if (running.add(key(connectionId, profile, sessionId)) && running.size == 1) TurnWatchService.start(context)
    }

    private fun turnEnded(scope: String) {
        if (running.remove(scope) && running.isEmpty()) TurnWatchService.stop()
    }

    fun onEvent(connectionId: ConnectionId, profile: String, envelope: EventEnvelope) {
        val sessionId = envelope.sessionId ?: return
        val done = envelope.event
        // Only the end of the reply counts. `session.info` also reports "not running" just before a turn starts.
        if (done is GatewayEvent.MessageComplete) turnEnded(key(connectionId, profile, sessionId))
        if (appVisible || !settings.notifications.value) return
        val target = known[key(connectionId, profile, sessionId)] ?: return
        val (channel, text) = when (val event = envelope.event) {
            is GatewayEvent.ApprovalRequest, is GatewayEvent.ClarifyRequest -> CHANNEL_INPUT to R.string.notify_needs_answer
            is GatewayEvent.MessageComplete ->
                CHANNEL_REPLY to (if (event.status == "error") R.string.notify_turn_failed else R.string.notify_reply_ready)
            else -> return
        }
        if (!manager.areNotificationsEnabled()) return
        ensureChannels()
        val id = key(connectionId, profile, sessionId).hashCode()
        val open = Intent(context, MainActivity::class.java)
            .setAction(ACTION_OPEN_CHAT)
            // Makes each chat's PendingIntent distinct, so one notification cannot open another chat.
            .setData(android.net.Uri.fromParts("hermob", "chat", id.toString()))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra(EXTRA_CONNECTION, connectionId.value)
            .putExtra(EXTRA_PROFILE, profile)
            .putExtra(EXTRA_SESSION, sessionId)
            .putExtra(EXTRA_READ_ONLY, target.readOnly)
        val pending = PendingIntent.getActivity(context, id, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val line = context.getString(text, profile)
        val notification = Notification.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.getString(R.string.app_name))
            .setContentText(line)
            .setContentIntent(pending)
            .setAutoCancel(true)
            // The same wording on the lock screen. No actions: answering always happens in the app.
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(
                Notification.Builder(context, channel).setSmallIcon(R.drawable.ic_notification)
                    .setContentTitle(context.getString(R.string.app_name))
                    .setContentText(context.getString(R.string.notify_public)).build()
            )
            .build()
        try {
            manager.notify(id, notification)
        } catch (e: SecurityException) {
            // Permission was withdrawn between the check and the post.
        }
    }

    fun cancel(connectionId: ConnectionId, profile: String, sessionId: String) {
        manager.cancel(key(connectionId, profile, sessionId).hashCode())
    }

    private fun ensureChannels() {
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_REPLY, context.getString(R.string.channel_replies), NotificationManager.IMPORTANCE_DEFAULT)
        )
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_INPUT, context.getString(R.string.channel_input), NotificationManager.IMPORTANCE_HIGH)
        )
    }

    companion object {
        const val ACTION_OPEN_CHAT = "app.hermob.android.OPEN_CHAT"
        const val EXTRA_CONNECTION = "connection"
        const val EXTRA_PROFILE = "profile"
        const val EXTRA_SESSION = "session"
        const val EXTRA_READ_ONLY = "read_only"
        private const val CHANNEL_REPLY = "replies"
        private const val CHANNEL_INPUT = "input"
    }
}
