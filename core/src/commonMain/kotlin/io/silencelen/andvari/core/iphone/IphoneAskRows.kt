package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EarlierAccountKnown
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.InstanceCardState
import io.silencelen.andvari.core.app.InstanceSnapshot
import io.silencelen.andvari.core.app.KeptWayOut
import io.silencelen.andvari.core.app.content.ContentState

/**
 * Questions of the person's drawn as rows: one [IphoneRow.Ask] each, built from the state the model shows when the list
 * is built ([IphoneForm] builds the list again at a tap), so that a tap acts only on the question as it stands then.
 */
internal object IphoneAskRows {
    /** The step of a question that has only one, for [lossLine]. */
    const val ASKED = "asked"

    /**
     * A line that says what the yes of an open question would lose, on the question's [step]. The [first] such line of a
     * step is where a screen reader's focus goes when the step comes up on the page on show
     * ([IphoneRow.Line.focusKey]); the others are said after it ([IphoneRow.Line.announceKey], [lossSaid]). So a person
     * who does not see the question hears what it would lose, and a second double-tap on the spot of the press that
     * opened the step does not answer it.
     */
    fun lossLine(id: String, words: IphoneText, look: IphoneLineLook, step: String, first: Boolean): IphoneRow.Line =
        IphoneRow.Line(id, words, look, announceKey = lossSaid(step, words), focusKey = if (first) step else null)

    /**
     * The announce key of [words] that say what the yes of an open question would lose, on the question's [step]: they
     * are said when the question opens, again at its next step, and again when they change while it stands (another count).
     */
    fun lossSaid(step: String, words: IphoneText): String = "$step: ${words.shown()}"

    /**
     * The lines of [words] on their ask's [step], ids `$id.line.0` on, in the plain look: those that say what the yes
     * would lose ([IphoneAskWords.losses]) as [lossLine]s, the first of them the step's first unless a loss line already
     * stands above ([led]); the others (what sending first answered, the working mark) as plain lines.
     */
    fun wordLines(id: String, words: IphoneAskWords, step: String, led: Boolean = false): List<IphoneRow.Line> =
        words.lines.mapIndexed { i, line ->
            if (i < words.losses) lossLine("$id.line.$i", line, IphoneLineLook.PLAIN, step, first = i == 0 && !led)
            else IphoneRow.Line("$id.line.$i", line, IphoneLineLook.PLAIN)
        }

