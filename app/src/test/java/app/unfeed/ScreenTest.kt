package app.unfeed

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import app.unfeed.call.CallScreen
import app.unfeed.call.LiveCall
import app.unfeed.data.Transcript
import app.unfeed.data.ThemeMode
import app.unfeed.demo.DemoProvider
import app.unfeed.messaging.*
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
        runBlocking { app.account("demo")!!.repository.dao.save(Transcript("c-emma-2", "c-emma", "en,fr", "It went really well! On a fini par marcher le long du canal, and I found that bookshop you told me about.", model = "base", createdAt = 1)) }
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

    @Test fun linkScreen() {
        show(ThemeMode.LIGHT); rule.onNodeWithText("Link WhatsApp").performClick()
        rule.waitUntil(5_000) { rule.onAllNodesWithText("Get a code").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("Get a code").assertIsNotEnabled()
        rule.onNode(hasSetTextAction()).performTextReplacement("+1 514 555 0199")
        rule.onNodeWithText("Get a code").assertIsEnabled(); shot("whatsapp-link")
    }

    /** A made-up WhatsApp next to the demo. */
    private class Second(private val demo: DemoProvider, private val listener: MessagingProvider.Listener) : MessagingProvider by demo {
        override val service = "whatsapp"
        override val name = "WhatsApp"
        override val capabilities = Capabilities(requests = false, serverHistory = false)
        override val calls: CallsModule? = null
        override fun connect() = runBlocking {
            val sam = Person("15145550199@s.whatsapp.net", "15145550199@s.whatsapp.net", "+15145550199", "Sam")
            listener.onEvent(ProviderEvent.Inbox(Person("me@s.whatsapp.net", "me@s.whatsapp.net", "+15145550100", "Me"), ConversationPage()))
            listener.onEvent(ProviderEvent.History(RemoteConversation(sam.id, sam.id, users = listOf(sam), lastActivity = System.currentTimeMillis(), unread = 1, partial = true,
                messages = listOf(RemoteMessage("w1", sam.id, senderId = sam.id, timestamp = System.currentTimeMillis(), text = "Hello from WhatsApp")))))
            listener.onEvent(ProviderEvent.Status(ConnectionStatus(ConnectionState.NEEDS_ATTENTION, "logged_out")))
        }
    }

    private val alex = Person("alex", "alex", "alex.demo", "Alex")
    private fun until(what: String, ok: () -> Boolean) { val end = System.currentTimeMillis() + 10_000; while (!ok()) { org.junit.Assert.assertTrue(what, System.currentTimeMillis() < end); Thread.sleep(20); org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle() } }
    private fun notes() = org.robolectric.Shadows.shadowOf(app.getSystemService(android.app.NotificationManager::class.java)).activeNotifications.map { it.tag.orEmpty() }

    @Test fun demoCall() {
        org.robolectric.Shadows.shadowOf(app).grantPermissions(android.Manifest.permission.RECORD_AUDIO)
        demo(ThemeMode.DARK)
        rule.onNodeWithText("Alex").performClick(); rule.waitForIdle()
        rule.onNodeWithContentDescription("Call").performClick()
        until("the call starts") { app.calls.current.value?.state == CallState.ACTIVE }
        org.junit.Assert.assertFalse("one at a time", app.calls.start(app.account("demo")!!, "c-emma", alex))
        app.calls.mute(true); app.calls.speaker(true); org.junit.Assert.assertTrue(app.calls.current.value!!.run { muted && speaker })
        app.calls.hangUp(); org.junit.Assert.assertEquals("Call ended", app.calls.current.value!!.text)
        until("the call leaves") { app.calls.current.value == null }
    }

    @Test fun ringing() {
        org.robolectric.Shadows.shadowOf(app).grantPermissions(android.Manifest.permission.RECORD_AUDIO, android.Manifest.permission.POST_NOTIFICATIONS)
        demo(ThemeMode.DARK)
        val a = app.account("demo")!!
        fun event(id: String, state: CallState, reason: String = "") = runBlocking { a.repository.onEvent(ProviderEvent.Call(id, "c-alex", true, state, reason)) }
        event("1", CallState.RINGING)
        org.junit.Assert.assertEquals("Alex", app.calls.current.value!!.person.displayName); org.junit.Assert.assertTrue("ring" in notes())
        event("2", CallState.ENDED); org.junit.Assert.assertEquals("another call changes nothing", CallState.RINGING, app.calls.current.value!!.state)
        event("1", CallState.ENDED, "timeout"); org.junit.Assert.assertFalse("ring" in notes()); org.junit.Assert.assertTrue("missed/demo/c-alex" in notes())
        app.notifier.clearAll()
        event("3", CallState.RINGING); app.calls.answer(); org.junit.Assert.assertFalse("ring" in notes())
        event("3", CallState.ACTIVE); org.junit.Assert.assertEquals(CallState.ACTIVE, app.calls.current.value!!.state)
        event("3", CallState.ENDED, ""); org.junit.Assert.assertEquals("Call ended", app.calls.current.value!!.text)
        event("4", CallState.RINGING); event("4", CallState.ENDED, "accepted_elsewhere")
        org.junit.Assert.assertEquals("Answered on another device", app.calls.current.value!!.text); org.junit.Assert.assertTrue("taken elsewhere isn't missed", notes().none { it.startsWith("missed") })
    }

    private fun callScreen(call: LiveCall) = rule.setContent { UnfeedTheme(ThemeMode.DARK) { CallScreen(call, false, {}, {}, {}, {}) } }
    private val live = LiveCall("whatsapp", "c", alex, true, "1", CallState.RINGING)

    @Test fun callRinging() { callScreen(live); rule.onNodeWithContentDescription("Answer").assertExists(); rule.onNodeWithContentDescription("Decline").assertExists(); shot("call-ringing") }

    @Test fun callActive() {
        rule.mainClock.autoAdvance = false // the clock on this screen never rests
        callScreen(live.copy(state = CallState.ACTIVE, since = System.currentTimeMillis() - 65_000, muted = true))
        repeat(5) { rule.mainClock.advanceTimeByFrame() }
        rule.onNodeWithContentDescription("Hang up").assertExists(); rule.onNodeWithContentDescription("Unmute").assertExists(); shot("call-active")
    }

    @Test fun callLinks() {
        fun link(service: String, name: String) = chatLink(service, Person("1", "1", name, "X"))
        org.junit.Assert.assertEquals("https://ig.me/m/sam.b_1", link("instagram", "sam.b_1"))
        for ((service, name) in listOf("instagram" to "a/../b", "instagram" to "", "whatsapp" to "+1∙∙∙∙∙∙∙99", "whatsapp" to "", "demo" to "sam")) org.junit.Assert.assertNull(link(service, name))
    }

    @Test fun twoAccounts() {
        demo(ThemeMode.LIGHT)
        app.add(app.make("whatsapp") { Second(DemoProvider(it, app.scope), it) })
        rule.waitUntil(8_000) { rule.onAllNodesWithText("Hello from WhatsApp").fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("WhatsApp is no longer linked.").assertExists(); shot("two-inbox")
        rule.onNodeWithText("Sam").performClick()
        rule.waitUntil(5_000) { rule.onAllNodesWithText("Message").fetchSemanticsNodes().isNotEmpty() }
        shot("two-chat")
        rule.onNodeWithContentDescription("Call").performClick(); rule.onNodeWithText("Call inside Unfeed?").assertExists(); shot("call-offer")
        rule.onNodeWithText("Open WhatsApp").performClick(); rule.waitForIdle()
        org.robolectric.Shadows.shadowOf(app).nextStartedActivity.let { org.junit.Assert.assertEquals("https://wa.me/15145550199", it.dataString); org.junit.Assert.assertEquals("com.whatsapp", it.`package`) }
        rule.onNodeWithContentDescription("Back").performClick()
        rule.onNodeWithText("Profile").performClick(); shot("two-profile")
        rule.onNodeWithText("Settings").performClick()
        rule.onNodeWithText("Unlink").performScrollTo().performClick()
        rule.onNodeWithText("Unlink WhatsApp?").assertExists(); shot("two-unlink")
    }
}
