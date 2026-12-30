package app.unfeed.demo

import app.unfeed.messaging.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

/** Fictional chats for trying the app without an account. It never uses the network. */
class DemoProvider(private val listener: MessagingProvider.Listener, private val scope: CoroutineScope, private val now: () -> Long = System::currentTimeMillis) : MessagingProvider {
    override val service = "demo"
    override val name = "The demo"
    override val capabilities = Capabilities(requests = false)
    private var next = 1

    private val me = Person("me", "me", "you", "You")
    private val people = listOf("Alex", "Emma", "Sam", "Julia", "Nathan").map {
        Person(it.lowercase(), it.lowercase(), it.lowercase() + ".demo", it)
    }
    private val minute = 60_000L

    private fun text(c: String, n: Int, from: String, ago: Long, text: String) = RemoteMessage("$c-$n", c, senderId = from, timestamp = now() - ago * minute, text = text)

    private fun chats(): List<RemoteConversation> {
        fun chat(id: String, users: List<Person>, unread: Int, messages: List<RemoteMessage>, title: String = "") = RemoteConversation(
            id, "t-$id", id, users.size > 1, title, users = users, lastActivity = messages.maxOf { it.timestamp }, unread = unread,
            readUpTo = mapOf("me" to messages.maxOf { it.timestamp } - unread, users[0].id to now()), messages = messages,
        )
        val (alex, emma, sam, julia, nathan) = people
        return listOf(
            chat("c-alex", listOf(alex), 1, listOf(
                text("c-alex", 1, "alex", 50, "Are you coming on Saturday?"),
                text("c-alex", 2, "me", 45, "Yes! What time?").copy(reactions = listOf(Reaction("alex", "❤️"))),
                text("c-alex", 3, "alex", 40, "Around 7. Bring a jacket, it gets cold by the water"),
                RemoteMessage("c-alex-4", "c-alex", senderId = "alex", timestamp = now() - minute, kind = "share",
                    share = Share("reel", "https://www.instagram.com/reel/demo/", "1", "trail.demo", "Sunrise from the top of the ridge")),
            )),
            chat("c-emma", listOf(emma), 1, listOf(
                text("c-emma", 1, "me", 30, "How did it go?"),
                RemoteMessage("c-emma-2", "c-emma", senderId = "emma", timestamp = now() - 5 * minute, kind = "media", attachments = listOf(
                    Attachment("audio", "demo", "demo:voice", durationMs = 11_000, waveform = List(44) { 0.15f + 0.8f * kotlin.math.abs(kotlin.math.sin(it * 0.9f) * kotlin.math.cos(it * 0.23f)) }))),
            )),
            chat("c-friends", listOf(sam, alex, julia), 0, listOf(
                text("c-friends", 1, "julia", 20, "Movie night on Friday?"),
                text("c-friends", 2, "me", 15, "I'm in 🍿"),
                text("c-friends", 3, "sam", 12, "Sounds good!").copy(reply = Reply("c-friends-1", "julia", "Movie night on Friday?")),
            ), "Friends"),
            chat("c-julia", listOf(julia), 0, listOf(text("c-julia", 1, "me", 70, "Library at 10?"), text("c-julia", 2, "julia", 60, "See you tomorrow!"))),
            chat("c-nathan", listOf(nathan), 0, listOf(text("c-nathan", 1, "nathan", 120, "Thanks for the notes, they really helped"))),
        )
    }

    override fun connect() {
        scope.launch {
            listener.onEvent(ProviderEvent.Status(ConnectionStatus(ConnectionState.CONNECTED)))
            listener.onEvent(ProviderEvent.Inbox(me, ConversationPage(chats())))
        }
    }

    /** A pretend call that plays back what the microphone hears, one second later. */
    override val calls = object : CallsModule {
        private var id = ""
        private var chat = ""
        private val sound = ArrayDeque<ByteArray>()
        override var speaker: ((ByteArray) -> Unit)? = null
        override val lastStarted get() = id
        private suspend fun tell(state: CallState, reason: String = "") = listener.onEvent(ProviderEvent.Call(id, chat, false, state, reason))
        override suspend fun start(conversationId: String) {
            id = newMessageId(); chat = conversationId
            val mine = id
            synchronized(sound) { sound.clear() }
            for ((state, wait) in listOf(CallState.CALLING to 1500L, CallState.CONNECTING to 500L, CallState.ACTIVE to 0L)) if (id == mine) { tell(state); delay(wait) }
        }
        override suspend fun answer(id: String) {}
        override suspend fun hangUp(id: String) { if (id == this.id) { tell(CallState.ENDED, "hangup"); this.id = "" } }
        override suspend fun mute(id: String, muted: Boolean) {}
        override fun hear(pcm: ByteArray) {
            val old = synchronized(sound) { sound.addLast(pcm); if (sound.sumOf { it.size } > 32_000) sound.removeFirst() else null }
            if (old != null) speaker?.invoke(old)
        }
    }

    override fun disconnect() {}
    override fun poke() {}
    override fun newMessageId() = "demo-${now()}-${next++}"
    override suspend fun conversations(cursor: String, requests: Boolean) = ConversationPage()
    override suspend fun conversation(id: String) = chats().firstOrNull { it.id == id } ?: throw ProviderException("not_found", "No such chat")
    override suspend fun olderMessages(conversationId: String, cursor: String) = MessagePage()

    override suspend fun sendText(conversationId: String, recipient: Person?, text: String, replyTo: String, localId: String): SentMessage {
        delay(400)
        val from = chats().firstOrNull { it.id == conversationId }?.users?.first()
        if (from != null) scope.launch {
            delay(1000)
            listener.onEvent(ProviderEvent.Typing("t-$conversationId", from.igid, true))
            delay(1800)
            listener.onEvent(ProviderEvent.NewMessage(RemoteMessage(newMessageId(), conversationId, senderId = from.id, timestamp = now(), text = "This is a demo, so I only know one answer 🙂")))
        }
        return SentMessage("sent-$localId", now())
    }

    override suspend fun sendFile(conversationId: String, file: File, mime: String, voice: VoiceInfo?, replyTo: String, localId: String): SentMessage {
        delay(400)
        return SentMessage("sent-$localId", now())
    }

    override suspend fun react(conversationId: String, messageId: String, emoji: String, remove: Boolean) {}
    override suspend fun edit(conversationId: String, messageId: String, text: String) {}
    override suspend fun unsend(threadId: String, messageId: String) {}
    override suspend fun markRead(threadId: String, messageId: String, timestamp: Long) {}
    override suspend fun typing(threadId: String, active: Boolean) {}
    override suspend fun acceptRequest(conversationId: String) {}
    override suspend fun deleteConversation(conversationId: String) {}
    override suspend fun mute(conversationId: String, muted: Boolean) {}
    override suspend fun searchPeople(query: String) = people.filter { query.lowercase() in it.username }
    override suspend fun conversationWith(person: Person) = chats().firstOrNull { !it.group && it.users.single().id == person.id } ?: throw ProviderException("not_found", "No chat yet")
    override suspend fun logout() {}
    override fun diagnostics() = "Demo mode: nothing is connected."
}
