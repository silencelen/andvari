package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.OpenedInvite
import io.silencelen.andvari.core.app.TrustGatePrompt
import io.silencelen.andvari.core.app.content.ItemText

/**
 * The page of a link opened while the vault is open (the engine's [io.silencelen.andvari.core.app.AccountSnapshot.opened]),
 * in Android's order, by the link's kind: the question to connect with the server it names and Connect
 * ([IphoneActions.connectOpened]), off while busy or while its connect is awaited, which may open the question for the
 * person's own name first ([IphoneNameAskRows]); the line of a contact's changed key and Continue
 * ([IphoneActions.acknowledgeKeyChange]); the line that the person is connected; the Trust Gate of a server this device
 * holds no pin for and its confirm ([IphoneActions.confirmOpenedGate]), off while busy or while its confirm is awaited;
 * for the kinds this page does not draw,
 * one quiet line. Last in every kind, the quiet way out ([IphoneActions.dismissOpened]), Done once connected. Every press
 * acts only on the link it was drawn for, and nothing of the link is in an id.
 */
internal object IphoneOpenedRows {
    const val ROOT = "vault.opened"
    const val QUESTION = "$ROOT.question"
    const val SERVER = "$ROOT.server"
    const val CONNECT = "$ROOT.connect"
    const val LINE = "$ROOT.line"
    const val CONTINUE = "$ROOT.continue"
    const val CONNECTED = "$ROOT.connected"
    const val NOT_DRAWN = "$ROOT.notDrawn"

    /** What the ids of the Trust Gate's title and body start with. */
    const val GATE = "$ROOT.gate"
    const val CONFIRM = "$ROOT.confirm"
    const val OUT = "$ROOT.out"

    /** What a key of this page carries before the number of the link on show. */
    private const val MARK = "+opened"

    /**
     * The page is drawn: the vault is open on an account (the place and the snapshot unlocked, no entry screen) and a link
     * opened while signed in stands. It stands over the account's other screens (the person tapped the link on purpose)
     * but two: a recovery kit's page and a running device link's page are drawn in front of it, as on Android. This page
     * steps aside only where one of them is drawn ([IphoneKitRows.showsInVault], [IphoneDeviceLinkRows.shows]); once it
     * is gone this page comes.
     */
    fun shows(place: Place, snapshot: AppSnapshot): Boolean =
        place.phase == AppPhase.UNLOCKED && snapshot.phase == AppPhase.UNLOCKED && place.screen == null &&
            snapshot.account?.opened != null && !IphoneDeviceLinkRows.shows(place, snapshot) &&
            !IphoneKitRows.showsInVault(place, snapshot)

    /** The mark of the link on show for a key of this page: the number [model] gives that link of [snapshot]. */
    fun keyMark(model: IphoneTrustModel, snapshot: AppSnapshot): String =
        MARK + (model.openedNumber(snapshot.account?.opened)?.toString() ?: "-")

    fun page(form: IphoneForm, model: IphoneTrustModel, key: String, now: () -> AppSnapshot, actions: IphoneActions, frame: (List<IphoneRow>) -> List<IphoneRow>): IphoneRowList =
        form.list(key, false, false, false) { frame(rows(form, model, now(), actions)) }

    private fun rows(form: IphoneForm, model: IphoneTrustModel, s: AppSnapshot, actions: IphoneActions): List<IphoneRow> {
        val opened = s.account?.opened ?: return emptyList()
        val enabled = !s.busy
        val rows = ArrayList<IphoneRow>()
        when (opened) {
            is OpenedInvite.Connect -> {
                rows += IphoneRow.Line(QUESTION, IphoneSharingRows.line(opened.question), IphoneLineLook.PLAIN)
                rows += IphoneEntryRows.instanceRows(SERVER, opened.instance)
                val awaited = model.openedConnectAwaited(opened)
                rows += form.press(CONNECT, IphoneSentences.key(CopyKey.CONNECT), null, IphonePressStyle.MAIN, enabled && !awaited, awaited, emptyList()) { _, run ->
                    actions.connectOpened(opened) { run.done() }
                }
            }
            is OpenedInvite.KeyChanged -> {
                rows += IphoneRow.Line(LINE, IphoneSharingRows.line(opened.line), IphoneLineLook.PLAIN)
                rows += form.press(CONTINUE, IphoneSentences.placeholder(IphonePlaceholder.CONTINUE), null, IphonePressStyle.SECOND, enabled, false, emptyList()) { _, run ->
                    actions.acknowledgeKeyChange(opened)
                    run.done()
                }
            }
            is OpenedInvite.Connected -> rows += IphoneRow.Line(
                CONNECTED,
                IphoneText.ph(IphonePlaceholder.LINK_CONNECTED, ItemText.label(opened.contact.label)),
                IphoneLineLook.PLAIN,
            )
            is OpenedInvite.TrustGate -> {
                rows += gateBody(opened.gate)
                val awaited = model.openedGateConfirmAwaited(opened)
                rows += form.press(CONFIRM, IphoneEntryRows.trustGateConfirmLabel(opened.gate), null, IphonePressStyle.MAIN, enabled && !awaited, awaited, emptyList()) { _, run ->
                    actions.confirmOpenedGate(opened) { run.done() }
                }
            }
            is OpenedInvite.OtherInstance, is OpenedInvite.ServerChanged ->
                rows += IphoneRow.Line(NOT_DRAWN, IphoneSentences.placeholder(IphonePlaceholder.SCREEN_NOT_DRAWN), IphoneLineLook.QUIET)
        }
        // The way out comes last: after connected there is nothing to cancel, only to close.
        val out = if (opened is OpenedInvite.Connected) IphoneSentences.placeholder(IphonePlaceholder.DONE) else IphoneSentences.key(CopyKey.CANCEL)
        rows += form.press(OUT, out, null, IphonePressStyle.QUIET, enabled, false, emptyList()) { _, run ->
            actions.dismissOpened(opened)
            run.done()
        }
        return rows
    }

    /**
     * The Trust Gate's title and body for [p], as the entry draws them, ids under [GATE]: the origin with its breaks and
     * the operator key in groups of four as there, and each of the prompt's lines with its values shown as labels, since
     * the name the server gives itself is nobody's word.
     */
    private fun gateBody(p: TrustGatePrompt): List<IphoneRow> {
        val lines = p.lines
        return IphoneEntryRows.trustGateBody(GATE, p).map { row ->
            val i = if (row is IphoneRow.Line) row.id.removePrefix("$GATE.line.").takeIf { it != row.id }?.toIntOrNull() else null
            val line = i?.let { lines.getOrNull(it) }
            if (row is IphoneRow.Line && line != null) IphoneRow.Line(row.id, IphoneSharingRows.line(line), row.look) else row
        }
    }
}
