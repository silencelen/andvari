package io.silencelen.andvari.app.trust

import io.silencelen.andvari.core.app.ComparisonResult
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.DeletionResult
import io.silencelen.andvari.core.app.DeviceLinkScanResult
import io.silencelen.andvari.core.app.InviteResult
import io.silencelen.andvari.core.app.IntentResult
import io.silencelen.andvari.core.app.KitRecoverResult
import io.silencelen.andvari.core.app.KitScanResult
import io.silencelen.andvari.core.app.LinkDeviceEnd
import io.silencelen.andvari.core.app.LinkPasswordResult
import io.silencelen.andvari.core.app.MoveResult
import io.silencelen.andvari.core.app.OperatorResult
import io.silencelen.andvari.core.app.QuickEnrolResult
import io.silencelen.andvari.core.app.QuickUnlockResult
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.Trouble
import io.silencelen.andvari.core.app.VaultActionResult
import io.silencelen.andvari.core.app.VaultLogState

/**
 * What the app says for a result, a trouble or a state that the shared code gives no sentence for. A person never
 * reads a type's name: each outcome without words has a placeholder of its own here, whose gloss says what happened
 * (it is not proposed wording). `OutcomeWordsTest` walks every result type of the shared code, so a new result fails
 * until it has an entry.
 */
internal object OutcomeWords {

    /** A trouble any intent can have. */
    fun trouble(t: Trouble, retryAfterSeconds: Int): UiText = when (t) {
        Trouble.STALE -> UiText.ph(Placeholder.TROUBLE_STALE)
        Trouble.UNREACHABLE -> UiText.ph(Placeholder.TROUBLE_UNREACHABLE)
        Trouble.RATE_LIMITED -> counted(retryAfterSeconds.coerceAtLeast(1).toLong(), Placeholder.TROUBLE_RATE_LIMITED, Placeholder.TROUBLE_RATE_LIMITED_ONE)
        Trouble.UPDATE_REQUIRED -> UiText.ph(Placeholder.TROUBLE_UPDATE_REQUIRED)
        Trouble.FAILED -> UiText.ph(Placeholder.TROUBLE_FAILED)
        Trouble.SERVER_STOPPED -> UiText.of(CopyKey.RESTORED_NOT_ASKED)
    }

    /**
     * An intent's own refusal with no sentence of the design's: the wording page's words ([OutcomePageWords]), else its
     * placeholder, or null when neither table has it.
     */
    fun refusal(r: IntentResult): UiText? = (r as? Enum<*>)?.let { e ->
        OutcomePageWords.words[e]?.let { UiText.Plain(it) } ?: refusals[e]?.let { UiText.outcome(it) }
    }

    /**
     * Outcomes that are drawn as nothing in place: nothing draws a cancelled prompt; the others move the person to a
     * screen of their own, or come with that screen's own words (the server-changed and the address-mismatch screens,
     * the Trust Gate, a device link's end, the compare screen's line, the new-address card, the sign-up words, the
     * uncompared-codes warning, the deletion's own lines), which say it already.
     */
    val saysNothing: Set<IntentResult> = setOf(
        QuickUnlockResult.CANCELLED,
        QuickEnrolResult.CANCELLED,
        SignInAnswer.LINK_REQUIRED,
        SignInAnswer.TRUST_GATE_FIRST,
        LinkPasswordResult.ENDED,
        ComparisonResult.LINK_FAILED,
        ServerResult.SERVER_CHANGED,
        InviteResult.SERVER_CHANGED,
        DeviceLinkScanResult.SERVER_CHANGED,
        KitScanResult.SERVER_CHANGED,
        DeviceLinkScanResult.OTHER_ADDRESS,
        KitScanResult.OTHER_ADDRESS,
        ServerResult.NOT_TAKING_ACCOUNTS,
        MoveResult.ALREADY_PINNED_THERE,
        VaultActionResult.NEEDS_UNCOMPARED_WARNING,
        DeletionResult.BLOCKED,
        DeletionResult.OUTCOME_UNKNOWN,
    )

    /** How a link of this device to another ended. */
    /**
     * A sentence of the shared code that may carry the server's wait in its slot ({0}: a link refused as one of too many
     * requests): filled with the wait where the server named one, empty where it did not. [tooMany] false: the sentence
     * as it is. Null where there is no sentence.
     */
    fun tooManyLine(sentence: io.silencelen.andvari.core.app.CopyKey?, tooMany: Boolean, retryAfterSeconds: Int): UiText? = when {
        sentence == null -> null
        tooMany -> UiText.of(sentence, waitLength(retryAfterSeconds).shown())
        else -> UiText.of(sentence)
    }

