package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.FirstRunNotice
import io.silencelen.andvari.core.app.JoinMode
import io.silencelen.andvari.core.app.KeptWayOut
import io.silencelen.andvari.core.app.LateRecoveryResult

/**
 * The rows of the entry screens, one function for each screen, drawn as the phone draws that screen: the same rows in
 * the same order, the same words, and the same calls. Each press calls the plain call of [IphoneActions] that the
 * phone's button makes, with the screen object of the list it was built in. Each build reads the snapshot on show when
 * it runs ([IphoneForm] builds the list again at a tap), so that a tap acts only as the screen stands at that moment.
 */
internal object IphoneEntryRows {
    /**
     * The first screen: its notices above all else ([firstRunNotices]), then the three ways in as equal choices, none chosen in advance (the invite; an account on the public
     * instance, only in a build that has one; the person's own server), a gap, the sign-in as text below them, and the
     * resume of a request for the operator's help where one waits. Each is enabled only while the engine is not [busy].
     * A phone never takes a server's setup link, so no choice for one is drawn. The rows stand in the middle of the
     * screen, as the phone's column does.
     */
    fun firstRun(form: IphoneForm, key: String, now: () -> AppSnapshot, actions: IphoneActions, frame: (List<IphoneRow>) -> List<IphoneRow> = { it }): IphoneRowList =
        form.list(key, true, false, false) { frame(firstRunRows(form, now, actions)) }

    private fun firstRunRows(form: IphoneForm, now: () -> AppSnapshot, actions: IphoneActions): List<IphoneRow> {
        val s = now()
        val screen = s.entry as? EntryScreen.FirstRun ?: return emptyList()
        val enabled = !s.busy
        val rows = ArrayList<IphoneRow>()
        rows += firstRunNotices(form, s, screen, enabled, actions)
        rows += choice(form, "firstRun.invite", IphoneText.of(CopyKey.FIRST_SCAN_INVITE), null, enabled) { actions.openInviteEntry(screen) }
        if (screen.offersPublicInstance) rows += createAccount(form, screen, enabled, actions)
        rows += choice(form, "firstRun.ownServer", IphoneText.of(CopyKey.FIRST_OWN_SERVER), null, enabled) { actions.openOwnServer(screen) }
        rows += IphoneRow.Gap("firstRun.gap")
        rows += form.press("firstRun.signIn", IphoneText.of(CopyKey.FIRST_SIGN_IN), null, IphonePressStyle.QUIET, enabled, false, emptyList()) { _, run ->
            actions.openSignIn(screen)
            run.done()
        }
        if (screen.operatorHelpWaiting) {
            rows += form.press("firstRun.resumeHelp", IphoneSentences.placeholder(IphonePlaceholder.RESUME_OPERATOR_HELP), null, IphonePressStyle.QUIET, enabled, false, emptyList()) { _, run ->
                actions.resumeOperatorHelp(screen) { run.done() }
            }
        }
        return rows
    }

