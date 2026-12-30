package app.unfeed.call

import android.Manifest
import android.content.pm.PackageManager
import app.unfeed.Account
import app.unfeed.App
import app.unfeed.messaging.CallState
import app.unfeed.messaging.Person
import app.unfeed.messaging.ProviderEvent
import app.unfeed.ui.explain
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** The call on screen. [id] is empty until the service has given it one. */
data class LiveCall(
    val service: String, val conversationId: String, val person: Person, val incoming: Boolean, val id: String = "", val state: CallState = CallState.CALLING,
    val text: String = "", val since: Long = 0, val answered: Boolean = !incoming, val muted: Boolean = false, val speaker: Boolean = false,
)

/** Runs the one call that can exist at a time: its state, its sound, ringing and the notification. */
class Calls(private val app: App) {
    private val flow = MutableStateFlow<LiveCall?>(null)
    val current: StateFlow<LiveCall?> = flow
    private var audio: CallAudio? = null

    private val module get() = flow.value?.let { app.account(it.service)?.provider?.calls }
    val microphoneAllowed get() = app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /** Returns false if there already is a call. */
    @Synchronized fun start(account: Account, conversationId: String, person: Person): Boolean {
        val calls = account.provider.calls ?: return false
        if (flow.value.let { it != null && it.state != CallState.ENDED }) return false
        val call = LiveCall(account.service, conversationId, person, incoming = false)
        flow.value = call
        app.hold("call", true)
        CallService.start(app)
        app.scope.launch(Dispatchers.IO) { try { calls.start(conversationId) } catch (e: Exception) { end(call, explain(e)) } }
        return true
    }

    suspend fun onEvent(account: Account, e: ProviderEvent.Call) {
        if (e.incoming && e.state == CallState.RINGING) return ring(account, e)
        val call = synchronized(this) {
            val old = flow.value ?: return
            if (old.state == CallState.ENDED || old.conversationId != e.conversationId || (old.id.isNotEmpty() && old.id != e.id) || (old.id.isEmpty() && e.incoming)) return
            if (e.state == CallState.ENDED) old.copy(id = e.id)
            else old.copy(id = e.id, state = e.state, since = if (e.state == CallState.ACTIVE) System.currentTimeMillis() else 0).also { flow.value = it }
        }
        when (e.state) {
            CallState.CONNECTING, CallState.ACTIVE -> if (call.answered) sound()
            CallState.ENDED -> end(call, reason(call, e.reason), missed = call.incoming && !call.answered && "elsewhere" !in e.reason && e.reason != "rejected")
            else -> {}
        }
    }

    private suspend fun ring(account: Account, e: ProviderEvent.Call) {
        val person = account.repository.dao.conversation(e.conversationId)?.people?.singleOrNull()
            ?: runCatching { account.provider.conversation(e.conversationId).users.single() }.getOrDefault(Person(e.conversationId))
        synchronized(this) {
            if (flow.value.let { it != null && it.state != CallState.ENDED }) return
            flow.value = LiveCall(account.service, e.conversationId, person, incoming = true, id = e.id, state = CallState.RINGING)
        }
        app.hold("call", true)
        app.notifier.ring(person)
    }

    /** Needs the microphone permission and has to be called from the screen, or Android doesn't allow the microphone. */
    fun answer() {
        val call = synchronized(this) { flow.value?.takeIf { it.state == CallState.RINGING && !it.answered }?.copy(answered = true, state = CallState.CONNECTING)?.also { flow.value = it } } ?: return
        app.notifier.stopRinging()
        CallService.start(app)
        app.scope.launch(Dispatchers.IO) { try { module?.answer(call.id) } catch (e: Exception) { end(call, explain(e)) } }
    }

    fun hangUp() {
        val call = flow.value ?: return
        val calls = module
        end(call, if (call.incoming && !call.answered) "Declined" else "Call ended")
        app.scope.launch(Dispatchers.IO) {
            if (call.id.isNotEmpty()) runCatching { calls?.hangUp(call.id) }
            // The person can hang up before the service has even given the call an ID.
            else repeat(20) { delay(500); val id = calls?.lastStarted.orEmpty(); if (id.isNotEmpty()) { runCatching { calls?.hangUp(id) }; return@launch } }
        }
    }

    fun mute(on: Boolean) {
        val call = change { it.copy(muted = on) } ?: return
        app.scope.launch(Dispatchers.IO) { runCatching { module?.mute(call.id, on) } }
    }

    fun speaker(on: Boolean) { change { it.copy(speaker = on) }; audio?.speaker(on) }

    @Synchronized private fun change(f: (LiveCall) -> LiveCall) = flow.value?.takeIf { it.state != CallState.ENDED }?.let(f)?.also { flow.value = it }

    @Synchronized private fun sound() {
        val calls = module ?: return
        if (audio != null || !microphoneAllowed) return
        val a = CallAudio(app) { pcm -> if (flow.value?.muted == false) calls.hear(pcm) }
        audio = a
        calls.speaker = a::play
        a.start()
        if (flow.value?.speaker == true) a.speaker(true)
    }

    private fun end(call: LiveCall, text: String, missed: Boolean = false) {
        val ended = synchronized(this) {
            val now = flow.value ?: return
            if (now.state == CallState.ENDED || now.conversationId != call.conversationId || (now.id.isNotEmpty() && call.id.isNotEmpty() && now.id != call.id)) return
            module?.speaker = null
            audio?.stop()
            audio = null
            now.copy(state = CallState.ENDED, text = text).also { flow.value = it }
        }
        app.notifier.stopRinging()
        if (missed) app.notifier.missed(ended.service, ended.conversationId, ended.person)
        app.hold("call", false)
        app.scope.launch { delay(2500); synchronized(this@Calls) { if (flow.value == ended) flow.value = null } }
    }

    private fun reason(call: LiveCall, code: String) = when {
        "elsewhere" in code -> "Answered on another device"
        code == "rejected" -> if (call.incoming) "Declined" else "Didn't take the call"
        code == "timeout" -> "No answer"
        code == "media_lost" -> "The connection was lost"
        code.startsWith("server:") -> "WhatsApp didn't allow the call"
        call.state == CallState.ACTIVE -> "Call ended"
        call.incoming -> "Missed call"
        else -> "No answer"
    }
}
