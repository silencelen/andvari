package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CsvImportView
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.SpaceFor
import io.silencelen.andvari.core.app.content.SpaceVerdict

/**
 * The import's plan and its run, while the content holds a CSV import open ([ContentState.csvImport]), as a page of its
 * own in place of the vault's other pages, in Android's order: the title; what the file was read as; the note on the
 * file where there is one; the choice of the vault (one choice per vault the import offers, the one it holds chosen) or
 * the vault's name; how many items it adds, what else was found, and the rows by what happens to them; the line of a
 * shortage of space for this import; the rows that could not be read; the progress; why it stopped; how it ended. Then
 * the presses: the run and Cancel while it can run ([canRun]), else Close. Everything said is the engine's view, its
 * own sentences, names and counts, or a placeholder.
 */
internal object IphoneImportRows {
    const val ROOT = "vault.import"
    const val TITLE = "$ROOT.title"
    const val SOURCE = "$ROOT.source"
    const val NOTE = "$ROOT.note"
    const val VAULT = "$ROOT.vault"
    const val VAULT_NAME = "$ROOT.vaultName"
    const val COUNT = "$ROOT.count"
    const val COUNTS = "$ROOT.counts"
    const val BUCKET = "$ROOT.bucket"
    const val SPACE = "$ROOT.space"
    const val ERRORS = "$ROOT.errors"
    const val PROGRESS = "$ROOT.progress"
    const val STOP = "$ROOT.stop"
    const val DONE = "$ROOT.done"
    const val RUN = "$ROOT.run"
    const val CANCEL = "$ROOT.cancel"
    const val CLOSE = "$ROOT.close"

    /** What stands between the names of a bucket, as Android joins them. */
    private const val NAMES = ", "

    fun rows(form: IphoneForm, state: ContentState, v: CsvImportView, actions: IphoneActions): List<IphoneRow> {
        val rows = ArrayList<IphoneRow>()
        rows += IphoneRow.Title(TITLE, IphoneSentences.placeholder(IphonePlaceholder.IMPORT_CSV), false, false)
        rows += IphoneRow.Line(SOURCE, IphoneText.Plain(v.source), IphoneLineLook.PLAIN)
        v.note?.let { rows += IphoneRow.Line(NOTE, IphoneText.Plain(it), IphoneLineLook.ERROR) }
        for (choice in v.vaultChoices) {
            rows += form.choice("$VAULT.${idPart(choice.vaultId)}", IphoneText.Plain(choice.name), null, v.vaultId == choice.vaultId, !v.busy) {
                actions.setImportVault(choice.vaultId) {}
            }
        }
        if (v.vaultChoices.isEmpty()) rows += IphoneRow.Line(VAULT_NAME, IphoneText.Plain(v.vaultName), IphoneLineLook.PLAIN)
        rows += IphoneRow.Line(COUNT, IphoneText.ph(IphonePlaceholder.IMPORT_COUNT, v.toImport.toString()), IphoneLineLook.PLAIN)
        v.counts.forEachIndexed { n, c -> rows += IphoneRow.Line("$COUNTS.$n", IphoneText.Plain(c), IphoneLineLook.PLAIN) }
        v.buckets.forEachIndexed { n, b ->
            rows += IphoneRow.Line("$BUCKET.$n", IphoneText.Plain(b.title + " (" + b.count + ")"), IphoneLineLook.PLAIN)
            if (b.names.isNotEmpty()) rows += IphoneRow.Line("$BUCKET.$n.names", IphoneText.Plain(b.names.joinToString(NAMES)), IphoneLineLook.QUIET)
        }
        spaceLine(state)?.let { rows += IphoneRow.Line(SPACE, it, IphoneLineLook.ERROR) }
        v.errors.forEachIndexed { n, e -> rows += IphoneRow.Line("$ERRORS.$n", IphoneText.Plain(e), IphoneLineLook.ERROR) }
        v.progress?.let { rows += IphoneRow.Line(PROGRESS, IphoneText.ph(IphonePlaceholder.IMPORT_PROGRESS, it.done.toString(), it.total.toString()), IphoneLineLook.PLAIN) }
        v.error?.let { rows += IphoneRow.Line(STOP, IphoneText.Plain(it), if (stopIsFailure(v)) IphoneLineLook.ERROR else IphoneLineLook.PLAIN) }
        v.done?.let { rows += IphoneRow.Line(DONE, IphoneText.Plain(it), IphoneLineLook.PLAIN) }
        if (canRun(v)) {
            rows += form.press(RUN, IphoneSentences.placeholder(runLabel(v)), null, IphonePressStyle.SECOND, runEnabled(state, v), false, emptyList()) { _, run ->
                actions.confirmImport { run.done() }
            }
            rows += form.press(CANCEL, IphoneText.of(CopyKey.CANCEL), null, IphonePressStyle.QUIET, !v.busy, false, emptyList()) { _, run ->
                actions.closeImport()
                run.done()
            }
        } else {
            rows += form.press(CLOSE, IphoneSentences.placeholder(IphonePlaceholder.CLOSE), null, IphonePressStyle.SECOND, true, false, emptyList()) { _, run ->
                actions.closeImport()
                run.done()
            }
        }
        return rows
    }

    /**
     * The import can be run, as Android's: before its first run, and again after a stop the engine says a retry can
     * finish without duplicates; not once it is done, nor after a stop that is not retryable or an import kept on this
     * device to be sent later, where a second run could add the same items twice.
     */
    fun canRun(v: CsvImportView): Boolean = v.done == null && !v.kept && (v.error == null || v.retryable)

    /** The run's press is enabled, as Android's: the import is not busy, something can be saved, and it adds something. */
    fun runEnabled(state: ContentState, v: CsvImportView): Boolean = !v.busy && IphoneVaultRows.canAdd(state) && v.toImport > 0

    /** The stop is a failure only where the import was not kept on this device to be sent later. */
    private fun stopIsFailure(v: CsvImportView): Boolean = !v.kept

    /** Try again after a stop; the import's own word before the first run. */
    private fun runLabel(v: CsvImportView): IphonePlaceholder = if (v.error != null) IphonePlaceholder.TRY_AGAIN else IphonePlaceholder.IMPORT_CONFIRM

    /** The content's line of a shortage of space, only where its check for this import says the import does not fit. */
    private fun spaceLine(state: ContentState): IphoneText? {
        val s = state.space ?: return null
        val line = s.line ?: return null
        return if (s.forWhat == SpaceFor.CSV_IMPORT && s.verdict == SpaceVerdict.NOT_ENOUGH) IphoneSentences.line(line) else null
    }

    /**
     * A vault's id as part of a row's id: letters, digits and the dash as they are, every other character as an
     * underscore, its code in hex and an underscore, so two ids never give the same part.
     */
    private fun idPart(id: String): String = buildString {
        for (c in id) {
            if (c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '-') append(c) else append('_').append(c.code.toString(16)).append('_')
        }
    }
}
