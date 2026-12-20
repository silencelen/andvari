package io.silencelen.andvari.core.client.session

/**
 * What a sign-out's word to its server came to ([SessionKeeper.signOut], and the logout [SessionKeeper.endNow] hands
 * back). A kept session ends on this device whatever it is; this says only whether the server ended it too, or that no
 * session was kept ([NO_SESSION]).
 */
enum class SignOutOutcome(
    /**
     * True: nothing of this device's sign-in is live at the server any more. False: the server did not end it: the
     * sign-out ended on this device only, and the sign-in may still be live there until it lapses, or until another
     * device signs this one out ([unconfirmed]); or no session was kept ([NO_SESSION]).
     */
    val endedAtServer: Boolean,
) {
    /** The server took the logout: every session of this device there ended, and the device shows as signed out. */
    ENDED(true),

    /** The server holds no live session for this device's tokens: it refused their renewal, or ended the session earlier. */
    ALREADY_ENDED(true),

    /**
     * Nothing was sent: the origin is stopped here or holds no pin in force, or no token of the session may be sent (a
     * refresh cut off while out with no try left, an account held here as its server's operator).
     */
    NOT_SENT(false),

    /** The server gave no answer this device can read, to the logout or to its renewal: it may not have ended anything. */
    NO_ANSWER(false),

    /** The server refused the logout or its renewal by another answer (a rate limit, a fault of its own): the session may still be live there. */
    REFUSED(false),

    /** No session was kept on this device: there was nothing to sign out, and nothing was sent. */
    NO_SESSION(false);

    /**
     * A kept session's sign-out that its server did not confirm ([NOT_SENT], [NO_ANSWER], [REFUSED]), so the device's
     * sign-in may still be live there, and the first screen says so
     * ([io.silencelen.andvari.core.app.FirstRunNotice.SIGN_OUT_NOT_CONFIRMED]). False where the server ended it
     * ([endedAtServer]), and where no session was kept ([NO_SESSION]).
     */
    val unconfirmed: Boolean
        get() = when (this) {
            NOT_SENT, NO_ANSWER, REFUSED -> true
            ENDED, ALREADY_ENDED, NO_SESSION -> false
        }
}
