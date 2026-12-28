package app.unfeed.ui

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.webkit.CookieManager
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import app.unfeed.go.igcore.Igcore
import app.unfeed.web.WebPolicy
import app.unfeed.web.WebPurpose
import kotlinx.coroutines.delay

/**
 * Instagram's real website, held to one purpose. The app never sees or stores the password: it's typed into
 * Instagram's page, and the app only takes over the session cookies once signing in is complete.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun WebScreen(purpose: WebPurpose, go: Navigator) {
    val app = app
    val signingIn = purpose == WebPurpose.Login || purpose is WebPurpose.Attention
    var progress by remember { mutableIntStateOf(0) }
    var blocked by remember { mutableIntStateOf(0) }
    var done by remember { mutableStateOf(false) }
    var web by remember { mutableStateOf<WebView?>(null) }
    val snackbar = LocalSnackbar.current

    fun check(view: WebView, url: String) {
        if (done) return
        if (signingIn && WebPolicy.loginFinished(url)) {
            val cookies = WebPolicy.parseCookies(CookieManager.getInstance().getCookie("https://www.instagram.com/"))
            if (WebPolicy.signedIn(cookies)) {
                done = true
                view.stopLoading()
                CookieManager.getInstance().flush()
                runCatching { app.signIn(cookies) }.onSuccess { go.home() }.onFailure { done = false }
                return
            }
        }
        if (url != "about:blank" && !WebPolicy.allows(purpose, url)) {
            blocked++
            view.stopLoading()
            if (view.canGoBack()) view.goBack() else view.loadUrl(purpose.start)
        }
    }

    LaunchedEffect(blocked) { if (blocked == 1 && !signingIn) snackbar.showSnackbar("That page isn't part of Unfeed.") }
    // Instagram's page can finish signing in without loading another page.
    LaunchedEffect(web) { while (signingIn && !done) { delay(700); web?.let { w -> w.url?.let { check(w, it) } } } }
    BackHandler { val w = web; if (w != null && w.canGoBack() && !signingIn) w.goBack() else go.back() }

    Scaffold(topBar = {
        BackBar(
            when (purpose) {
                WebPurpose.Login -> "Sign in to Instagram"
                is WebPurpose.Attention -> "Instagram"
                WebPurpose.Notes -> "Notes"
                is WebPurpose.Profile -> "@" + purpose.username
                is WebPurpose.SinglePost -> "Post"
            }, go::back,
        )
    }) { padding ->
        Column(Modifier.padding(padding).imePadding()) {
            if (progress < 100) LinearProgressIndicator({ progress / 100f }, Modifier.fillMaxWidth()) else Spacer(Modifier.height(4.dp))
            if (purpose == WebPurpose.Login) Text("This is Instagram's own page. Unfeed can't see your password.", Modifier.fillMaxWidth().padding(8.dp), textAlign = TextAlign.Center, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            AndroidView({ context ->
                WebView(context).apply {
                    settings.apply {
                        javaScriptEnabled = true
                        domStorageEnabled = true
                        // The bridge library describes itself as this browser, so the session has to start as the same one.
                        userAgentString = Igcore.userAgent()
                        useWideViewPort = true
                        loadWithOverviewMode = true
                        builtInZoomControls = true
                        displayZoomControls = false
                        allowFileAccess = false
                        allowContentAccess = false
                        setGeolocationEnabled(false)
                        mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                        mediaPlaybackRequiresUserGesture = true
                    }
                    CookieManager.getInstance().setAcceptCookie(true)
                    if (!signingIn && WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT))
                        WebViewCompat.addDocumentStartJavaScript(this, WebPolicy.hideFeedLinks, setOf("https://www.instagram.com"))
                    webChromeClient = object : WebChromeClient() {
                        override fun onProgressChanged(view: WebView, p: Int) { progress = p }
                        override fun onPermissionRequest(request: PermissionRequest) = request.deny()
                    }
                    webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                            if (!request.isForMainFrame) return false
                            val url = request.url.toString()
                            if (signingIn && WebPolicy.loginFinished(url)) return false
                            return !WebPolicy.allows(purpose, url).also { if (!it) blocked++ }
                        }
                        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) = check(view, url)
                        // Also called when the page changes its address without loading, which is how Instagram moves around.
                        override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) = check(view, url)
                    }
                    loadUrl(purpose.start)
                    web = this
                }
            }, Modifier.fillMaxSize(), onRelease = { web = null; it.stopLoading(); it.destroy() })
        }
    }
}