    /**
     * The first screen's notices, above its choices and in the phone's order, each announced and with its close: what the
     * screen says once after a journey that ended by itself; the session this device could not confirm, in the words that
     * do not say "sign in again" while a way out that signs the kept account out stands; what a recovery the person left
     * came to (an error unless the reset went through); the account deleted here; and a deletion whose outcome nobody can
     * tell yet. One close takes them all away ([IphoneActions.dismissNotice]); it acts on the screen of the build at the
     * tap, and is disabled while the engine is busy.
     */
    private fun firstRunNotices(form: IphoneForm, s: AppSnapshot, screen: EntryScreen.FirstRun, enabled: Boolean, actions: IphoneActions): List<IphoneRow> {
        val rows = ArrayList<IphoneRow>()
        fun add(id: String, text: IphoneText, tone: IphoneTone) {
            val close = form.press("$id.dismiss", IphoneSentences.placeholder(IphonePlaceholder.DISMISS), null, IphonePressStyle.QUIET, enabled, false, emptyList()) { _, run ->
                actions.dismissNotice(screen)
                run.done()
            }
            rows += IphoneRow.Notice(id, text, tone, true, close, null)
        }
        screen.notice?.let { add("firstRun.notice", noticeLine(it), IphoneTone.PLAIN) }
        val notConfirmed = (if (signOutWayOutStands(s)) screen.sessionNotConfirmedBesideSignOut else null)
            ?: CopyKey.SESSION_NOT_CONFIRMED.takeIf { screen.sessionNotConfirmed }
        notConfirmed?.let { add("firstRun.sessionNotConfirmed", IphoneSentences.key(it), IphoneTone.PLAIN) }
        screen.lateRecovery?.let {
            add("firstRun.lateRecovery", IphoneSentences.line(it.line), if (it.result == LateRecoveryResult.RESET) IphoneTone.PLAIN else IphoneTone.ERROR)
        }
        screen.accountDeleted?.let { add("firstRun.accountDeleted", IphoneSentences.line(it.line), IphoneTone.PLAIN) }
        screen.deletionOutcomeUnknown?.let { add("firstRun.deletionUnknown", IphoneSentences.line(it.line), IphoneTone.PLAIN) }
        return rows
    }

    private fun noticeLine(notice: FirstRunNotice): IphoneText = IphoneSentences.placeholder(
        when (notice) {
            FirstRunNotice.RECOVERY_STOPPED -> IphonePlaceholder.RECOVERY_CHECK_STOPPED
            FirstRunNotice.SIGNED_OUT_BY_SERVER -> IphonePlaceholder.NOTICE_SIGNED_OUT_BY_SERVER
            FirstRunNotice.OPERATOR_NEEDS_COMPUTER -> IphonePlaceholder.NOTICE_OPERATOR_NEEDS_COMPUTER
        },
    )

    /**
     * A way out that signs the kept account OUT stands on the screen: the notice that a kit was wiped names that way out
     * for the kept session that is still the one here (the same mark, neither empty; compared only, never shown).
     */
    private fun signOutWayOutStands(s: AppSnapshot): Boolean {
        val wiped = s.kitWiped ?: return false
        if (wiped.wayOut != KeptWayOut.SIGN_OUT_KEPT_ACCOUNT) return false
        val named = wiped.namedKept?.takeIf { it.isNotEmpty() } ?: return false
        val kept = (s.keptSignedOut ?: s.locked?.prompt)?.keptMark?.takeIf { it.isNotEmpty() } ?: return false
        return named == kept
    }

    /**
     * The second choice, as the public instance says: open (also while its mode is not known yet, which is never shown as
     * closed: the call asks the server); full, in the design's words and disabled; closed or by invitation only, which the
     * design gives no words for, disabled in the iPhone's own lines as the Android app draws them. Closed is said before
     * full, and full before invitation only.
     */
    private fun createAccount(form: IphoneForm, screen: EntryScreen.FirstRun, enabled: Boolean, actions: IphoneActions): IphoneRow.Press {
        val signup = screen.signup
        val line = IphoneText.of(CopyKey.FIRST_CREATE_ACCOUNT_LINE)
        val label: IphoneText
        val under: IphoneText
        val open: Boolean
        when {
            signup.mode == JoinMode.CLOSED -> {
                label = IphoneSentences.placeholder(IphonePlaceholder.FIRST_SIGNUP_CLOSED)
                under = IphoneSentences.placeholder(IphonePlaceholder.FIRST_SIGNUP_CLOSED_LINE)
                open = false
            }
            signup.full -> {
                label = IphoneText.of(CopyKey.FIRST_SIGNUP_FULL)
                under = line
                open = false
            }
            signup.mode == JoinMode.INVITATION_ONLY -> {
                label = IphoneSentences.placeholder(IphonePlaceholder.FIRST_SIGNUP_INVITATION_ONLY)
                under = IphoneSentences.firstSignupInvitationOnlyLine()
                open = false
            }
            else -> {
                label = IphoneText.of(CopyKey.FIRST_CREATE_ACCOUNT)
                under = line
                open = true
            }
        }
        return form.press("firstRun.createAccount", label, under, IphonePressStyle.CHOICE, enabled && open, false, emptyList()) { _, run ->
            actions.createAccountOnAndvari(screen) { run.done() }
        }
    }