    /**
     * The plain sign-out's confirmation ([IphoneActions.signOutAskShown]) as one question drawn in place; null while it
     * is closed and while the one open is the switch to another server's invitation, which is not drawn here.
     *
     * The question is the words' title ([IphoneSentences.signOutAsk]), else [label]. Its body, in order: on the first
     * step over a copy that can be opened, the caller's [body] (id `$id.body`), where there is one, and its [warning] of
     * what is lost, where there is one; the words' lines;
     * on the first step, where the check offers it and no send is under way, the press that sends the waiting changes
     * first; where the words have one, the press that tries the opening again. The yes signs out or moves to the second
     * step ([IphoneActions.confirmSignOutAsk]); it is enabled only while [enabled] and no send or try is under way. Its
     * id names the step it stands on, so that a tap kept from one step finds no row of its id on the next. A new tap on
     * the second step's yes asks nothing until that step has been on show for its hold
     * ([IphoneTrustModel.SIGN_OUT_SECOND_YES_HOLD_MS]); the yes stays enabled meanwhile. The no closes the question and is
     * always enabled; it says [dismiss] at every step, else the engine's cancel word. Every id starts with [id].
     *
     * Drawn with the vault open ([settings], the state of the content Settings is drawn for), on the first step over a
     * check that asks about the backup file of a stopped copy ([io.silencelen.andvari.core.app.SignOutCheck.restoredLine]):
     * the backup press ([IphonePlaceholder.EXPORT_BACKUP]) directly under that line, as Android draws it, in the second style and
     * enabled as Settings' own Backup press is ([IphoneVaultRows.backupEnabled] of [appBusy] and [settings]). Its tap
     * opens the backup export ([IphoneActions.backupBeforeSignOut]); the question closes with it and nothing is deleted.
     */
    fun signOutAsk(
        form: IphoneForm, id: String, label: IphoneText, warning: IphoneText?, enabled: Boolean, actions: IphoneActions,
        body: IphoneText? = null, dismiss: IphoneText? = null, settings: ContentState? = null, appBusy: Boolean = true,
    ): IphoneRow.Ask? {
        val state = actions.signOutAskShown
        if (state.switching) return null
        val words = IphoneSentences.signOutAsk(state) ?: return null
        // A plain sign-out's words always carry the confirming label; without one there is nothing to confirm.
        val confirm = words.confirm ?: return null
        val unopenable = state.check?.unopenableCopy == true
        val first = state.step == SignOutStep.FIRST
        val step = when {
            unopenable -> "delete"
            first -> "first"
            else -> "second"
        }
        val rows = ArrayList<IphoneRow>()
        if (first && !unopenable && body != null) rows += IphoneRow.Line("$id.body", body, IphoneLineLook.PLAIN)
        val warned = if (first && !unopenable) warning else null
        if (warned != null) rows += lossLine("$id.warning", warned, IphoneLineLook.ERROR, step, first = true)
        // The line about the backup file stands first among the words' lines; the way to the backup stands right under it.
        val backupUnder = first && !unopenable && settings != null && state.check?.restoredLine != null
        wordLines(id, words, step, led = warned != null).forEachIndexed { i, line ->
            rows += line
            if (i == 0 && backupUnder && settings != null) {
                val backupEnabled = IphoneVaultRows.backupEnabled(appBusy, settings)
                rows += form.press("$id.backup", IphoneSentences.placeholder(IphonePlaceholder.EXPORT_BACKUP), null, IphonePressStyle.SECOND, backupEnabled, false, emptyList()) { _, run ->
                    actions.backupBeforeSignOut { run.done() }
                }
            }
        }
        val sendFirst = state.check?.sendFirstLabel
        if (first && sendFirst != null && !state.sending) {
            rows += form.press("$id.sendFirst", IphoneText.of(sendFirst), null, IphonePressStyle.SECOND, enabled, false, emptyList()) { _, run ->
                actions.sendFirstBeforeSignOut()
                run.done()
            }
        }
        words.tryAgain?.let { tryAgain ->
            rows += form.press("$id.tryAgain", tryAgain, null, IphonePressStyle.SECOND, enabled && !state.trying, false, emptyList()) { _, run ->
                actions.tryOpeningBeforeSignOut()
                run.done()
            }
        }
        val yes = form.press("$id.yes.$step", confirm, null, IphonePressStyle.DANGER, enabled && !state.sending && !state.trying, false, emptyList()) { _, run ->
            actions.confirmSignOutAsk()
            run.done()
        }
        val no = form.press("$id.cancel", dismiss ?: IphoneText.of(CopyKey.CANCEL), null, IphonePressStyle.SECOND, true, false, emptyList()) { _, run ->
            actions.closeSignOutAsk()
            run.done()
        }
        return IphoneRow.Ask(id, words.title ?: label, rows, yes, no, false)
    }

    /**
     * The one way out ([KeptWayOut]) of a stop that something kept on this phone stands behind, as the rows drawn under
     * the stop's line, every id under [id]: nothing for none, and nothing while the kit is on show (it is typed back
     * first). The kept account's sign-out and the removal of this phone's copy stand only while [s] keeps an account
     * ([AppSnapshot.keptSignedOut]): while the plain sign-out's confirmation is closed, one press that opens it
     * ([IphoneActions.openSignOutAsk]); while it is open, the question in the press's place ([signOutAsk], with what the
     * act deletes as its warning); while a switch's confirmation is open, nothing. The removal of the operator's account
     * held here stands in the journey away from the first screen, whose notice offers it: one press that asks for it
     * ([IphoneActions.askRemoveHeldOperator]), whose confirmation opens on the first screen. Every press, and the
     * question's yes, is enabled only while [s] is not busy.
     */
    fun wayOut(way: KeptWayOut?, s: AppSnapshot, id: String, form: IphoneForm, actions: IphoneActions): List<IphoneRow> {
        if (way == null || s.entry is EntryScreen.Kit) return emptyList()
        val enabled = !s.busy
        return when (way) {
            KeptWayOut.SIGN_OUT_KEPT_ACCOUNT -> s.keptSignedOut?.let { kept ->
                keptAccountAct(form, "$id.signOut", "$id.ask", IphoneSentences.placeholder(IphonePlaceholder.KEPT_ACCOUNT_SIGN_OUT), IphoneSentences.keptSignOutWarning(kept), enabled, actions)
            }.orEmpty()
            KeptWayOut.REMOVE_THIS_COPY -> s.keptSignedOut?.let { kept ->
                keptAccountAct(form, "$id.removeCopy", "$id.ask", IphoneSentences.placeholder(IphonePlaceholder.COPY_REMOVE), IphoneSentences.copyRemovalWarning(kept), enabled, actions)
            }.orEmpty()
            KeptWayOut.REMOVE_HELD_OPERATOR_ACCOUNT -> if (s.phase == AppPhase.ENTRY && s.entry !is EntryScreen.FirstRun) {
                listOf(
                    form.press("$id.removeHeld", IphoneSentences.placeholder(IphonePlaceholder.OPERATOR_HELD_REMOVE), null, IphonePressStyle.SECOND, enabled, false, emptyList()) { _, run ->
                        actions.askRemoveHeldOperator()
                        run.done()
                    },
                )
            } else emptyList()
        }
    }

