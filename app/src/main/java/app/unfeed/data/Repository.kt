package app.unfeed.data

import app.unfeed.messaging.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File

/**
 * Everything the screens know about messages. It writes what a provider reports into the database,
 * and the screens only ever read the database, so chats that were synced before also work offline.
 */
class Repository(
    val dao: UnfeedDao,
    private val scope: CoroutineScope,
    private val settings: Settings?,
    private val now: () -> Long = System::currentTimeMillis,
    service: String = "instagram",
) : MessagingProvider.Listener {
    lateinit var provider: MessagingProvider
    private val state = settings?.AccountState(service)

    private val statusFlow = MutableStateFlow(ConnectionStatus(ConnectionState.OFFLINE))
    val status: StateFlow<ConnectionStatus> = statusFlow
    private val meFlow = MutableStateFlow(state?.me?.takeIf { it.isNotEmpty() }?.let { runCatching { json.decodeFromString<Person>(it) }.getOrNull() })
    val me: StateFlow<Person?> = meFlow
    /** Conversation ID to the names of the people typing. */
    private val typingFlow = MutableStateFlow<Map<String, List<String>>>(emptyMap())
    val typing: StateFlow<Map<String, List<String>>> = typingFlow
    private val typingEnds = mutableMapOf<Pair<String, String>, Job>()

    /** The conversation on screen, which never needs a notification. */
    var openConversation: String? = null
    /** Called for messages from other people that arrive while connected. */
    var onIncoming: suspend (Conversation, Message) -> Unit = { _, _ -> }
    var onCall: suspend (ProviderEvent.Call) -> Unit = {}
    var onRead: (conversationId: String) -> Unit = {}

    // Events and answers to requests both change conversations, so only one change happens at a time.
    private val lock = Mutex()
    private val refreshing = mutableMapOf<String, Job>()

    private val myId get() = meFlow.value?.id.orEmpty()

    override suspend fun onEvent(event: ProviderEvent) {
        when (event) {
            is ProviderEvent.Status -> statusFlow.value = event.status
            is ProviderEvent.Inbox -> {
                meFlow.value = event.me
                state?.me = json.encodeToString(event.me)
                if (state?.inboxCursor.isNullOrEmpty()) state?.inboxCursor = event.page.cursor.takeIf { event.page.hasMore } ?: END
                event.page.conversations.forEach { store(it, notify = true) }
            }
            is ProviderEvent.NewMessage -> incoming(event.message)
            is ProviderEvent.Edited -> {
                change(event.messageId) { it.copy(text = event.text, edited = true) }
                dao.message(event.messageId)?.let { m -> changeConversation(m.conversationId) { it.copy(preview = preview(dao.newest(it.id), it)) } }
            }
            is ProviderEvent.Deleted -> removeMessage(event.messageId)
            is ProviderEvent.Reacted -> change(event.messageId) { m ->
                val others = m.reactions.filter { it.senderId != event.senderId }
                m.copy(reactions = if (event.emoji.isEmpty()) others else others + Reaction(event.senderId, event.emoji))
            }
            is ProviderEvent.Read -> {
                changeConversation(event.conversationId) { c ->
                    c.copy(
                        readUpTo = c.readUpTo + (event.userId to maxOf(event.timestamp, c.readUpTo[event.userId] ?: 0)),
                        unread = if (event.userId == myId && event.timestamp >= c.lastActivity) 0 else c.unread,
                    )
                }
                if (event.userId == myId) onRead(event.conversationId)
            }
            is ProviderEvent.Unread -> changeConversation(event.conversationId) { it.copy(unread = if (event.unread) maxOf(1, it.unread) else 0) }
            is ProviderEvent.Typing -> showTyping(event)
            is ProviderEvent.ConversationChanged -> changeConversation(event.conversationId) {
                it.copy(title = event.title ?: it.title, image = event.image ?: it.image, muted = event.muted ?: it.muted, pinned = event.pinned ?: it.pinned)
            }
            is ProviderEvent.ConversationGone -> dao.forget(event.conversationId)
            is ProviderEvent.Refresh -> refreshSoon(event.conversationId)
            is ProviderEvent.History -> store(event.conversation, complete = true)
            is ProviderEvent.People -> rename(event.people)
            is ProviderEvent.Call -> onCall(event)
        }
    }

    private suspend fun rename(people: List<Person>) = lock.withLock {
        val names = people.associateBy { it.id }
        for (c in dao.allConversations()) {
            val updated = c.people.map { p -> names[p.id]?.takeIf { it.name.isNotEmpty() }?.let { p.copy(name = it.name, username = it.username.ifEmpty { p.username }) } ?: p }
            if (updated != c.people) dao.save(c.copy(people = updated))
        }
    }

    /** Disappearing messages, and what was made from them. */
    suspend fun forgetExpired() = dao.expired(now()).forEach { removeMessage(it.id) }

    private suspend fun changeConversation(id: String, change: suspend (Conversation) -> Conversation) = lock.withLock {
        dao.conversation(id)?.let { dao.save(change(it)) }
        Unit
    }

    private suspend fun change(messageId: String, change: (Message) -> Message) = lock.withLock {
        dao.message(messageId)?.let { dao.save(change(it)) }
        Unit
    }

    private suspend fun removeMessage(id: String) = lock.withLock {
        val message = dao.message(id) ?: return@withLock
        dao.deleteMessage(id)
        dao.deleteTranscript(id)
        dao.conversation(message.conversationId)?.let { dao.save(it.copy(preview = preview(dao.newest(it.id), it))) }
        Unit
    }

    private suspend fun incoming(remote: RemoteMessage, again: Boolean = false) {
        val known = lock.withLock {
            val conversation = dao.conversation(remote.conversationId) ?: return@withLock null
            val isNew = dao.message(remote.id) == null
            val message = merge(remote)
            val fromOther = remote.senderId != myId && remote.kind != "system"
            val updated = conversation.copy(
                lastActivity = maxOf(conversation.lastActivity, remote.timestamp),
                unread = when {
                    !fromOther -> if (remote.kind == "system") conversation.unread else 0
                    isNew && openConversation != conversation.id -> conversation.unread + 1
                    else -> conversation.unread
                },
                preview = if (remote.timestamp >= conversation.lastActivity) preview(message, conversation) else conversation.preview,
            )
            dao.save(updated)
            Triple(updated, message, isNew && fromOther)
        }
        if (known == null) {
            if (provider.capabilities.serverHistory) return refreshSoon(remote.conversationId, notify = true)
            // Nobody can be asked for this message again, so the conversation has to exist before it's handled.
            if (again) return
            store(provider.conversation(remote.conversationId).copy(id = remote.conversationId), complete = true)
            return incoming(remote, again = true)
        }
        val (conversation, message, tell) = known
        stopTyping(conversation.id, conversation.person(message.senderId)?.displayName)
        if (tell) onIncoming(conversation, message)
    }

    /** Saves a message from the server without losing what only this phone knows. Call with [lock] held. */
    private suspend fun merge(remote: RemoteMessage): Message {
        val pending = remote.otid.takeIf { it.isNotEmpty() }?.let { dao.pending(it) }
        val old = pending ?: dao.message(remote.id)
        val message = remote.toMessage(old)
        if (pending != null && pending.id != message.id) dao.replacePending(pending.id, message) else dao.save(message)
        return message
    }

    private fun RemoteMessage.toMessage(old: Message?) = Message(
        id, conversationId, otid, senderId, timestamp, kind, if (old != null && old.edited && !provider.capabilities.serverHistory) old.text else text,
        attachments.mapIndexed { i, a ->
            val before = old?.attachments?.getOrNull(i)
            if (before != null && before.kind == a.kind && before.localPath.isNotEmpty()) a.copy(localPath = before.localPath) else a
        },
        share, if (provider.capabilities.serverHistory || old == null) reactions else old.reactions, reply, edited || (old != null && old.edited), forwarded, expiresAt = expiresAt,
    )

    /**
     * Saves a conversation from the server. With [notify], unread messages this phone hasn't seen count as new.
     * The inbox list only has the last few messages, so without [complete] there may be older ones.
     */
    private suspend fun store(remote: RemoteConversation, notify: Boolean = false, complete: Boolean = false): Conversation {
        val fresh = mutableListOf<Message>()
        val saved = lock.withLock {
            val old = dao.conversation(remote.id)
            val read = remote.readUpTo[myId] ?: 0
            for (m in remote.messages) {
                val isNew = dao.message(m.id) == null
                val message = merge(m)
                if (isNew && old != null && m.senderId != myId && m.kind != "system" && m.timestamp > maxOf(read, old.lastActivity)) fresh += message
            }
            // Until the whole gap is known, scrolling up continues from where the server's page ended.
            val gap = old == null || (old.cursor.isEmpty() && old.hasOlder) || (remote.messages.isNotEmpty() && fresh.size == remote.messages.size)
            val kept = old?.takeIf { remote.partial }
            val base = Conversation(
                remote.id, provider.service, remote.threadId.ifEmpty { old?.threadId.orEmpty() }, remote.group, remote.title.ifEmpty { kept?.title.orEmpty() }, remote.image.ifEmpty { kept?.image.orEmpty() },
                remote.users.ifEmpty { kept?.people.orEmpty() }, maxOf(remote.lastActivity, old?.lastActivity ?: 0), if (openConversation == remote.id) 0 else kept?.unread ?: remote.unread,
                kept?.muted ?: remote.muted, kept?.pinned ?: remote.pinned, remote.request,
                (old?.readUpTo.orEmpty().keys + remote.readUpTo.keys).associateWith { maxOf(old?.readUpTo?.get(it) ?: 0, remote.readUpTo[it] ?: 0) },
                if (gap) remote.cursor else old!!.cursor, if (gap) remote.hasOlder || (!complete && remote.cursor.isEmpty()) else old!!.hasOlder,
                draft = old?.draft.orEmpty(),
            )
            base.copy(preview = preview(dao.newest(remote.id), base)).also { dao.save(it) }
        }
        if (notify) fresh.sortedBy { it.timestamp }.forEach { onIncoming(saved, it) }
        return saved
    }

    fun preview(m: Message?, c: Conversation): String {
        if (m == null) return ""
        val what = describe(m)
        return when {
            m.kind == "system" -> what
            m.senderId == myId -> "You: $what"
            c.isGroup -> (c.person(m.senderId)?.displayName?.substringBefore(' ') ?: "Someone") + ": " + what
            else -> what
        }
    }

    private fun showTyping(e: ProviderEvent.Typing) {
        scope.launch {
            val c = dao.conversationByThread(e.threadId) ?: return@launch
            val name = c.people.firstOrNull { it.igid == e.profileId }?.displayName ?: return@launch
            synchronized(typingEnds) { typingEnds.remove(c.id to name)?.cancel() }
            if (!e.active) return@launch stopTyping(c.id, name)
            typingFlow.update { it + (c.id to (it[c.id].orEmpty() - name + name)) }
            val end = scope.launch { delay(6000); stopTyping(c.id, name) }
            synchronized(typingEnds) { typingEnds[c.id to name] = end }
        }
    }

    private fun stopTyping(id: String, name: String?) {
        if (name != null) typingFlow.update { all -> (all[id].orEmpty() - name).let { if (it.isEmpty()) all - id else all + (id to it) } }
    }

    private fun refreshSoon(id: String, notify: Boolean = false): Unit = synchronized(refreshing) {
        if (refreshing[id]?.isActive == true) return
        refreshing[id] = scope.launch {
            for (wait in listOf(300L, 5_000L, 30_000L)) {
                delay(wait)
                try {
                    val isNew = dao.conversation(id) == null
                    val c = store(provider.conversation(id), notify, true)
                    if (isNew && notify && c.unread > 0) dao.newest(id)?.takeIf { it.senderId != myId }?.let { onIncoming(c, it) }
                    return@launch
                } catch (e: ProviderException) {
                    if (e.code == "not_found") return@launch
                }
            }
        }
    }

    // What the screens can do. These throw ProviderException.

    suspend fun refresh(id: String): Conversation = store(provider.conversation(id), complete = true)

    suspend fun loadOlder(id: String) {
        val c = dao.conversation(id) ?: return
        if (!c.hasOlder) return
        if (c.cursor.isEmpty()) { refresh(id); return }
        val page = provider.olderMessages(id, c.cursor)
        lock.withLock {
            page.messages.forEach { merge(it) }
            dao.conversation(id)?.let { dao.save(it.copy(cursor = page.cursor, hasOlder = page.hasOlder && page.cursor.isNotEmpty())) }
        }
    }

    val hasMoreConversations get() = state?.inboxCursor.let { !it.isNullOrEmpty() && it != END }

    suspend fun loadMoreConversations() {
        val cursor = state?.inboxCursor?.takeIf { hasMoreConversations } ?: return
        val page = provider.conversations(cursor, false)
        page.conversations.forEach { store(it) }
        state.inboxCursor = if (page.hasMore) page.cursor else END
    }

    suspend fun loadRequests() = provider.conversations("", true).conversations.forEach { store(it.copy(request = true)) }

    suspend fun acceptRequest(id: String) {
        provider.acceptRequest(id)
        changeConversation(id) { it.copy(request = false) }
    }

    suspend fun deleteConversation(id: String) { provider.deleteConversation(id); dao.forget(id) }
    suspend fun mute(id: String, muted: Boolean) { provider.mute(id, muted); changeConversation(id) { it.copy(muted = muted) } }

    suspend fun markRead(id: String) {
        val c = dao.conversation(id) ?: return
        val newest = dao.newest(id) ?: return
        onRead(id)
        dao.unread(id, 0)
        if (c.unread == 0 || c.request || newest.senderId == myId || settings?.now?.sendReadReceipts == false) return
        runCatching { provider.markRead(c.threadId, newest.id, newest.timestamp) }.onFailure { if (it is CancellationException) throw it }
    }

    suspend fun setTyping(c: Conversation, active: Boolean) {
        if (settings?.now?.sendTyping == false || c.request) return
        runCatching { provider.typing(c.threadId, active) }.onFailure { if (it is CancellationException) throw it }
    }

    suspend fun send(c: Conversation, text: String, reply: Message?) = deliver(outgoing(c, reply).copy(text = text.trim()))

    suspend fun sendFile(c: Conversation, file: File, mime: String, voice: VoiceInfo?, reply: Message?) {
        val kind = when { voice != null || mime.startsWith("audio/") -> "audio"; mime.startsWith("image/") -> "image"; mime.startsWith("video/") -> "video"; else -> "file" }
        val attachment = Attachment(kind, name = mime, durationMs = voice?.durationMs ?: 0, waveform = voice?.waveform.orEmpty(), localPath = file.path)
        deliver(outgoing(c, reply).copy(kind = "media", attachments = listOf(attachment)))
    }

    private fun outgoing(c: Conversation, reply: Message?): Message {
        val otid = provider.newMessageId()
        return Message(
            "local:$otid", c.id, otid, myId, now(), "text", "", emptyList(), null, emptyList(),
            reply?.let { Reply(it.id, it.senderId, describe(it)) }, false, false, SendState.SENDING,
        )
    }

    suspend fun retry(message: Message) = deliver(message.copy(state = SendState.SENDING, timestamp = now()))

    private suspend fun deliver(message: Message) {
        lock.withLock {
            dao.save(message)
            dao.conversation(message.conversationId)?.let { dao.save(it.copy(lastActivity = message.timestamp, preview = preview(message, it), draft = "")) }
        }
        try {
            val reply = message.reply?.id.orEmpty()
            val file = message.attachments.firstOrNull()
            val sent = if (file == null) provider.sendText(message.conversationId, null, message.text, reply, message.otid)
            else provider.sendFile(
                message.conversationId, File(file.localPath), file.name,
                if (file.kind == "audio") VoiceInfo(file.durationMs, file.waveform) else null, reply, message.otid,
            )
            lock.withLock {
                // The server's own copy may have arrived first.
                val pending = dao.message(message.id) ?: return
                val existing = dao.message(sent.id)
                if (existing != null) dao.deleteMessage(message.id)
                else dao.replacePending(message.id, pending.copy(id = sent.id, timestamp = sent.timestamp.takeIf { it > 0 } ?: pending.timestamp, state = SendState.SENT, expiresAt = sent.expiresAt))
            }
        } catch (e: Exception) {
            lock.withLock { dao.message(message.id)?.let { dao.save(it.copy(state = SendState.FAILED)) } }
            throw e
        }
    }

    suspend fun deleteLocal(message: Message) = dao.deleteMessage(message.id)

    /** The conversation with a person, or null if there is none yet. */
    suspend fun conversationWith(person: Person): Conversation? {
        findLocal(person)?.let { return it }
        return try { store(provider.conversationWith(person), complete = true) } catch (e: ProviderException) { if (e.code == "not_found") null else throw e }
    }

    private suspend fun findLocal(person: Person) = dao.directConversations().firstOrNull { it.people.singleOrNull()?.id == person.id }

    /** The first message to someone starts the conversation. */
    suspend fun startConversation(person: Person, text: String): Conversation {
        provider.sendText("", person, text.trim(), "", provider.newMessageId())
        for (wait in listOf(500L, 1500L, 3000L)) {
            delay(wait)
            conversationWith(person)?.let { return it }
        }
        throw ProviderException("network", "The message was sent, but the conversation didn't open yet", provider.name)
    }

    suspend fun react(m: Message, emoji: String) {
        val mine = m.reactions.firstOrNull { it.senderId == myId }?.emoji
        val remove = mine == emoji
        val before = m.reactions
        onEvent(ProviderEvent.Reacted(m.id, myId, if (remove) "" else emoji))
        try { provider.react(m.conversationId, m.id, emoji, remove) } catch (e: Exception) {
            change(m.id) { it.copy(reactions = before) }
            throw e
        }
    }

    suspend fun edit(m: Message, text: String) {
        provider.edit(m.conversationId, m.id, text)
        onEvent(ProviderEvent.Edited(m.id, text))
    }

    suspend fun unsend(m: Message) {
        val c = dao.conversation(m.conversationId) ?: return
        provider.unsend(c.threadId, m.id)
        removeMessage(m.id)
    }

    suspend fun setLocalPath(messageId: String, index: Int, path: String) = change(messageId) { m ->
        m.copy(attachments = m.attachments.mapIndexed { i, a -> if (i == index) a.copy(localPath = path) else a })
    }

    fun setOffline() { statusFlow.value = ConnectionStatus(ConnectionState.OFFLINE) }

    companion object {
        private const val END = "end"

        fun describe(m: Message): String {
            val attachment = m.attachments.firstOrNull()
            return when {
                m.kind == "viewonce" -> "View-once photo or video"
                m.kind == "unsupported" -> "Message Unfeed can't show"
                m.share != null -> when (m.share.kind) {
                    "reel" -> "Sent a Reel"
                    "post" -> "Sent a post"
                    "story" -> m.text.ifBlank { "Shared a Story" }
                    "profile" -> "Shared a profile"
                    else -> m.text.ifBlank { m.share.title.ifBlank { "Sent a link" } }
                }
                attachment != null -> when (attachment.kind) {
                    "audio" -> "Voice message" + if (attachment.durationMs > 0) " · " + clock(attachment.durationMs) else ""
                    "video" -> "Video"
                    "gif" -> "GIF"
                    "sticker" -> "Sticker"
                    "file" -> "File"
                    else -> if (m.attachments.size > 1) "${m.attachments.size} photos" else "Photo"
                }
                else -> m.text
            }
        }

        fun clock(ms: Int) = "%d:%02d".format(java.util.Locale.ROOT, ms / 60000, ms / 1000 % 60)
    }
}
