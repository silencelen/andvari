package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountSnapshot
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.TwoStepResult
import io.silencelen.andvari.core.app.TwoStepScreen

/**
 * Settings' card Two-step sign-in, in Android's order. Closed, it is the title and one quiet press that asks the engine
 * to open the two-step screen ([IphoneActions.openTwoStep]), with the answer said under it. Open, it is the title; the
 * line that two-step sign-in is on or off; while it is on with no setup under way, the master password, the code, Turn
 * off ([IphoneActions.turnOffTwoStepWithPassword]) and one quiet line where Android's press for a new key stands;
 * otherwise one quiet line where Android's fields and presses stand, which are not drawn yet (with an enrolment too,
 * whose key is never read here); the answer said at the card; and Close last ([IphoneActions.closeTwoStep]). Nothing
 * here turns two-step sign-in on.
 */
internal object IphoneTwoStepRows {
    const val ROOT = "vault.settings.twoStep"
    const val TITLE = "$ROOT.title"
    const val OPEN = "$ROOT.open"
    const val SAID = "$ROOT.said"
    const val STATE = "$ROOT.state"
    const val MORE = "$ROOT.more.notDrawn"
    const val CLOSE = "$ROOT.close"
    const val MASTER_FIELD = "$ROOT.password"
    const val CODE_FIELD = "$ROOT.code"
    const val TURN_OFF = "$ROOT.turnOff"
    const val NEW_KEY = "$ROOT.newKey.notDrawn"

    /** The card is offered as Android offers it: not on a copy stopped at a jump of the server's counter. */
    fun offered(account: AccountSnapshot): Boolean = account.restoredStop.isEmpty()

    /** The closed card's press is enabled: neither the engine nor the content is busy and no open is awaited. */
    fun openEnabled(appBusy: Boolean, contentBusy: Boolean, awaited: Boolean): Boolean = !appBusy && !contentBusy && !awaited

    /** The card for the two-step screen [screen] of the snapshot [s], with what [model] says in the two-step section. */
    fun rows(form: IphoneForm, model: IphoneTrustModel, screen: TwoStepScreen?, s: AppSnapshot, contentBusy: Boolean, actions: IphoneActions): List<IphoneRow> {
        val said = model.saidIn(s, SaidSection.TWO_STEP)?.let { saidText(it) }
        return card(form, screen, s.busy, contentBusy, model.twoStepOpenAwaited, said, actions)
    }

    fun card(form: IphoneForm, screen: TwoStepScreen?, appBusy: Boolean, contentBusy: Boolean, awaited: Boolean, said: IphoneText?, actions: IphoneActions): List<IphoneRow> {
        val rows = ArrayList<IphoneRow>()
        rows += IphoneRow.Title(TITLE, IphoneSentences.placeholder(IphonePlaceholder.TWO_STEP_TITLE), true, false)
        if (screen == null) {
            rows += form.press(OPEN, IphoneSentences.placeholder(IphonePlaceholder.TWO_STEP_OPEN), null, IphonePressStyle.QUIET, openEnabled(appBusy, contentBusy, awaited), false, emptyList()) { _, run ->
                actions.openTwoStep { run.done() }
            }
            said?.let { rows += IphoneRow.Line(SAID, it, IphoneLineLook.ERROR) }
            return rows
        }
        val state = if (screen.enabled) IphonePlaceholder.TWO_STEP_ON else IphonePlaceholder.TWO_STEP_OFF
        rows += IphoneRow.Line(STATE, IphoneSentences.placeholder(state), IphoneLineLook.PLAIN)
        if (screen.enabled && screen.enrolment == null) {
            rows += onRows(form, appBusy, awaited, actions)
        } else {
            // Android's fields and presses here (the enrolment's key and code, turning it on) come later: one quiet line
            // stands in their place.
            rows += IphoneRow.Line(MORE, IphoneSentences.placeholder(IphonePlaceholder.SCREEN_NOT_DRAWN), IphoneLineLook.QUIET)
        }
        said?.let { rows += IphoneRow.Line(SAID, it, IphoneLineLook.ERROR) }
        rows += form.press(CLOSE, IphoneSentences.placeholder(IphonePlaceholder.CLOSE), null, IphonePressStyle.QUIET, !appBusy, false, emptyList()) { _, run ->
            actions.closeTwoStep()
            run.done()
        }
        return rows
    }

    /**
     * While two-step sign-in is on and no setup is under way, in Android's order: the master password and the code, both
     * hidden from the list; Turn off, which sends both, is drawn off by the form while either is empty, and is enabled
     * while the engine is not busy and no ask of the card is awaited; then one quiet line where Android's press for a new
     * key stands. Both fields forget their text when the work of Turn off ends, whatever its end.
     */
    private fun onRows(form: IphoneForm, appBusy: Boolean, awaited: Boolean, actions: IphoneActions): List<IphoneRow> {
        val rows = ArrayList<IphoneRow>()
        rows += form.input(MASTER_FIELD, IphoneSentences.placeholder(IphonePlaceholder.PASSWORD_FIELD), IphoneInputKind.PASSWORD, false, true, false, false, CODE_FIELD)
        rows += form.input(CODE_FIELD, IphoneSentences.placeholder(IphonePlaceholder.TWO_STEP_CODE_FIELD), IphoneInputKind.ONE_TIME_CODE, true, false, false, false, TURN_OFF)
        val sent = listOf(MASTER_FIELD, CODE_FIELD)
        rows += form.press(TURN_OFF, IphoneSentences.placeholder(IphonePlaceholder.TURN_OFF), null, IphonePressStyle.SECOND, !appBusy && !awaited, false, sent) { texts, run ->
            actions.turnOffTwoStepWithPassword(texts[CODE_FIELD].orEmpty(), texts[MASTER_FIELD].orEmpty()) { run.answered(sent) }
        }
        rows += IphoneRow.Line(NEW_KEY, IphoneSentences.placeholder(IphonePlaceholder.SCREEN_NOT_DRAWN), IphoneLineLook.QUIET)
        return rows
    }

    /**
     * What the card says for [said], as Android's words for the card choose: too many tries with a known wait names the
     * wait in seconds (its own entry for one second); every other answer as the iPhone says the result.
     */
    fun saidText(said: Said): IphoneText? {
        val wait = said.retryAfterSeconds
        if (said.result == TwoStepResult.TOO_MANY_TRIES && wait > 0) {
            return counted(wait.toLong(), IphonePlaceholder.TWO_STEP_WAIT, IphonePlaceholder.TWO_STEP_WAIT_ONE)
        }
        return IphoneSentences.said(said)
    }
}