    /**
     * The offer to forget an earlier account on this phone ([EarlierAccountKnown]), as the rows drawn under a refused
     * screen's line, every id under [id]: nothing for no offer and outside the entry phase. In order: a gap; at the first
     * step the offer's title, then one line each for the refusal, the two possibilities and how to tell; at the second
     * step the confirmation's title and one line for each line it carries; then the step's own press (the offer's, which
     * asks for the second step, [IphoneActions.askToForgetEarlierAccount]; or the confirmation's, which forgets once its
     * hold is over, [IphoneActions.forgetEarlierAccount]) and cancel ([IphoneActions.keepEarlierAccount]). The two
     * presses weigh the same and are enabled only while [s] is not busy. The step's press has an id of its own at each
     * step, so that a tap kept from one step finds no row of its id on the other.
     */
    fun earlierAccount(offer: EarlierAccountKnown?, s: AppSnapshot, id: String, form: IphoneForm, actions: IphoneActions): List<IphoneRow> {
        if (offer == null || s.phase != AppPhase.ENTRY) return emptyList()
        val enabled = !s.busy
        val rows = ArrayList<IphoneRow>()
        rows += IphoneRow.Gap("$id.gap")
        val confirmTitle = offer.confirmTitle
        val confirmLabel = offer.confirmLabel
        if (offer.confirming && confirmTitle != null && confirmLabel != null) {
            rows += IphoneRow.Title("$id.title", IphoneText.of(confirmTitle), true, false)
            offer.confirmLines.forEachIndexed { i, line -> rows += lossLine("$id.line.${i + 1}", IphoneText.of(line), IphoneLineLook.PLAIN, "second", first = i == 0) }
            rows += form.press("$id.confirm", IphoneText.of(confirmLabel), null, IphonePressStyle.SECOND, enabled, false, emptyList()) { _, run ->
                actions.forgetEarlierAccount()
                run.done()
            }
        } else {
            rows += IphoneRow.Title("$id.title", IphoneText.of(offer.title), true, false)
            val lines = listOf(IphoneText.of(offer.refusal), IphoneText.of(offer.ifRemade), IphoneText.of(offer.ifServer), IphoneText.of(offer.howToTell))
            lines.forEachIndexed { i, line -> rows += IphoneRow.Line("$id.line.${i + 1}", line, IphoneLineLook.PLAIN) }
            rows += form.press("$id.forget", IphoneText.of(offer.forgetLabel), null, IphonePressStyle.SECOND, enabled, false, emptyList()) { _, run ->
                actions.askToForgetEarlierAccount()
                run.done()
            }
        }
        rows += form.press("$id.cancel", IphoneText.of(CopyKey.CANCEL), null, IphonePressStyle.SECOND, enabled, false, emptyList()) { _, run ->
            actions.keepEarlierAccount()
            run.done()
        }
        return rows
    }

