package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.IntentResult
import io.silencelen.andvari.core.app.OpenedInvite
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.SendFirstResult
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignOutCheck
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

// A sign-out deletes this phone's copy of the account, and with it every change made here that the server does not
// have. Rule of 2026-11-17: no copy on a device is deleted over changes that were not sent without the person being
// told how many. Every place the iPhone signs out (Settings, the lock screen, the account its server signed out and the
// phone kept, and the switch to another server's invitation) asks through one [SignOutAsk]:
//
// - When the confirmation opens it reads the engine's check ([AppApi.signOutCheck]).
// - Nothing waits and no vault is kept under Recently removed: the confirmation signs out ([AppApi.signOut], or the
//   plain switch).
// - Changes wait: the screen shows the line that says how many are lost ([SignOutCheck.line]) and, where the engine
//   offers it, "try sending them first" ([AppApi.sendBeforeSignOut], then the check is read again). Its sign-out
//   button opens a second confirmation, and only that one signs out ([AppApi.signOutConfirmed] with the check it
//   showed, or [io.silencelen.andvari.core.app.LinksApi.switchInstanceConfirmed]).
// - Locked: the lines say this phone cannot tell, and the second confirmation is still asked.
// - Vaults kept under Recently removed: the line that says they go too, or that this phone cannot tell whether there
//   are any ([SignOutCheck.heldLine]), comes right after the line about unsent changes in both confirmations. Where no
//   change waits it stands alone, and the second confirmation is still asked.
// - Logins autofill caught for the account that still wait on this phone go too: the line that says how many, or that
//   this phone cannot tell ([SignOutAskState.caught]), comes last of what is lost, wherever the question is asked. Where
//   nothing else is lost it stands alone, and the first confirmation signs out. A copy stopped at a jump of the server's
//   counter keeps them, so nothing is said there.
// - This phone's copy cannot be opened ([SignOutCheck.unopenableCopy]): the one confirmation says so
//   ([SignOutCheck.unopenableLine]) and has two answers. The first tries the opening again ([AppApi.tryOpeningAgain];
//   where this phone is locked, [SignOutCheck.unlockTriesAgain], the ask closes and the unlock tries it): the copy
//   opened closes the ask, and nothing is deleted. The second signs out at once ([AppApi.signOutConfirmed] with the
//   check it showed), with no second confirmation.
// - A check that is no longer the one on show when the person confirms (another change, a save sent, a lock, another
//   account), or another count of caught logins: nothing is deleted, and the first confirmation is shown again with what
//   holds now.
//
// The model holds the ask: it is the one ask open at a time, a lock, the app going away or the end of what it is about
// closes it, and an answer to a closed ask does nothing.

