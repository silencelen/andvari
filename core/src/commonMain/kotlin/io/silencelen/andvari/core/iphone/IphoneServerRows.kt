package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.InstanceCardState
import io.silencelen.andvari.core.app.InstanceSnapshot

/**
 * The rows of the screen of a server whose card changed ([EntryScreen.ServerChanged]), drawn as the phone draws it: the
 * server's name, a gap, the card's own rows, the way back. Every card of this screen is drawn here.
 */
internal object IphoneServerRows {
    /**
     * Whether these rows draw [screen]: always, since every card of the screen is drawn. It stays as a function because
     * the tests of other screens ask it which scenes this screen draws.
     */
    @Suppress("UNUSED_PARAMETER")
    fun serverChangedDrawn(screen: EntryScreen.ServerChanged): Boolean = true

    /**
     * The screen in the phone's order: the server as the sign-in names it; a gap; the card's line where it has one, and for
     * a move the main press that follows it ([IphoneActions.followMove]), enabled only while the engine is not busy and
     * drawn busy while it is; for a change of kind its gate ([kindChangeRows]); for a stop its line in the error look and
     * "Forget this server" ([IphoneAskRows.forgetServer]); for a damaged record its title and body with the server's
     * address, then "Forget this server"; for a move to an address this device already pins, in place of the follow, the
     * card's line, its title and body with the new address, "Forget the server at the new address"
     * ([IphoneAskRows.forgetOtherServer]) and "Forget this server"; the way out. The follow and the gate's
     * presses act only on the card the newest list read showed: a tap made after the screen shows another card asks
     * nothing, and the list is read again.
     */
    fun serverChanged(form: IphoneForm, key: String, now: () -> AppSnapshot, actions: IphoneActions, frame: (List<IphoneRow>) -> List<IphoneRow> = { it }): IphoneRowList {
        val read = (now().entry as? EntryScreen.ServerChanged)?.instance?.card
        return form.list(key, false, false, false) { frame(serverChangedRows(form, now, actions, read)) }
    }

    private fun serverChangedRows(form: IphoneForm, now: () -> AppSnapshot, actions: IphoneActions, read: InstanceCardState?): List<IphoneRow> {
        val s = now()
        val screen = s.entry as? EntryScreen.ServerChanged ?: return emptyList()
        val enabled = !s.busy
        val rows = ArrayList<IphoneRow>()
        rows += IphoneEntryRows.instanceRows("serverChanged", screen.instance.label)
        rows += IphoneRow.Gap("serverChanged.instanceGap")
        rows += cardRows("serverChanged", screen.instance, s, read, form, actions)
        rows += IphoneRow.Gap("serverChanged.gap")
        rows += form.back("serverChanged.back", IphoneText.ph(IphonePlaceholder.BACK), enabled) { actions.back() }
        return rows
    }

    /**
     * The card of a server whose card changed, as rows, every id under [prefix]: the card's line where it has one, and
     * for a move the main press that follows it, enabled only while [s] is not busy and drawn busy while it is; for a
     * change of kind its gate ([kindChangeRows]); for a stop its line in the error look and "Forget this server"; for a
     * damaged record its title and body with the server's address, then "Forget this server"; for a move to an address
     * this device already pins, in place of the follow, the card's line, its title and body with the new address,
     * "Forget the server at the new address" and "Forget this server". The follow and the gate's presses act only while
     * [instance]'s card is [read], the card the newest list read showed. The screen of a changed server and the page of
     * a link opened while signed in draw this same card, each under its own ids. While a followed move of [instance] has
     * not finished ([InstanceSnapshot.unfinishedMove]), its line in the error look with the old and the new address and
     * its main press that tries again ([IphoneActions.finishMove]), enabled only while [s] is not busy, stand in place of the
     * card.
     */
    internal fun cardRows(
        prefix: String,
        instance: InstanceSnapshot,
        s: AppSnapshot,
        read: InstanceCardState?,
        form: IphoneForm,
        actions: IphoneActions,
    ): List<IphoneRow> {
        val enabled = !s.busy
        val rows = ArrayList<IphoneRow>()
        // A followed move whose data has not reached the new address stands in place of the card, which reads "not
        // verified" meanwhile.
        instance.unfinishedMove?.let { move ->
            rows += IphoneRow.Line("$prefix.move.line", IphoneText.ph(IphonePlaceholder.MOVE_UNFINISHED, move.fromOrigin, instance.label.origin), IphoneLineLook.ERROR)
            rows += form.press("$prefix.move.finish", IphoneSentences.placeholder(IphonePlaceholder.TRY_AGAIN), null, IphonePressStyle.MAIN, enabled, s.busy, emptyList()) { _, run ->
                actions.finishMove(move) { run.done() }
            }
            return rows
        }
        val lineId = "$prefix.card.line"
        when (val card = instance.card) {
            is InstanceCardState.Withheld -> rows += line(lineId, IphoneText.of(card.line))
            is InstanceCardState.NotVerified -> rows += line(lineId, IphoneText.Plain(IphoneApproved.CARD_NOT_VERIFIED))
            is InstanceCardState.UpdateAndvari -> rows += line(lineId, IphoneText.of(card.sentence))
            is InstanceCardState.Moved -> if (card.alreadyPinnedThere) {
                rows += line(lineId, IphoneSentences.line(card.line))
                rows += IphoneRow.Title("$prefix.card.title", IphoneText.Plain(IphoneApproved.CARD_MOVE_NOT_FOLLOWED_TITLE), false, false)
                rows += IphoneRow.Line("$prefix.card.body", IphoneText.approved(IphoneApproved.CARD_MOVE_NOT_FOLLOWED_BODY, card.toOrigin), IphoneLineLook.PLAIN)
                rows += IphoneAskRows.forgetOtherServer(card, s, "$prefix.forgetOther", form, actions)
                rows += IphoneAskRows.forgetServer(instance, s, "$prefix.forget", form, actions)
            } else {
                rows += line(lineId, IphoneSentences.line(card.line))
                val same = card === read
                rows += form.press("$prefix.follow", IphoneSentences.placeholder(IphonePlaceholder.FOLLOW_MOVE), null, IphonePressStyle.MAIN, enabled && same, s.busy, emptyList()) { _, run ->
                    actions.followMove(card) { run.done() }
                }
            }
            is InstanceCardState.KindChanged -> rows += kindChangeRows(form, actions, card, card === read, s.busy, prefix)
            is InstanceCardState.Stopped -> {
                rows += IphoneRow.Line(lineId, IphoneText.of(CopyKey.CARD_FORK), IphoneLineLook.ERROR)
                rows += IphoneAskRows.forgetServer(instance, s, "$prefix.forget", form, actions)
            }
            is InstanceCardState.Damaged -> {
                rows += IphoneRow.Title("$prefix.card.title", IphoneText.Plain(IphoneApproved.CARD_RECORD_DAMAGED_TITLE), false, false)
                rows += IphoneRow.Line("$prefix.card.body", IphoneText.approved(IphoneApproved.CARD_RECORD_DAMAGED_BODY, instance.label.origin), IphoneLineLook.PLAIN)
                rows += IphoneAskRows.forgetServer(instance, s, "$prefix.forget", form, actions)
            }
            else -> Unit
        }
        return rows
    }