    /**
     * "Forget this server" for [instance], as rows, every id under [id]. While its question is closed (or open for another
     * instance): one press of the second style that opens it ([IphoneActions.askToForgetServer]), which forgets nothing.
     * While it is open: the title; the server's name where it has one, else its address; the address, monospaced; the
     * check's lines in the engine's order ([io.silencelen.andvari.core.app.ForgetServerCheck.restoredLine], then
     * [io.silencelen.andvari.core.app.ForgetServerCheck.countLine]) in the error look; the yes, for the very state drawn
     * ([IphoneActions.forgetServer]); and cancel ([IphoneActions.cancelForgetServer]). Where the check offers a backup
     * file: drawn with the vault open ([settings], the state of the content the page is drawn for: Settings, or the
     * vault's own page for a stopped or damaged server's card), the press "Export an encrypted backup" stands under the
     * first line, as Android draws it, and opens the export Settings' own Backup press opens ([IphoneActions.openExport];
     * the question closes with it), and the yes stays; anywhere else there is no yes at all: the line that says so
     * ([IphonePlaceholder.FORGET_SERVER_YES_ELSEWHERE]) stands in its place and only cancel can be pressed. Every press is enabled only while [s] is not busy, and with the vault
     * open while its content is not busy either. Where [quiet], the press that opens the
     * question is drawn in the quiet style instead, as Android draws it in Settings. Where not [opens] (the model would
     * not open the question now), the press that opens it is drawn off. Where [off] (a page on which the person types
     * an item's fields), only the press that opens the question is drawn, off, whatever the question's state.
     */
    fun forgetServer(
        instance: InstanceSnapshot,
        s: AppSnapshot,
        id: String,
        form: IphoneForm,
        actions: IphoneActions,
        quiet: Boolean = false,
        settings: ContentState? = null,
        opens: Boolean = true,
        off: Boolean = false,
    ): List<IphoneRow> {
        val enabled = !s.busy && settings?.busy != true
        val label = IphoneText.of(CopyKey.FORGET_THIS_SERVER)
        val opening = if (quiet) IphonePressStyle.QUIET else IphonePressStyle.SECOND
        val asked = actions.forgetServerAsked?.takeIf { it.instance === instance && !off }
            ?: return listOf(
                form.press("$id.forget", label, null, opening, enabled && opens && !off, false, emptyList()) { _, run ->
                    actions.askToForgetServer(instance)
                    run.done()
                },
            )
        val rows = ArrayList<IphoneRow>()
        rows += IphoneRow.Title("$id.title", label, true, false)
        rows += IphoneRow.Line("$id.name", IphoneText.Plain(instance.label.name.ifEmpty { instance.label.origin }), IphoneLineLook.PLAIN)
        rows += IphoneEntryRows.instanceRows(id, instance.label).filter { it.id == "$id.origin" }
        val check = asked.check
        val backupBeside = settings != null && check != null && check.backupOffered
        listOfNotNull(check?.restoredLine, check?.countLine).forEachIndexed { i, line ->
            rows += lossLine("$id.line.${i + 1}", IphoneText.of(line), IphoneLineLook.ERROR, ASKED, first = i == 0)
            if (i == 0 && backupBeside && settings != null) {
                val backupEnabled = IphoneVaultRows.backupEnabled(s.busy, settings)
                rows += form.press("$id.backup", IphoneSentences.placeholder(IphonePlaceholder.EXPORT_BACKUP), null, IphonePressStyle.SECOND, backupEnabled, false, emptyList()) { _, run ->
                    actions.openExport(ExportKind.BACKUP) { run.done() }
                }
            }
        }
        if (check != null && check.backupOffered && !backupBeside) {
            rows += IphoneRow.Line("$id.notDrawn", IphoneSentences.placeholder(IphonePlaceholder.FORGET_SERVER_YES_ELSEWHERE), IphoneLineLook.QUIET)
        } else {
            rows += form.press("$id.yes", label, null, IphonePressStyle.DANGER, enabled, false, emptyList()) { _, run ->
                actions.forgetServer(asked) { run.done() }
            }
        }
        rows += form.press("$id.cancel", IphoneText.of(CopyKey.CANCEL), null, IphonePressStyle.SECOND, enabled, false, emptyList()) { _, run ->
            actions.cancelForgetServer()
            run.done()
        }
        return rows
    }

