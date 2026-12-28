package app.unfeed

import app.unfeed.web.WebPolicy
import app.unfeed.web.WebPurpose
import org.junit.Assert.*
import org.junit.Test

class WebPolicyTest {
    private val ig = "https://www.instagram.com"
    private fun allowed(p: WebPurpose, vararg paths: String) = paths.forEach { assertTrue("$p should allow $it", WebPolicy.allows(p, if (it.startsWith("/")) ig + it else it)) }
    private fun blocked(p: WebPurpose, vararg paths: String) = paths.forEach { assertFalse("$p should block $it", WebPolicy.allows(p, if (it.startsWith("/")) ig + it else it)) }

    @Test fun `no purpose ever opens a feed`() {
        for (p in listOf(WebPurpose.Login, WebPurpose.Notes, WebPurpose.Profile("friend"), WebPurpose.SinglePost("$ig/reel/ABC/"), WebPurpose.Attention("$ig/challenge/")))
            blocked(p, "/explore/", "/reels/", "/reels/XYZ/", "/explore/tags/cats/", "https://evil.com/", "http://www.instagram.com/friend/", "https://instagram.com.evil.com/friend/", "javascript:alert(1)", "intent://x")
    }

    @Test fun `profile stays with one person`() {
        val p = WebPurpose.Profile("friend")
        allowed(p, "/friend/", "/friend", "/Friend/", "/friend/reels/", "/friend/tagged/", "/friend/followers/", "/p/ABC_1-/", "/friend/p/ABC/", "/friend/reel/ABC/", "/reel/ABC/?img_index=1", "/stories/friend/123/")
        blocked(p, "/", "/other/", "/other/p/ABC/", "/friend2/", "/stories/other/123/", "/direct/inbox/", "/friend/similar_accounts/", "/accounts/edit/")
    }

    @Test fun `a shared Reel doesn't lead to the next one`() {
        val p = WebPurpose.SinglePost("$ig/reel/ABC/")
        allowed(p, "/reel/ABC/", "/p/ABC/", "/friend/reel/ABC/", "/reel/ABC/comments/")
        blocked(p, "/reel/DEF/", "/p/DEF/", "/friend/", "/")
    }

    @Test fun `signing in`() {
        allowed(WebPurpose.Login, "/accounts/login/", "/", "/challenge/action/", "/auth_platform/codeentry/", "https://www.facebook.com/dialog/oauth", "https://m.facebook.com/login.php")
        assertTrue(WebPolicy.loginFinished("$ig/")); assertTrue(WebPolicy.loginFinished("$ig/accounts/onetap/?next=%2F"))
        assertFalse(WebPolicy.loginFinished("$ig/challenge/")); assertFalse(WebPolicy.loginFinished("$ig/accounts/login/two_factor"))
        assertFalse(WebPolicy.loginFinished("https://www.facebook.com/"))
        val cookies = WebPolicy.parseCookies("csrftoken=a; sessionid=1%3Ab=c; ds_user_id=5; mid=")
        assertEquals("1%3Ab=c", cookies["sessionid"]); assertTrue(WebPolicy.signedIn(cookies)); assertFalse(WebPolicy.signedIn(cookies - "sessionid"))
    }
}
