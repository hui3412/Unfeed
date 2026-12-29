package app.unfeed.instagram

import app.unfeed.go.igcore.Client
import app.unfeed.go.igcore.Igcore
import app.unfeed.messaging.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.io.File

/** Instagram, through the Go library in core/. [onSession] must store the session encrypted. */
class InstagramProvider(
    session: String,
    private val onSession: (String) -> Unit,
    private val listener: MessagingProvider.Listener,
) : MessagingProvider {
    override val service = "instagram"
    override val name = NAME
    override val capabilities = Capabilities()

    // Go waits for this to return, so events stay in order and are stored before the next one arrives.
    private val client: Client = guarded(NAME) { Igcore.newClient(session) { raw -> runBlocking { handle(raw) } } }

    private suspend fun handle(raw: String) {
        val e = json.parseToJsonElement(raw).jsonObject
        if (e.text("type") == "session") return onSession(e.getValue("session").toString())
        parseEvent(e)?.let { listener.onEvent(it) }
    }

    override fun connect() = client.connect()
    override fun disconnect() = client.disconnect()
    override fun poke() = client.poke()
    override fun newMessageId(): String = Igcore.newOTID()
    override fun diagnostics(): String = client.diagnostics()

    private suspend inline fun <reified T> call(crossinline block: () -> String): T =
        withContext(Dispatchers.IO) { json.decodeFromString<T>(guarded(NAME) { block() }) }

    private suspend fun run(block: () -> Unit) = withContext(Dispatchers.IO) { guarded(NAME, block) }

    override suspend fun conversations(cursor: String, requests: Boolean) = call<ConversationPage> { client.loadConversations(cursor, requests) }
    override suspend fun conversation(id: String) = call<RemoteConversation> { client.getConversation(id) }
    override suspend fun olderMessages(conversationId: String, cursor: String) = call<MessagePage> { client.loadMessages(conversationId, cursor) }
    override suspend fun sendText(conversationId: String, recipient: Person?, text: String, replyTo: String, localId: String) =
        call<SentMessage> { client.sendText(conversationId, recipient?.igid.orEmpty(), text, replyTo, localId) }

    override suspend fun sendFile(conversationId: String, file: File, mime: String, voice: VoiceInfo?, replyTo: String, localId: String) =
        call<SentMessage> {
            val waveform = json.encodeToString(ListSerializer(Float.serializer()), voice?.waveform.orEmpty())
            client.sendFile(conversationId, file.path, mime, voice != null, voice?.durationMs?.toLong() ?: 0, waveform, replyTo, localId)
        }

    override suspend fun react(conversationId: String, messageId: String, emoji: String, remove: Boolean) = run { client.react(conversationId, messageId, emoji, remove) }
    override suspend fun edit(conversationId: String, messageId: String, text: String) = run { client.editMessage(conversationId, messageId, text) }
    override suspend fun unsend(threadId: String, messageId: String) = run { client.unsend(threadId, messageId) }
    override suspend fun markRead(threadId: String, messageId: String, timestamp: Long) = run { client.markRead(threadId, messageId, timestamp) }
    override suspend fun typing(threadId: String, active: Boolean) = run { client.setTyping(threadId, active) }
    override suspend fun acceptRequest(conversationId: String) = run { client.acceptRequest(conversationId) }
    override suspend fun deleteConversation(conversationId: String) = run { client.deleteConversation(conversationId) }
    override suspend fun mute(conversationId: String, muted: Boolean) = run { client.mute(conversationId, muted) }
    override suspend fun searchPeople(query: String) = call<List<Person>> { client.searchUsers(query) }
    override suspend fun conversationWith(person: Person) = call<RemoteConversation> { client.findConversation(person.id) }
    override suspend fun logout() = run { client.logout() }

    override val stories = object : StoriesModule {
        override suspend fun story(profileId: String) = call<Post> { client.fetchStory(profileId) }
    }
    override val posts = object : PostsModule {
        override suspend fun post(mediaId: String, link: String) = call<Post> { client.fetchPost(mediaId, link) }
        override fun inspect(link: String) = json.decodeFromString<Share>(Igcore.inspectLink(link))
    }

    companion object {
        /** The first session after signing in on Instagram's own page. */
        fun sessionFromCookies(cookies: Map<String, String>) = buildJsonObject {
            putJsonObject("cookies") { cookies.forEach { (k, v) -> put(k, v) } }
        }.toString()

        private const val NAME = "Instagram"
    }
}
