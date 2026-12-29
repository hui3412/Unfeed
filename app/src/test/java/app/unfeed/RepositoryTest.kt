package app.unfeed

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.unfeed.data.*
import coil3.toUri
import app.unfeed.demo.DemoProvider
import app.unfeed.messaging.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class RepositoryTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var db: UnfeedDb
    private lateinit var repo: Repository
    private lateinit var fake: Fake
    private val told = mutableListOf<String>()

    private inner class Fake(val demo: DemoProvider) : MessagingProvider by demo {
        var fail: Exception? = null
        var beforeAnswer: suspend (String) -> Unit = {}
        val read = mutableListOf<String>()
        var remote: RemoteConversation? = null
        override suspend fun sendText(conversationId: String, recipient: Person?, text: String, replyTo: String, localId: String): SentMessage {
            fail?.let { throw it }
            beforeAnswer(localId)
            return SentMessage("server-$localId", 5000)
        }
        override suspend fun markRead(threadId: String, messageId: String, timestamp: Long) { read += messageId }
        var caps = Capabilities()
        override val capabilities get() = caps
        override suspend fun conversation(id: String) = remote ?: throw ProviderException("not_found", "")
    }

    private val alex = Person("7", "77", "alex", "Alex")
    private fun msg(id: String, at: Long, from: String = "7", text: String = id, otid: String = "") = RemoteMessage(id, "c", otid, from, at, text = text)
    private suspend fun event(raw: String) = repo.onEvent(parseEvent(json.parseToJsonElement(raw).jsonObject)!!)
    private suspend fun inbox(vararg m: RemoteMessage, unread: Int = 0) = repo.onEvent(ProviderEvent.Inbox(Person("me"), ConversationPage(listOf(
        RemoteConversation("c", "t", users = listOf(alex), lastActivity = m.maxOf { it.timestamp }, unread = unread, messages = m.toList(), cursor = "p1", hasOlder = true)))))

    @Before fun open() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), UnfeedDb::class.java).build()
        repo = Repository(db.dao(), scope, null)
        fake = Fake(DemoProvider(repo, scope))
        repo.provider = fake
        repo.onIncoming = { _, m -> told += m.id }
    }
    @After fun close() { scope.cancel(); db.close() }

    @Test fun `new messages count, notify once and update the preview`() = runBlocking {
        inbox(msg("a", 1000))
        assertTrue("old messages don't notify at first sign in", told.isEmpty())
        repeat(2) { event("""{"type":"message","conversationId":"c","message":{"id":"b","conversationId":"c","senderId":"7","timestamp":2000,"kind":"text","text":"hey"}}""") }
        val c = db.dao().conversation("c")!!
        assertEquals(1, c.unread); assertEquals("hey", c.preview); assertEquals(2000, c.lastActivity); assertEquals(listOf("b"), told)
    }

    @Test fun `messages missed while offline notify after reconnecting`() = runBlocking {
        inbox(msg("a", 1000)); inbox(msg("c1", 3000), msg("b", 2000), msg("a", 1000), unread = 2)
        assertEquals(listOf("b", "c1"), told); assertEquals(2, db.dao().conversation("c")!!.unread)
    }

    @Test fun `open conversation doesn't become unread`() = runBlocking {
        inbox(msg("a", 1000)); repo.openConversation = "c"; repo.onEvent(ProviderEvent.NewMessage(msg("b", 2000)))
        assertEquals(0, db.dao().conversation("c")!!.unread)
    }

    @Test fun `sent message appears once, whichever answer comes first`() = runBlocking {
        inbox(msg("a", 1000))
        val c = db.dao().conversation("c")!!
        repo.send(c, " one ", null)
        fake.beforeAnswer = { otid -> repo.onEvent(ProviderEvent.NewMessage(msg("server-$otid", 5000, "me", "two", otid))) }
        repo.send(c, "two", null)
        val all = db.dao().recent("c", 50)
        assertEquals(listOf("a", "one", "two"), all.map { it.text }.sorted()); assertTrue(all.all { it.state == SendState.SENT })
        assertEquals(0, told.size)
    }

    @Test fun `failed message stays and can be sent again`() = runBlocking {
        inbox(msg("a", 1000))
        fake.fail = ProviderException("network", "x")
        assertThrows(ProviderException::class.java) { runBlocking { repo.send(db.dao().conversation("c")!!, "hello", null) } }
        val failed = db.dao().recent("c", 9).single { it.text == "hello" }
        assertEquals(SendState.FAILED, failed.state)
        fake.fail = null; repo.retry(failed)
        assertEquals(SendState.SENT, db.dao().recent("c", 9).single { it.text == "hello" }.state)
    }

    @Test fun `reactions, edits, deletions and receipts`() = runBlocking {
        inbox(msg("a", 1000), msg("b", 2000))
        event("""{"type":"reaction","conversationId":"c","messageId":"a","senderId":"7","emoji":"🔥"}""")
        event("""{"type":"reaction","conversationId":"c","messageId":"a","senderId":"7","emoji":"❤️"}""")
        assertEquals(listOf(Reaction("7", "❤️")), db.dao().message("a")!!.reactions)
        event("""{"type":"reaction","conversationId":"c","messageId":"a","senderId":"7","emoji":""}""")
        event("""{"type":"edit","conversationId":"c","messageId":"a","text":"new"}""")
        db.dao().message("a")!!.let { assertTrue(it.reactions.isEmpty()); assertEquals("new", it.text); assertTrue(it.edited) }
        event("""{"type":"delete","conversationId":"c","messageId":"b"}""")
        assertNull(db.dao().message("b")); assertEquals("new", db.dao().conversation("c")!!.preview)
        event("""{"type":"read","conversationId":"c","userId":"7","timestamp":900}"""); event("""{"type":"read","conversationId":"c","userId":"7","timestamp":800}""")
        assertEquals(900L, db.dao().conversation("c")!!.readUpTo["7"])
    }

    @Test fun `reading sends one receipt for the newest message`() = runBlocking {
        inbox(msg("a", 1000), msg("b", 2000), unread = 2); repo.markRead("c"); repo.markRead("c")
        assertEquals(listOf("b"), fake.read); assertEquals(0, db.dao().conversation("c")!!.unread)
    }

    @Test fun `message in an unknown conversation loads it`() = runBlocking {
        fake.remote = RemoteConversation("n", "tn", users = listOf(alex), lastActivity = 9, unread = 1, messages = listOf(RemoteMessage("x", "n", senderId = "7", timestamp = 9, text = "hi")))
        repo.onEvent(ProviderEvent.NewMessage(RemoteMessage("x", "n", senderId = "7", timestamp = 9, text = "hi")))
        withTimeout(5000) { while (told.isEmpty()) delay(20) }
        assertEquals("hi", db.dao().conversation("n")!!.preview); assertEquals(listOf("x"), told)
    }

    @Test fun `typing ends when the message arrives`() = runBlocking {
        inbox(msg("a", 1000)); event("""{"type":"typing","threadId":"t","igid":"77","active":true}""")
        withTimeout(5000) { repo.typing.first { it["c"] == listOf("Alex") } }
        repo.onEvent(ProviderEvent.NewMessage(msg("b", 2000))); assertTrue(repo.typing.value.isEmpty())
    }

    @Test fun `search finds text and transcripts, literally`() = runBlocking {
        inbox(msg("a", 1000, text = "100% sure"), msg("b", 2000, text = "voice"))
        db.dao().save(Transcript("b", "c", "fr", "Rendez-vous à la gare", model = "base", createdAt = 1))
        assertEquals(listOf("b"), db.dao().search(likePattern("gare")).map { it.message.id })
        assertEquals(listOf("a"), db.dao().search(likePattern("0%")).map { it.message.id }); assertTrue(db.dao().search(likePattern("_%_%_%x")).isEmpty())
    }

    @Test fun `error codes from Go`() {
        assertEquals("challenge", toProviderException("challenge: details: more", "Instagram").code)
        assertEquals("unknown", toProviderException("something: else", "Instagram").code)
    }

    // Services like WhatsApp, which can't be asked for old messages.

    private fun noHistory() { fake.caps = Capabilities(serverHistory = false) }

    @Test fun `without server history a message in an unknown conversation isn't lost`() = runBlocking {
        noHistory(); inbox(msg("a", 1000))
        fake.remote = RemoteConversation("n", "n", users = listOf(alex), partial = true)
        repeat(2) { repo.onEvent(ProviderEvent.NewMessage(RemoteMessage("x", "n", senderId = "7", timestamp = 9, text = "hi"))) }
        val c = db.dao().conversation("n")!!
        assertEquals("hi", c.preview); assertEquals(1, c.unread); assertFalse(c.hasOlder); assertEquals(listOf("x"), told)
    }

    @Test fun `a message that can't be stored is reported, so the service sends it again`() {
        noHistory()
        assertThrows(ProviderException::class.java) { runBlocking { repo.onEvent(ProviderEvent.NewMessage(RemoteMessage("x", "n", senderId = "7", timestamp = 9, text = "hi"))) } }
    }

    @Test fun `history fills gaps without undoing what this phone knows`() = runBlocking {
        noHistory()
        val event = """{"type":"history","conversation":{"id":"c","threadId":"c","title":"","unread":3,"lastActivity":2000,"partial":true,"users":[{"id":"7","igid":"7","username":"+1 555","name":"Alex"}],"messages":[{"id":"b","conversationId":"c","senderId":"7","timestamp":2000,"kind":"text","text":"old text"}]}}"""
        event(event)
        assertEquals(3, db.dao().conversation("c")!!.unread); assertTrue(told.isEmpty())
        event("""{"type":"edit","conversationId":"c","messageId":"b","text":"new text"}""")
        assertEquals("new text", db.dao().conversation("c")!!.preview)
        repo.markRead("c"); repo.mute("c", true); event(event)
        val c = db.dao().conversation("c")!!
        assertEquals(0, c.unread); assertTrue(c.muted); assertEquals("new text", db.dao().message("b")!!.text); assertTrue(told.isEmpty())
    }

    @Test fun `disappearing messages disappear, with their transcript`() = runBlocking {
        inbox(msg("a", 1000), msg("b", 2000).copy(expiresAt = 3000), msg("d", 1500).copy(expiresAt = Long.MAX_VALUE))
        db.dao().save(Transcript("b", "c", "en", "secret", model = "base", createdAt = 1))
        repo.forgetExpired()
        assertNull(db.dao().message("b")); assertNull(db.dao().transcript("b")); assertNotNull(db.dao().message("d"))
        assertEquals("d", db.dao().conversation("c")!!.preview)
    }

    @Test fun `new names show up in conversations`() = runBlocking {
        inbox(msg("a", 1000)); event("""{"type":"people","people":[{"id":"7","igid":"77","name":"Alexandra"},{"id":"8","igid":"8","name":"Sam"}]}""")
        assertEquals("Alexandra", db.dao().conversation("c")!!.people.single().name); assertEquals("alex", db.dao().conversation("c")!!.people.single().username)
    }

    @Test fun `version 1 data survives the update`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.app.Application>()
        val schema = json.parseToJsonElement(java.io.File("schemas/app.unfeed.data.UnfeedDb/1.json").readText()).jsonObject.getValue("database").jsonObject
        val file = context.getDatabasePath("instagram.db").apply { parentFile!!.mkdirs() }
        android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(file, null).use { old ->
            for (t in schema.getValue("entities").jsonArray) {
                val name = t.jsonObject.text("tableName")
                old.execSQL(t.jsonObject.text("createSql").replace("\${TABLE_NAME}", name))
                t.jsonObject["indices"]?.jsonArray?.forEach { old.execSQL(it.jsonObject.text("createSql").replace("\${TABLE_NAME}", name)) }
            }
            schema.getValue("setupQueries").jsonArray.forEach { old.execSQL(it.jsonPrimitive.content) }
            old.execSQL("INSERT INTO messages (id, conversationId, otid, senderId, timestamp, kind, text, attachments, reactions, edited, forwarded, state) VALUES ('m','c','','7',5,'text','kept','[]','[]',0,0,'SENT')")
            old.version = 1
        }
        val new = UnfeedDb.open(context, "instagram")
        try { new.dao().message("m")!!.let { assertEquals("kept", it.text); assertEquals(0L, it.expiresAt) } } finally { new.close() }
    }

    @Test fun `picture links of WhatsApp are recognised`() {
        assertEquals("wa-avatar", "wa-avatar:15145550199@s.whatsapp.net".toUri().scheme); assertEquals("wa", "wa:3EB0AA".toUri().scheme)
        assertEquals("wa-avatar:15145550199@s.whatsapp.net", "wa-avatar:15145550199@s.whatsapp.net".toUri().toString())
    }
}
