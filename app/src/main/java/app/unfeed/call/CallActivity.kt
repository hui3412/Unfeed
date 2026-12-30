package app.unfeed.call

import android.Manifest
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.CallEnd
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.unfeed.App
import app.unfeed.data.Repository
import app.unfeed.data.ThemeMode
import app.unfeed.messaging.CallState
import app.unfeed.ui.PersonAvatar
import app.unfeed.ui.UnfeedTheme
import kotlinx.coroutines.delay

/** The call screen. It also shows above the lock screen, and holds nothing but the call. */
class CallActivity : ComponentActivity() {
    private val calls get() = (application as App).calls
    private val ask = registerForActivityResult(ActivityResultContracts.RequestPermission()) { if (it) calls.answer() else denied = true }
    private var denied by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        enableEdgeToEdge(SystemBarStyle.dark(0), SystemBarStyle.dark(0))
        setContent {
            val call by calls.current.collectAsStateWithLifecycle()
            LaunchedEffect(call == null) { if (call == null) finish() }
            UnfeedTheme(ThemeMode.DARK) { call?.let { CallScreen(it, denied, ::answer, calls::hangUp, calls::mute, calls::speaker) } }
        }
        read(intent)
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); read(intent) }
    private fun read(intent: Intent) { if (intent.action == ANSWER) { intent.action = null; answer() } }
    private fun answer() { if (calls.microphoneAllowed) calls.answer() else ask.launch(Manifest.permission.RECORD_AUDIO) }

    companion object { const val ANSWER = "app.unfeed.ANSWER" }
}

@Composable
fun CallScreen(call: LiveCall, denied: Boolean, answer: () -> Unit, hangUp: () -> Unit, mute: (Boolean) -> Unit, speaker: (Boolean) -> Unit) {
    val seconds by produceState(0L, call.since, call.state) { while (call.state == CallState.ACTIVE) { value = System.currentTimeMillis() - call.since; delay(500) } }
    Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(Modifier.weight(1f))
        PersonAvatar(call.person, 128.dp)
        Text(call.person.displayName, Modifier.padding(top = 24.dp), style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.onBackground, textAlign = TextAlign.Center)
        Text(
            when (call.state) {
                CallState.CALLING -> "Calling…"
                CallState.RINGING -> if (call.service == "whatsapp") "WhatsApp call" else "Incoming call"
                CallState.CONNECTING -> "Connecting…"
                CallState.ACTIVE -> Repository.clock(seconds.toInt())
                CallState.ENDED -> call.text
            }, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
        )
        if (denied && call.state == CallState.RINGING) Text("Unfeed needs the microphone to take calls. Allow it in Android's settings.", Modifier.padding(top = 16.dp), color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center)
        Spacer(Modifier.weight(2f))
        if (call.state != CallState.ENDED) Row(Modifier.fillMaxWidth(), Arrangement.SpaceEvenly) {
            if (call.state == CallState.RINGING) {
                Round(Icons.Rounded.CallEnd, "Decline", RED, Color.White, hangUp)
                Round(Icons.Rounded.Call, "Answer", GREEN, Color.White, answer)
            } else {
                Round(Icons.Rounded.MicOff, if (call.muted) "Unmute" else "Mute", if (call.muted) Color.White else GREY, if (call.muted) Color.Black else Color.White) { mute(!call.muted) }
                Round(Icons.AutoMirrored.Rounded.VolumeUp, if (call.speaker) "Speaker off" else "Speaker", if (call.speaker) Color.White else GREY, if (call.speaker) Color.Black else Color.White) { speaker(!call.speaker) }
                Round(Icons.Rounded.CallEnd, "Hang up", RED, Color.White, hangUp)
            }
        } else Spacer(Modifier.height(100.dp))
        Spacer(Modifier.height(24.dp))
    }
}

private val RED = Color(0xFFC62828)
private val GREEN = Color(0xFF2E7D32)
private val GREY = Color(0xFF3A3A44)

@Composable
private fun Round(icon: ImageVector, text: String, back: Color, front: Color, click: () -> Unit) = Column(horizontalAlignment = Alignment.CenterHorizontally) {
    FilledIconButton(click, Modifier.size(72.dp), colors = IconButtonDefaults.filledIconButtonColors(back, front)) { Icon(icon, text, Modifier.size(32.dp)) }
    Text(text, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
