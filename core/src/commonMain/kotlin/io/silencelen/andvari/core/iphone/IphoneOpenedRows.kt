package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.InstanceCardState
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
 * a link for another server with the switch that signs out here and its questions ([otherInstance]);
 * a link whose server changed, with that server's card as the entry screen draws it ([IphoneServerRows.cardRows]), its
 * ids under the link's mark ([keyMark]). Last in every kind, the quiet way out ([IphoneActions.dismissOpened]), Done once
 * connected. Every press acts only on the link it was drawn for, and nothing the link carries is in an id.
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

    /** What the ids of a changed server's card start with, before the link's mark. */
    const val CARD = "$ROOT.card"

    /** What the ids of the Trust Gate's title and body start with. */
    const val GATE = "$ROOT.gate"
    const val CONFIRM = "$ROOT.confirm"

    /** A link for another server: its line, the quiet line that the switch signs out here, and the switch. */
    const val OTHER = "$ROOT.other"
    const val SIGNS_OUT = "$ROOT.signsOut"
    const val SWITCH = "$ROOT.switch"

    /** What the ids of the switch's lines about changes not sent start with. */
    const val UNSENT = "$ROOT.unsent"
    const val SEND_FIRST = "$ROOT.sendFirst"
    const val TRY_AGAIN = "$ROOT.tryAgain"

    /** The switch's second question, drawn in the switch's place, with its yes and its way back. */
    const val SWITCH_ASK = "$ROOT.switchAsk"
    const val SWITCH_YES = "$SWITCH_ASK.yes"
    const val SWITCH_BACK = "$SWITCH_ASK.back"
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

    /**
     * The page as a list. For a link whose server changed, the card that this list read showed is kept, so that the card's
     * follow and gate presses act only while the link on show still shows that very card.
     */
    fun page(form: IphoneForm, model: IphoneTrustModel, key: String, now: () -> AppSnapshot, actions: IphoneActions, frame: (List<IphoneRow>) -> List<IphoneRow>): IphoneRowList {
        val read = (now().account?.opened as? OpenedInvite.ServerChanged)?.instance?.card
        return form.list(key, false, false, false) { frame(rows(form, model, now(), actions, read)) }
    }

    private fun rows(form: IphoneForm, model: IphoneTrustModel, s: AppSnapshot, actions: IphoneActions, read: InstanceCardState?): List<IphoneRow> {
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
            is OpenedInvite.OtherInstance -> rows += otherInstance(form, model, opened, enabled, actions)
            // The changed server's card as the entry screen draws it, its ids under the link's mark.
            is OpenedInvite.ServerChanged ->
                rows += IphoneServerRows.cardRows(CARD + keyMark(model, s), opened.instance, s, read, form, actions)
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
     * A link for another server, in Android's order: the link's line and that server, the quiet line of what the switch
     * signs out here, then the switch's question as the model holds it open for this very link
     * ([IphoneTrustModel.openedSwitchShown]). On its first step: the lines about changes not sent (and what sending them
     * first answered), sending first where the engine offers it, trying the opening again where the words have it, and
     * the switch ([IphoneActions.switchOpened]), off while busy or while its switch is under way. On its second step the
     * switch's own question stands in the switch's place, its yes ([IphoneActions.confirmSwitch]) and its way back
     * ([IphoneActions.backFromSwitch]). Every value is shown as a label: a server's name is nobody's word.
     */
    private fun otherInstance(form: IphoneForm, model: IphoneTrustModel, opened: OpenedInvite.OtherInstance, enabled: Boolean, actions: IphoneActions): List<IphoneRow> {
        val rows = ArrayList<IphoneRow>()
        rows += IphoneRow.Line(OTHER, IphoneSharingRows.line(opened.line), IphoneLineLook.PLAIN)
        // The other server's name is drawn as one safe line, so a direction mark in it never turns what follows.
        val other = opened.inviteInstance
        val named = if (other.name.isEmpty()) other else io.silencelen.andvari.core.app.InstanceLabel(io.silencelen.andvari.core.app.content.ItemText.label(other.name), other.origin, other.kind, other.selfNamed)
        rows += IphoneEntryRows.instanceRows(SERVER, named)
        rows += IphoneRow.Line(SIGNS_OUT, IphoneSharingRows.line(opened.signOutLine), IphoneLineLook.QUIET)
        val state = model.openedSwitchShown(opened)
        val words = state?.let { IphoneSentences.signOutAsk(it) }
        if (state != null && words != null && state.step == SignOutStep.SECOND) {
            val body = words.lines.mapIndexed { i, line -> IphoneRow.Line("$SWITCH_ASK.line.$i", line, IphoneLineLook.PLAIN) }
            val confirm = words.confirm ?: IphoneSharingRows.line(opened.switchLabel)
            val yes = form.press(SWITCH_YES, confirm, null, IphonePressStyle.DANGER, enabled, false, emptyList()) { _, run ->
                actions.confirmSwitch(opened)
                run.done()
            }
            val back = form.press(SWITCH_BACK, IphoneText.of(CopyKey.CANCEL), null, IphonePressStyle.SECOND, true, false, emptyList()) { _, run ->
                actions.backFromSwitch(opened)
                run.done()
            }
            rows += IphoneRow.Ask(SWITCH_ASK, words.title ?: IphoneSharingRows.line(opened.switchLabel), body, yes, back, false)
            return rows
        }
        if (state != null && words != null) {
            words.lines.forEachIndexed { i, line -> rows += IphoneRow.Line("$UNSENT.line.$i", line, IphoneLineLook.PLAIN) }
            val sendFirst = state.check?.sendFirstLabel
            if (sendFirst != null && !state.sending && state.check?.unopenableCopy != true) {
                rows += form.press(SEND_FIRST, IphoneText.of(sendFirst), null, IphonePressStyle.SECOND, enabled, false, emptyList()) { _, run ->
                    actions.sendFirstBeforeSignOut()
                    run.done()
                }
            }
            words.tryAgain?.let { tryAgain ->
                rows += form.press(TRY_AGAIN, tryAgain, null, IphonePressStyle.SECOND, enabled && !state.trying, false, emptyList()) { _, run ->
                    actions.tryOpeningBeforeSignOut()
                    run.done()
                }
            }
        }
        val awaited = model.openedSwitchAwaited(opened)
        val free = state == null || (!state.sending && !state.trying)
        rows += form.press(SWITCH, IphoneSharingRows.line(opened.switchLabel), null, IphonePressStyle.SECOND, enabled && !awaited && free, awaited, emptyList()) { _, run ->
            actions.switchOpened(opened)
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
