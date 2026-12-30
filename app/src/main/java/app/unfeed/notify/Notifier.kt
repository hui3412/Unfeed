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
import android.media.AudioAttributes
import android.media.RingtoneManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.RemoteInput
import androidx.core.net.toUri
import app.unfeed.App
import app.unfeed.MainActivity
import app.unfeed.R
import app.unfeed.call.CallActions
import app.unfeed.call.CallActivity
import app.unfeed.data.Conversation
import app.unfeed.data.Message
import app.unfeed.data.Repository
import app.unfeed.messaging.MessagingProvider
import app.unfeed.messaging.Person
import kotlinx.coroutines.launch
import androidx.core.app.Person as NotificationPerson

class Notifier(private val context: Context, private val hideText: () -> Boolean) {
    private val manager = NotificationManagerCompat.from(context)

    init {
        context.getSystemService(NotificationManager::class.java).createNotificationChannels(
            listOf(
                NotificationChannel(CALLS, "Calls", NotificationManager.IMPORTANCE_HIGH).apply {
                    setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE), AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE).build())
                    enableVibration(true)
                },
                NotificationChannel(ONGOING, "Ongoing call", NotificationManager.IMPORTANCE_LOW),
                NotificationChannel(MESSAGES, "Messages", NotificationManager.IMPORTANCE_HIGH),
                NotificationChannel(REQUESTS, "Message requests", NotificationManager.IMPORTANCE_LOW),
                NotificationChannel(ACCOUNT, "Account problems", NotificationManager.IMPORTANCE_DEFAULT),
                NotificationChannel(CONNECTION, "Staying connected", NotificationManager.IMPORTANCE_MIN).apply { setShowBadge(false) },
            )
        )
    }

    private val allowed get() = android.os.Build.VERSION.SDK_INT < 33 ||
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    fun open(service: String = "", conversationId: String = ""): PendingIntent = PendingIntent.getActivity(
        context, 0,
        Intent(context, MainActivity::class.java).setAction(Intent.ACTION_VIEW).setData("unfeed:conversation/$service/$conversationId".toUri())
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun action(name: String, c: Conversation, mutable: Boolean) = PendingIntent.getBroadcast(
        context, 0, Intent(context, NotificationActions::class.java).setAction(name).setData("unfeed:$name/${c.service}/${c.id}".toUri()),
        PendingIntent.FLAG_UPDATE_CURRENT or if (mutable) PendingIntent.FLAG_MUTABLE else PendingIntent.FLAG_IMMUTABLE,
    )

    @Synchronized fun show(c: Conversation, m: Message) {
        if (!allowed || c.muted) return
        val tag = c.service + "/" + c.id
        val hidden = hideText()
        val old = manager.activeNotifications.firstOrNull { it.tag == tag }?.notification
        val style = old?.let { NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(it) }
            ?: NotificationCompat.MessagingStyle(NotificationPerson.Builder().setName("You").build())
        val sender = c.person(m.senderId)?.displayName ?: c.displayTitle
        style.isGroupConversation = c.isGroup
        if (c.isGroup) style.conversationTitle = c.displayTitle
        style.addMessage(if (hidden) "New message" else Repository.describe(m), m.timestamp, NotificationPerson.Builder().setName(sender).setKey(m.senderId).build())
        val builder = NotificationCompat.Builder(context, if (c.request) REQUESTS else MESSAGES)
            .setSmallIcon(R.drawable.ic_notification).setStyle(style).setContentIntent(open(c.service, c.id)).setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE).setWhen(m.timestamp).setShowWhen(true)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
        if (!c.request) {
            builder.addAction(
                NotificationCompat.Action.Builder(0, "Reply", action(REPLY, c, true))
                    .addRemoteInput(RemoteInput.Builder(REPLY).setLabel("Message").build())
                    .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY).setShowsUserInterface(false).build()
            )
            builder.addAction(
                NotificationCompat.Action.Builder(0, "Mark as read", action(READ, c, false))
                    .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_MARK_AS_READ).setShowsUserInterface(false).build()
            )
        }
        @Suppress("MissingPermission") manager.notify(tag, 1, builder.build())
    }

    private fun callScreen(answer: Boolean): PendingIntent = PendingIntent.getActivity(
        context, 0, Intent(context, CallActivity::class.java).setAction(if (answer) CallActivity.ANSWER else null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
    private fun hangUp() = PendingIntent.getBroadcast(context, 0, Intent(context, CallActions::class.java), PendingIntent.FLAG_IMMUTABLE)
    private fun caller(p: Person?) = NotificationPerson.Builder().setName(p?.displayName ?: "Call").setImportant(true).build()

    fun ring(p: Person) {
        if (!allowed) return
        val n = NotificationCompat.Builder(context, CALLS).setSmallIcon(R.drawable.ic_notification).setContentTitle(p.displayName).setContentText("Incoming call")
            .setStyle(NotificationCompat.CallStyle.forIncomingCall(caller(p), hangUp(), callScreen(true)))
            .setCategory(NotificationCompat.CATEGORY_CALL).setPriority(NotificationCompat.PRIORITY_MAX).setOngoing(true).setTimeoutAfter(80_000)
            .setContentIntent(callScreen(false)).setFullScreenIntent(callScreen(false), true).build()
        n.flags = n.flags or Notification.FLAG_INSISTENT // rings until it's answered
        @Suppress("MissingPermission") manager.notify("ring", CALL_ID, n)
    }

    fun stopRinging() = manager.cancel("ring", CALL_ID)

    fun ongoing(p: Person?): Notification = NotificationCompat.Builder(context, ONGOING).setSmallIcon(R.drawable.ic_notification).setContentTitle(p?.displayName ?: "Call").setContentText("Ongoing call")
        .setStyle(NotificationCompat.CallStyle.forOngoingCall(caller(p), hangUp())).setCategory(NotificationCompat.CATEGORY_CALL).setOngoing(true).setSilent(true)
        .setContentIntent(callScreen(false)).setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE).build()

    fun missed(service: String, conversationId: String, p: Person) {
        if (!allowed) return
        val n = NotificationCompat.Builder(context, MESSAGES).setSmallIcon(R.drawable.ic_notification).setContentTitle(p.displayName).setContentText("Missed call")
            .setCategory(NotificationCompat.CATEGORY_MISSED_CALL).setAutoCancel(true).setContentIntent(open(service, conversationId)).build()
        @Suppress("MissingPermission") manager.notify("missed/$service/$conversationId", CALL_ID, n)
    }

    fun clear(service: String, conversationId: String) = manager.cancel("$service/$conversationId", 1)
    fun clearAll() = manager.cancelAll()

    fun accountProblem(provider: MessagingProvider, show: Boolean) {
        val tag = "account " + provider.service
        if (!show) return manager.cancel(tag, 2)
        if (!allowed) return
        val n = NotificationCompat.Builder(context, ACCOUNT).setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("${provider.name} needs your attention").setContentText("Open Unfeed to get your messages again")
            .setContentIntent(open()).setAutoCancel(true).build()
        @Suppress("MissingPermission") manager.notify(tag, 2, n)
    }

    fun connection(text: String): Notification = NotificationCompat.Builder(context, CONNECTION)
        .setSmallIcon(R.drawable.ic_notification).setContentTitle(text).setOngoing(true).setSilent(true)
        .setContentIntent(open()).setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_DEFERRED).build()

    companion object {
        const val REPLY = "reply"
        const val READ = "read"
        const val CONNECTION_ID = 3
        const val CALL_ID = 4
        private const val CALLS = "calls"
        private const val ONGOING = "ongoing"
        private const val MESSAGES = "messages"
        private const val REQUESTS = "requests"
        private const val ACCOUNT = "account"
        private const val CONNECTION = "connection"
    }
}

class NotificationActions : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as App
        val (service, id) = intent.data?.schemeSpecificPart?.split('/', limit = 3)?.takeIf { it.size == 3 }?.let { it[1] to it[2] } ?: return
        val text = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(Notifier.REPLY)?.toString()
        val pending = goAsync()
        app.scope.launch {
            try {
                val account = app.account(service) ?: return@launch
                app.keepConnected("reply", 20_000)
                val c = account.repository.dao.conversation(id) ?: return@launch
                if (intent.action == Notifier.REPLY && !text.isNullOrBlank()) runCatching { account.repository.send(c, text, null) }
                account.repository.markRead(id)
            } finally {
                app.notifier.clear(service, id)
                pending.finish()
            }
        }
    }
}