    /** One of the first screen's equal choices that moves to another screen: its run ends at once. */
    private fun choice(form: IphoneForm, id: String, label: IphoneText, under: IphoneText?, enabled: Boolean, call: () -> Unit): IphoneRow.Press =
        form.press(id, label, under, IphonePressStyle.CHOICE, enabled, false, emptyList()) { _, run ->
            call()
            run.done()
        }

    /**
     * "Already have an account? Sign in": a title, the three ways in as the phone's second buttons, a gap and a quiet
     * back. Each is enabled only while the engine is not [busy]; none is ever hidden, and the screen says no line.
     */
    fun signInChoice(form: IphoneForm, key: String, now: () -> AppSnapshot, actions: IphoneActions, frame: (List<IphoneRow>) -> List<IphoneRow> = { it }): IphoneRowList =
        form.list(key, false, false, false) { frame(signInChoiceRows(form, now, actions)) }

    private fun signInChoiceRows(form: IphoneForm, now: () -> AppSnapshot, actions: IphoneActions): List<IphoneRow> {
        val s = now()
        val screen = s.entry as? EntryScreen.SignInChoice ?: return emptyList()
        val enabled = !s.busy
        return listOf(
            IphoneRow.Title("signInChoice.title", IphoneText.of(CopyKey.FIRST_SIGN_IN), false, false),
            move(form, "signInChoice.link", CopyKey.SIGN_IN_LINK_DEVICE, enabled) { actions.openLinkDevice(screen) },
            move(form, "signInChoice.password", CopyKey.SIGN_IN_PASSWORD, enabled) { actions.openPasswordSignIn(screen) },
            move(form, "signInChoice.forgot", CopyKey.SIGN_IN_FORGOT, enabled) { actions.openForgot(screen) },
        ) + leave(form, "signInChoice", enabled, actions)
    }

    /**
     * "Forgot your master password?": a title, the kit and the operator's help as the phone's second buttons, a gap and
     * a quiet back. Each is enabled only while the engine is not [busy]; none is ever hidden, and the screen says no line.
     */
    fun forgot(form: IphoneForm, key: String, now: () -> AppSnapshot, actions: IphoneActions, frame: (List<IphoneRow>) -> List<IphoneRow> = { it }): IphoneRowList =
        form.list(key, false, false, false) { frame(forgotRows(form, now, actions)) }

    private fun forgotRows(form: IphoneForm, now: () -> AppSnapshot, actions: IphoneActions): List<IphoneRow> {
        val s = now()
        val screen = s.entry as? EntryScreen.Forgot ?: return emptyList()
        val enabled = !s.busy
        return listOf(
            IphoneRow.Title("forgot.title", IphoneText.of(CopyKey.SIGN_IN_FORGOT), false, false),
            move(form, "forgot.kit", CopyKey.SIGN_IN_SCAN_KIT, enabled) { actions.openKitEntry(screen) },
            move(form, "forgot.operator", CopyKey.LOST_PASSWORD_AND_KIT, enabled) { actions.openAskOperator(screen) },
        ) + leave(form, "forgot", enabled, actions)
    }

    /** The phone's way out of a signed-out screen that can be left: a gap, then the quiet back. */
    private fun leave(form: IphoneForm, screen: String, enabled: Boolean, actions: IphoneActions): List<IphoneRow> = listOf(
        IphoneRow.Gap("$screen.gap"),
        form.back("$screen.back", IphoneText.ph(IphonePlaceholder.BACK), enabled) { actions.back() },
    )

    /** A second button that moves to another screen: a move awaits no answer, so its run ends at once. */
    private fun move(form: IphoneForm, id: String, key: CopyKey, enabled: Boolean, call: () -> Unit): IphoneRow.Press =
        form.press(id, IphoneText.of(key), null, IphonePressStyle.SECOND, enabled, false, emptyList()) { _, run ->
            call()
            run.done()
        }
}
