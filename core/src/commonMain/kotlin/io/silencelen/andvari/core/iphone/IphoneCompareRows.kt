package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CompareScreen
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CopyLine
import io.silencelen.andvari.core.app.content.ItemText

/**
 * The page of a comparison of codes with one contact (the engine's [io.silencelen.andvari.core.app.AccountSnapshot.comparing]),
 * in Android's order, by the comparison's kind: the contact's label first; while no code exists, the quiet line that
 * the code is awaited; once ready, the engine's line that a match replaces the contact's key where it does, the line to
 * read this device's own code to them, the code itself as two groups of three in the mono look, the line to type theirs,
 * one field for the six digits they read out and Verify ([IphoneActions.verifyCompare]); the line that the link failed;
 * the line that the codes match. Last on every kind, the quiet Close ([IphoneActions.closeCompare]). Every press acts only
 * on the comparison it was drawn for, as the model numbers its openings, and nothing of the contact or of the code is in
 * an id.
 */
internal object IphoneCompareRows {
    const val ROOT = "vault.compare"
    const val LABEL = "$ROOT.label"
    const val WAITING = "$ROOT.waiting"
    const val KEY_CHANGED = "$ROOT.keyChanged"
    const val READ_THIS = "$ROOT.readThis"
    const val CODE = "$ROOT.code"
    const val TYPE_THEIRS = "$ROOT.typeTheirs"
    const val FIELD = "$ROOT.field"
    const val VERIFY = "$ROOT.verify"
    const val LINK_FAILED = "$ROOT.linkFailed"
    const val MATCHED = "$ROOT.matched"
    const val CLOSE = "$ROOT.close"

    /** What a key of this page carries before the number of the comparison on show. */
    private const val MARK = "+compare"

    /**
     * The page is drawn: the vault is open on an account (the place and the snapshot unlocked, no entry screen) and a
     * comparison stands. As on Android, a recovery kit's page, a device link's page and the page of a link opened while
     * signed in are drawn in front of it, and while a device link stands this page is never drawn; once they are gone
     * this page comes.
     */
    fun shows(place: Place, snapshot: AppSnapshot): Boolean =
        place.phase == AppPhase.UNLOCKED && snapshot.phase == AppPhase.UNLOCKED && place.screen == null &&
            snapshot.account?.comparing != null && snapshot.account?.deviceLink == null &&
            !IphoneKitRows.showsInVault(place, snapshot) && !IphoneOpenedRows.shows(place, snapshot)

    /** The mark of the comparison on show for a key of this page: the number [model] gives that opening. */
    fun keyMark(model: IphoneTrustModel, snapshot: AppSnapshot): String =
        MARK + (snapshot.account?.comparing?.let { model.compareNumber(it).toString() } ?: "-")

    fun page(form: IphoneForm, model: IphoneTrustModel, key: String, now: () -> AppSnapshot, actions: IphoneActions, frame: (List<IphoneRow>) -> List<IphoneRow>): IphoneRowList =
        form.list(key, false, false, false) { frame(rows(form, model, now(), actions)) }

    private fun rows(form: IphoneForm, model: IphoneTrustModel, s: AppSnapshot, actions: IphoneActions): List<IphoneRow> {
        val c = s.account?.comparing ?: return emptyList()
        val number = model.compareNumber(c)
        val enabled = !s.busy
        val label = ItemText.label(c.label)
        val rows = ArrayList<IphoneRow>()
        rows += IphoneRow.Line(LABEL, IphoneText.Plain(label), IphoneLineLook.PLAIN)
        when (c) {
            is CompareScreen.Waiting -> rows += IphoneRow.Line(WAITING, IphoneSentences.placeholder(IphonePlaceholder.COMPARE_WAITING), IphoneLineLook.QUIET)
            is CompareScreen.Ready -> {
                // A match here replaces the key pinned for this person: the engine's own line says why the codes are asked.
                if (c.replacesKey) rows += IphoneRow.Line(KEY_CHANGED, IphoneSharingRows.line(CopyLine(CopyKey.CONTACT_KEY_CHANGED, listOf(c.label))), IphoneLineLook.PLAIN)
                rows += IphoneRow.Line(READ_THIS, IphoneText.approved(IphoneApproved.COMPARE_READ_THIS, label), IphoneLineLook.PLAIN)
                rows += IphoneRow.Line(CODE, IphoneText.Plain(c.code.chunked(3).joinToString(" ")), IphoneLineLook.MONO)
                val typeTheirs = IphoneText.approved(IphoneApproved.COMPARE_TYPE_THEIRS, label)
                rows += IphoneRow.Line(TYPE_THEIRS, typeTheirs, IphoneLineLook.PLAIN)
                rows += form.input(FIELD, typeTheirs, IphoneInputKind.ONE_TIME_CODE, true, false, false, false, VERIFY)
                val awaited = model.compareVerifyAwaited()
                val sent = listOf(FIELD)
                val userId = c.userId
                rows += form.press(VERIFY, IphoneSentences.placeholder(IphonePlaceholder.VERIFY_CODE), null, IphonePressStyle.MAIN, enabled && !awaited, awaited, sent) { texts, run ->
                    // The field is emptied after every try the engine answered, whatever it answered.
                    actions.verifyCompare(userId, number, texts[FIELD].orEmpty()) { r -> if (r != null) run.answered(sent) else run.done() }
                }
            }
            is CompareScreen.LinkFailed -> rows += IphoneRow.Line(LINK_FAILED, IphoneSentences.placeholder(IphonePlaceholder.COMPARE_LINK_FAILED), IphoneLineLook.PLAIN)
            is CompareScreen.Matched -> rows += IphoneRow.Line(MATCHED, IphoneSentences.placeholder(IphonePlaceholder.COMPARE_MATCHED), IphoneLineLook.PLAIN)
        }
        val userId = c.userId
        rows += form.press(CLOSE, IphoneSentences.placeholder(IphonePlaceholder.CLOSE), null, IphonePressStyle.QUIET, enabled, false, emptyList()) { _, run ->
            actions.closeCompare(userId, number)
            run.done()
        }
        return rows
    }
}
