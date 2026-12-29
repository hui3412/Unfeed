package app.unfeed.ui

import android.text.format.DateFormat
import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Phone
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.unfeed.App
import app.unfeed.data.Conversation
import app.unfeed.messaging.Person
import app.unfeed.messaging.ProviderException
import coil3.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.util.Calendar
import java.util.Date

val app: App @Composable get() = LocalContext.current.applicationContext as App

/** Short messages at the bottom of the screen. */
val LocalSnackbar = staticCompositionLocalOf { SnackbarHostState() }

fun explain(e: Throwable): String = explain((e as? ProviderException)?.code, (e as? ProviderException)?.service.orEmpty(), e)

private fun explain(code: String?, name: String, e: Throwable): String = when (code) {
    "network" -> "Can't reach $name. Check your connection and try again."
    "rate_limited" -> "$name asks to slow down. Wait a few minutes, then try again."
    "not_found" -> "This isn't available anymore, or it's private."
    "logged_out" -> "$name signed you out. Sign in again."
    "challenge", "consent", "suspended", "restricted" -> "$name needs you to check something first."
    "file" -> "This file can't be sent. It may be larger than 100 MB."
    "phone" -> "Enter the number with its country code, like +1 514 555 0199."
    null -> e.message ?: "Something went wrong."
    else -> "$name didn't accept that. Try again."
}

/** Runs something that can fail and says so if it does. */
@Composable
fun rememberAction(): (suspend () -> Unit) -> Unit {
    val scope: CoroutineScope = rememberCoroutineScope()
    val snackbar = LocalSnackbar.current
    return remember(scope, snackbar) {
        { block ->
            scope.launch {
                try { block() } catch (e: CancellationException) { throw e } catch (e: Exception) { snackbar.showSnackbar(explain(e)) }
            }
        }
    }
}

private val avatarColors = listOf(0xFF75628F, 0xFFA0766A, 0xFF64836F, 0xFF6B7AA8, 0xFF8A7A5A, 0xFF7E5F7B, 0xFF57808A).map { Color(it) }

@Composable
fun Avatar(url: String, name: String, size: Dp, modifier: Modifier = Modifier) {
    val color = avatarColors[(name.hashCode() and Int.MAX_VALUE) % avatarColors.size]
    Box(modifier.size(size).clip(CircleShape).background(color), contentAlignment = Alignment.Center) {
        Text(name.firstOrNull { it.isLetterOrDigit() }?.uppercase() ?: "?", color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = (size.value * 0.4f).sp)
        if (url.isNotEmpty()) AsyncImage(url, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop)
    }
}

/** Shows which service something belongs to. Only needed with more than one account. */
@Composable
fun ServiceBadge(service: String?, size: Dp = 20.dp, modifier: Modifier = Modifier) {
    val (color, icon, name) = when (service) {
        "whatsapp" -> Triple(Color(0xFF1B8755), Icons.Rounded.Phone, "WhatsApp")
        "instagram" -> Triple(Color(0xFFB13A78), Icons.Rounded.PhotoCamera, "Instagram")
        else -> return
    }
    Box(modifier.size(size).clip(CircleShape).background(MaterialTheme.colorScheme.background).padding(2.dp).clip(CircleShape).background(color), contentAlignment = Alignment.Center) {
        Icon(icon, name, Modifier.size(size * 0.55f), tint = Color.White)
    }
}

@Composable
fun PersonAvatar(p: Person, size: Dp, modifier: Modifier = Modifier) = Avatar(p.avatar, p.displayName, size, modifier)

@Composable
fun ConversationAvatar(c: Conversation, size: Dp) {
    if (c.isGroup && c.image.isEmpty() && c.people.size > 1) Box(Modifier.size(size)) {
        PersonAvatar(c.people[0], size * 0.68f, Modifier.align(Alignment.TopEnd))
        PersonAvatar(c.people[1], size * 0.68f, Modifier.align(Alignment.BottomStart).border(2.dp, MaterialTheme.colorScheme.background, CircleShape))
    } else Avatar(if (c.isGroup) c.image else c.people.firstOrNull()?.avatar.orEmpty(), c.displayTitle, size)
}

/** The colored ring means there's a Story that hasn't been opened yet. */
@Composable
fun StoryAvatar(p: Person, size: Dp, unseen: Boolean) {
    val ring = if (unseen) Brush.linearGradient(listOf(Color(0xFFB98CFF), Color(0xFFE07BB0))) else Brush.linearGradient(List(2) { MaterialTheme.colorScheme.outlineVariant })
    PersonAvatar(p, size, Modifier.border(2.5.dp, ring, CircleShape).padding(5.dp))
}

fun shortAgo(time: Long, now: Long = System.currentTimeMillis()): String {
    val minutes = (now - time) / 60_000
    return when {
        time == 0L -> ""
        minutes < 1 -> "Now"
        minutes < 60 -> "${minutes}m"
        minutes < 24 * 60 -> "${minutes / 60}h"
        minutes < 7 * 24 * 60 -> "${minutes / (24 * 60)}d"
        else -> "${minutes / (7 * 24 * 60)}w"
    }
}

@Composable
fun timeOfDay(time: Long): String = DateFormat.getTimeFormat(LocalContext.current).format(Date(time))

@Composable
fun dayName(time: Long): String {
    val day = DateUtils.getRelativeTimeSpanString(time, System.currentTimeMillis(), DateUtils.DAY_IN_MILLIS, DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_SHOW_DATE)
    return day.toString()
}

fun sameDay(a: Long, b: Long): Boolean {
    val x = Calendar.getInstance().apply { timeInMillis = a }
    val y = Calendar.getInstance().apply { timeInMillis = b }
    return x[Calendar.YEAR] == y[Calendar.YEAR] && x[Calendar.DAY_OF_YEAR] == y[Calendar.DAY_OF_YEAR]
}

fun megabytes(bytes: Long) = if (bytes < 100_000) "Less than 0.1 MB" else if (bytes < 10_000_000) "%.1f MB".format(bytes / 1e6) else "${bytes / 1_000_000} MB"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BackBar(title: String, back: () -> Unit, actions: @Composable RowScope.() -> Unit = {}) = TopAppBar(
    title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
    navigationIcon = { IconButton(back) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") } },
    actions = actions,
    colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
)

@Composable
fun EmptyState(icon: ImageVector, title: String, text: String, modifier: Modifier = Modifier, action: (@Composable () -> Unit)? = null) = Column(
    modifier.fillMaxWidth().padding(horizontal = 40.dp, vertical = 48.dp), horizontalAlignment = Alignment.CenterHorizontally,
) {
    Icon(icon, null, Modifier.size(40.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    Spacer(Modifier.height(16.dp))
    Text(title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
    Spacer(Modifier.height(4.dp))
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
    if (action != null) { Spacer(Modifier.height(16.dp)); action() }
}
