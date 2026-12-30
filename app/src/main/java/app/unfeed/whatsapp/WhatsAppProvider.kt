package app.unfeed.whatsapp

import android.media.MediaMetadataRetriever
import app.unfeed.go.wacore.Client
import app.unfeed.go.wacore.Wacore
import app.unfeed.messaging.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.jsonObject
import java.io.File

/** Where linking stands. [error] is expired, passkey or refused. */
data class LinkState(val code: String = "", val error: String = "", val linked: Boolean = false)

/**
 * WhatsApp, as one of the linked devices of the person's phone, through the Go library in core/.
 * [database] holds the device's keys. WhatsApp's server keeps no old messages, so everything arrives as events.
 */
class WhatsAppProvider(database: File, withCalls: Boolean, private val listener: MessagingProvider.Listener, private val onLinked: () -> Unit) : MessagingProvider {
    override val service = "whatsapp"
    override val name = NAME
    override val capabilities = Capabilities(requests = false, serverHistory = false, opusVoice = true, onlyJpeg = true)

    private val linkFlow = MutableStateFlow(LinkState())
    val link: StateFlow<LinkState> = linkFlow

    // Go waits for this to return, so events stay in order and are stored before the next one arrives.
    private val client: Client = guarded(NAME) { Wacore.newClient(database.path) { raw -> runBlocking { handle(raw) } } }

    /** Has to be set up before connecting. Null if it's turned off or doesn't work with this version of the library. */
    override val calls: CallsModule? = if (withCalls) runCatching { WhatsAppCalls() }.getOrNull() else null

    private inner class WhatsAppCalls : CallsModule {
        @Volatile override var speaker: ((ByteArray) -> Unit)? = null
        @Volatile override var lastStarted = ""
        init { guarded(NAME) { client.enableCalls { pcm -> speaker?.invoke(pcm) } } }
        override suspend fun start(conversationId: String) { lastStarted = ""; run { client.startCall(conversationId) } }
        override suspend fun answer(id: String) = run { client.answerCall(id) }
        override suspend fun hangUp(id: String) = run { client.hangUp(id) }
        override suspend fun mute(id: String, muted: Boolean) = run { client.muteCall(id, muted) }
        override fun hear(pcm: ByteArray) = client.hear(pcm)
    }

    private suspend fun handle(raw: String) {
        val e = json.parseToJsonElement(raw).jsonObject
        if (e.text("type") == "call" && e.text("incoming") == "false") (calls as? WhatsAppCalls)?.lastStarted = e.text("callId")
        when (e.text("type")) {
            "code" -> linkFlow.value = LinkState(e.text("code"))
            // A connection that breaks before there is a code is reported by requestCode instead.
            "linkError" -> if (e.text("error") != "expired" || linkFlow.value.code.isNotEmpty()) linkFlow.value = LinkState(error = e.text("error"))
            "linked" -> { linkFlow.value = LinkState(linked = true); onLinked() }
            else -> parseEvent(e)?.let { listener.onEvent(it) }
        }
    }

    /** Asks for the code that the person then enters in WhatsApp. */
    suspend fun requestCode(phone: String) {
        linkFlow.value = LinkState()
        val code = withContext(Dispatchers.IO) { guarded(NAME) { client.requestCode(phone) } }
        linkFlow.value = LinkState(code)
    }

    override fun connect() = client.connect()
    override fun disconnect() = client.disconnect()
    override fun poke() = client.poke()
    override fun setOnline(online: Boolean) = client.setOnline(online)
    override fun newMessageId(): String = client.newMessageID()
    override fun diagnostics(): String = client.diagnostics()

    private suspend inline fun <reified T> call(crossinline block: () -> String): T =
        withContext(Dispatchers.IO) { json.decodeFromString<T>(guarded(NAME) { block() }) }

    private suspend fun run(block: () -> Unit) = withContext(Dispatchers.IO) { guarded(NAME, block) }

    override suspend fun conversations(cursor: String, requests: Boolean) = ConversationPage()
    override suspend fun conversation(id: String) = call<RemoteConversation> { client.getConversation(id) }
    override suspend fun olderMessages(conversationId: String, cursor: String) = MessagePage()
    override suspend fun conversationWith(person: Person) = conversation(person.id)
    override suspend fun sendText(conversationId: String, recipient: Person?, text: String, replyTo: String, localId: String) =
        call<SentMessage> { client.sendText(conversationId.ifEmpty { recipient!!.id }, text, replyTo, localId) }

    override suspend fun sendFile(conversationId: String, file: File, mime: String, voice: VoiceInfo?, replyTo: String, localId: String) =
        call<SentMessage> {
            val waveform = json.encodeToString(ListSerializer(Float.serializer()), voice?.waveform.orEmpty())
            val length = voice?.durationMs ?: if (mime.startsWith("video/")) lengthOf(file) else 0
            client.sendFile(conversationId, file.path, mime, "", voice != null, length.toLong(), waveform, replyTo, localId)
        }

    private fun lengthOf(video: File): Int = runCatching {
        val reader = MediaMetadataRetriever()
        try { reader.setDataSource(video.path); reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toInt() } finally { reader.release() }
    }.getOrDefault(0)

    override suspend fun react(conversationId: String, messageId: String, emoji: String, remove: Boolean) = run { client.react(messageId, if (remove) "" else emoji) }
    override suspend fun edit(conversationId: String, messageId: String, text: String) = run { client.editMessage(messageId, text) }
    override suspend fun unsend(threadId: String, messageId: String) = run { client.unsend(messageId) }
    override suspend fun markRead(threadId: String, messageId: String, timestamp: Long) = run { client.markRead(threadId, timestamp) }
    override suspend fun typing(threadId: String, active: Boolean) = run { client.setTyping(threadId, active) }
    override suspend fun acceptRequest(conversationId: String) {}
    override suspend fun deleteConversation(conversationId: String) = run { client.deleteConversation(conversationId) }
    override suspend fun mute(conversationId: String, muted: Boolean) = run { client.mute(conversationId, muted) }
    override suspend fun searchPeople(query: String) = call<List<Person>> { client.searchPeople(query) }
    override suspend fun logout() = run { client.logout() }

    override suspend fun download(link: String, target: File) = run {
        val id = link.substringAfter(':')
        if (link.startsWith("wa-avatar:")) client.downloadAvatar(id, target.path) else client.download(id, target.path)
    }

    private companion object { const val NAME = "WhatsApp" }
}
