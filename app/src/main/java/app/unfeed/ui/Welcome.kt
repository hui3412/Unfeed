package app.unfeed.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.RecordVoiceOver
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import app.unfeed.web.WebPurpose

@Composable
fun WelcomeScreen(go: Navigator) {
    val app = app
    Column(Modifier.fillMaxSize().systemBarsPadding().padding(horizontal = 28.dp)) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.Center) {
            Spacer(Modifier.height(40.dp))
            Text("Your friends,\nwithout the feed", style = MaterialTheme.typography.headlineLarge)
            Text("Instagram and WhatsApp messages in a quiet app of their own.", Modifier.padding(top = 8.dp, bottom = 32.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            Point(Icons.Outlined.VisibilityOff, "Nothing to scroll", "No Reels feed, no Explore, no suggestions. A Reel a friend sends you plays on its own.")
            Point(Icons.Outlined.RecordVoiceOver, "Read voice messages", "Your phone turns them into text. The recording never leaves it.")
            Point(Icons.Outlined.PhoneAndroid, "No one in between", "There is no Unfeed server. Your messages are stored on this phone only.")
            Point(Icons.Outlined.Info, "Unofficial app", "Instagram and WhatsApp don't support apps like this one. They may ask you to confirm it's you, sign you out, or limit your account.")
        }
        Button({ go.web(WebPurpose.Login) }, Modifier.fillMaxWidth().height(54.dp)) { Text("Sign in with Instagram") }
        OutlinedButton({ go.whatsApp() }, Modifier.fillMaxWidth().padding(top = 8.dp).height(54.dp), colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.primary)) { Text("Link WhatsApp") }
        TextButton({ app.startDemo(); go.home() }, Modifier.fillMaxWidth().padding(vertical = 8.dp)) { Text("Look around first") }
    }
}

@Composable
private fun Point(icon: ImageVector, title: String, text: String) = Row(Modifier.padding(vertical = 10.dp), verticalAlignment = Alignment.Top) {
    Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
    Column(Modifier.padding(start = 16.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