    /**
     * A wait the server named, in seconds, as a length of time a person reads: seconds under a minute, else whole minutes
     * under an hour, else whole hours, each rounded up so a wait is never said shorter than the server asked; "a while"
     * where it named none (0). The one place a wait in seconds becomes words of time.
     */
    fun waitLength(seconds: Int): UiText = when {
        seconds <= 0 -> UiText.ph(Placeholder.WAIT_A_WHILE)
        seconds < 60 -> counted(seconds.toLong(), Placeholder.WAIT_SECONDS, Placeholder.WAIT_ONE_SECOND)
        seconds < 3600 -> counted(((seconds + 59) / 60).toLong(), Placeholder.WAIT_MINUTES, Placeholder.WAIT_ONE_MINUTE)
        else -> counted(((seconds.toLong() + 3599) / 3600), Placeholder.WAIT_HOURS, Placeholder.WAIT_ONE_HOUR)
    }

    fun linkDeviceEnd(e: LinkDeviceEnd, retryAfterSeconds: Int = 0): UiText = tooManyLine(e.sentence, e == LinkDeviceEnd.TOO_MANY, retryAfterSeconds)
        ?: OutcomePageWords.words[e]?.let { UiText.Plain(it) }
        ?: UiText.outcome("the link ended; nothing was linked; start again from your other device")

    /**
     * A shared vault's history state: the design's sentence, the approved words, or its own placeholder. The
     * row's own lines ([logStateLine]) come first where the row carries more (who removed, who to confirm).
     */
    fun vaultLogState(s: VaultLogState): UiText? = s.sentence?.let { UiText.of(it) } ?: when (s) {
        VaultLogState.VERIFIED -> null
        VaultLogState.FROZEN -> UiText.Plain(Approved.VAULT_HISTORY_FORKED)
        VaultLogState.KEY_MISSING -> UiText.Plain(Approved.VAULT_KEY_MISSING)
        VaultLogState.REMOVED -> UiText.ph(Placeholder.VAULT_REMOVED_UNVERIFIED)
        else -> OutcomePageWords.words[s]?.let { UiText.Plain(it) } ?: UiText.outcome("this vault's history is in a state this build has no words for")
    }

    /**
     * The refusals that keep their own placeholder: the operator's (never met on the phone), and those whose words
     * name the account or the server's addresses, which the result alone does not carry (where they are known, the
     * screen says the words with them: [keptAccountWords]).
     */
    val refusals: Map<Enum<*>, String> = mapOf(
        SignUpStartResult.ANOTHER_ACCOUNT_KEPT to "this phone keeps another account that its server signed out: sign out of it first; nothing was sent",
        CreateAccountResult.ANOTHER_ACCOUNT_KEPT to "this phone keeps another account that its server signed out: sign out of it first; no account was made",
        SignInAnswer.ANOTHER_ACCOUNT_KEPT to "this phone keeps another account that its server signed out: sign out of it first",
        LinkPasswordResult.ANOTHER_ACCOUNT_KEPT to "this phone keeps another account that its server signed out: sign out of it first",
        KitRecoverResult.ANOTHER_ACCOUNT_KEPT to "this phone keeps another account that its server signed out: sign out of it first; nothing was changed",
        MoveResult.NOT_FINISHED to "the move stands, but this device's data could not be moved yet: try again",

        // ---- the operator's panel (the desktop app and the command-line tool; never a phone screen) ----
        OperatorResult.WRONG_PASSWORD to "the master password is wrong",
        OperatorResult.NOT_THE_OPERATOR to "this account is not the server's operator",
        OperatorResult.NO_SUCH_ACCOUNT to "there is no such account",
        OperatorResult.CANNOT_TARGET_SELF to "the operator cannot do this to their own account",
        OperatorResult.NOT_DISABLED_LONG_ENOUGH to "only an account disabled for 30 days can be deleted",
        OperatorResult.BLOCKED_BY_SHARED_VAULT to "the account owns a shared vault that others hold",
        OperatorResult.NO_SUCH_DEVICE to "there is no such device",
        OperatorResult.NOT_TIGHTER to "sign-up can only be made stricter here",
        OperatorResult.BAD_POLICY to "these settings are below what the server allows",
        OperatorResult.NO_ESCROW to "this account did not choose recovery by the operator",
        OperatorResult.REQUEST_NOT_READY to "this request is still waiting, was cancelled, or is gone",
        OperatorResult.ANSWER_EMPTY to "there is no answer in what was pasted",
        OperatorResult.ANSWER_IS_THE_COPY to "this is the recovery copy, not the answer the tool wrote",
        OperatorResult.ANSWER_NOT_AN_ANSWER to "this is not an answer from the recovery tool",
        OperatorResult.ANSWER_BARE to "only part of the answer was pasted: the whole last line is needed",
        OperatorResult.ANSWER_OTHER_REQUEST to "this answer was made for another request",
        OperatorResult.ANSWER_OTHER_REQUEST_KEY to "this answer was made for another request",
        OperatorResult.ANSWER_CUT_SHORT to "part of the answer is missing",
        OperatorResult.ANSWER_TOO_LONG to "the answer is longer than it can be",
        OperatorResult.CARD_MOVED_ON to "another device changed the server's identity card meanwhile: look again and retry",
        OperatorResult.CARD_REFUSED to "the server refused the identity card",
        OperatorResult.ROTATION_REFUSED to "the change of the recovery key did not check out",
        OperatorResult.SETUP_ALREADY_DONE to "there is nothing to finish: the server is set up",
    )
}
