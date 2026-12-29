package app.unfeed.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.unfeed.BuildConfig
import app.unfeed.update.UpdateState
import java.io.File
import java.io.IOException

/** Settings > Update. Opening it looks for a new version; nothing is downloaded without a tap. */
@Composable
fun UpdatePage() {
    val updater = app.updater
    val state by updater.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val browser = LocalUriHandler.current
    val run = rememberAction()
    LaunchedEffect(Unit) { if (updater.state.value !is UpdateState.Downloading) updater.check() }

    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 16.dp)) {
        val (title, text) = when (val s = state) {
            UpdateState.Idle, UpdateState.Checking -> "Looking for updates…" to ""
            UpdateState.Newest -> "You have the newest version" to ""
            is UpdateState.Available -> "Version ${s.version} is available" to "${megabytes(s.bytes)} to download instead of ${megabytes(s.size)}. The rest comes from the app you have."
            is UpdateState.Downloading -> "Downloading version ${s.version}" to "${megabytes(s.done)} of ${megabytes(s.total)}"
            is UpdateState.Ready -> "Version ${s.version} is ready" to "Your chats and settings stay. The first time, Android asks you to allow installs from Unfeed: turn it on and go back."
            is UpdateState.Failed -> "The update didn't work" to s.reason
        }
        Text(title, style = MaterialTheme.typography.headlineSmall, color = if (state is UpdateState.Failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
        Text("You have version ${BuildConfig.VERSION_CODE}", Modifier.padding(top = 4.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (text.isNotEmpty()) Text(text, Modifier.padding(top = 12.dp))
        when (val s = state) {
            UpdateState.Idle, UpdateState.Checking -> LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 24.dp))
            is UpdateState.Downloading -> LinearProgressIndicator({ if (s.total == 0L) 1f else s.done.toFloat() / s.total }, Modifier.fillMaxWidth().padding(top = 24.dp))
            else -> {}
        }
        Spacer(Modifier.height(24.dp))
        val wide = Modifier.fillMaxWidth().height(54.dp)
        when (val s = state) {
            is UpdateState.Available -> Button(updater::download, wide) { Text("Download") }
            is UpdateState.Ready -> Button({ run { install(context, s.apk) } }, wide) { Text("Install") }
            is UpdateState.Downloading -> OutlinedButton(updater::cancel, wide) { Text("Cancel") }
            UpdateState.Newest, is UpdateState.Failed -> OutlinedButton(updater::check, wide) { Text(if (s is UpdateState.Failed) "Try again" else "Check again") }
            else -> {}
        }
        TextButton({ runCatching { browser.openUri(UPDATE_PAGE) } }, Modifier.padding(top = 8.dp)) { Text("Open the update page in a browser") }
    }
}

private fun install(context: Context, apk: File) {
    if (!apk.exists()) throw IOException("The file is gone. Check for updates again.")
    val uri = FileProvider.getUriForFile(context, context.packageName + ".files", apk)
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
    } catch (_: ActivityNotFoundException) { throw IOException("This phone doesn't allow installing apps from files.") }
}
