package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.IntentResult
import io.silencelen.andvari.core.app.KitRecoverResult
import io.silencelen.andvari.core.app.LinkPasswordResult
import io.silencelen.andvari.core.app.ReplacePasswordResult
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.SignUpStartResult

// Which results the iPhone's screen model treats apart, the same as the Android app's model does.

/** What an ANOTHER_ACCOUNT_KEPT answer means for the person. */
internal enum class KeptRefusal {
    /** Sign out of the kept account first, then try again. */
    SIGN_OUT_FIRST,

    /** A kit recovery's commit went through: the new master password is in force; sign out of the kept account, then sign in with it. */
    PASSWORD_IN_FORCE,
}

/** Which kept-account refusal [r] is; null for every other answer. */
internal fun keptRefusal(r: IntentResult?): KeptRefusal? = when (r) {
    SignInAnswer.ANOTHER_ACCOUNT_KEPT,
    // The sign-up's first step refuses already, with the same offer.
    SignUpStartResult.ANOTHER_ACCOUNT_KEPT,
    CreateAccountResult.ANOTHER_ACCOUNT_KEPT,
    LinkPasswordResult.ANOTHER_ACCOUNT_KEPT,
    KitRecoverResult.ANOTHER_ACCOUNT_KEPT,
    -> KeptRefusal.SIGN_OUT_FIRST
    ReplacePasswordResult.ANOTHER_ACCOUNT_KEPT -> KeptRefusal.PASSWORD_IN_FORCE
    else -> null
}

/**
 * Whether [r] moved the person from the screen it was asked on to another one (the kit after a committed change, the
 * kit's entry or the request's screen after a stop before the commit, the first screen): it is said where the person
 * now is.
 */
internal fun movesWithPerson(r: IntentResult): Boolean = when (r) {
    ReplacePasswordResult.ANOTHER_ACCOUNT_KEPT,
    ReplacePasswordResult.IDENTITY_FAULT_COMMITTED,
    ReplacePasswordResult.SERVER_KEYS_NOT_KNOWN_HERE_COMMITTED,
    ReplacePasswordResult.COMMITTED_NOT_KEPT,
    ReplacePasswordResult.OPERATOR_ACCOUNT_HELD_COMMITTED,
    ReplacePasswordResult.KEPT_COPY_DAMAGED_COMMITTED,
    ReplacePasswordResult.SERVER_KEYS_NOT_KNOWN_HERE,
    ReplacePasswordResult.ANOTHER_ACCOUNT_KEPT_NOT_COMMITTED,
    ReplacePasswordResult.IDENTITY_FAULT,
    ReplacePasswordResult.OPERATOR_ACCOUNT_HELD,
    ReplacePasswordResult.KEPT_COPY_DAMAGED,
    ReplacePasswordResult.NOT_THE_KEPT_ACCOUNT,
    // A commit the server took whose answer did not open the account here: the journey is back at the first screen.
    ReplacePasswordResult.COMMITTED_NOT_OPENED,
    // A commit after the operator's help that the request can no longer finish: nothing was committed.
    ReplacePasswordResult.REQUEST_ENDED,
    // A request cancelled before its mailed code: it is forgotten here and the journey is back at the first screen.
    CodeResult.REQUEST_CANCELLED,
    // A device link's claim refused as one of too many requests: the journey is back where a link is handed in.
    ServerResult.RATE_LIMITED,
    CreateAccountResult.ACCOUNT_MADE_NOT_KEPT,
    CreateAccountResult.ACCOUNT_MADE_IDENTITY_FAULT,
    CreateAccountResult.ACCOUNT_MADE_OPERATOR_ACCOUNT_HELD,
    CreateAccountResult.IDENTITY_FAULT,
    KitRecoverResult.SERVER_KEYS_NOT_KNOWN_HERE,
    KitRecoverResult.ANOTHER_ACCOUNT_KEPT,
    KitRecoverResult.IDENTITY_FAULT,
    KitRecoverResult.OPERATOR_ACCOUNT_HELD,
    KitRecoverResult.KEPT_COPY_DAMAGED,
    -> true
    else -> false
}

/**
 * Whether the request's screen stops because the operator's answer cannot be used on this phone now: it then says why
 * in place of its stage's line, with its way out, and a result that moved the person there is not said again above it.
 */
internal fun operatorHelpStops(screen: EntryScreen.OperatorHelp): Boolean =
    (screen.operatorAccountHeld ?: screen.keptCopyDamaged ?: screen.anotherAccountKept ?: screen.keysNotKnownHere
        ?: screen.notTheKeptAccount ?: screen.identityFault) != null
