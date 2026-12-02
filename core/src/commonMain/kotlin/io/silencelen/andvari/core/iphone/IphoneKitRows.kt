package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.KitReason
import io.silencelen.andvari.core.app.KitScreen
import io.silencelen.andvari.core.app.KitStep

/**
 * The recovery kit's page ([KitScreen]), in the journey ([EntryScreen.Kit], ids under [ENTRY]) and with a vault open
 * ([io.silencelen.andvari.core.app.AccountSnapshot.kit], ids under [VAULT]), in the Android app's order. While the model
 * covers the kit on its reveal or confirm step, only the cover: its line and, over the background's cover, the main
 * press that shows the kit again. Otherwise, above every step: the line that an earlier kit no longer works, the
 * refusal's lines and the idle warning, each in the error look; then the step. Making: its line with a spinner.
 * Not made: the line by the kit's reason, the line that names the account and the server, the master password and the
 * main press that makes the kit again. The reveal draws the kit from the model's hold and its press on to the confirming
 * ([reveal]); the confirm draws one quiet not-drawn line.
 */
internal object IphoneKitRows {
    /** The prefix of every id of the journey's kit. */
    const val ENTRY = "kit."

    /** The prefix of every id of a kit with a vault open. */
    const val VAULT = "vault.kit."

    /** A kit stands over the open vault at [place]: whatever else the vault has open, the kit is drawn. */
    fun showsInVault(place: Place, snapshot: AppSnapshot): Boolean =
        place.phase == AppPhase.UNLOCKED && snapshot.phase == AppPhase.UNLOCKED && place.screen == null && snapshot.account?.kit != null

    /** The journey's kit, under [key]; [frame] puts the rows above every screen in front. */
    fun entry(form: IphoneForm, model: IphoneTrustModel, key: String, now: () -> AppSnapshot, actions: IphoneActions, frame: (List<IphoneRow>) -> List<IphoneRow> = { it }): IphoneRowList =
        form.list(key, false, false, false) {
            val s = now()
            frame(rows(form, model, ENTRY, s, (s.entry as? EntryScreen.Kit)?.kit, actions))
        }

    /** The kit made with the vault open, under [key]. */
    fun vault(form: IphoneForm, model: IphoneTrustModel, key: String, now: () -> AppSnapshot, actions: IphoneActions, frame: (List<IphoneRow>) -> List<IphoneRow> = { it }): IphoneRowList =
        form.list(key, false, false, false) {
            val s = now()
            frame(rows(form, model, VAULT, s, s.account?.kit?.takeIf { s.phase == AppPhase.UNLOCKED }, actions))
        }

    private fun rows(form: IphoneForm, model: IphoneTrustModel, p: String, s: AppSnapshot, kit: KitScreen?, actions: IphoneActions): List<IphoneRow> {
        kit ?: return emptyList()
        val rows = ArrayList<IphoneRow>()
        val covered = model.kitCovered.value
        if (covered && (kit.step == KitStep.REVEAL || kit.step == KitStep.CONFIRM)) {
            val byFault = model.kitCoveredByFault.value
            IphoneSentences.kitCovered(true, byFault)?.let { rows += IphoneRow.Line(p + "covered", it, IphoneLineLook.PLAIN) }
            // The fault's cover: the kit was closed, and nothing shows it again.
            if (!byFault) {
                rows += form.press(p + "showAgain", IphoneSentences.placeholder(IphonePlaceholder.KIT_SHOW_AGAIN), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, run ->
                    actions.uncoverKit()
                    run.done()
                }
            }
            return rows
        }
        kit.earlierKitVoidLine?.let {
            rows += IphoneRow.Line(p + "void", IphoneSentences.key(it), IphoneLineLook.ERROR)
            rows += IphoneRow.Gap(p + "voidGap")
        }
        val notKept = kit.notKeptLine
        if (notKept != null) {
            rows += IphoneRow.Line(p + "notKept", IphoneSentences.key(notKept), IphoneLineLook.ERROR)
            model.kitRefusal.value?.let { IphoneSentences.kitRefusal(it) }?.let { rows += IphoneRow.Line(p + "refusal", it, IphoneLineLook.ERROR) }
            kit.notKeptHoldsLine?.let { rows += IphoneRow.Line(p + "holds", IphoneSentences.key(it), IphoneLineLook.ERROR) }
            rows += IphoneRow.Gap(p + "notKeptGap")
        }
        IphoneSentences.kitIdleWarning(model.kitIdleWarning.value)?.let { rows += IphoneRow.Line(p + "idle", it, IphoneLineLook.ERROR) }
        when (kit.step) {
            KitStep.MAKING -> rows += IphoneRow.Waiting(p + "making", IphoneSentences.placeholder(IphonePlaceholder.KIT_MAKING), true, false, 0)
            KitStep.NOT_MADE -> rows += notMade(form, p, s, kit, actions)
            KitStep.REVEAL -> rows += reveal(form, model, p, s, kit, actions)
            KitStep.CONFIRM -> rows += IphoneRow.Line(p + "notDrawn", IphoneSentences.placeholder(IphonePlaceholder.SCREEN_NOT_DRAWN), IphoneLineLook.QUIET)
        }
        return rows
    }

