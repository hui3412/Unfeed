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
import app.unfeed.call.Calls
import app.unfeed.data.*
import app.unfeed.demo.DemoProvider
import app.unfeed.instagram.InstagramProvider
import app.unfeed.messaging.ProviderException
import app.unfeed.whatsapp.WhatsAppProvider
import app.unfeed.messaging.ConnectionState
import app.unfeed.messaging.MessagingProvider
import app.unfeed.notify.ConnectionService
import app.unfeed.notify.Notifier
import app.unfeed.transcribe.ModelStore
import app.unfeed.transcribe.Transcriber
import app.unfeed.transcribe.WhisperEngine
import app.unfeed.ui.UPDATE_PAGE
import app.unfeed.update.Updater
import coil3.ImageLoader
import coil3.SingletonImageLoader
import androidx.annotation.VisibleForTesting
import coil3.Uri
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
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
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okio.Path.Companion.toOkioPath
import java.io.File
import java.io.IOException

/** A signed-in account with its own database. */
class Account(val repository: Repository, val provider: MessagingProvider, private val jobs: List<Job>) {
    val service get() = provider.service
    /** Guarded by [App]. */
    var connected = false
    fun stopJobs() = jobs.forEach { it.cancel() }
}

/** Creates and connects everything. At most one account per service. */
class App : Application(), SingletonImageLoader.Factory {
    // A failed background job is not worth a crash.
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, _ -> })
    val http by lazy { OkHttpClient() }
    val settings by lazy { Settings(this) }
    val secure by lazy { SecureStore(this) }
    val notifier by lazy { Notifier(this) { settings.now.hideNotificationText } }
    val models by lazy { ModelStore(File(filesDir, "models"), http) }
    val media by lazy { MediaFiles(File(cacheDir, "media"), http) { settings.now.cacheLimitMb } }
    val updater by lazy { Updater(UPDATE_PAGE, http, File(cacheDir, "update"), { File(applicationInfo.sourceDir) }, packageName, BuildConfig.VERSION_CODE, scope) }
    val calls by lazy { Calls(this) }
    val transcriber by lazy { Transcriber(WhisperEngine(models, settings, scope), settings, scope) }

    /** Profile pictures from services without plain links. They change now and then, so they aren't kept forever. */
    private val avatars by lazy { MediaFiles(File(cacheDir, "avatars"), http) { 20 } }

    private val accountsFlow = MutableStateFlow<List<Account>>(emptyList())
    val accounts: StateFlow<List<Account>> = accountsFlow
    fun account(service: String) = accountsFlow.value.firstOrNull { it.service == service }
    /** A WhatsApp account whose code hasn't been entered yet. */
    private var linking: Account? = null
    private var linkedAt = 0L
    /** While the person enters the code in WhatsApp, and while the first chats arrive, Android must not pause Unfeed. */
    val busyLinking get() = linking != null || (linkedAt != 0L && SystemClock.elapsedRealtime() - linkedAt < FIRST_SYNC)

    // The connections stay open while anyone needs them: the screen, the service, a worker or a reply.
    private val holders = mutableSetOf<String>()
    private var closing: Job? = null
    private val databases = mutableMapOf<String, UnfeedDb>()

    override fun onCreate() {
        super.onCreate()
        scope.launch(Dispatchers.IO) { updater.cleanUp() }
        if (settings.now.demo) openDemo() else {
            secure.load()?.let { runCatching { openInstagram(it) } }
            if (settings.now.whatsapp) runCatching { add(makeWhatsApp()) }
        }
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) { hold("screen", true); ConnectionService.update(this@App) }
            override fun onStop(owner: LifecycleOwner) = hold("screen", false)
        })
        getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            private var last = 0L
            override fun onAvailable(network: Network) {
                val now = SystemClock.elapsedRealtime()
                if (last != 0L && now - last > 3000) scope.launch { accounts.value.forEach { if (it.connected) it.provider.poke() } }
                last = now
            }
        })
    }

    @Synchronized fun hold(who: String, on: Boolean) {
        if (on) holders += who else holders -= who
        closing?.cancel()
        if (who == "screen") accounts.value.forEach(::tellOnline)
        if (holders.isNotEmpty()) accounts.value.forEach(::connect)
        else if (accounts.value.any { it.connected }) closing = scope.launch {
            delay(20_000)
            reopen()
        }
    }

    private fun connect(a: Account) { if (!a.connected) { a.connected = true; scope.launch(Dispatchers.IO) { a.provider.connect() } } }

    /** Being online is visible to others, so it follows the typing setting. */
    fun tellOnline(a: Account) { val on = synchronized(this) { "screen" in holders } && settings.now.sendTyping; scope.launch(Dispatchers.IO) { a.provider.setOnline(on) } }

    /** A stopped provider can't be started again, so fresh ones wait for the next time they're needed. */
    @Synchronized private fun reopen() {
        if (holders.isNotEmpty() || settings.now.demo) return
        for (a in accounts.value.filter { it.connected }) {
            close(a)
            runCatching { if (a.service == "whatsapp") add(makeWhatsApp()) else secure.load()?.let { openInstagram(it) } }
        }
    }

    fun keepConnected(who: String, ms: Long) { hold(who, true); scope.launch { delay(ms); hold(who, false) } }

    private fun openInstagram(session: String) = add(make("instagram") { repository -> InstagramProvider(session, { secure.save(it) }, repository) })
    private fun openDemo() = add(make("demo") { DemoProvider(it, scope) })
    private val whatsAppKeys by lazy { File(noBackupFilesDir, "whatsapp").apply { mkdirs() } }
    private fun makeWhatsApp() = make("whatsapp") { WhatsAppProvider(File(whatsAppKeys, "keys.db"), settings.now.calls, it, ::finishLinking) }

    @VisibleForTesting internal fun make(service: String, provide: (Repository) -> MessagingProvider): Account {
        // One instance per file, so every screen hears about every change.
        val db = synchronized(databases) { databases.getOrPut(service) { UnfeedDb.open(this, service) } }
        val repository = Repository(db.dao(), scope, settings, service = service)
        val provider = provide(repository)
        repository.provider = provider
        repository.onIncoming = { c, m ->
            notifier.show(c, m)
            if (settings.now.autoTranscribe && transcriber.ready && m.voice != null && !c.request) account(service)?.let { transcribe(it, m) }
        }
        repository.onCall = { e -> account(service)?.let { calls.onEvent(it, e) } }
        repository.onRead = { notifier.clear(service, it) }
        val watcher = scope.launch {
            repository.status.collect { notifier.accountProblem(provider, it.state == ConnectionState.NEEDS_ATTENTION && it.error !in setOf("network", "rate_limited")) }
        }
        val cleaner = scope.launch {
            repository.dao.failInterrupted()
            while (true) { repository.forgetExpired(); delay(60_000) }
        }
        return Account(repository, provider, listOf(watcher, cleaner))
    }

    @VisibleForTesting @Synchronized internal fun add(a: Account) {
        accountsFlow.value = (accountsFlow.value.filter { it.service != a.service } + a).sortedBy { it.service }
        tellOnline(a)
        if (holders.isNotEmpty()) connect(a)
    }

    @Synchronized private fun close(a: Account) {
        accountsFlow.value = accountsFlow.value - a
        a.stopJobs()
        a.repository.setOffline()
        scope.launch(Dispatchers.IO) { a.provider.disconnect() }
    }

    /** Calls are part of the connection, so WhatsApp connects again. */
    @Synchronized fun setCalls(on: Boolean) {
        if (settings.now.calls == on) return
        settings.update { it.copy(calls = on) }
        val old = account("whatsapp") ?: return
        old.stopJobs()
        old.repository.setOffline()
        // One after the other, since both use the same keys. The chats stay on screen meanwhile.
        scope.launch(Dispatchers.IO) { old.provider.disconnect(); runCatching { add(makeWhatsApp()) } }
    }

    private fun leaveDemo() {
        account("demo")?.let(::close)
        settings.update { it.copy(demo = false) }
    }

    /** Called after the person signed in on Instagram's own page. */
    fun signIn(cookies: Map<String, String>) {
        val session = InstagramProvider.sessionFromCookies(cookies)
        leaveDemo()
        account("instagram")?.let(::close)
        secure.save(session)
        openInstagram(session)
        ConnectionService.update(this)
    }

    /** Starts linking WhatsApp. The account appears once the code was entered in WhatsApp. */
    @Synchronized fun startLinking(): WhatsAppProvider {
        dropLinking()
        account("whatsapp")?.let(::close)
        val a = makeWhatsApp()
        linking = a
        ConnectionService.update(this)
        return a.provider as WhatsAppProvider
    }

    /** Leaving the screen. If WhatsApp was linked before, its messages stay readable. */
    @Synchronized fun cancelLinking() {
        if (!dropLinking()) return
        if (settings.now.whatsapp) runCatching { add(makeWhatsApp()) }
        ConnectionService.update(this)
    }

    private fun dropLinking(): Boolean {
        val a = linking ?: return false
        linking = null
        a.stopJobs()
        scope.launch(Dispatchers.IO) { a.provider.disconnect() }
        return true
    }

    private fun finishLinking() {
        synchronized(this) {
            val a = linking ?: return
            linking = null
            leaveDemo()
            settings.update { it.copy(whatsapp = true) }
            a.connected = true
            linkedAt = SystemClock.elapsedRealtime()
            add(a)
        }
        ConnectionService.update(this)
        keepConnected("first sync", FIRST_SYNC)
        scope.launch { delay(FIRST_SYNC + 1000); ConnectionService.update(this@App) }
    }

    fun startDemo() {
        accounts.value.forEach(::close)
        settings.update { it.copy(demo = true) }
        settings.AccountState("demo").clear()
        openDemo()
    }

    suspend fun signOut(a: Account) = withContext(Dispatchers.IO) {
        transcriber.cancelAll()
        if (a.service != "demo") withTimeoutOrNull(30_000) { runCatching { a.provider.logout() } }
        close(a)
        settings.AccountState(a.service).clear()
        a.repository.dao.withFiles().flatMap { it.attachments }.forEach { if (it.localPath.startsWith(sentFiles.path)) File(it.localPath).delete() }
        databases.getValue(a.service).clearAllTables()
        media.clear()
        avatars.clear()
        notifier.clearAll()
        when (a.service) {
            "demo" -> settings.update { it.copy(demo = false) }
            "whatsapp" -> { settings.update { it.copy(whatsapp = false) }; a.provider.disconnect(); whatsAppKeys.listFiles()?.forEach { it.delete() } }
            else -> {
                secure.clear()
                withContext(Dispatchers.Main) {
                    CookieManager.getInstance().removeAllCookies(null)
                    WebStorage.getInstance().deleteAllData()
                }
            }
        }
        ConnectionService.update(this@App)
    }

    /** Files the person recorded or picked, kept so that sending can be tried again. */
    val sentFiles by lazy { File(filesDir, "sent") }

    suspend fun file(a: Account, key: String, url: String): File = media.get(key, url, a.provider::download)

    /** For pictures whose link starts with "wa:" or "wa-avatar:". */
    suspend fun picture(link: String): File {
        val a = account("whatsapp") ?: linking ?: throw IOException("WhatsApp isn't linked")
        if (!link.startsWith("wa-avatar:")) return media.get(link.substringAfter(':') + "-0", link, a.provider::download)
        val week = System.currentTimeMillis() / (7 * 24 * 3_600_000L)
        // Someone without a picture isn't asked about again until next week either.
        return avatars.get("$link-$week", link) { url, target -> try { a.provider.download(url, target) } catch (e: ProviderException) { if (e.code == "not_found") target.createNewFile() else throw e } }
            .also { if (it.length() == 0L) throw IOException("No picture") }
    }

    /** The file of a photo, video, voice message or document. Links expire after a while, so a dead one is refreshed once. */
    suspend fun attachmentFile(account: Account, message: Message, index: Int): File {
        val a = message.attachments[index]
        if (a.localPath.isNotEmpty() && File(a.localPath).exists()) return File(a.localPath)
        if (a.url == "demo:voice") return File(cacheDir, "demo.mp3").also { f -> resources.openRawResource(R.raw.demo_voice).use { i -> f.outputStream().use { i.copyTo(it) } } }
        return try { file(account, message.id + "-" + index, a.url) } catch (e: LinkExpired) {
            val repository = account.repository
            repository.refresh(message.conversationId)
            val url = repository.dao.message(message.id)?.attachments?.getOrNull(index)?.url.orEmpty()
            if (url == a.url) throw e
            file(account, message.id + "-" + index, url)
        }
    }

    suspend fun voiceFile(account: Account, message: Message) = attachmentFile(account, message, message.attachments.indexOfFirst { it.kind == "audio" })

    fun transcribe(account: Account, message: Message, toEnglish: Boolean = false) =
        transcriber.start(account.repository.dao, message.id, message.conversationId, toEnglish) { voiceFile(account, message) }

    override fun newImageLoader(context: coil3.PlatformContext) = ImageLoader.Builder(context).components {
        add(AnimatedImageDecoder.Factory())
        add(Fetcher.Factory<Uri> { data, options, _ ->
            if (data.scheme == "wa" || data.scheme == "wa-avatar") Fetcher {
                SourceFetchResult(ImageSource(picture(data.toString()).toOkioPath(), options.fileSystem), null, DataSource.DISK)
            } else null
        })
    }.crossfade(true).build()

    private companion object { const val FIRST_SYNC = 3 * 60_000L }
}