/** One sign-out confirmation and its steps. Made by [IphoneTrustModel.signOutAsk] and [IphoneTrustModel.switchAsk]. */
class SignOutAsk internal constructor(
    private val model: IphoneTrustModel,
    /** The act when nothing waits: [AppApi.signOut], or the switch. */
    private val plain: suspend AppApi.() -> IntentResult,
    /** The act after the person's second confirmation of the check on show. */
    private val confirmed: suspend AppApi.(SignOutCheck) -> IntentResult,
    /** The switch to another server's invitation, not a plain sign-out. */
    internal val switching: Boolean,
    /** The engine's invitation the switch is for, as the snapshot showed it; null for a sign-out. */
    internal val opened: OpenedInvite.OtherInstance?,
) {
    private var step = SignOutStep.CLOSED
    private var check: SignOutCheck? = null
    private var caught: Int? = 0
    private var sendAnswer: SendFirstResult? = null
    private var sending = false
    private var trying = false

    private val flow = MutableStateFlow(SignOutAskState(SignOutStep.CLOSED, null, null, false, switching))

    /** Where the confirmation stands, for the screen to draw. */
    val state: StateFlow<SignOutAskState> get() = flow

    private fun publish() {
        val now = SignOutAskState(step, check, sendAnswer, sending, switching, trying, caught)
        flow.value = now
        // The model shows it while this is the ask it holds open ([IphoneTrustModel.signOutAskShown]).
        model.signOutAskSet(this, now)
    }

    /**
     * Reads what the sign-out would lose as it is now: the engine's check, and with it how many logins autofill caught for
     * its account would go. True where both are what the question already shows.
     */
    private fun read(): Boolean {
        val now = model.signOutCheckNow()
        val waiting = model.caughtLoginsNow(now)
        val shown = now === check && waiting == caught
        check = now
        caught = waiting
        return shown
    }

    /** The second confirmation is needed for the check on show. */
    val asksTwice: Boolean get() = check?.needsConfirmation == true

    /** The confirmation opens: the check is read now. Any other ask that was open closes. */
    fun open() {
        if (!model.signOutAskOpens(this)) return
        read()
        sendAnswer = null
        step = SignOutStep.FIRST
        publish()
    }

    /**
     * Read the check again (the snapshot changed): the first confirmation, and the switch's screen, show what holds
     * now. The second confirmation keeps the check it shows; the answer finds out whether it still holds.
     * Nothing is read again while a send or a try of the opening is under way.
     */
    fun refresh() {
        if (step == SignOutStep.CLOSED || step == SignOutStep.SECOND || sending || trying) return
        read()
        publish()
    }

    /** The person backs out: nothing is deleted. */
    fun close() {
        shut()
        model.signOutAskClosed(this)
    }

    /** Closed by the model (a lock, the app going away, another ask, the end of what it is about) or by the person. */
    internal fun shut() {
        step = SignOutStep.CLOSED
        sendAnswer = null
        publish()
    }

    /** Back from the second confirmation to the first (the switch's screen stays). */
    fun back() {
        if (step == SignOutStep.CLOSED) return
        step = SignOutStep.FIRST
        refresh()
        publish()
    }

    /**
     * The sign-out button. On the first confirmation: signs out when nothing waits, otherwise opens the second one. On
     * the second: signs out with the check it showed. A closed ask, an end under way (any of the model's, whichever
     * confirmation started it), a send under way or a try of the opening under way does nothing; an ask whose subject is
     * gone closes; a check that is no longer the one on show, or another count of caught logins, is shown again, first
     * step. Over a copy that cannot be opened ([SignOutCheck.unopenableCopy]) the first confirmation signs out with the
     * check it shows.
     */
    fun confirm() {
        if (step == SignOutStep.CLOSED || model.endUnderWay || sending || trying) return
        if (!model.signOutAskHolds(this)) {
            close()
            return
        }
        if (!read()) {
            sendAnswer = null
            step = SignOutStep.FIRST
            publish()
            return
        }
        val c = check
        when (step) {
            SignOutStep.SECOND -> if (c != null) go { confirmed(this, c) } else go(plain)
            // The copy cannot be opened: the confirming answer is the deletion itself, with no second step.
            else -> if (c?.unopenableCopy == true) {
                go { confirmed(this, c) }
            } else if (c?.needsConfirmation == true) {
                step = SignOutStep.SECOND
                publish()
            } else {
                go(plain)
            }
        }
    }

    /**
     * The backup press of the first confirmation may open the backup export now, as Android's offers it: the plain
     * sign-out (not the switch), its first step, the check on show asks about the backup file of a copy stopped at a jump
     * of the server's counter ([SignOutCheck.restoredLine]), and no end, send or try of the opening is under way. An ask
     * whose subject is gone closes; a check that is no longer the one on show is shown again, first step. Nothing is
     * asked of the engine here: the export's opening closes the ask ([IphoneActions.backupBeforeSignOut]).
     */
    internal fun backupHolds(): Boolean {
        if (switching || step != SignOutStep.FIRST || model.endUnderWay || sending || trying) return false
        if (!model.signOutAskHolds(this)) {
            close()
            return false
        }
        if (!read()) {
            sendAnswer = null
            step = SignOutStep.FIRST
            publish()
            return false
        }
        return check?.restoredLine != null
    }

    private fun go(act: suspend AppApi.() -> IntentResult) {
        step = SignOutStep.CLOSED
        sendAnswer = null
        publish()
        model.signOutAskClosed(this)
        val at = model.askSubjectNow()
        // The person's own end of the session: work it overtakes is said as not done by it, never as the server's.
        model.runEnd(true, null, act, { r -> if (notConfirmed(r)) null else model.wordsFor(r) }) { r ->
            model.personEndAnswered(r.done)
            // The check no longer held: nothing was deleted; the first confirmation opens again with the new check,
            // unless what it was about changed meanwhile (a lock, another opening) or another ask was opened.
            if (notConfirmed(r) && model.mayAskAgain(at)) open()
        }
    }

    /** "Try sending them first": a sync of what waits, then the check is read again. Nothing is deleted. */
    fun sendFirst() {
        if (step == SignOutStep.CLOSED) return
        val c = check ?: return
        if (c.sendFirstLabel == null || sending) return
        sending = true
        sendAnswer = null
        publish()
        val launched = model.launchOrNull({
            try {
                sendBeforeSignOut(c)
            } finally {
                sending = false
                publish()
            }
        }, { null }) { r ->
            // An ask closed meanwhile stays closed: the answer is not a reason to show it again.
            if (step == SignOutStep.CLOSED) return@launchOrNull
            read()
            sendAnswer = r.takeUnless { it == SendFirstResult.DONE }
            step = SignOutStep.FIRST
            publish()
        }
        // Nothing was launched (a fault at the tap, said above): no send is left under way.
        if (launched == null) {
            sending = false
            publish()
        }
    }

    /**
     * The first answer over this phone's copy that cannot be opened ([SignOutCheck.unopenableCopy]): the opening is tried
     * again ([AppApi.tryOpeningAgain]). Nothing is deleted. A closed ask, an end under way, a try under way or a check
     * that does not say the copy cannot be opened does nothing; an ask whose subject is gone closes. Locked
     * ([SignOutCheck.unlockTriesAgain]) the ask closes, and the unlock is what tries the opening again. The copy opened:
     * the ask closes. Still not opened: the ask stays as it was. Any other answer: the check is read again, first step.
     */
    fun tryAgain() {
        if (step == SignOutStep.CLOSED || model.endUnderWay || trying) return
        val c = check ?: return
        if (!c.unopenableCopy) return
        if (!model.signOutAskHolds(this)) {
            close()
            return
        }
        if (c.unlockTriesAgain) {
            close()
            return
        }
        trying = true
        publish()
        val launched = model.launchOrNull({
            try {
                tryOpeningAgain(c)
            } finally {
                trying = false
                publish()
            }
        }, { null }) { r ->
            // An ask closed meanwhile stays closed: the answer is not a reason to show it again.
            if (step == SignOutStep.CLOSED) return@launchOrNull
            when (r) {
                PlainResult.DONE -> close()
                // Still not opened: the question stays as it was, nothing read again and nothing added.
                PlainResult.FAILED -> Unit
                else -> {
                    read()
                    step = SignOutStep.FIRST
                    publish()
                }
            }
        }
        // Nothing was launched (a fault at the tap, said above): no try is left under way.
        if (launched == null) {
            trying = false
            publish()
        }
    }

    internal companion object {
        /** No confirmation open: what [IphoneTrustModel.signOutAskShown] holds while the model holds none. */
        val SIGN_OUT_ASK_CLOSED = SignOutAskState(SignOutStep.CLOSED, null, null, false, false)

        fun notConfirmed(r: IntentResult): Boolean = r == PlainResult.UNSENT_NOT_CONFIRMED || r == ServerResult.UNSENT_NOT_CONFIRMED
    }
}
