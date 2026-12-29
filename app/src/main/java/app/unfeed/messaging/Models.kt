package app.unfeed.messaging

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Shared by every messaging service. The names match the JSON made by core/. */
val json = Json { ignoreUnknownKeys = true; encodeDefaults = false; coerceInputValues = true }

@Serializable
data class Person(
    val id: String,
    /** The ID used by the service's profile and Story pages. */
    val igid: String = "",
    val username: String = "",
    val name: String = "",
    val avatar: String = "",
    val verified: Boolean = false,
    val storyAt: Long = 0,
    val storySeenAt: Long = 0,
) {
    val displayName get() = name.ifBlank { username.ifBlank { "Unknown" } }
    fun hasStory(nowSeconds: Long) = storyAt > nowSeconds - 24 * 3600
}

@Serializable
data class Attachment(
    val kind: String,
    val id: String = "",
    val url: String = "",
    val preview: String = "",
    val width: Int = 0,
    val height: Int = 0,
    val durationMs: Int = 0,
    val waveform: List<Float> = emptyList(),
    val name: String = "",
    /** Set for files sent from this phone, or already downloaded. */
    val localPath: String = "",
)

@Serializable
data class Share(
    val kind: String,
    val url: String = "",
    val mediaId: String = "",
    val author: String = "",
    val title: String = "",
    val subtitle: String = "",
    val preview: String = "",
    val width: Int = 0,
    val height: Int = 0,
)

@Serializable
data class Reaction(val senderId: String, val emoji: String)

@Serializable
data class Reply(val id: String, val senderId: String = "", val text: String = "")

@Serializable
data class RemoteMessage(
    val id: String,
    val conversationId: String,
    val otid: String = "",
    val senderId: String,
    val timestamp: Long,
    val kind: String = "text",
    val text: String = "",
    val attachments: List<Attachment> = emptyList(),
    val share: Share? = null,
    val reactions: List<Reaction> = emptyList(),
    val reply: Reply? = null,
    val edited: Boolean = false,
    val forwarded: Boolean = false,
    /** For disappearing messages, otherwise 0. */
    val expiresAt: Long = 0,
)

@Serializable
data class RemoteConversation(
    val id: String,
    val threadId: String = "",
    val key: String = "",
    val group: Boolean = false,
    val title: String = "",
    val image: String = "",
    val users: List<Person> = emptyList(),
    val lastActivity: Long = 0,
    val unread: Int = 0,
    val muted: Boolean = false,
    val pinned: Boolean = false,
    val request: Boolean = false,
    val readUpTo: Map<String, Long> = emptyMap(),
    val messages: List<RemoteMessage> = emptyList(),
    val cursor: String = "",
    val hasOlder: Boolean = false,
    /** Only fills in what this phone doesn't know yet, for services that can't be asked for the whole state. */
    val partial: Boolean = false,
)

@Serializable
data class ConversationPage(val conversations: List<RemoteConversation> = emptyList(), val cursor: String = "", val hasMore: Boolean = false)

@Serializable
data class MessagePage(val messages: List<RemoteMessage> = emptyList(), val cursor: String = "", val hasOlder: Boolean = false)

@Serializable
data class SentMessage(val id: String, val timestamp: Long, val expiresAt: Long = 0)

@Serializable
data class MediaItem(
    val video: Boolean = false,
    val url: String = "",
    val preview: String = "",
    val width: Int = 0,
    val height: Int = 0,
    val duration: Double = 0.0,
    val mediaId: String = "",
    val takenAt: Long = 0,
    val expiringAt: Long = 0,
    val caption: String = "",
)

/** One shared Reel, one post, or one person's Story. Never a feed. */
@Serializable
data class Post(
    val author: String = "",
    val authorName: String = "",
    val authorId: String = "",
    val authorAvatar: String = "",
    val caption: String = "",
    val code: String = "",
    val likes: Int = 0,
    val comments: Int = 0,
    val items: List<MediaItem> = emptyList(),
)
