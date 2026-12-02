package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountSnapshot
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.OperatorHelpStage
import io.silencelen.andvari.core.app.RecoveryRequestRow
import io.silencelen.andvari.core.app.RecoveryScreen
import io.silencelen.andvari.core.app.WhoCanRecover

/**
 * Settings' card Recovery in its first form, in Android's order. Closed, it is one quiet press that asks the engine to
 * open the recovery screen ([IphoneActions.openRecovery]), with the answer said under it. Open, it is the title; the
 * takeover lines in the error look, only while the screen holds no warning; who can recover the account; where there
 * are live requests for the operator's help, the alert, then for each its line, its flag lines and a quiet Cancel
 * ([IphoneActions.cancelRecoveryRequest]); the lines under the list; the answer said at the card; one quiet line where
 * Android has what changes the recovery (the choice, the warning with its tick, the master password, Turn off and a new
 * kit), none of which this card draws or reaches; and Close last ([IphoneActions.closeRecovery]).
 */
internal object IphoneRecoveryRows {
    const val ROOT = "vault.settings.recovery"
    const val OPEN = "$ROOT.open"
    const val SAID = "$ROOT.said"
    const val TITLE = "$ROOT.title"
    const val TAKEOVER_TITLE = "$ROOT.takeover.title"
    const val TAKEOVER_BODY = "$ROOT.takeover.body"
    const val WHO = "$ROOT.who"
    const val ALERT = "$ROOT.alert"
    const val REQUEST = "$ROOT.request"
    const val FLAG = "$ROOT.flag"
    const val CANCEL = "$ROOT.cancel"
    const val UNREADABLE = "$ROOT.unreadable"
    const val NOT_READ = "$ROOT.notRead"
    const val NOT_DRAWN = "$ROOT.notDrawn"
    const val CLOSE = "$ROOT.close"

    /** The card is offered where the two-step card is: not on a copy stopped at a jump of the server's counter. */
    fun offered(account: AccountSnapshot): Boolean = IphoneTwoStepRows.offered(account)

    /** The closed card's press is enabled: neither the engine nor the content is busy and no ask of the card is awaited. */
    fun openEnabled(appBusy: Boolean, contentBusy: Boolean, awaited: Boolean): Boolean = !appBusy && !contentBusy && !awaited

    /** The card for the recovery screen [screen] of the snapshot [s], with what [model] says in the recovery section. */
    fun rows(form: IphoneForm, model: IphoneTrustModel, screen: RecoveryScreen?, s: AppSnapshot, contentBusy: Boolean, actions: IphoneActions): List<IphoneRow> {
        val said = model.saidIn(s, SaidSection.RECOVERY)?.let { IphoneSentences.said(it) }
        return card(form, screen, s.busy, contentBusy, model.recoveryAwaited, said, actions)
    }

    fun card(form: IphoneForm, screen: RecoveryScreen?, appBusy: Boolean, contentBusy: Boolean, awaited: Boolean, said: IphoneText?, actions: IphoneActions): List<IphoneRow> {
        val rows = ArrayList<IphoneRow>()
        if (screen == null) {
            rows += form.press(OPEN, IphoneSentences.placeholder(IphonePlaceholder.RECOVERY_SETTINGS), null, IphonePressStyle.QUIET, openEnabled(appBusy, contentBusy, awaited), false, emptyList()) { _, run ->
                actions.openRecovery { run.done() }
            }
            said?.let { rows += IphoneRow.Line(SAID, it, IphoneLineLook.ERROR) }
            return rows
        }
        rows += IphoneRow.Title(TITLE, IphoneSentences.placeholder(IphonePlaceholder.RECOVERY_SETTINGS), true, false)
        if (screen.warning == null) {
            screen.question?.takeoverTitle?.let { title ->
                rows += IphoneRow.Line(TAKEOVER_TITLE, IphoneSentences.line(title), IphoneLineLook.ERROR)
                rows += IphoneRow.Line(TAKEOVER_BODY, IphoneSentences.key(CopyKey.RECOVERY_KEY_CHANGED_BODY), IphoneLineLook.ERROR)
            }
        }
        rows += IphoneRow.Line(WHO, whoCanRecover(screen), IphoneLineLook.PLAIN)
        if (screen.requests.isNotEmpty()) {
            rows += IphoneRow.Line(ALERT, IphoneSentences.key(CopyKey.RECOVERY_REQUEST_ALERT), IphoneLineLook.ERROR)
            for (r in screen.requests) rows += requestRows(form, r, appBusy, awaited, actions)
        }
        screen.unreadableLine?.let { rows += IphoneRow.Line(UNREADABLE, IphoneSentences.line(it), IphoneLineLook.ERROR) }
        screen.notReadLine?.let { rows += IphoneRow.Line(NOT_READ, IphoneSentences.key(it), IphoneLineLook.ERROR) }
        said?.let { rows += IphoneRow.Line(SAID, it, IphoneLineLook.ERROR) }
        rows += IphoneRow.Line(NOT_DRAWN, IphoneSentences.placeholder(IphonePlaceholder.SCREEN_NOT_DRAWN), IphoneLineLook.QUIET)
        rows += form.press(CLOSE, IphoneSentences.placeholder(IphonePlaceholder.CLOSE), null, IphonePressStyle.QUIET, !appBusy && !awaited, false, emptyList()) { _, run ->
            actions.closeRecovery()
            run.done()
        }
        return rows
    }

