package app.unfeed.ui

import android.content.ClipData
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.unfeed.BuildConfig
import app.unfeed.data.Prefs
import app.unfeed.data.SyncMode
import app.unfeed.data.ThemeMode
import app.unfeed.notify.ConnectionService
import app.unfeed.transcribe.SpeechModel
import app.unfeed.transcribe.Whisper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

const val UPDATE_PAGE = "https://hui3412.github.io/Unfeed/"

@Composable
fun SettingsScreen(page: String, go: Navigator) {
    val app = app
    val prefs by app.settings.prefs.collectAsStateWithLifecycle()
    fun set(change: (Prefs) -> Prefs) = app.settings.update(change)
    Scaffold(topBar = {
        BackBar(when (page) { "transcription" -> "Transcription"; "notifications" -> "Notifications"; "privacy" -> "Privacy"; "storage" -> "Storage"; "log" -> "Connection log"; "about" -> "About"; else -> "Settings" }, go::back)
    }) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 32.dp)) {
            when (page) {
                "transcription" -> Transcription(prefs, ::set)
                "notifications" -> Notifications(prefs, ::set)
                "privacy" -> Privacy(prefs, ::set)
                "storage" -> Storage(prefs, ::set)
                "log" -> Log()
                "about" -> About()
                else -> Main(prefs, ::set, go)
            }
        }
    }
}

private typealias Change = ((Prefs) -> Prefs) -> Unit

