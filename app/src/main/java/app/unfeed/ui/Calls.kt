package app.unfeed.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.core.net.toUri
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
 * Neither library can carry the sound of a call, so calls happen in the official app.
 * This opens the chat with that person there, not its start page.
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
