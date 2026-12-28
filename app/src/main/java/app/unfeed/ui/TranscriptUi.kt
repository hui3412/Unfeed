package app.unfeed.ui

import android.content.ClipData
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Notes
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.unfeed.data.Transcript
import app.unfeed.transcribe.TranscriptionState
import app.unfeed.transcribe.Whisper
import app.unfeed.transcribe.keyPoints
import java.util.Locale

/** The Transcribe button, the progress, and the finished text. Used under voice messages and videos. */
@Composable
fun TranscriptView(id: String, transcript: Transcript?, tint: Color, go: Navigator, start: (toEnglish: Boolean) -> Unit) {
    val app = app
    val states by app.transcriber.state.collectAsStateWithLifecycle()
    val state = states[id]
    val clipboard = LocalClipboard.current
    val run = rememberAction()
    val buttons = ButtonDefaults.textButtonColors(contentColor = tint)
    val tight = PaddingValues(horizontal = 10.dp, vertical = 4.dp)

    fun begin(toEnglish: Boolean) {
        if (app.transcriber.ready) start(toEnglish)
        else if (!Whisper.supported) run { throw IllegalStateException("This phone's processor is too old for transcription on the phone.") }
        else go.settings("transcription")
    }

    Column(Modifier.animateContentSize()) {
        if (transcript != null) {
            var points by remember(id) { mutableStateOf(false) }
            val summary = remember(transcript.text) { keyPoints(transcript.text) }
            SelectionContainer {
                Column(Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
                    if (transcript.text.isBlank()) Text("No speech found", color = tint.copy(alpha = 0.7f), style = MaterialTheme.typography.bodyMedium)
                    else if (points && summary != null) summary.forEach { Text("• $it", color = tint, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(bottom = 4.dp)) }
                    else Text(transcript.text, color = tint, style = MaterialTheme.typography.bodyMedium)
                    if (transcript.english.isNotBlank() && transcript.english != transcript.text) {
                        Text("English", Modifier.padding(top = 8.dp), color = tint.copy(alpha = 0.7f), style = MaterialTheme.typography.labelSmall)
                        Text(transcript.english, color = tint, style = MaterialTheme.typography.bodyMedium)
                    }
                    val names = transcript.language.split(',').filter { it.isNotEmpty() }.joinToString(" + ") { Locale.forLanguageTag(it).getDisplayLanguage(Locale.ENGLISH) }
                    if (names.isNotEmpty()) Text("$names · made on this phone", Modifier.padding(top = 4.dp), color = tint.copy(alpha = 0.7f), style = MaterialTheme.typography.labelSmall)
                }
            }
            if (transcript.text.isNotBlank()) FlowRow {
                TextButton({ run { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("Transcript", transcript.text))) } }, colors = buttons, contentPadding = tight) {
                    Icon(Icons.Rounded.ContentCopy, null, Modifier.size(16.dp)); Spacer(Modifier.width(6.dp)); Text("Copy")
                }
                if (summary != null) TextButton({ points = !points }, colors = buttons, contentPadding = tight) { Text(if (points) "Full text" else "Key sentences") }
                if (transcript.language != "en" && transcript.english.isEmpty() && state == null) TextButton({ begin(true) }, colors = buttons, contentPadding = tight) { Text("To English") }
            }
        }
        when (state) {
            null -> if (transcript == null) TextButton({ begin(false) }, colors = buttons, contentPadding = tight) {
                Icon(Icons.AutoMirrored.Rounded.Notes, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Transcribe")
            }
            is TranscriptionState.Failed -> Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 12.dp)) {
                Text(state.reason, Modifier.weight(1f, false), color = tint, style = MaterialTheme.typography.bodySmall)
                TextButton({ begin(false) }, colors = buttons, contentPadding = tight) { Text("Try again") }
            }
            else -> Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 12.dp)) {
                val p = (state as? TranscriptionState.Working)?.progress ?: 0f
                if (p > 0f) CircularProgressIndicator({ p }, Modifier.size(16.dp), strokeWidth = 2.dp, color = tint) else CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = tint)
                Text(if (state == TranscriptionState.Waiting) "Waiting…" else "Transcribing…", Modifier.padding(start = 8.dp), color = tint, style = MaterialTheme.typography.bodySmall)
                TextButton({ app.transcriber.cancel(id) }, colors = buttons, contentPadding = tight) { Text("Cancel") }
            }
        }
    }
}
