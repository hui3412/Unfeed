package app.unfeed.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.core.net.toUri
import app.unfeed.Account
import app.unfeed.call.CallActivity
import app.unfeed.messaging.Person
import java.io.IOException

/** The page of the service that opens the chat with one person in its own app, or null if that isn't possible. */
fun chatLink(service: String, p: Person): String? = when (service) {
    "instagram" -> p.username.takeIf { Regex("[A-Za-z0-9._]+").matches(it) }?.let { "https://ig.me/m/$it" }
    // WhatsApp hides some numbers, which then hold other signs than digits.
    "whatsapp" -> p.username.takeIf { Regex("\\+[0-9]{7,15}").matches(it) }?.let { "https://wa.me/" + it.drop(1) }
    else -> null
}

/**
 * What the call button does: a call inside Unfeed where that works, otherwise the official app.
 * The result takes the conversation's ID, or null if there may be no conversation yet.
 */
@Composable
fun rememberCall(account: Account, p: Person): (conversationId: String?) -> Unit {
    val app = app
    val context = LocalContext.current
    val run = rememberAction()
    var offer by remember { mutableStateOf(false) }
    var wanted by remember { mutableStateOf<String?>(null) }
    val name = account.provider.name
    fun call(conversationId: String?) = run {
        val id = conversationId ?: account.repository.conversationWith(p)?.id ?: throw IOException("Send a message first, then you can call.")
        if (!app.calls.start(account, id, p)) throw IOException("There is already a call.")
        context.startActivity(Intent(context, CallActivity::class.java))
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> if (ok) call(wanted) else run { throw IOException("Calls need the microphone. Allow it in Android's settings.") } }
    if (offer) AlertDialog(
        { offer = false }, title = { Text("Call inside Unfeed?") },
        text = { Text("This is new and unofficial. WhatsApp could block your number for it, and calls can fail. Never rely on it in an emergency.") },
        confirmButton = { TextButton({ offer = false; app.setCalls(true); run { throw IOException("Calls are on. Tap the phone again when WhatsApp is connected.") } }) { Text("Turn on") } },
        dismissButton = { TextButton({ offer = false; run { openForCall(context, account.service, name, p) } }) { Text("Open $name") } },
    )
    return { id ->
        when {
            account.provider.calls != null -> if (app.calls.microphoneAllowed) call(id) else { wanted = id; ask.launch(Manifest.permission.RECORD_AUDIO) }
            account.service == "whatsapp" && !app.settings.now.calls -> offer = true
            else -> run { openForCall(context, account.service, name, p) }
        }
    }
}

/**
 * For calls that Unfeed can't carry itself. This opens the chat with that person there, not its start page.
 */
fun openForCall(context: Context, service: String, name: String, p: Person) {
    val link = chatLink(service, p) ?: throw IOException("$name doesn't share this person's number or name. Call from $name itself.")
    for (app in if (service == "whatsapp") listOf("com.whatsapp", "com.whatsapp.w4b") else listOf("com.instagram.android")) try {
        context.startActivity(Intent(Intent.ACTION_VIEW, link.toUri()).setPackage(app).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        Toast.makeText(context, "Tap the phone or camera icon to call", Toast.LENGTH_LONG).show()
        return
    } catch (_: ActivityNotFoundException) {}
    throw IOException("Calls need the $name app on this phone.")
}
