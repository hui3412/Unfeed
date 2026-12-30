package app.unfeed.messaging

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

// The Go libraries in core/ report everything as JSON. This turns it into the app's own types.

/** Go puts a code in front of the message of an error. */
fun <T> guarded(service: String, block: () -> T): T = try { block() } catch (e: Exception) { throw toProviderException(e.message.orEmpty(), service) }

fun toProviderException(message: String, service: String): ProviderException {
    val code = message.substringBefore(':').takeIf { it in CODES }
    return ProviderException(code ?: "unknown", if (code != null) message.substringAfter(": ") else message, service)
}

private val CODES = setOf("challenge", "consent", "suspended", "restricted", "logged_out", "rate_limited", "not_found", "network", "file", "refused", "phone")

internal fun JsonObject.text(key: String) = get(key)?.jsonPrimitive?.content.orEmpty()

@Serializable
private data class InboxEvent(val viewer: Person, val conversations: List<RemoteConversation> = emptyList(), val cursor: String = "", val hasMore: Boolean = false)

internal fun parseEvent(e: JsonObject): ProviderEvent? {
    val conversation = e.text("conversationId")
    return when (e.text("type")) {
        "status" -> ProviderEvent.Status(
            ConnectionStatus(
                when (e.text("state")) {
                    "connected" -> ConnectionState.CONNECTED
                    "connecting" -> ConnectionState.CONNECTING
                    "reconnecting" -> ConnectionState.RECONNECTING
                    else -> ConnectionState.NEEDS_ATTENTION
                },
                e.text("error"), e.text("detail"), e.text("url"),
            )
        )
        "inbox" -> json.decodeFromJsonElement<InboxEvent>(e).let { ProviderEvent.Inbox(it.viewer, ConversationPage(it.conversations, it.cursor, it.hasMore)) }
        "message" -> ProviderEvent.NewMessage(json.decodeFromJsonElement(e.getValue("message")))
        "edit" -> ProviderEvent.Edited(e.text("messageId"), e.text("text"))
        "delete" -> ProviderEvent.Deleted(e.text("messageId"))
        "reaction" -> ProviderEvent.Reacted(e.text("messageId"), e.text("senderId"), e.text("emoji"))
        "read" -> ProviderEvent.Read(conversation, e.text("userId"), e.getValue("timestamp").jsonPrimitive.long)
        "unread" -> ProviderEvent.Unread(conversation, e.getValue("unread").jsonPrimitive.boolean)
        "typing" -> ProviderEvent.Typing(e.text("threadId"), e.text("igid"), e.getValue("active").jsonPrimitive.boolean)
        "conversation" -> ProviderEvent.ConversationChanged(
            conversation, e["title"]?.jsonPrimitive?.content, e["image"]?.jsonPrimitive?.content,
            e["muted"]?.jsonPrimitive?.boolean, e["pinned"]?.jsonPrimitive?.boolean,
        )
        "conversationDeleted" -> ProviderEvent.ConversationGone(conversation)
        "refresh" -> ProviderEvent.Refresh(conversation)
        "call" -> ProviderEvent.Call(
            e.text("callId"), conversation, e.getValue("incoming").jsonPrimitive.boolean,
            CallState.entries.firstOrNull { it.name.equals(e.text("state"), true) } ?: return null, e.text("reason"),
        )
        "history" -> ProviderEvent.History(json.decodeFromJsonElement(e.getValue("conversation")))
        "people" -> ProviderEvent.People(json.decodeFromJsonElement(e.getValue("people")))
        else -> null
    }
}