@Composable private fun Heading(text: String) = Text(text, Modifier.padding(start = 24.dp, end = 24.dp, top = 20.dp, bottom = 6.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
@Composable private fun Info(text: String) = Text(text, Modifier.padding(horizontal = 24.dp, vertical = 8.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
private fun Item(title: String, text: String = "", click: (() -> Unit)? = null, end: @Composable () -> Unit = {}) = Row(
    Modifier.fillMaxWidth().then(if (click != null) Modifier.clickable(onClick = click) else Modifier).padding(horizontal = 24.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically,
) {
    Column(Modifier.weight(1f)) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        if (text.isNotEmpty()) Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    end()
}

@Composable
private fun Toggle(title: String, text: String, on: Boolean, change: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().toggleable(on, role = Role.Switch, onValueChange = change).padding(horizontal = 24.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically,
) {
    Column(Modifier.weight(1f).padding(end = 16.dp)) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        if (text.isNotEmpty()) Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Switch(on, null)
}

@Composable
private fun Choice(title: String, text: String, on: Boolean, enabled: Boolean = true, choose: () -> Unit) = Row(
    Modifier.fillMaxWidth().selectable(on, enabled, Role.RadioButton, onClick = choose).padding(horizontal = 24.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
) {
    RadioButton(on, null, enabled = enabled)
    Column(Modifier.padding(start = 16.dp)) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        if (text.isNotEmpty()) Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun Main(prefs: Prefs, set: Change, go: Navigator) {
    val app = app
    var leaving by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    Heading("Appearance")
    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 6.dp)) {
        ThemeMode.entries.forEachIndexed { i, mode ->
            SegmentedButton(prefs.theme == mode, { set { it.copy(theme = mode) } }, SegmentedButtonDefaults.itemShape(i, 3)) { Text(when (mode) { ThemeMode.SYSTEM -> "System"; ThemeMode.LIGHT -> "Light"; ThemeMode.DARK -> "Dark" }) }
        }
    }
    if (android.os.Build.VERSION.SDK_INT >= 31) Toggle("Colors from wallpaper", "", prefs.dynamicColor) { v -> set { it.copy(dynamicColor = v) } }
    Heading("Messages")
    Item("Transcription", "Models, languages", { go.settings("transcription") })
    Item("Notifications", "", { go.settings("notifications") })
    Item("Privacy", "Read receipts, typing, what is stored where", { go.settings("privacy") })
    Item("Storage", "", { go.settings("storage") })
    Heading("App")
    Item("Connection log", "Helps to find out why something doesn't work", { go.settings("log") })
    Item("About", "Version ${BuildConfig.VERSION_CODE}", { go.settings("about") })
    Item(if (prefs.demo) "Leave the demo" else "Sign out", if (prefs.demo) "" else "Also deletes messages and transcripts from this phone", { leaving = true })
    if (leaving) AlertDialog(
        { if (!busy) leaving = false }, title = { Text(if (prefs.demo) "Leave the demo?" else "Sign out?") },
        text = { Text(if (prefs.demo) "The made-up chats are deleted." else "Messages and transcripts are deleted from this phone. Your messages stay on Instagram, but transcripts can't be brought back.") },
        confirmButton = { TextButton({ busy = true; app.scope.launch { app.signOut(); withContext(Dispatchers.Main) { go.welcome() } } }, enabled = !busy) { Text(if (busy) "One moment…" else if (prefs.demo) "Leave" else "Sign out") } },
        dismissButton = { TextButton({ leaving = false }, enabled = !busy) { Text("Cancel") } },
    )
}

@Composable
private fun Transcription(prefs: Prefs, set: Change) {
    val app = app
    val installed by app.models.installed.collectAsStateWithLifecycle()
    val progress by app.models.progress.collectAsStateWithLifecycle()
    val run = rememberAction()
    Info("Speech is turned into text on this phone. Recordings are never uploaded. A model is downloaded once from Hugging Face.")
    if (!Whisper.supported) return Info("This phone's processor is too old for this feature.")
    Heading("Model")
    for (m in SpeechModel.all) Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(end = 16.dp)) {
        Box(Modifier.weight(1f)) {
            Choice(m.title, "${m.about} · ${megabytes(m.bytes)}", prefs.model == m.id && m.id in installed, m.id in installed) { set { it.copy(model = m.id) } }
        }
        val p = progress[m.id]
        when {
            p != null -> CircularProgressIndicator({ p }, Modifier.padding(12.dp).size(24.dp), strokeWidth = 3.dp)
            m.id in installed -> TextButton({ app.models.delete(m) }) { Text("Delete") }
            else -> TextButton({ run { app.models.download(m); set { it.copy(model = m.id) } } }) { Text("Download") }
        }
    }
    Heading("Languages")
    Info("Fewer languages means fewer mistakes. A message can switch between them.")
    for ((title, codes) in listOf("English and French" to "en,fr", "English" to "en", "French" to "fr", "Any language" to "")) Choice(title, "", prefs.languages == codes) { set { it.copy(languages = codes) } }
    Heading("When")
    Toggle("Transcribe new voice messages by itself", "Uses more battery", prefs.autoTranscribe) { v -> set { it.copy(autoTranscribe = v) } }
}

@Composable
private fun Notifications(prefs: Prefs, set: Change) {
    val app = app
    fun sync(mode: SyncMode) { set { it.copy(sync = mode) }; ConnectionService.update(app) }
    Heading("Check for messages")
    Choice("At once", "Stays connected. Uses more battery, and Android shows a small permanent notification.", prefs.sync == SyncMode.INSTANT) { sync(SyncMode.INSTANT) }
    Choice("About every 15 minutes", "Android decides the exact time.", prefs.sync == SyncMode.PERIODIC) { sync(SyncMode.PERIODIC) }
    Choice("Only while the app is open", "", prefs.sync == SyncMode.OFF) { sync(SyncMode.OFF) }
    Heading("Content")
    Toggle("Hide message text", "Notifications only say who wrote", prefs.hideNotificationText) { v -> set { it.copy(hideNotificationText = v) } }
    Info("If messages come late, allow Unfeed to run without battery limits in Android's app settings.")
}

@Composable
private fun Privacy(prefs: Prefs, set: Change) {
    Heading("What others see")
    Toggle("Send read receipts", "When off, others don't see that you read a message, and Instagram keeps showing it as unread.", prefs.sendReadReceipts) { v -> set { it.copy(sendReadReceipts = v) } }
    Toggle("Show when I'm typing", "", prefs.sendTyping) { v -> set { it.copy(sendTyping = v) } }
    Heading("Stored on this phone")
    Info("Messages, transcripts and downloaded media, in storage other apps can't read. Your Instagram session is also encrypted with a key held by Android. Pages from Instagram keep their own cookies. None of this goes into Android's backup.")
    Heading("Sent to Instagram")
    Info("What you write, record, search and open, and read receipts and typing unless you turn them off. Instagram can also see your internet address, as in its own app. Unfeed doesn't report which Stories you watched.")
    Heading("Sent to others")
    Info("Hugging Face sees your internet address when you download a speech model. Nothing else is sent to anyone: Unfeed has no server, ads or statistics.")
    Heading("Good to know")
    Info("Unfeed is unofficial. Instagram may interrupt the connection, ask you to confirm it's you, or limit your account.")
}

@Composable
private fun Storage(prefs: Prefs, set: Change) {
    val app = app
    val run = rememberAction()
    var version by remember { mutableIntStateOf(0) }
    var confirm by remember { mutableStateOf(false) }
    val media by produceState(0L, version) { value = withContext(Dispatchers.IO) { app.media.size() } }
    val models by produceState(0L, version) { value = withContext(Dispatchers.IO) { app.models.size() } }
    Item("Downloaded media", megabytes(media), end = { TextButton({ run { withContext(Dispatchers.IO) { app.media.clear() }; version++ } }) { Text("Clear") } })
    Item("Speech models", megabytes(models))
    Item("Transcripts", "Search needs them", end = { TextButton({ confirm = true }) { Text("Delete all") } })
    Heading("Keep at most")
    for (mb in listOf(200, 500, 1000, 2000)) Choice(if (mb < 1000) "$mb MB of media" else "${mb / 1000} GB of media", "", prefs.cacheLimitMb == mb) { set { it.copy(cacheLimitMb = mb) }; run { withContext(Dispatchers.IO) { app.media.trim() }; version++ } }
    if (confirm) AlertDialog(
        { confirm = false }, title = { Text("Delete all transcripts?") }, text = { Text("You can transcribe a message again as long as Instagram still has it.") },
        confirmButton = { TextButton({ confirm = false; run { app.account?.repository?.dao?.deleteAllTranscripts() } }) { Text("Delete") } },
        dismissButton = { TextButton({ confirm = false }) { Text("Cancel") } },
    )
}

@Composable
private fun Log() {
    val app = app
    val run = rememberAction()
    val clipboard = LocalClipboard.current
    val log = remember { "Unfeed ${BuildConfig.VERSION_CODE}, Android ${android.os.Build.VERSION.RELEASE}, ${android.os.Build.MODEL}\n" + (app.account?.provider?.diagnostics() ?: "Not signed in") }
    Info("Passwords, cookies, links and message text are left out. The log only exists while the app is running.")
    Button({ run { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("Unfeed log", log))) } }, Modifier.padding(horizontal = 24.dp, vertical = 8.dp)) { Text("Copy") }
    SelectionContainer { Text(log, Modifier.padding(horizontal = 24.dp), style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace) }
}

@Composable
private fun About() {
    val open = LocalUriHandler.current
    Item("Version", "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
    Item("Check for updates", "Opens the update page. Only the changed parts are downloaded.", { runCatching { open.openUri(UPDATE_PAGE) } })
    Heading("Made with")
    Info("mautrix-meta by Tulir Asokan (AGPL-3.0), which knows how to talk to Instagram.\nwhisper.cpp by Georgi Gerganov and the Whisper models by OpenAI (MIT).\nAndroid Jetpack, Kotlin, Coil and OkHttp (Apache-2.0).")
    Info("Unfeed itself is AGPL-3.0: anyone who gets the app may also have its source code. It isn't connected to Instagram or Meta.")
}
