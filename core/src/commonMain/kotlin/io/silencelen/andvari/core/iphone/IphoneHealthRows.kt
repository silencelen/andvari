package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.HealthPasswordView
import io.silencelen.andvari.core.app.HealthTilesView
import io.silencelen.andvari.core.app.HealthView
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.ItemText

/**
 * The Password health page of the open vault, in Android's order: a way back that lets the content's view go
 * ([IphoneActions.closeHealth]) and its title; the view's message, where it has one, with a quiet Close
 * ([IphoneActions.dismissHealthMessage]); the engine's message of the page's last breach check that was not done, in the
 * error look ([IphoneActions.healthBreachesSaid]); the seven counts, one line each ([tiles], [tileText], [tileLook]); the
 * breach scan's progress while one runs; Check for breaches ([IphoneActions.checkBreaches]), enabled only while nothing
 * is busy, no scan runs and no check of the press waits for its answer; Check again ([IphoneActions.refreshHealth]),
 * enabled only while nothing is busy; the logins with a password under their title, in the view's order, each its name
 * as the vault's list shows it and its line ([passwordLine]), none a press; the copies ([duplicateRows]); and one quiet
 * line for what is not drawn yet.
 */
internal object IphoneHealthRows {
    const val BACK = "vault.health.back"
    const val TITLE = "vault.health.title"
    const val MESSAGE = "vault.health.message"
    const val MESSAGE_CLOSE = "vault.health.message.close"
    const val TILE = "vault.health.tile"
    const val REFRESH = "vault.health.refresh"
    const val MORE = "vault.health.more.notDrawn"
    const val SAID = "vault.health.said"
    const val SCAN = "vault.health.scan"
    const val CHECK_BREACHES = "vault.health.checkBreaches"
    const val PASSWORDS_TITLE = "vault.health.passwords.title"
    const val LOGIN = "vault.health.password"
    const val DUPLICATES_TITLE = "vault.health.duplicates.title"
    const val DUPLICATE = "vault.health.duplicate"
    const val MARKED_TITLE = "vault.health.marked.title"
    const val MARKED = "vault.health.marked"

    /** What stands between the Breached count and what qualifies it, as Android's card says it. */
    private const val HINT_PARTS = " · "

    /** What stands between the parts of a login's line, as Android's Passwords tab joins them. */
    private const val MARK_PARTS = "  ·  "

    /** One of the seven counts: its label, its value as text, its verdict (null: none) and what qualifies it. */
    internal class Tile(val label: IphonePlaceholder, val value: String, val bad: Boolean?, val hint: String?)

    fun rows(form: IphoneForm, state: ContentState, h: HealthView, s: AppSnapshot, actions: IphoneActions): List<IphoneRow> {
        val rows = ArrayList<IphoneRow>()
        rows += form.back(BACK, IphoneSentences.placeholder(IphonePlaceholder.ITEM_BACK), true) { actions.closeHealth() }
        rows += IphoneRow.Title(TITLE, IphoneSentences.placeholder(IphonePlaceholder.HEALTH), false, false)
        h.message?.let {
            rows += IphoneRow.Line(MESSAGE, IphoneText.Plain(it), IphoneLineLook.PLAIN)
            rows += form.press(MESSAGE_CLOSE, IphoneSentences.placeholder(IphonePlaceholder.CLOSE), null, IphonePressStyle.QUIET, true, false, emptyList()) { _, run ->
                actions.dismissHealthMessage()
                run.done()
            }
        }
        actions.healthBreachesSaid?.let { rows += IphoneRow.Line(SAID, IphoneText.Plain(it), IphoneLineLook.ERROR) }
        tiles(h.tiles).forEachIndexed { n, t -> rows += IphoneRow.Line("$TILE.$n", IphoneText.Plain(tileText(t)), tileLook(t.bad)) }
        h.scan?.let { rows += IphoneRow.Line(SCAN, IphoneText.ph(IphonePlaceholder.HEALTH_CHECKING, it.done.toString(), it.total.toString()), IphoneLineLook.PLAIN) }
        val free = !s.busy && !state.busy
        val checkable = free && h.scan == null && !actions.healthBreachesRuns
        rows += form.press(CHECK_BREACHES, IphoneSentences.placeholder(IphonePlaceholder.HEALTH_CHECK_BREACHES), null, IphonePressStyle.SECOND, checkable, false, emptyList()) { _, run ->
            actions.checkBreaches { run.done() }
        }
        rows += form.press(REFRESH, IphoneSentences.placeholder(IphonePlaceholder.HEALTH_REFRESH), null, IphonePressStyle.SECOND, free, false, emptyList()) { _, run ->
            actions.refreshHealth()
            run.done()
        }
        rows += IphoneRow.Title(PASSWORDS_TITLE, IphoneSentences.placeholder(IphonePlaceholder.HEALTH_TAB_PASSWORDS), true, false)
        for (p in h.passwords) {
            rows += IphoneRow.Line("$LOGIN.${p.itemId}", IphoneText.Plain(ItemText.label(p.name)), IphoneLineLook.PLAIN)
            rows += IphoneRow.Line("$LOGIN.${p.itemId}.line", IphoneText.Plain(passwordLine(p)), IphoneLineLook.QUIET)
        }
        rows += duplicateRows(form, h, free && IphoneVaultRows.canAdd(state) && !actions.healthBreachesRuns, actions)
        // The other lists and the offers are drawn later: one quiet line in their place.
        rows += IphoneRow.Line(MORE, IphoneSentences.placeholder(IphonePlaceholder.SCREEN_NOT_DRAWN), IphoneLineLook.QUIET)
        return rows
    }