    /** Who can recover the account, in the engine's words; the card's own entry where the engine gives none. */
    private fun whoCanRecover(screen: RecoveryScreen): IphoneText = when (screen.whoCanRecover) {
        WhoCanRecover.ONLY_ME -> IphoneSentences.key(CopyKey.RECOVERY_ONLY_ME)
        WhoCanRecover.ME_OR_OPERATOR -> screen.question?.let { IphoneSentences.line(it.meOrOperator) } ?: IphoneSentences.placeholder(IphonePlaceholder.RECOVERY_ME_OR_OPERATOR)
    }

    /**
     * One live request, as Android draws it: its line (the stage's name, the day it was asked, the day its wait ends and
     * the platform the asking device reported), its flag lines in the error look, and a quiet Cancel. Every id carries
     * the request's own number ([IphoneActions.recoveryRequestNumber]), so a press drawn for one request is never
     * reached by another's; Cancel sends only that number, and the model looks the standing request up by it.
     */
    private fun requestRows(form: IphoneForm, r: RecoveryRequestRow, appBusy: Boolean, awaited: Boolean, actions: IphoneActions): List<IphoneRow> {
        val n = actions.recoveryRequestNumber(r)
        val rows = ArrayList<IphoneRow>()
        rows += IphoneRow.Line("$REQUEST.$n", requestLine(r), IphoneLineLook.QUIET)
        flagKeys(r).forEachIndexed { i, key -> rows += IphoneRow.Line("$FLAG.$n.$i", IphoneSentences.key(key), IphoneLineLook.ERROR) }
        rows += form.press("$CANCEL.$n", IphoneSentences.key(CopyKey.CANCEL), null, IphonePressStyle.QUIET, !appBusy && !awaited, false, emptyList()) { _, run ->
            actions.cancelRecoveryRequest(n) { run.done() }
        }
        return rows
    }

    /** A request's line: each time as the iPhone writes a date and time of day in a sentence ([dayTimeSlot]), the platform as reported. */
    private fun requestLine(r: RecoveryRequestRow): IphoneText {
        val stage = if (r.stage == OperatorHelpStage.HOLDING) IphonePlaceholder.RECOVERY_ROW_STAGE_HOLDING else IphonePlaceholder.RECOVERY_ROW_STAGE_AWAITING_OPERATOR
        return IphoneText.ph(IphonePlaceholder.RECOVERY_REQUEST_ROW, IphoneText.ph(stage).shown(), dayTimeSlot(r.askedAtMs), dayTimeSlot(r.holdEndsAtMs), r.reportedPlatform.wireName)
    }

    /** What a request's flags say, in Android's order: answered, a wait cut short, a cancel not taken. */
    private fun flagKeys(r: RecoveryRequestRow): List<CopyKey> = listOfNotNull(
        if (r.answered) CopyKey.RECOVERY_REQUEST_ANSWERED else null,
        if (r.holdCutShort) CopyKey.RECOVERY_REQUEST_HOLD_CUT_SHORT else null,
        if (r.cancelNotTaken) CopyKey.RECOVERY_REQUEST_CANCEL_NOT_TAKEN else null,
    )
}
