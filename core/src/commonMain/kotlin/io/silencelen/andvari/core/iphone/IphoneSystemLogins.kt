package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.CredentialIdentity

/**
 * What the system's list of logins (the suggestions iOS offers above the keyboard) should hold now
 * ([IphoneTrustModel.systemLogins]). It names hosts and usernames only, never a password.
 */
sealed class IphoneSystemLogins {
    /** Nobody is signed in on this device: the system's list is emptied. */
    data object Forget : IphoneSystemLogins()

    /**
     * Somebody is signed in but no vault content is open, or it cannot be read just now: the system's list stays as it
     * is, as it does on the lock screen.
     */
    data object Leave : IphoneSystemLogins()

    /** The open vault's logins, one entry per web address; empty where there are none or none may be offered. */
    data class Hold(val list: List<CredentialIdentity>) : IphoneSystemLogins()
}