    /**
     * A change of kind, as the phone asks it. Put off and not opened again: the put-off line and the quiet press that
     * opens the gate again, which asks nothing of the engine. Otherwise the gate: the Trust Gate's body for the card's
     * prompt, then "not now" ([IphoneActions.kindChangeNotNow]), which also closes the gate opened again, and the accept
     * ([IphoneActions.acceptKindChange]), drawn busy while the engine is. The accept stands only under the whole body of
     * the gate. Every press is enabled only while the engine is not [busy] and the card on show is the one the newest list
     * read showed ([same]); the two presses of the gate carry the gate's mark ([IphoneEntryRows.gateMark]) in their ids,
     * so that a tap kept from a list that showed another gate finds no row.
     *
     * "Opened again" is a flag of the form named by that mark and by [round]: the form forgets it when the screen is
     * left, and the "not now" clears it. Two cards with the same gate share it, so it can open the gate of a newer card
     * of the same question; it never presses anything. Every id stands under [prefix], so that the open vault's card
     * draws the same gate under its own ids.
     */
    internal fun kindChangeRows(
        form: IphoneForm,
        actions: IphoneActions,
        card: InstanceCardState.KindChanged,
        same: Boolean,
        busy: Boolean,
        prefix: String = "serverChanged",
        round: String = "",
    ): List<IphoneRow> {
        val enabled = !busy && same
        val body = IphoneEntryRows.trustGateBody("$prefix.gate", card.gate)
        val mark = IphoneEntryRows.gateMark(card.gate, body)
        val opened = "$prefix.opened.$mark$round"
        val rows = ArrayList<IphoneRow>()
        if (card.putOff && !form.flag(opened)) {
            rows += IphoneRow.Line("$prefix.putOff", IphoneSentences.placeholder(IphonePlaceholder.KIND_CHANGE_PUT_OFF), IphoneLineLook.PLAIN)
            rows += form.press("$prefix.answerNow", IphoneSentences.placeholder(IphonePlaceholder.KIND_CHANGE_ANSWER_NOW), null, IphonePressStyle.QUIET, enabled, false, emptyList()) { _, run ->
                form.setFlag(opened, true)
                run.done()
            }
            return rows
        }
        rows += body
        rows += form.press("$prefix.notNow.$mark", IphoneText.Plain(IphoneApproved.GATE_KIND_CHANGE_NOT_NOW), null, IphonePressStyle.SECOND, enabled, false, emptyList()) { _, run ->
            form.setFlag(opened, false)
            actions.kindChangeNotNow(card)
            run.done()
        }
        rows += form.press("$prefix.accept.$mark",IphoneEntryRows.trustGateConfirmLabel(card.gate), null, IphonePressStyle.MAIN, enabled, busy, emptyList()) { _, run ->
            actions.acceptKindChange(card) { run.done() }
        }
        return rows
    }

    private fun line(id: String, text: IphoneText): IphoneRow = IphoneRow.Line(id, text, IphoneLineLook.PLAIN)
}
