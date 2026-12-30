package app.unfeed.data

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

enum class ThemeMode { SYSTEM, LIGHT, DARK }
enum class SyncMode { INSTANT, PERIODIC, OFF }

data class Prefs(
    val theme: ThemeMode = ThemeMode.SYSTEM,
    val dynamicColor: Boolean = false,
    val sync: SyncMode = SyncMode.INSTANT,
    val hideNotificationText: Boolean = false,
    val sendReadReceipts: Boolean = true,
    val sendTyping: Boolean = true,
    val model: String = "base",
    val autoTranscribe: Boolean = false,
    /** Comma separated language codes to choose from. Empty means any language. */
    val languages: String = "en,fr",
    val cacheLimitMb: Int = 500,
    val demo: Boolean = false,
    /** WhatsApp is linked. Its keys are in its own database. */
    val whatsapp: Boolean = false,
    /** WhatsApp calls inside Unfeed. */
    val calls: Boolean = false,
)

class Settings(context: Context) {
    private val store: SharedPreferences = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val state = MutableStateFlow(read())
    val prefs: StateFlow<Prefs> = state
    val now get() = state.value

    private inline fun <reified T : Enum<T>> enum(key: String, default: T) =
        store.getString(key, null)?.let { v -> enumValues<T>().firstOrNull { it.name == v } } ?: default

    private fun read(): Prefs = Prefs().let { d ->
        Prefs(
            enum("theme", d.theme), store.getBoolean("dynamicColor", d.dynamicColor), enum("sync", d.sync),
            store.getBoolean("hideNotificationText", d.hideNotificationText), store.getBoolean("sendReadReceipts", d.sendReadReceipts),
            store.getBoolean("sendTyping", d.sendTyping), store.getString("model", d.model)!!, store.getBoolean("autoTranscribe", d.autoTranscribe),
            store.getString("languages", d.languages)!!, store.getInt("cacheLimitMb", d.cacheLimitMb), store.getBoolean("demo", d.demo), store.getBoolean("whatsapp", d.whatsapp), store.getBoolean("calls", d.calls),
        )
    }

    @Synchronized fun update(change: (Prefs) -> Prefs) {
        val p = change(state.value)
        store.edit {
            putString("theme", p.theme.name); putBoolean("dynamicColor", p.dynamicColor); putString("sync", p.sync.name)
            putBoolean("hideNotificationText", p.hideNotificationText); putBoolean("sendReadReceipts", p.sendReadReceipts)
            putBoolean("sendTyping", p.sendTyping); putString("model", p.model); putBoolean("autoTranscribe", p.autoTranscribe)
            putString("languages", p.languages); putInt("cacheLimitMb", p.cacheLimitMb); putBoolean("demo", p.demo); putBoolean("whatsapp", p.whatsapp); putBoolean("calls", p.calls)
        }
        state.value = p
    }

    /** Small values that aren't preferences: who is signed in and where the inbox list stopped. */
    inner class AccountState(service: String) {
        private val prefix = if (service == "whatsapp") "whatsapp." else ""
        var me: String
            get() = store.getString(prefix + "me", "")!!
            set(v) = store.edit { putString(prefix + "me", v) }
        var inboxCursor: String
            get() = store.getString(prefix + "inboxCursor", "")!!
            set(v) = store.edit { putString(prefix + "inboxCursor", v) }

        fun clear() = store.edit { remove(prefix + "me"); remove(prefix + "inboxCursor") }
    }
}
