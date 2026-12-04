package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.content.ItemText

/**
 * What the iPhone may do with a login's saved site: say why it does not open it ([Refused]), open it at [Address.address]
 * ([Address]), or offer nothing ([None]). A saved site is the person's data, and in a shared vault anyone who may
 * write it, so it never runs as anything but a web address.
 */
internal sealed class IphoneSiteOpen {
    /** The site names a user or password before its host, which can hide where it really goes: it is not opened. */
    object Refused : IphoneSiteOpen()

    /** The site opens at [address]: an http or https address as written, a bare host with https in front. */
    class Address(val address: String) : IphoneSiteOpen()

    /** Nothing is offered: any other scheme, a backslash, a space, a control or format character, an empty site. */
    object None : IphoneSiteOpen()
}

/**
 * The one rule for a saved site the iPhone opens, with Android's three outcomes for a site in the check run, in
 * Android's order: a user or password before the host is refused ([carriesUserInfo]); then a backslash anywhere, which
 * browsers read as a slash, offers nothing; then the shared rule for every opened address
 * ([ItemText.openableAddress]) decides between an address and nothing.
 */
internal object IphoneSiteOpening {
    private val SCHEME_AND_SLASHES = Regex("^[A-Za-z][A-Za-z0-9+.-]*://")

    fun of(site: String): IphoneSiteOpen {
        if (carriesUserInfo(site)) return IphoneSiteOpen.Refused
        if (site.contains('\\')) return IphoneSiteOpen.None
        return ItemText.openableAddress(site)?.let { IphoneSiteOpen.Address(it) } ?: IphoneSiteOpen.None
    }

    /**
     * Whether [site] carries a user name or password before its host: an `@` in the part before the first `/`, `?`,
     * `#` or backslash after the scheme and its two slashes (or from the start, for a bare host).
     */
    private fun carriesUserInfo(site: String): Boolean {
        val s = site.trim()
        val afterScheme = SCHEME_AND_SLASHES.find(s)?.let { s.substring(it.range.last + 1) } ?: s
        val authority = afterScheme.takeWhile { it != '/' && it != '?' && it != '#' && it != '\\' }
        return authority.contains('@')
    }
}