    /**
     * "Forget the server at the new address" for the move [card], as rows, every id under [id]: the server it forgets is
     * the one this device pins at [InstanceCardState.Moved.toOrigin], not the one whose card is on show. While its
     * question is closed (or open for another card): one press of the second style that opens it
     * ([IphoneActions.askToForgetOtherServer]), which forgets nothing. While it is open: the title; the new address,
     * monospaced; the lines of the engine's check for the server there, the one the question carries, in the engine's
     * order ([io.silencelen.andvari.core.app.ForgetServerCheck.restoredLine], then
     * [io.silencelen.andvari.core.app.ForgetServerCheck.countLine]) in the error look, as "Forget this server" draws its
     * own; the yes, for the very state drawn ([IphoneActions.forgetOtherServer]); and cancel
     * ([IphoneActions.cancelForgetOtherServer]). No backup press stands here: a backup is made of the copy open in the
     * session, never of a copy held at the other server. Every press is enabled only while [s] is not busy, and, drawn
     * with the vault open ([content], the state of the content the vault's own page is drawn for), while that content is
     * not busy either. Where not [opens] (the model would not open the question now), the press that opens it is drawn
     * off. Where [off] (a page on which the person types an item's fields), only the press that opens the question is
     * drawn, off, whatever the question's state.
     */
    fun forgetOtherServer(
        card: InstanceCardState.Moved,
        s: AppSnapshot,
        id: String,
        form: IphoneForm,
        actions: IphoneActions,
        content: ContentState? = null,
        opens: Boolean = true,
        off: Boolean = false,
    ): List<IphoneRow> {
        val enabled = !s.busy && content?.busy != true
        val what = IphoneSentences.placeholder(IphonePlaceholder.FORGET_OTHER_SERVER)
        val asked = actions.forgetOtherServerAsked?.takeIf { it.card === card && !off }
            ?: return listOf(
                form.press("$id.forget", what, null, IphonePressStyle.SECOND, enabled && opens && !off, false, emptyList()) { _, run ->
                    actions.askToForgetOtherServer(card)
                    run.done()
                },
            )
        val rows = ArrayList<IphoneRow>()
        rows += IphoneRow.Title("$id.title", what, true, false)
        rows += IphoneRow.Line("$id.origin", IphoneText.Plain(card.toOrigin), IphoneLineLook.MONO)
        val check = asked.check
        listOfNotNull(check?.restoredLine, check?.countLine).forEachIndexed { i, line ->
            rows += lossLine("$id.line.${i + 1}", IphoneText.of(line), IphoneLineLook.ERROR, ASKED, first = i == 0)
        }
        rows += form.press("$id.yes", what, null, IphonePressStyle.DANGER, enabled, false, emptyList()) { _, run ->
            actions.forgetOtherServer(asked) { run.done() }
        }
        rows += form.press("$id.cancel", IphoneText.of(CopyKey.CANCEL), null, IphonePressStyle.SECOND, enabled, false, emptyList()) { _, run ->
            actions.cancelForgetOtherServer()
            run.done()
        }
        return rows
    }

    /**
     * The engine's offer to forget an account whose deletion got no answer ([IphoneActions.forgetUnknownCheck]), as rows,
     * every id under [id]: nothing where the engine gives no check. While its question is closed: one press of the second
     * style, with the engine's offer line, that opens it ([IphoneActions.askToForgetUnknownDeletion]) and forgets nothing.
     * While it is open: the question in the press's place, its body the lines [IphoneSentences.forgetUnknownAsk] gives in
     * the engine's order, its yes in the danger style for the very state drawn ([IphoneActions.forgetUnknownDeletion]),
     * which forgets only once that state's hold is over, and cancel with the engine's word
     * ([IphoneActions.keepUnknownDeletion]). Every press is enabled only while [enabled], which the caller gives as its
     * snapshot is not busy.
     */
    fun forgetUnknown(id: String, enabled: Boolean, form: IphoneForm, actions: IphoneActions): List<IphoneRow> {
        val check = actions.forgetUnknownCheck ?: return emptyList()
        val asked = actions.forgetUnknownAsked?.takeIf { it.check === check }
        val words = IphoneSentences.forgetUnknownAsk(asked)
        val confirm = words?.confirm
        if (asked == null || words == null || confirm == null) {
            return listOf(
                form.press("$id.offer", IphoneText.of(check.offerLine), null, IphonePressStyle.SECOND, enabled, false, emptyList()) { _, run ->
                    actions.askToForgetUnknownDeletion()
                    run.done()
                },
            )
        }
        // The backup file this question offers on Android needs the open vault, which neither screen of this offer has.
        val body = wordLines(id, words, ASKED)
        val yes = form.press("$id.yes", confirm, null, IphonePressStyle.DANGER, enabled, false, emptyList()) { _, run ->
            actions.forgetUnknownDeletion(asked) { run.done() }
        }
        val no = form.press("$id.cancel", IphoneText.of(CopyKey.CANCEL), null, IphonePressStyle.SECOND, enabled, false, emptyList()) { _, run ->
            actions.keepUnknownDeletion()
            run.done()
        }
        return listOf(IphoneRow.Ask(id, IphoneText.of(check.offerLine), body, yes, no, false))
    }

    /**
     * An act on the kept account behind the plain sign-out's confirmation: the press [pressId] that opens it while it is
     * closed, the question [askId] while it is open, nothing while a switch's is open.
     */
    private fun keptAccountAct(
        form: IphoneForm, pressId: String, askId: String, label: IphoneText, warning: IphoneText, enabled: Boolean, actions: IphoneActions,
    ): List<IphoneRow> {
        val shown = actions.signOutAskShown
        if (shown.switching) return emptyList()
        if (shown.step != SignOutStep.CLOSED) return listOfNotNull(signOutAsk(form, askId, label, warning, enabled, actions))
        return listOf(
            form.press(pressId, label, null, IphonePressStyle.SECOND, enabled, false, emptyList()) { _, run ->
                actions.openSignOutAsk()
                run.done()
            },
        )
    }
}
