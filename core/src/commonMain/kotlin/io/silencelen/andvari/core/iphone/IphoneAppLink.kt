package io.silencelen.andvari.core.iphone

/**
 * The app's one app link, `https://<join host>/l`, told without `java.net.URI` so that the iPhone reads it as the
 * Android app does. Android's rule parses the link with `java.net.URI` and takes it when its scheme is exactly `https`,
 * its host is exactly the join host, it has no port and its raw path is exactly `/l`.
 *
 * This rule never takes a link that rule refuses, and refuses where it cannot be sure the two would agree: it reads the
 * link as `https://`, the join host and nothing else as the authority (no user information, no port, not even an empty
 * one), the path `/l` exactly, then an optional query and an optional fragment made only of the characters
 * `java.net.URI` takes there without question (ASCII letters and digits, `-_.!~*'()`, `;/?:@&=+$,`, and `%` followed by
 * two hex digits). Anything else is refused: another letter case, a backslash, a space, a character outside ASCII.
 * Where Android's rule takes a link with user information before the host, this rule refuses it: such a link hides
 * where it goes.
 */
object AppLinkRule {
    /** Whether [url] is the app link of the product origin [joinBase] (`https://<host>`, an optional `/` after it). */
    fun isAppLink(url: String, joinBase: String): Boolean {
        val host = joinHost(joinBase) ?: return false
        val head = "https://$host/l"
        if (!url.startsWith(head)) return false
        val rest = url.substring(head.length)
        if (rest.isEmpty()) return true
        var i = 0
        if (rest[0] == '?') {
            i = 1
            while (i < rest.length && rest[i] != '#') {
                if (!takenAt(rest, i)) return false
                i += if (rest[i] == '%') 3 else 1
            }
        }
        if (i == rest.length) return true
        if (rest[i] != '#') return false
        i++
        while (i < rest.length) {
            if (rest[i] == '#' || !takenAt(rest, i)) return false
            i += if (rest[i] == '%') 3 else 1
        }
        return true
    }

    /** The host of [joinBase] when it is `https://` and a plain host name, with at most a `/` after it; null otherwise. */
    private fun joinHost(joinBase: String): String? {
        if (!joinBase.startsWith("https://")) return null
        val host = joinBase.substring("https://".length).removeSuffix("/")
        if (host.isEmpty() || host.first() == '.' || host.first() == '-') return null
        return host.takeIf { h -> h.all { it in 'a'..'z' || it in '0'..'9' || it == '.' || it == '-' } }
    }

    private const val MARKS = "-_.!~*'();/?:@&=+$,"

    /** Whether the character at [i] of [s] is one a query or a fragment takes, a `%` with its two hex digits included. */
    private fun takenAt(s: String, i: Int): Boolean {
        val c = s[i]
        if (c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c in MARKS) return true
        if (c != '%') return false
        return i + 2 < s.length && isHex(s[i + 1]) && isHex(s[i + 2])
    }

    private fun isHex(c: Char): Boolean = c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F'
}
