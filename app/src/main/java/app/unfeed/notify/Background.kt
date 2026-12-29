package app.unfeed.notify

import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.ServiceCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.unfeed.App
import app.unfeed.data.SyncMode
import app.unfeed.messaging.ConnectionState
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.TimeUnit

/**
 * Keeps the process, and with it the connection, alive for instant notifications. Instagram's normal push service
 * only works for Instagram's own app, so an open connection is the only way to hear about messages at once.
 */
class ConnectionService : Service() {
    private var job: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val app = application as App
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        ServiceCompat.startForeground(this, Notifier.CONNECTION_ID, app.notifier.connection("Connected for messages"), type)
        if (!wanted(app)) {
            stopSelf()
            return START_NOT_STICKY
        }
        app.hold("service", true)
        if (job == null) job = app.scope.launch {
            app.accounts.collectLatest { list ->
                // Nothing to stay connected for when every account waits for the person.
                if (list.isNotEmpty()) combine(list.map { it.repository.status }) { all -> all.all { it.state == ConnectionState.NEEDS_ATTENTION && it.error != "network" } }.first { it }.also { if (!app.busyLinking) stopSelf() }
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        job?.cancel()
        (application as App).hold("service", false)
    }

    companion object {
        private fun wanted(app: App) = app.busyLinking || (app.accounts.value.isNotEmpty() && !app.settings.now.demo && app.settings.now.sync == SyncMode.INSTANT)

        /** Follows the setting. Safe to call at any time. */
        fun update(app: App) {
            val signedIn = app.accounts.value.isNotEmpty() && !app.settings.now.demo
            val sync = app.settings.now.sync
            val intent = Intent(app, ConnectionService::class.java)
            if (wanted(app)) runCatching { app.startForegroundService(intent) } else app.stopService(intent)
            val work = WorkManager.getInstance(app)
            // Also with INSTANT: it restarts the connection if Android stopped the service.
            if (signedIn && sync != SyncMode.OFF) work.enqueueUniquePeriodicWork(
                "sync", ExistingPeriodicWorkPolicy.UPDATE,
                PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES)
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build(),
            ) else work.cancelUniqueWork("sync")
        }
    }
}

class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as App
        if (app.accounts.value.isEmpty()) return Result.success()
        app.hold("work", true)
        try {
            withTimeoutOrNull(60_000) {
                app.accounts.value.forEach { a -> a.repository.status.first { it.state == ConnectionState.CONNECTED || it.state == ConnectionState.NEEDS_ATTENTION } }
                delay(8_000) // messages that waited on the server arrive right after connecting
            }
        } finally { app.hold("work", false) }
        return Result.success()
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) ConnectionService.update(context.applicationContext as App)
    }
}
