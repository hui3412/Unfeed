package app.unfeed.notify

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.RemoteInput
import androidx.core.net.toUri
import app.unfeed.App
import app.unfeed.MainActivity
import app.unfeed.R
import app.unfeed.data.Conversation
import app.unfeed.data.Message
import app.unfeed.data.Repository
import kotlinx.coroutines.launch
import androidx.core.app.Person as NotificationPerson

class Notifier(private val context: Context, private val hideText: () -> Boolean) {
    private val manager = NotificationManagerCompat.from(context)

    init {
        context.getSystemService(NotificationManager::class.java).createNotificationChannels(
            listOf(
                NotificationChannel(MESSAGES, "Messages", NotificationManager.IMPORTANCE_HIGH),
                NotificationChannel(REQUESTS, "Message requests", NotificationManager.IMPORTANCE_LOW),
                NotificationChannel(ACCOUNT, "Account problems", NotificationManager.IMPORTANCE_DEFAULT),
                NotificationChannel(CONNECTION, "Staying connected", NotificationManager.IMPORTANCE_MIN).apply { setShowBadge(false) },
            )
        )
    }

    private val allowed get() = android.os.Build.VERSION.SDK_INT < 33 ||
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    fun open(conversationId: String?): PendingIntent = PendingIntent.getActivity(
        context, 0,
        Intent(context, MainActivity::class.java).setAction(Intent.ACTION_VIEW).setData("unfeed:conversation/${conversationId.orEmpty()}".toUri())
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun action(name: String, conversationId: String, mutable: Boolean) = PendingIntent.getBroadcast(
        context, 0, Intent(context, NotificationActions::class.java).setAction(name).setData("unfeed:$name/$conversationId".toUri()),
        PendingIntent.FLAG_UPDATE_CURRENT or if (mutable) PendingIntent.FLAG_MUTABLE else PendingIntent.FLAG_IMMUTABLE,
    )

    @Synchronized fun show(c: Conversation, m: Message) {
        if (!allowed || c.muted) return
        val tag = c.id
        val hidden = hideText()
        val old = manager.activeNotifications.firstOrNull { it.tag == tag }?.notification
        val style = old?.let { NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(it) }
            ?: NotificationCompat.MessagingStyle(NotificationPerson.Builder().setName("You").build())
        val sender = c.person(m.senderId)?.displayName ?: c.displayTitle
        style.isGroupConversation = c.isGroup
        if (c.isGroup) style.conversationTitle = c.displayTitle
        style.addMessage(if (hidden) "New message" else Repository.describe(m), m.timestamp, NotificationPerson.Builder().setName(sender).setKey(m.senderId).build())
        val builder = NotificationCompat.Builder(context, if (c.request) REQUESTS else MESSAGES)
            .setSmallIcon(R.drawable.ic_notification).setStyle(style).setContentIntent(open(c.id)).setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE).setWhen(m.timestamp).setShowWhen(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
        if (!c.request) {
            builder.addAction(
                NotificationCompat.Action.Builder(0, "Reply", action(REPLY, c.id, true))
                    .addRemoteInput(RemoteInput.Builder(REPLY).setLabel("Message").build())
                    .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY).setShowsUserInterface(false).build()
            )
            builder.addAction(
                NotificationCompat.Action.Builder(0, "Mark as read", action(READ, c.id, false))
                    .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_MARK_AS_READ).setShowsUserInterface(false).build()
            )
        }
        @Suppress("MissingPermission") manager.notify(tag, 1, builder.build())
    }

    fun clear(conversationId: String) = manager.cancel(conversationId, 1)
    fun clearAll() = manager.cancelAll()

    fun accountProblem(show: Boolean) {
        if (!show) return manager.cancel("account", 2)
        if (!allowed) return
        val n = NotificationCompat.Builder(context, ACCOUNT).setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("Instagram needs your attention").setContentText("Open Unfeed to get your messages again")
            .setContentIntent(open(null)).setAutoCancel(true).build()
        @Suppress("MissingPermission") manager.notify("account", 2, n)
    }

    fun connection(text: String): Notification = NotificationCompat.Builder(context, CONNECTION)
        .setSmallIcon(R.drawable.ic_notification).setContentTitle(text).setOngoing(true).setSilent(true)
        .setContentIntent(open(null)).setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_DEFERRED).build()

    companion object {
        const val REPLY = "reply"
        const val READ = "read"
        const val CONNECTION_ID = 3
        private const val MESSAGES = "messages"
        private const val REQUESTS = "requests"
        private const val ACCOUNT = "account"
        private const val CONNECTION = "connection"
    }
}

class NotificationActions : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as App
        val id = intent.data?.schemeSpecificPart?.substringAfter('/') ?: return
        val text = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(Notifier.REPLY)?.toString()
        val pending = goAsync()
        app.scope.launch {
            try {
                val account = app.account ?: return@launch
                app.keepConnected("reply", 20_000)
                val c = account.repository.dao.conversation(id) ?: return@launch
                if (intent.action == Notifier.REPLY && !text.isNullOrBlank()) runCatching { account.repository.send(c, text, null) }
                account.repository.markRead(id)
            } finally {
                app.notifier.clear(id)
                pending.finish()
            }
        }
    }
}
