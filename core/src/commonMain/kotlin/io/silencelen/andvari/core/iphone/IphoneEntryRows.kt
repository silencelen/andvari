package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EntryScreen

/**
 * The rows of the entry screens, one function for each screen, drawn as the phone draws that screen: the same rows in
 * the same order, the same words, and the same calls. Each press calls the plain call of [IphoneActions] that the
 * phone's button makes, with the screen object of the list it was built in. Each build reads the snapshot on show when
 * it runs ([IphoneForm] builds the list again at a tap), so that a tap acts only as the screen stands at that moment.
 */
internal object IphoneEntryRows {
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
