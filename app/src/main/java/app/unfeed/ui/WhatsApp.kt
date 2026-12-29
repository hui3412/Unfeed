package app.unfeed.ui

import android.content.ClipData
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.unfeed.whatsapp.LinkState
import app.unfeed.whatsapp.WhatsAppProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.withContext

/** Links Unfeed to WhatsApp with the code from WhatsApp's own "Link with phone number instead". */
@Composable
fun WhatsAppScreen(go: Navigator) {
    val app = app
    val run = rememberAction()
    var phone by rememberSaveable { mutableStateOf("+") }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    var provider by remember { mutableStateOf<WhatsAppProvider?>(null) }
    val state by remember(provider) { provider?.link ?: flowOf(LinkState()) }.collectAsStateWithLifecycle(LinkState())

    DisposableEffect(Unit) { onDispose { app.cancelLinking() } }
    LaunchedEffect(state.linked) { if (state.linked) go.home() }

    fun ask() = run {
        busy = true
        problem = null
        try {
            provider = withContext(Dispatchers.IO) { app.startLinking() }
            provider!!.requestCode(phone)
        } catch (e: CancellationException) { throw e } catch (e: Exception) { problem = explain(e) } finally { busy = false }
    }

    Scaffold(topBar = { BackBar("Link WhatsApp", go::back) }) { padding ->
        Column(Modifier.padding(padding).imePadding().fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 8.dp)) {
            if (state.code.isEmpty()) {
                Text("Unfeed joins your account as a linked device, like WhatsApp on a computer. WhatsApp has to stay installed on your main phone.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(
                    phone, { phone = it.filter { c -> c.isDigit() || c in "+ -()" }.take(24) }, Modifier.fillMaxWidth().padding(top = 24.dp), label = { Text("Your WhatsApp number") },
                    supportingText = { Text("With the country code, like +1 514 555 0199") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                )
                problem?.let { Problem(it) }
                when (state.error) {
                    "" -> {}
                    "passkey" -> Problem("Your WhatsApp account asks for a passkey to link devices. Unfeed can't do that.")
                    "expired" -> Problem("The code has expired. Ask for a new one.")
                    else -> Problem("WhatsApp didn't accept the link. Try again later.")
                }
                Button(::ask, Modifier.fillMaxWidth().padding(top = 16.dp).height(54.dp), enabled = !busy && phone.count { it.isDigit() } >= 7) { Text(if (busy) "One moment…" else "Get a code") }
                Text("Unfeed is unofficial. WhatsApp's terms don't allow such apps, and it can block accounts that use them.", Modifier.padding(top = 24.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                val clipboard = LocalClipboard.current
                Text(state.code.chunked(4).joinToString("-").replace("--", "-"), Modifier.fillMaxWidth().padding(vertical = 24.dp), textAlign = TextAlign.Center, style = MaterialTheme.typography.displaySmall, fontFamily = FontFamily.Monospace)
                OutlinedButton({ run { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("Code", state.code))) } }, Modifier.align(Alignment.CenterHorizontally)) { Text("Copy") }
                Spacer(Modifier.height(24.dp))
                for ((i, step) in listOf(
                    "Open WhatsApp on your main phone. It may already show a notification: tap it.",
                    "Otherwise go to Settings (on Android the ⋮ menu), Linked devices, Link a device, Link with phone number instead.",
                    "Enter this code within about two minutes. Keep Unfeed open.",
                ).withIndex()) Row(Modifier.padding(vertical = 6.dp)) {
                    Text("${i + 1}.", Modifier.width(24.dp), color = MaterialTheme.colorScheme.primary)
                    Text(step)
                }
                Row(Modifier.padding(top = 24.dp), verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Text("Waiting for WhatsApp…", Modifier.padding(start = 12.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                TextButton(::ask, Modifier.align(Alignment.CenterHorizontally).padding(top = 8.dp), enabled = !busy) { Text("New code") }
            }
        }
    }
}

@Composable
private fun Problem(text: String) = Text(text, Modifier.padding(top = 8.dp), color = MaterialTheme.colorScheme.error)
