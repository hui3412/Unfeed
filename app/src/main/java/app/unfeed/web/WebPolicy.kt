package app.unfeed.web

import java.net.URI

/** What Instagram's own site is opened for. Anything else, above all the feed, stays closed. */
sealed interface WebPurpose {
    val start: String

    data object Login : WebPurpose { override val start = "https://www.instagram.com/accounts/login/" }
    /** A check Instagram asks for. The person completes it on Instagram's page. */
    data class Attention(override val start: String) : WebPurpose
    data class Profile(val username: String) : WebPurpose { override val start = "https://www.instagram.com/$username/" }
    data class SinglePost(override val start: String) : WebPurpose
    data object Notes : WebPurpose { override val start = "https://www.instagram.com/direct/inbox/" }
}

object WebPolicy {
    private val feeds = listOf("/explore", "/reels", "/shop", "/threads", "/web/", "/directory")
    private val postPath = Regex("^/(?:([A-Za-z0-9._]+)/)?(?:p|reel|tv)/[A-Za-z0-9_-]+(?:/.*)?$")

    fun isInstagram(host: String?) = host != null && (host == "instagram.com" || host.endsWith(".instagram.com"))
    private fun isMeta(host: String?) = isInstagram(host) || host != null &&
        listOf("facebook.com", "accountscenter.meta.com").any { host == it || host.endsWith(".$it") }

    fun allows(purpose: WebPurpose, url: String): Boolean {
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        val host = uri.host?.lowercase()
        if (uri.scheme != "https" || uri.userInfo != null) return false
        val path = uri.path.orEmpty().ifEmpty { "/" }
        val feed = path == "/" || feeds.any { path.startsWith(it) }
        return when (purpose) {
            // Signing in may pass through Facebook, and ends on the home page, where the app takes over.
            WebPurpose.Login -> isMeta(host) && (path == "/" || !feed)
            is WebPurpose.Attention -> isMeta(host) && (path == "/" || !feed)
            WebPurpose.Notes -> isInstagram(host) && path.startsWith("/direct/")
            is WebPurpose.SinglePost -> isInstagram(host) && postId(path) != null && postId(path) == postId(URI(purpose.start).path)
            is WebPurpose.Profile -> isInstagram(host) && !feed && (
                path.trim('/').split('/').let { it[0].equals(purpose.username, true) && (it.size == 1 || it[1] != "similar_accounts") } ||
                    // A post opened from the profile's grid. Instagram leaves out the name in some of these.
                    postPath.matchEntire(path)?.let { it.groupValues[1].isEmpty() || it.groupValues[1].equals(purpose.username, true) } == true ||
                    path.startsWith("/stories/${purpose.username}/", true)
                )
        }
    }

    private fun postId(path: String) = Regex("/(?:p|reel|tv)/([A-Za-z0-9_-]+)").find(path)?.groupValues?.get(1)

    /** The page Instagram shows once signing in is complete. */
    fun loginFinished(url: String): Boolean {
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        val path = uri.path.orEmpty().ifEmpty { "/" }
        return isInstagram(uri.host) && (path == "/" || path.startsWith("/direct/") || path.startsWith("/accounts/onetap"))
    }

    fun parseCookies(header: String?): Map<String, String> = header.orEmpty().split(';').mapNotNull {
        val name = it.substringBefore('=', "").trim()
        if (name.isEmpty()) null else name to it.substringAfter('=').trim()
    }.toMap()

    fun signedIn(cookies: Map<String, String>) = listOf("sessionid", "csrftoken", "ds_user_id").all { !cookies[it].isNullOrEmpty() }

    /** Hides the ways out of the page. [allows] blocks them too, this only makes the page calmer. */
    val hideFeedLinks = """
        (function () {
          var css = 'a[href="/"],a[href^="/explore"],a[href="/reels/"],a[href^="/reels/?"],a[href*="threads."],a[href*="similar_accounts"]{display:none!important}';
          function add() {
            if (document.getElementById('unfeed') || !document.documentElement) return;
            var s = document.createElement('style'); s.id = 'unfeed'; s.textContent = css;
            document.documentElement.appendChild(s);
          }
          add(); document.addEventListener('DOMContentLoaded', add);
        })();
    """.trimIndent()
}
