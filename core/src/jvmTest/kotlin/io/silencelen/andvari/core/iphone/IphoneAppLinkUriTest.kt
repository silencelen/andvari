package io.silencelen.andvari.core.iphone

import java.net.URI
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The shared app-link rule against the Android app's, which reads the link with `java.net.URI` (scheme exactly
 * `https`, host exactly the join host, no port, raw path exactly `/l`).
 */
class IphoneAppLinkUriTest {
    private val joinBase = "https://andvaripass.com"

    /** The Android app's rule, as its model has it. */
    private fun android(url: String): Boolean {
        val u = runCatching { URI(url) }.getOrNull() ?: return false
        val base = runCatching { URI(joinBase) }.getOrNull() ?: return false
        return u.scheme == "https" && u.host != null && u.host == base.host && u.port == -1 && u.rawPath == "/l"
    }

    /**
     * Where the shared rule refuses on purpose although `java.net.URI` would take the link: user information before
     * the host (it hides where the link goes), a colon in the authority (an empty port), and characters it does not
     * judge (outside ASCII, square brackets).
     */
    private fun cannotTell(url: String): Boolean {
        val authority = url.substringAfter("://", "").substringBefore('/').substringBefore('?').substringBefore('#')
        return '@' in authority || ':' in authority || url.any { it.code > 126 || it == '[' || it == ']' }
    }

    private fun corpus(): List<String> {
        val schemes = listOf("https", "http", "HTTPS", "Https", "ftp", "")
        val authorities = listOf(
            "andvaripass.com", "Andvaripass.com", "ANDVARIPASS.COM", "andvaripass.com.", "andvaripass.com:443",
            "andvaripass.com:", "andvaripass.com:444", "user@andvaripass.com", "user:pw@andvaripass.com",
            "andvaripass.com@evil.example", "evil.example", "andvaripass.com.evil.example", "evilandvaripass.com",
            "andvaripass.co", "andvaripass.com%2e", "andva_ripass.com", "[::1]", "", "andvaripass.com\\",
        )
        val paths = listOf("/l", "/L", "/l/", "/%6c", "/%6C", "/l;x", "/./l", "//l", "", "/d", "\\l", "/l%20", "/l/..", "/ l")
        val tails = listOf(
            "", "#v2.a.b.c", "?x=1", "?x=1#y", "#", "?", "#a b", "#é", "#%zz", "#%41", "#a#b", "#[x]", "?<>", "#v2.a!~*'()",
            "#;/?:@&=+\$,", "?q=%", "#%4", "#\u0000", "#\t", "#\"", "#{}", "#|", "#^", "#`",
        )
        val out = ArrayList<String>()
        for (s in schemes) for (a in authorities) for (p in paths) for (t in tails) out += "$s://$a$p$t"
        out += listOf(
            "https://andvaripass.com/l#v2.a.b.c",
            "https:/andvaripass.com/l#v2", "https:andvaripass.com/l", "https:///l", "//andvaripass.com/l",
            "andvari-kit:2:a:b:c:d", "", " ", " https://andvaripass.com/l", "https://andvaripass.com/l ",
            "https://andvaripass.com/l\n", "\nhttps://andvaripass.com/l", "https://andvaripass.com/l\u200b",
            "https://andvaripass.com\u200b/l", "https://аndvaripass.com/l", "https://andvaripass.com/ｌ",
            "https://andvaripass.com/l#\u202e", "javascript:alert(1)//andvaripass.com/l", "https://andvaripass.com/l?#",
            "https://andvaripass.com/l??", "https://andvaripass.com/l?a#b?c", "https://andvaripass.com/l#a?b",
            "https://andvaripass.com/l#%", "https://andvaripass.com/l#%%41", "https://andvaripass.com/l#%4G",
        )
        return out
    }

    /**
     * Attack: a link the iPhone takes as the app link that the Android app would refuse (another host, a port, a
     * path, a scheme or host in other letter case, an encoding, a character `java.net.URI` rejects). Over the corpus the
     * shared rule never takes one Android's rule refuses, answers as it does everywhere else except the named cases it
     * cannot tell, and does take the app link.
     */
    @Test
    fun theSharedRuleNeverAcceptsWhatAndroidsUriRuleRefuses() {
        val m = model(fake(io.silencelen.andvari.core.app.fake.FakeScene.FIRST_RUN))
        val all = corpus()
        assertTrue(all.size >= 200, "a corpus of ${all.size}")
        var bothTake = 0
        var refusedOnPurpose = 0
        for (url in all) {
            val shared = m.isAppLink(url)
            assertEquals(AppLinkRule.isAppLink(url, joinBase), shared, "the model answers by the shared rule: <$url>")
            val theirs = android(url)
            if (shared) assertTrue(theirs, "taken although Android refuses: <$url>")
            if (theirs && !shared) {
                assertTrue(cannotTell(url), "refused where Android takes it, and not a case it cannot tell: <$url>")
                refusedOnPurpose++
            }
            if (shared && theirs) bothTake++
        }
        assertTrue(bothTake >= 8, "the app link, with its fragments and queries, is taken: $bothTake")
        assertTrue(refusedOnPurpose > 0, "the corpus holds the cases Android takes and this rule refuses")
        assertTrue(android("https://user@andvaripass.com/l#v2"), "Android's rule takes user information before the host")
        assertFalse(m.isAppLink("https://user@andvaripass.com/l#v2"), "the shared rule does not")
        assertEquals(true, m.isAppLink("https://andvaripass.com/l#v2.a.b.c"))
    }
}
