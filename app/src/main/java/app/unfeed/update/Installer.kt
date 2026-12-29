package app.unfeed.update

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import app.unfeed.App
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/** Hands the finished file to Android, which asks the person and checks the signing key. */
class Installer(private val context: Context) {
    suspend fun install(apk: File) = withContext(Dispatchers.IO) {
        if (!apk.exists()) throw IOException("The file is gone. Check for updates again.")
        val installer = context.packageManager.packageInstaller
        installer.mySessions.forEach { runCatching { installer.abandonSession(it.sessionId) } }
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(context.packageName)
        params.setSize(apk.length())
        installer.openSession(installer.createSession(params)).use { session ->
            session.openWrite("app", 0, apk.length()).use { out -> apk.inputStream().use { it.copyTo(out) }; session.fsync(out) }
            // Android adds its answer to this intent, so it has to be changeable.
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
            session.commit(PendingIntent.getBroadcast(context, 0, Intent(context, InstallAnswer::class.java), flags).intentSender)
        }
    }
}

/** Not exported, so only Android can reach it through the intent above. */
class InstallAnswer : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION") val question = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                context.startActivity(question.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            PackageInstaller.STATUS_SUCCESS, PackageInstaller.STATUS_FAILURE_ABORTED -> {}
            else -> (context.applicationContext as App).updater.failed(
                when (status) {
                    PackageInstaller.STATUS_FAILURE_STORAGE -> "There isn't enough free space on this phone."
                    PackageInstaller.STATUS_FAILURE_BLOCKED -> "This phone blocked the installation."
                    PackageInstaller.STATUS_FAILURE_CONFLICT -> "The update was signed with another key than the app you have."
                    else -> "Android didn't install the update ($status)."
                },
            )
        }
    }
}
