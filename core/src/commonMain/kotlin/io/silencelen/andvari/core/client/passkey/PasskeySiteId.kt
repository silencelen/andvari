package io.silencelen.andvari.core.client.passkey

/** The longest host name DNS allows, in characters. */
private const val SITE_ID_MAX_CHARS = 253

/**
 * Whether [rpId] has the shape of a plain host name: 1 to 253 characters, only lower-case ASCII letters, digits,
 * hyphens and dots, and no empty label (no leading dot, no trailing dot, no two dots in a row). Only the shape: the
 * caller holds the site id against the page's origin; no public-suffix or address rule is applied here.
 */
internal fun isPlainSiteId(rpId: String): Boolean =
    rpId.length in 1..SITE_ID_MAX_CHARS &&
        rpId.all { it in 'a'..'z' || it in '0'..'9' || it == '-' || it == '.' } &&
        rpId.split('.').none { it.isEmpty() } &&
        // A browser reads a host whose last label is a number (decimal or 0x hex) as an IP address, not a name.
        !rpId.substringAfterLast('.').let { last ->
            last.all { it in '0'..'9' } ||
                (last.startsWith("0x") || last.startsWith("0X")) && last.drop(2).all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
        }
