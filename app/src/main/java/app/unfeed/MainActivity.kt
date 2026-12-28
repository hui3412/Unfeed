package app.unfeed

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.unfeed.ui.Root
import app.unfeed.ui.UnfeedTheme
import app.unfeed.ui.isDark
import kotlinx.coroutines.flow.MutableStateFlow

class MainActivity : ComponentActivity() {
    /** A conversation opened from a notification. */
    private val requested = MutableStateFlow<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) read(intent)
        setContent {
            val prefs by (application as App).settings.prefs.collectAsStateWithLifecycle()
            val dark = isDark(prefs.theme)
            DisposableEffect(dark) {
                val style = if (dark) SystemBarStyle.dark(0) else SystemBarStyle.light(0, 0x33000000)
                enableEdgeToEdge(style, style)
                onDispose {}
            }
            UnfeedTheme(prefs.theme, prefs.dynamicColor) { Root(requested) }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        read(intent)
    }

    private fun read(intent: Intent) {
        intent.data?.schemeSpecificPart?.takeIf { it.startsWith("conversation/") }?.substringAfter('/')?.takeIf { it.isNotEmpty() }?.let { requested.value = it }
    }
}