    /**
     * The copies, as Android's Duplicates tab draws them: their title; each group in the view's order, with its sites,
     * each member's line with the engine's refusal or Keep this one, the group's merge refusal, then Merge (where the
     * engine does not refuse it) and Not duplicates; then the groups marked as not duplicates, each with Put back. Keep
     * this one and Merge open their question in place ([IphoneActions.askKeepDuplicate], [IphoneActions.askMergeDuplicates]):
     * the engine's sentence, a Back and the same press again, which alone acts, under an id of that question's own. Every
     * press but a question's Back is enabled only while [writable].
     */
    private fun duplicateRows(form: IphoneForm, h: HealthView, writable: Boolean, actions: IphoneActions): List<IphoneRow> {
        val rows = ArrayList<IphoneRow>()
        rows += IphoneRow.Title(DUPLICATES_TITLE, IphoneSentences.placeholder(IphonePlaceholder.HEALTH_TAB_DUPLICATES), true, false)
        val asked = actions.healthDuplicateAsked as? IphoneTrustModel.DuplicateQuestion
        for (d in h.duplicates) {
            val group = "$DUPLICATE.${d.signature}"
            rows += IphoneRow.Line(group, IphoneText.ph(IphonePlaceholder.HEALTH_DUPLICATES, d.sites), IphoneLineLook.PLAIN)
            for (mbr in d.members) {
                val member = "$group.member.${mbr.itemId}"
                rows += IphoneRow.Line(member, IphoneText.Plain(listOf(mbr.name, mbr.username, mbr.vaultName).joinToString(MARK_PARTS) { ItemText.label(it) }), IphoneLineLook.PLAIN)
                val refusal = mbr.keepRefusal
                if (refusal != null) {
                    rows += IphoneRow.Line("$member.refusal", IphoneText.Plain(refusal), IphoneLineLook.QUIET)
                    continue
                }
                val q = asked?.takeIf { it.signature == d.signature && it.itemId == mbr.itemId }
                if (q != null) {
                    rows += question(form, member, mbr.keepConfirm, "$member.keep.${q.number}", IphonePlaceholder.HEALTH_KEEP_THIS, q, writable, actions)
                } else {
                    rows += quiet(form, "$member.keep", IphonePlaceholder.HEALTH_KEEP_THIS, writable) { actions.askKeepDuplicate(d.signature, mbr.itemId) }
                }
            }
            d.mergeRefusal?.let { rows += IphoneRow.Line("$group.mergeRefusal", IphoneText.Plain(it), IphoneLineLook.QUIET) }
            val q = asked?.takeIf { it.signature == d.signature && it.itemId == null }
            if (q != null) {
                rows += question(form, group, d.mergeConfirm, "$group.merge.${q.number}", IphonePlaceholder.HEALTH_MERGE, q, writable, actions)
            } else {
                if (d.mergeRefusal == null) rows += quiet(form, "$group.merge", IphonePlaceholder.HEALTH_MERGE, writable) { actions.askMergeDuplicates(d.signature) }
                rows += form.press("$group.notDuplicates", IphoneSentences.placeholder(IphonePlaceholder.HEALTH_NOT_DUPLICATES), null, IphonePressStyle.QUIET, writable, false, emptyList()) { _, run ->
                    actions.markNotDuplicates(d.signature) { run.done() }
                }
            }
        }
        if (h.notDuplicates.isNotEmpty()) {
            rows += IphoneRow.Line(MARKED_TITLE, IphoneSentences.placeholder(IphonePlaceholder.HEALTH_MARKED_NOT_DUPLICATES), IphoneLineLook.PLAIN)
            for (d in h.notDuplicates) {
                val marked = "$MARKED.${d.signature}"
                rows += IphoneRow.Line(marked, IphoneText.Plain(ItemText.label(d.sites) + MARK_PARTS + d.members.joinToString(", ") { ItemText.label(it.name) }), IphoneLineLook.PLAIN)
                rows += form.press("$marked.putBack", IphoneSentences.placeholder(IphonePlaceholder.HEALTH_PUT_BACK), null, IphonePressStyle.QUIET, writable, false, emptyList()) { _, run ->
                    actions.restoreDuplicates(d.signature) { run.done() }
                }
            }
        }
        return rows
    }

