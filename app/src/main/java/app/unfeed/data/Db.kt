package app.unfeed.data

import android.content.Context
import androidx.room.AutoMigration
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import androidx.room.Upsert
import app.unfeed.messaging.*
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "conversations")
data class Conversation(
    @PrimaryKey val id: String,
    /** Which service it belongs to, so more services can share this table. */
    val service: String,
    val threadId: String,
    val isGroup: Boolean,
    val title: String,
    val image: String,
    val people: List<Person>,
    val lastActivity: Long,
    val unread: Int,
    val muted: Boolean,
    val pinned: Boolean,
    val request: Boolean,
    val readUpTo: Map<String, Long>,
    val cursor: String,
    val hasOlder: Boolean,
    val preview: String = "",
    @ColumnInfo(defaultValue = "") val draft: String = "",
) {
    val displayTitle get() = title.takeIf { isGroup && it.isNotBlank() }
        ?: people.joinToString { it.displayName }.ifBlank { title.ifBlank { "Conversation" } }
    fun person(id: String) = people.firstOrNull { it.id == id }
}

enum class SendState { SENT, SENDING, FAILED }

@Entity(tableName = "messages", indices = [Index("conversationId", "timestamp"), Index("otid")])
data class Message(
    @PrimaryKey val id: String,
    val conversationId: String,
    val otid: String,
    val senderId: String,
    val timestamp: Long,
    val kind: String,
    val text: String,
    val attachments: List<Attachment>,
    val share: Share?,
    val reactions: List<Reaction>,
    val reply: Reply?,
    val edited: Boolean,
    val forwarded: Boolean,
    val state: SendState = SendState.SENT,
    /** For disappearing messages, otherwise 0. */
    @ColumnInfo(defaultValue = "0") val expiresAt: Long = 0,
) {
    val voice get() = attachments.firstOrNull { it.kind == "audio" }
}

@Entity(tableName = "transcripts")
data class Transcript(
    /** A message ID, or "reel:" and a media ID. */
    @PrimaryKey val id: String,
    val conversationId: String,
    val language: String,
    val text: String,
    val english: String = "",
    val model: String,
    val createdAt: Long,
)

data class FoundMessage(
    @androidx.room.Embedded val message: Message,
    val transcript: String?,
)

class Converters {
    @TypeConverter fun people(v: List<Person>) = json.encodeToString(v)
    @TypeConverter fun toPeople(v: String): List<Person> = json.decodeFromString(v)
    @TypeConverter fun attachments(v: List<Attachment>) = json.encodeToString(v)
    @TypeConverter fun toAttachments(v: String): List<Attachment> = json.decodeFromString(v)
    @TypeConverter fun reactions(v: List<Reaction>) = json.encodeToString(v)
    @TypeConverter fun toReactions(v: String): List<Reaction> = json.decodeFromString(v)
    @TypeConverter fun read(v: Map<String, Long>) = json.encodeToString(v)
    @TypeConverter fun toRead(v: String): Map<String, Long> = json.decodeFromString(v)
    @TypeConverter fun share(v: Share?) = v?.let { json.encodeToString(it) }
    @TypeConverter fun toShare(v: String?): Share? = v?.let { json.decodeFromString(it) }
    @TypeConverter fun reply(v: Reply?) = v?.let { json.encodeToString(it) }
    @TypeConverter fun toReply(v: String?): Reply? = v?.let { json.decodeFromString(it) }
}

@Dao
interface UnfeedDao {
    @Query("SELECT * FROM conversations WHERE request = 0 AND (lastActivity > 0 OR draft != '') ORDER BY pinned DESC, lastActivity DESC") fun inbox(): Flow<List<Conversation>>
    @Query("SELECT * FROM conversations WHERE request = 1 ORDER BY lastActivity DESC") fun requests(): Flow<List<Conversation>>
    @Query("SELECT * FROM conversations WHERE id = :id") fun watchConversation(id: String): Flow<Conversation?>
    @Query("SELECT * FROM conversations WHERE id = :id") suspend fun conversation(id: String): Conversation?
    @Query("SELECT * FROM conversations WHERE threadId = :id") suspend fun conversationByThread(id: String): Conversation?
    @Query("SELECT * FROM conversations WHERE isGroup = 0") suspend fun directConversations(): List<Conversation>
    @Query("SELECT * FROM conversations") suspend fun allConversations(): List<Conversation>
    @Upsert suspend fun save(conversation: Conversation)
    @Query("DELETE FROM conversations WHERE id = :id") suspend fun deleteConversationRow(id: String)
    @Query("UPDATE conversations SET draft = :draft WHERE id = :id") suspend fun draft(id: String, draft: String)
    @Query("UPDATE conversations SET unread = :unread WHERE id = :id") suspend fun unread(id: String, unread: Int)

