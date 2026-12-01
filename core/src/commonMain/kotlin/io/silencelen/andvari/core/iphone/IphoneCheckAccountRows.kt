package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EntryScreen

/**
 * The check of the account a recovery through the operator delivered ([EntryScreen.CheckAccount]), in the phone's
 * order: the server as the sign-in names it; the approved title; the account ID as one code row in groups of four, not
 * numbered, with no words of its own (the title above says what it is, as on Android); the screen's line that says what
 * to compare it with; at the second step, that step's line; the one line of a key change the old key signed; a gap; the
 * second press that takes the account as the person's ([IphoneActions.acceptRecoveredAccount]), the second press that
 * says it is not ([IphoneActions.rejectRecoveredAccount]) and the quiet press that leaves the check unanswered
 * ([IphoneActions.recoveredAccountNotNow]). Each press is enabled only while the engine is not busy and is never drawn
 * busy. The screen has no way back of its own and refuses the system's, so that its three presses are its only ways on.
 *
 * At the second step the press that takes the account does nothing until that step has been on show for one second
 * ([IphoneTrustModel.checkAccountHoldOver]): the list is drawn again within a frame, so the second touch of a double tap
 * would otherwise land on it. The two steps have keys of their own ([IphoneScreenRows.keyOf]), so a press kept from
 * the first step's list acts on nothing once the second is on show.
 */
internal object IphoneCheckAccountRows {
    fun checkAccount(form: IphoneForm, key: String, now: () -> AppSnapshot, actions: IphoneActions, frame: (List<IphoneRow>) -> List<IphoneRow> = { it }): IphoneRowList =
        form.list(key, false, true, false) { frame(checkAccountRows(form, now, actions)) }

    private fun checkAccountRows(form: IphoneForm, now: () -> AppSnapshot, actions: IphoneActions): List<IphoneRow> {
        val s = now()
        val screen = s.entry as? EntryScreen.CheckAccount ?: return emptyList()
        val enabled = !s.busy
        val rows = ArrayList<IphoneRow>()
        rows += IphoneEntryRows.instanceRows("checkAccount", screen.instance)
        rows += IphoneRow.Title("checkAccount.title", IphoneText.Plain(IphoneApproved.RECOVERY_CHECK_ACCOUNT_TITLE), false, false)
        rows += IphoneRow.Code("checkAccount.id", IphoneText.Plain(""), screen.accountId.chunked(4), false, false)
        rows += IphoneRow.Line("checkAccount.compare", IphoneSentences.key(screen.compareLine), IphoneLineLook.PLAIN)
        screen.confirmLine?.let { rows += IphoneRow.Line("checkAccount.confirm", IphoneSentences.key(it), IphoneLineLook.PLAIN) }
        IphoneEntryRows.keyChangeLine(screen.keyChange)?.let { rows += IphoneRow.Line("checkAccount.keyChange", it, IphoneLineLook.PLAIN) }
        rows += IphoneRow.Gap("checkAccount.gap")
        rows += form.press("checkAccount.same", IphoneText.of(CopyKey.GATE_ITS_THE_SAME), null, IphonePressStyle.SECOND, enabled, false, emptyList()) { _, run ->
            actions.acceptRecoveredAccount(screen)
            run.done()
        }
        rows += form.press("checkAccount.different", IphoneText.Plain(IphoneApproved.RECOVERY_CHECK_ACCOUNT_DIFFERENT), null, IphonePressStyle.SECOND, enabled, false, emptyList()) { _, run ->
            actions.rejectRecoveredAccount(screen)
            run.done()
        }
        rows += form.press("checkAccount.notNow", IphoneText.Plain(IphoneApproved.RECOVERY_CHECK_ACCOUNT_NOT_NOW), null, IphonePressStyle.QUIET, enabled, false, emptyList()) { _, run ->
            actions.recoveredAccountNotNow(screen)
            run.done()
        }
        return rows
    }
}