    /** A quiet press that opens a question: it asks the engine nothing. */
    private fun quiet(form: IphoneForm, id: String, label: IphonePlaceholder, enabled: Boolean, open: () -> Unit): IphoneRow.Press =
        form.press(id, IphoneSentences.placeholder(label), null, IphonePressStyle.QUIET, enabled, false, emptyList()) { _, run ->
            open()
            run.done()
        }

    /** An open question under [at]: the engine's sentence where it gives one, Back, and the second press [yes], which alone acts. */
    private fun question(
        form: IphoneForm,
        at: String,
        sentence: String?,
        yes: String,
        label: IphonePlaceholder,
        q: IphoneTrustModel.DuplicateQuestion,
        writable: Boolean,
        actions: IphoneActions,
    ): List<IphoneRow> {
        val rows = ArrayList<IphoneRow>()
        val confirm = if (q.itemId == null) "$at.mergeConfirm" else "$at.confirm"
        sentence?.let { rows += IphoneRow.Line(confirm, IphoneText.Plain(it), IphoneLineLook.PLAIN) }
        rows += quiet(form, "$at.back", IphonePlaceholder.ITEM_BACK, true) { actions.closeDuplicateQuestion() }
        rows += form.press(yes, IphoneSentences.placeholder(label), null, IphonePressStyle.QUIET, writable, false, emptyList()) { _, run ->
            actions.confirmDuplicateQuestion(q) { run.done() }
        }
        return rows
    }

    /**
     * A login's line under its name, as Android's Passwords tab builds it: the engine's strength, then how many other
     * logins have this password where that is more than nought, then its breaches where they are known and more than
     * nought, joined with Android's separator.
     */
    internal fun passwordLine(p: HealthPasswordView): String = listOfNotNull(
        p.strength,
        counted(p.reused.toLong(), IphonePlaceholder.HEALTH_REUSED, IphonePlaceholder.HEALTH_REUSED_ONE).shown().takeIf { p.reused > 0 },
        p.breaches?.takeIf { it > 0 }?.let { counted(it, IphonePlaceholder.HEALTH_BREACHED, IphonePlaceholder.HEALTH_BREACHED_ONE).shown() },
    ).joinToString(MARK_PARTS)

    /**
     * The seven counts in Android's order. A count above nought is bad and nought is good; the logins have no verdict;
     * the breached count has none while it is not known (shown as a question mark) or while the view qualifies a count
     * of nought ([HealthTilesView.breachedHint]), and is bad above nought.
     */
    internal fun tiles(t: HealthTilesView): List<Tile> {
        fun n(label: IphonePlaceholder, v: Int, judged: Boolean = true) = Tile(label, v.toString(), if (judged) v > 0 else null, null)
        val breached = t.breached
        return listOf(
            n(IphonePlaceholder.HEALTH_TILE_LOGINS, t.logins, judged = false),
            n(IphonePlaceholder.HEALTH_TILE_WEAK, t.weak),
            n(IphonePlaceholder.HEALTH_TILE_REUSED, t.reused),
            Tile(
                IphonePlaceholder.HEALTH_TILE_BREACHED, breached?.toString() ?: "?",
                when {
                    breached == null -> null
                    breached > 0 -> true
                    t.breachedHint != null -> null
                    else -> false
                },
                t.breachedHint,
            ),
            n(IphonePlaceholder.HEALTH_TILE_DUPLICATES, t.duplicates),
            n(IphonePlaceholder.HEALTH_TILE_UNCHECKED, t.unchecked),
            n(IphonePlaceholder.HEALTH_TILE_FAILING, t.failing),
        )
    }

    /** A count's one line, as Android's card says it to a screen reader: its label, a colon, its value, and what qualifies it. */
    internal fun tileText(t: Tile): String =
        IphoneSentences.placeholder(t.label).shown() + ": " + t.value + (t.hint?.let { HINT_PARTS + it } ?: "")

    /** The look of a count's verdict: bad in the error look, good plain, none quiet. */
    internal fun tileLook(bad: Boolean?): IphoneLineLook = when (bad) {
        null -> IphoneLineLook.QUIET
        true -> IphoneLineLook.ERROR
        false -> IphoneLineLook.PLAIN
    }
}
