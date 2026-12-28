package app.unfeed

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.unfeed.data.Transcript
import app.unfeed.data.ThemeMode
import app.unfeed.messaging.Person
import app.unfeed.ui.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** Walks through the demo and saves pictures to app/build/screens. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = App::class, qualifiers = "w400dp-h860dp-xxhdpi")
class ScreenTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val app get() = rule.activity.application as App

    private fun show(theme: ThemeMode) {
        app.settings.update { it.copy(theme = theme) }
        app.hold("screen", true) // the process lifecycle doesn't run in this kind of test
        rule.setContent { UnfeedTheme(theme) { Root(MutableStateFlow(null)) } }
    }

    private fun shot(name: String) {
        rule.waitForIdle()
        val dir = File("build/screens").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { rule.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun demo(theme: ThemeMode) {
        show(theme)
        rule.onNodeWithText("Look around first").performClick()
        try { rule.waitUntil(10_000) { rule.onAllNodesWithText("Nathan").fetchSemanticsNodes().isNotEmpty() } } catch (e: Throwable) { shot("failed"); throw e }
    }

    @Test fun welcome() { show(ThemeMode.DARK); shot("welcome-dark") }

    @Test fun darkTour() {
        demo(ThemeMode.DARK); shot("inbox-dark")
        rule.onNodeWithText("Emma").performClick()
        rule.waitUntil(5_000) { rule.onAllNodesWithText("Transcribe").fetchSemanticsNodes().isNotEmpty() }
        runBlocking { app.account!!.repository.dao.save(Transcript("c-emma-2", "c-emma", "en,fr", "It went really well! On a fini par marcher le long du canal, and I found that bookshop you told me about.", model = "base", createdAt = 1)) }
        rule.waitUntil(5_000) { rule.onAllNodesWithText("Copy").fetchSemanticsNodes().isNotEmpty() }
        shot("voice-dark")
        rule.onNodeWithContentDescription("Back").performClick()
        rule.onNodeWithText("Alex").performClick()
        rule.waitUntil(5_000) { rule.onAllNodesWithText("Yes! What time?").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("Message").performTextInput("On my way")
        rule.onNodeWithContentDescription("Send").performClick()
        rule.waitUntil(8_000) { rule.onAllNodesWithText("On my way").fetchSemanticsNodes().isNotEmpty() }
        shot("chat-dark")
        rule.onNodeWithText("Yes! What time?").performTouchInput { longClick() }
        shot("menu-dark")
    }

    @Test fun lightTour() {
        demo(ThemeMode.LIGHT); shot("inbox-light")
        rule.onAllNodesWithText("Friends")[0].performClick()
        rule.waitUntil(5_000) { rule.onAllNodesWithText("Movie night on Friday?", substring = true).fetchSemanticsNodes().isNotEmpty() }
        shot("group-light")
        rule.onNodeWithContentDescription("Back").performClick()
        rule.onNodeWithText("Profile").performClick(); shot("profile-light")
        rule.onNodeWithText("Settings").performClick(); shot("settings-light")
        rule.onNodeWithText("Transcription").performClick(); shot("transcription-light")
        rule.onNodeWithContentDescription("Back").performClick()
        rule.onNodeWithText("Privacy").performClick(); shot("privacy-light")
    }

    @Test fun people() {
        demo(ThemeMode.DARK)
        rule.onAllNodesWithText("Friends").onLast().performClick()
        rule.waitUntil(5_000) { rule.onAllNodesWithText("Recent").fetchSemanticsNodes().isNotEmpty() }
        shot("friends-dark")
        rule.onNodeWithText("Julia").performClick(); shot("person-dark")
    }
}
