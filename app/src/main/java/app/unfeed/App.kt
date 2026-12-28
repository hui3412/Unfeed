package app.unfeed

import android.app.Application
import android.net.ConnectivityManager
import android.net.Network
import android.os.SystemClock
import android.webkit.CookieManager
import android.webkit.WebStorage
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import app.unfeed.data.*
import app.unfeed.demo.DemoProvider
import app.unfeed.instagram.InstagramProvider
import app.unfeed.messaging.ConnectionState
import app.unfeed.messaging.MessagingProvider
import app.unfeed.notify.ConnectionService
import app.unfeed.notify.Notifier
import app.unfeed.transcribe.ModelStore
import app.unfeed.transcribe.Transcriber
import app.unfeed.transcribe.WhisperEngine
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.gif.AnimatedImageDecoder
import coil3.request.crossfade
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.File

/** A signed-in account with its own database. */
class Account(val repository: Repository, val provider: MessagingProvider, val jobs: List<Job>)

/** Creates and connects everything. There is one account for now; [Repository] has no global state, so more can be added. */
class App : Application(), SingletonImageLoader.Factory {
    // A failed background job is not worth a crash.
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, _ -> })
    val http by lazy { OkHttpClient() }
    val settings by lazy { Settings(this) }
    val secure by lazy { SecureStore(this) }
    val notifier by lazy { Notifier(this) { settings.now.hideNotificationText } }
    val models by lazy { ModelStore(File(filesDir, "models"), http) }
    val media by lazy { MediaFiles(File(cacheDir, "media"), http) { settings.now.cacheLimitMb } }
    val transcriber by lazy { Transcriber({ account!!.repository.dao }, WhisperEngine(models, settings, scope), settings, scope) }

    private val accountFlow = MutableStateFlow<Account?>(null)
    val accounts: StateFlow<Account?> = accountFlow
    val account get() = accountFlow.value

    // The connection stays open while anyone needs it: the screen, the service, a worker or a reply.
    private val holders = mutableSetOf<String>()
    private var closing: Job? = null
    private var connected = false
    private val databases = mutableMapOf<String, UnfeedDb>()

    override fun onCreate() {
        super.onCreate()
        if (settings.now.demo) openDemo() else secure.load()?.let { runCatching { openInstagram(it) } }
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) { hold("screen", true); ConnectionService.update(this@App) }
            override fun onStop(owner: LifecycleOwner) = hold("screen", false)
        })
        getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            private var last = 0L
            override fun onAvailable(network: Network) {
                val now = SystemClock.elapsedRealtime()
                if (last != 0L && now - last > 3000 && connected) scope.launch { account?.provider?.poke() }
                last = now
            }
        })
    }

    @Synchronized fun hold(who: String, on: Boolean) {
        if (on) holders += who else holders -= who
        closing?.cancel()
        val current = account ?: return
        if (holders.isNotEmpty()) {
            if (!connected) { connected = true; scope.launch { current.provider.connect() } }
        } else if (connected) closing = scope.launch {
            delay(20_000)
            reopen()
        }
    }

    /** A stopped provider can't be started again, so a fresh one waits for the next time it's needed. */
    @Synchronized private fun reopen() {
        if (holders.isNotEmpty() || settings.now.demo) return
        closeAccount()
        secure.load()?.let { openInstagram(it) }
    }

    fun keepConnected(who: String, ms: Long) { hold(who, true); scope.launch { delay(ms); hold(who, false) } }

    private fun openInstagram(session: String) = open("instagram") { repository ->
        InstagramProvider(session, { secure.save(it) }, repository)
    }

    private fun openDemo() = open("demo") { DemoProvider(it, scope) }

    @Synchronized private fun open(name: String, make: (Repository) -> MessagingProvider) {
        // One instance per file, so every screen hears about every change.
        val db = databases.getOrPut(name) { UnfeedDb.open(this, name) }
        val repository = Repository(db.dao(), scope, settings)
        val provider = make(repository)
        repository.provider = provider
        repository.onIncoming = { c, m ->
            notifier.show(c, m)
            if (settings.now.autoTranscribe && transcriber.ready && m.voice != null && !c.request) transcribe(m)
        }
        repository.onRead = { notifier.clear(it) }
        val watcher = scope.launch {
            repository.status.collect { notifier.accountProblem(it.state == ConnectionState.NEEDS_ATTENTION && it.error !in setOf("network", "rate_limited")) }
        }
        scope.launch { repository.dao.failInterrupted() }
        accountFlow.value = Account(repository, provider, listOf(watcher))
        connected = false
        if (holders.isNotEmpty()) { connected = true; scope.launch { provider.connect() } }
    }

    @Synchronized private fun closeAccount() {
        val old = account ?: return
        accountFlow.value = null
        connected = false
        old.jobs.forEach { it.cancel() }
        old.repository.setOffline()
        scope.launch(Dispatchers.IO) { old.provider.disconnect() }
    }

    /** Called after the person signed in on Instagram's own page. */
    fun signIn(cookies: Map<String, String>) {
        val session = InstagramProvider.sessionFromCookies(cookies)
        closeAccount()
        settings.update { it.copy(demo = false) }
        secure.save(session)
        openInstagram(session)
        ConnectionService.update(this)
    }

    fun startDemo() { closeAccount(); settings.update { it.copy(demo = true) }; settings.clearAccount(); openDemo() }

    suspend fun signOut() = withContext(Dispatchers.IO) {
        val old = account
        val demo = settings.now.demo
        transcriber.cancelAll()
        if (!demo) runCatching { old?.provider?.logout() }
        closeAccount()
        secure.clear()
        settings.clearAccount()
        settings.update { it.copy(demo = false) }
        notifier.clearAll()
        val name = if (demo) "demo" else "instagram"
        databases.getOrPut(name) { UnfeedDb.open(this@App, name) }.clearAllTables()
        media.clear()
        sentFiles.deleteRecursively()
        withContext(Dispatchers.Main) {
            CookieManager.getInstance().removeAllCookies(null)
            WebStorage.getInstance().deleteAllData()
        }
        ConnectionService.update(this@App)
    }

    /** Files the person recorded or picked, kept so that sending can be tried again. */
    val sentFiles by lazy { File(filesDir, "sent") }

    /** The sound of a voice message. Links expire after a while, so a dead one is refreshed once. */
    suspend fun voiceFile(message: Message): File {
        val index = message.attachments.indexOfFirst { it.kind == "audio" || it.kind == "video" }
        val a = message.attachments[index]
        if (a.localPath.isNotEmpty() && File(a.localPath).exists()) return File(a.localPath)
        if (a.url == "demo:voice") return File(cacheDir, "demo.mp3").also { f -> resources.openRawResource(R.raw.demo_voice).use { i -> f.outputStream().use { i.copyTo(it) } } }
        return try { media.get(message.id + "-" + index, a.url) } catch (e: LinkExpired) {
            val repository = account!!.repository
            repository.refresh(message.conversationId)
            val url = repository.dao.message(message.id)?.attachments?.getOrNull(index)?.url.orEmpty()
            if (url == a.url) throw e
            media.get(message.id + "-" + index, url)
        }
    }

    fun transcribe(message: Message, toEnglish: Boolean = false) =
        transcriber.start(message.id, message.conversationId, toEnglish) { voiceFile(message) }

    override fun newImageLoader(context: coil3.PlatformContext) =
        ImageLoader.Builder(context).components { add(AnimatedImageDecoder.Factory()) }.crossfade(true).build()
}