    /**
     * The reveal of [kit], read from the model's hold ([IphoneTrustModel.kitHold]) and only while the hold says [kit] is
     * the kit under the clock and may be drawn; otherwise nothing. In Android's order: the title; the keep-private line
     * in the error look; the email and the server, each a value in its own line; the date after its label; the groups
     * as one numbered, large code row, built from the hold's arrays at this drawing and kept by nothing here; the
     * quiet not-drawn line where Android draws the picture to scan; the account's ID line; the how-to-recover line; the
     * main press, which asks [IphoneActions.proceedKitToConfirm] for [kit], the kit at the tap.
     */
    private fun reveal(form: IphoneForm, model: IphoneTrustModel, p: String, s: AppSnapshot, kit: KitScreen, actions: IphoneActions): List<IphoneRow> {
        val hold = model.kitHold
        if (!hold.reveal(kit)) return emptyList()
        val madeAt = hold.madeAtMs ?: return emptyList()
        val idLine = hold.accountIdLine ?: return emptyList()
        val rows = ArrayList<IphoneRow>()
        rows += IphoneRow.Title(p + "title", IphoneSentences.key(CopyKey.KIT_TITLE), false, false)
        rows += IphoneRow.Line(p + "keepPrivate", IphoneSentences.key(CopyKey.KIT_KEEP_PRIVATE), IphoneLineLook.ERROR)
        rows += IphoneRow.Gap(p + "privateGap")
        rows += IphoneRow.Line(p + "email", IphoneText.Plain(kit.email), IphoneLineLook.PLAIN)
        rows += IphoneEntryRows.instanceRows(p + "server", kit.instance)
        rows += IphoneRow.Moment(p + "madeOn", IphoneSentences.kitMadeOn(""), madeAt)
        rows += IphoneRow.Gap(p + "dateGap")
        rows += IphoneRow.Code(p + "groups", IphoneText.Plain(""), List(hold.groupCount) { hold.group(it)?.concatToString().orEmpty() }, true, true)
        rows += IphoneRow.Gap(p + "groupsGap")
        rows += IphoneRow.Line(p + "notDrawn", IphoneSentences.placeholder(IphonePlaceholder.SCREEN_NOT_DRAWN), IphoneLineLook.QUIET)
        rows += IphoneRow.Gap(p + "pictureGap")
        rows += IphoneRow.Line(p + "accountId", IphoneSentences.line(idLine), IphoneLineLook.PLAIN)
        rows += IphoneRow.Line(p + "howToRecover", IphoneSentences.key(CopyKey.KIT_HOW_TO_RECOVER), IphoneLineLook.PLAIN)
        rows += IphoneRow.Gap(p + "recoverGap")
        rows += form.press(p + "savedNext", IphoneSentences.placeholder(IphonePlaceholder.KIT_SAVED_NEXT), null, IphonePressStyle.MAIN, !s.busy, false, emptyList()) { _, run ->
            actions.proceedKitToConfirm(kit)
            run.done()
        }
        return rows
    }

    /**
     * The step on which the kit was not made: the line by its reason; the account and the server the master password is
     * for (each a value in its slot, never in an id); the master password, hidden, its return key the press; the main
     * press, which asks [IphoneActions.retryKit] once for [kit], the kit at the tap, with the password exactly as typed,
     * and lets the field go at every end. An empty field asks nothing.
     */
    private fun notMade(form: IphoneForm, p: String, s: AppSnapshot, kit: KitScreen, actions: IphoneActions): List<IphoneRow> {
        val field = p + "password"
        val retry = p + "retry"
        val reason = if (kit.reason == KitReason.REPLACED_ELSEWHERE) IphonePlaceholder.KIT_REPLACED_ELSEWHERE else IphonePlaceholder.KIT_NOT_MADE
        return listOf(
            IphoneRow.Line(p + "notMade", IphoneSentences.placeholder(reason), IphoneLineLook.PLAIN),
            IphoneRow.Gap(p + "notMadeGap"),
            IphoneRow.Line(p + "account", IphoneText.of(CopyKey.MASTER_PASSWORD_FOR, kit.email, kit.instance.name, kit.instance.origin), IphoneLineLook.PLAIN),
            form.input(field, IphoneSentences.placeholder(IphonePlaceholder.PASSWORD_FIELD), IphoneInputKind.PASSWORD, false, true, false, false, retry),
            form.press(retry, IphoneSentences.placeholder(IphonePlaceholder.KIT_RETRY), null, IphonePressStyle.MAIN, !s.busy, s.busy, listOf(field)) { texts, run ->
                val typed = texts[field].orEmpty()
                if (typed.isEmpty()) run.done() else actions.retryKit(kit, typed) { run.answered(listOf(field)) }
            },
        )
    }
}
