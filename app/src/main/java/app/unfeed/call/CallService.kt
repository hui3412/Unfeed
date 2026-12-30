package app.unfeed.call

import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.ServiceCompat
import app.unfeed.App
import app.unfeed.messaging.CallState
import app.unfeed.notify.Notifier
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Lets the call go on while another app is open or the screen is off. */
class CallService : Service() {
    private var job: Job? = null
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = application as App
        val microphone = if (Build.VERSION.SDK_INT >= 30 && app.calls.microphoneAllowed) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
        ServiceCompat.startForeground(this, Notifier.CALL_ID, app.notifier.ongoing(app.calls.current.value?.person), ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL or microphone)
        if (job == null) job = app.scope.launch { app.calls.current.first { it == null || it.state == CallState.ENDED }; stopSelf() }
        return START_NOT_STICKY
    }

    override fun onDestroy() { job?.cancel() }

    companion object { fun start(app: App) { runCatching { app.startForegroundService(Intent(app, CallService::class.java)) } } }
}

/** "Decline" and "Hang up" in the notification. */
class CallActions : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = (context.applicationContext as App).calls.hangUp()
}