    @Query("SELECT * FROM messages WHERE conversationId = :id ORDER BY timestamp DESC, id DESC LIMIT :limit") fun messages(id: String, limit: Int): Flow<List<Message>>
    @Query("SELECT * FROM messages WHERE conversationId = :id ORDER BY timestamp DESC, id DESC LIMIT :limit") suspend fun recent(id: String, limit: Int): List<Message>
    @Query("SELECT * FROM messages WHERE conversationId = :id AND state = 'SENT' ORDER BY timestamp DESC LIMIT 1") suspend fun newest(id: String): Message?
    @Query("SELECT * FROM messages WHERE id = :id") suspend fun message(id: String): Message?
    @Query("SELECT * FROM messages WHERE id = :id") fun watchMessage(id: String): Flow<Message?>
    @Query("SELECT * FROM messages WHERE otid = :otid AND state != 'SENT'") suspend fun pending(otid: String): Message?
    @Query("UPDATE messages SET state = 'FAILED' WHERE state = 'SENDING'") suspend fun failInterrupted()
    @Upsert suspend fun save(message: Message)
    @Upsert suspend fun save(messages: List<Message>)
    @Query("DELETE FROM messages WHERE id = :id") suspend fun deleteMessage(id: String)
    @Query("SELECT * FROM messages WHERE expiresAt > 0 AND expiresAt < :now") suspend fun expired(now: Long): List<Message>
    @Query("SELECT * FROM messages WHERE state = 'SENT' AND attachments LIKE '%\"localPath\":\"_%' OR state != 'SENT'") suspend fun withFiles(): List<Message>
    @Query("DELETE FROM messages WHERE conversationId = :id") suspend fun deleteMessages(id: String)

    @Query("SELECT * FROM transcripts WHERE id = :id") suspend fun transcript(id: String): Transcript?
    @Query("SELECT * FROM transcripts WHERE id = :id") fun watchTranscript(id: String): Flow<Transcript?>
    @Query("SELECT * FROM transcripts WHERE conversationId = :id") fun transcripts(id: String): Flow<List<Transcript>>
    @Upsert suspend fun save(transcript: Transcript)
    @Query("DELETE FROM transcripts WHERE conversationId = :id") suspend fun deleteTranscripts(id: String)
    @Query("DELETE FROM transcripts WHERE id = :id") suspend fun deleteTranscript(id: String)
    @Query("DELETE FROM transcripts") suspend fun deleteAllTranscripts()

    // :like comes from likePattern(), which escapes % and _
    @Query(
        """SELECT m.*, t.text AS transcript FROM messages m LEFT JOIN transcripts t ON t.id = m.id
        WHERE m.kind != 'system' AND (m.text LIKE :like ESCAPE '\' OR t.text LIKE :like ESCAPE '\' OR t.english LIKE :like ESCAPE '\')
        ORDER BY m.timestamp DESC LIMIT 100"""
    )
    suspend fun search(like: String): List<FoundMessage>

    @Transaction suspend fun forget(id: String) {
        deleteMessages(id); deleteTranscripts(id); deleteConversationRow(id)
    }

    /** Swaps the message shown while sending for the one the server knows. */
    @Transaction suspend fun replacePending(pendingId: String, sent: Message) {
        deleteMessage(pendingId); save(sent)
    }
}

fun likePattern(query: String) = "%" + query.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"

@Database(entities = [Conversation::class, Message::class, Transcript::class], version = 2, autoMigrations = [AutoMigration(1, 2)])
@TypeConverters(Converters::class)
abstract class UnfeedDb : RoomDatabase() {
    abstract fun dao(): UnfeedDao

    companion object {
        /** The demo has its own file, so fictional chats never mix with real ones. */
        fun open(context: Context, name: String) = Room.databaseBuilder(context, UnfeedDb::class.java, "$name.db").build()
    }
}
