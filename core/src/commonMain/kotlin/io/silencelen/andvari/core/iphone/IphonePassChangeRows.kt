package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountSnapshot
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.PasswordChangeResult

/**
 * Settings' card Change master password, in Android's order. Closed, it is one quiet press that opens it
 * ([IphoneActions.openPasswordChange]). Open, it is its own page of Settings: Back, which closes it
 * ([IphoneActions.closePasswordChange]) and is held while a change is awaited, and the page's title; then the line on
 * what the change does; the current master password; the new one, with the strength lines; the new one again; the
 * answer said at the card; and the main press ([IphoneActions.changeMasterPassword]). After a change that is done, it is
 * Back, the title and the lines on what happened. Every field is hidden and never echoed.
 */
internal object IphonePassChangeRows {
    const val ROOT = "vault.settings.passChange"
    const val OPEN = "$ROOT.open"
    const val TITLE = "$ROOT.title"
    const val EFFECT = "$ROOT.effect"
    const val CURRENT_FIELD = "$ROOT.current"
    const val NEW_FIELD = "$ROOT.new"
    const val AGAIN_FIELD = "$ROOT.again"
    const val SAID = "$ROOT.said"
    const val CHANGE = "$ROOT.change"
    const val BACK = "$ROOT.back"
    const val CHANGED = "$ROOT.changed"
    const val THIS_PHONE = "$ROOT.thisPhone"
    const val NO_KIT = "$ROOT.noKit"

    /** The system symbol that leads the words of [OPEN] ([IphoneRow.Press.symbol]). */
    const val SYMBOL_OPEN = "key.horizontal"

    /** The card is offered as Android offers it: the cards that ask the server are offered and the server is not stopped. */
    fun offered(account: AccountSnapshot): Boolean = IphoneTwoStepRows.offered(account) && !account.serverStopped

    /** The card for the snapshot [s], open and done as [model] holds it, with what [model] says in its section. */
    fun rows(form: IphoneForm, model: IphoneTrustModel, s: AppSnapshot, actions: IphoneActions): List<IphoneRow> {
        val said = model.saidIn(s, SaidSection.PASSWORD_CHANGE)?.let { IphoneSentences.said(it) }
        return card(form, model.passwordChangeOpen, model.passwordChangeDone, s.busy, model.passwordChangeUnderWay, said, actions, model.deletionUnderWay)
    }

    /**
     * The card, open and done as [open] and [done] say. [deleting]: the account's deletion is under way
     * ([IphoneTrustModel.deletionUnderWay]), which holds the closed card's press, so that the card's page never stands over
     * it.
     */
    fun card(form: IphoneForm, open: Boolean, done: Boolean, appBusy: Boolean, awaited: Boolean, said: IphoneText?, actions: IphoneActions, deleting: Boolean = false): List<IphoneRow> {
        val rows = ArrayList<IphoneRow>()
        if (!open) {
            rows += form.press(OPEN, IphoneSentences.placeholder(IphonePlaceholder.CHANGE_PASSWORD), null, IphonePressStyle.QUIET, !appBusy && !awaited && !deleting, false, emptyList(), emptyList(), symbol = SYMBOL_OPEN) { _, run ->
                actions.openPasswordChange()
                run.done()
            }
            return rows
        }
        // The open card is its own page of Settings: its way back closes the card and is held while a change is awaited,
        // on the form that asks for a change while the engine is busy too; its title is the page's.
        rows += wayBack(form, if (done) !awaited else !appBusy && !awaited, actions)
        rows += IphoneRow.Title(TITLE, IphoneSentences.placeholder(IphonePlaceholder.CHANGE_PASSWORD), false, false)
        if (done) {
            // Android's lines on what happened, in its order; this phone has no quick unlock yet, so its two lines are not drawn.
            rows += IphoneRow.Line(CHANGED, IphoneSentences.placeholder(IphonePlaceholder.PASSWORD_CHANGED), IphoneLineLook.PLAIN)
            rows += IphoneRow.Line(THIS_PHONE, IphoneSentences.placeholder(IphonePlaceholder.PASSWORD_CHANGED_THIS_PHONE), IphoneLineLook.PLAIN)
            rows += IphoneRow.Line(NO_KIT, IphoneSentences.placeholder(IphonePlaceholder.PASSWORD_CHANGED_NO_KIT), IphoneLineLook.PLAIN)
            return rows
        }
        rows += IphoneRow.Line(EFFECT, IphoneSentences.placeholder(IphonePlaceholder.CHANGE_PASSWORD_EFFECT), IphoneLineLook.QUIET)
        rows += form.input(CURRENT_FIELD, IphoneSentences.placeholder(IphonePlaceholder.PASSWORD_FIELD), IphoneInputKind.MASTER_PASSWORD,false, true, false, false, NEW_FIELD)
        rows += form.input(NEW_FIELD, IphoneSentences.placeholder(IphonePlaceholder.NEW_PASSWORD_FIELD), IphoneInputKind.NEW_MASTER_PASSWORD,false, true, true, false, AGAIN_FIELD)
        rows += form.input(AGAIN_FIELD, IphoneSentences.placeholder(IphonePlaceholder.NEW_PASSWORD_AGAIN_FIELD), IphoneInputKind.NEW_MASTER_PASSWORD,false, true, false, false, CHANGE)
        said?.let { rows += IphoneRow.Line(SAID, it, IphoneLineLook.ERROR) }
        val sent = listOf(CURRENT_FIELD, NEW_FIELD, AGAIN_FIELD)
        rows += form.press(CHANGE, IphoneSentences.placeholder(IphonePlaceholder.CHANGE_PASSWORD), null, IphonePressStyle.MAIN, !appBusy && !awaited, awaited, sent) { texts, run ->
            val current = texts[CURRENT_FIELD].orEmpty()
            val first = texts[NEW_FIELD].orEmpty()
            when {
                current.isEmpty() || first.isEmpty() -> run.done()
                first != texts[AGAIN_FIELD].orEmpty() -> {
                    actions.passwordsDiffer()
                    run.done()
                }
                else -> actions.changeMasterPassword(current, first) { result -> run.answered(if (keepsNew(result)) listOf(CURRENT_FIELD) else sent) }
            }
        }
        return rows
    }

    /**
     * After [result] the new password and its repeat stay, as on Android, so that only the current one is typed again:
     * every answer but a done change, a new one too weak and a change in force while this phone still opens with the
     * previous one. With no answer (a fault, a lock, nothing asked) they go.
     */
    private fun keepsNew(result: PasswordChangeResult?): Boolean =
        result != null && !result.done && result != PasswordChangeResult.WEAK_PASSWORD && result != PasswordChangeResult.CHANGED_PREVIOUS_OPENS_HERE

    /** The page's way back, Back, which closes the card ([IphoneActions.closePasswordChange]), enabled as [enabled] says. */
    private fun wayBack(form: IphoneForm, enabled: Boolean, actions: IphoneActions): IphoneRow.Back =
        form.back(BACK, IphoneSentences.placeholder(IphonePlaceholder.ITEM_BACK), enabled) { actions.closePasswordChange() }
}
