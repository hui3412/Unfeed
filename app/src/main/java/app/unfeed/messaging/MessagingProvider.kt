package app.unfeed.messaging

import java.io.File

enum class ConnectionState { OFFLINE, CONNECTING, CONNECTED, RECONNECTING, NEEDS_ATTENTION }

/** [error] is one of the codes in core/igcore/client.go; [url] is the service's own page that solves it. */
data class ConnectionStatus(val state: ConnectionState, val error: String = "", val detail: String = "", val url: String = "")

sealed interface ProviderEvent {
    data class Status(val status: ConnectionStatus) : ProviderEvent
    data class Inbox(val me: Person, val page: ConversationPage) : ProviderEvent
    data class NewMessage(val message: RemoteMessage) : ProviderEvent
    data class Edited(val messageId: String, val text: String) : ProviderEvent
    data class Deleted(val messageId: String) : ProviderEvent
    data class Reacted(val messageId: String, val senderId: String, val emoji: String) : ProviderEvent
    data class Read(val conversationId: String, val userId: String, val timestamp: Long) : ProviderEvent
    data class Unread(val conversationId: String, val unread: Boolean) : ProviderEvent
    data class Typing(val threadId: String, val profileId: String, val active: Boolean) : ProviderEvent
    data class ConversationChanged(
        val conversationId: String, val title: String? = null, val image: String? = null,
        val muted: Boolean? = null, val pinned: Boolean? = null,
    ) : ProviderEvent
    data class ConversationGone(val conversationId: String) : ProviderEvent
    data class Refresh(val conversationId: String) : ProviderEvent
}

/** [code] says what went wrong: network, rate_limited, not_found, logged_out, challenge, file... */
class ProviderException(val code: String, message: String) : Exception(message)

/**
 * One connected account of one messaging service. See docs/ADDING_A_PROVIDER.md.
 *
 * Calls may take a while and throw [ProviderException]. Events are delivered one at a time; the provider
 * must wait for [Listener.onEvent] and deliver a message again later if it throws.
 */
interface MessagingProvider {
    fun interface Listener { suspend fun onEvent(event: ProviderEvent) }

    val service: String
    val capabilities: Capabilities

    fun connect()
    fun disconnect()
    /** Try again now, for example when the phone is back online. */
    fun poke()

    fun newMessageId(): String
    suspend fun conversations(cursor: String, requests: Boolean): ConversationPage
    suspend fun conversation(id: String): RemoteConversation
    suspend fun olderMessages(conversationId: String, cursor: String): MessagePage
    suspend fun sendText(conversationId: String, recipient: Person?, text: String, replyTo: String, localId: String): SentMessage
    suspend fun sendFile(conversationId: String, file: File, mime: String, voice: VoiceInfo?, replyTo: String, localId: String): SentMessage
    suspend fun react(conversationId: String, messageId: String, emoji: String, remove: Boolean)
    suspend fun edit(conversationId: String, messageId: String, text: String)
    suspend fun unsend(threadId: String, messageId: String)
    suspend fun markRead(threadId: String, messageId: String, timestamp: Long)
    suspend fun typing(threadId: String, active: Boolean)
    suspend fun acceptRequest(conversationId: String)
    suspend fun deleteConversation(conversationId: String)
    suspend fun mute(conversationId: String, muted: Boolean)
    suspend fun searchPeople(query: String): List<Person>
    /** Throws not_found when there is no conversation with this person yet. */
    suspend fun conversationWith(person: Person): RemoteConversation
    suspend fun logout()
    fun diagnostics(): String

    /** Service-specific extras stay out of this interface. */
    val stories: StoriesModule? get() = null
    val posts: PostsModule? get() = null
}

data class VoiceInfo(val durationMs: Int, val waveform: List<Float>)
data class Capabilities(val edit: Boolean = true, val unsend: Boolean = true, val reactions: Boolean = true, val voice: Boolean = true)

interface StoriesModule { suspend fun story(profileId: String): Post }
interface PostsModule {
    suspend fun post(mediaId: String, link: String): Post
    /** Sorts a link without loading it. */
    fun inspect(link: String): Share
}
