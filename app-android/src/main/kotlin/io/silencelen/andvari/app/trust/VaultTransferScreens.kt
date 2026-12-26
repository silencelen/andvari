package io.silencelen.andvari.app.trust

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import io.silencelen.andvari.core.app.CopyKey
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.silencelen.andvari.app.ExternalExcursion
import io.silencelen.andvari.app.SecretField
import io.silencelen.andvari.core.app.CsvImportView
import io.silencelen.andvari.core.app.ExportCopy
import io.silencelen.andvari.core.app.ExportFile
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.ExportView
import io.silencelen.andvari.core.app.ExportVaultView
import io.silencelen.andvari.core.app.ImportBucketView
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.client.CsvImport
import io.silencelen.andvari.core.client.Strength
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import io.silencelen.andvari.app.launchOvertakable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.io.OutputStream

/**
 * Import a CSV and export a backup or a CSV, over the content (spec 06, spec 07). Every sentence is the content's own
 * ([CsvImportView], [ExportView]); the labels it does not carry are placeholders.
 */
@Composable
internal fun TransferButtons(c: VaultContent, state: ContentState) {
    val t = rememberTransferActions(c)
    t.answer?.let { Say(UiText.Plain(it), color = MaterialTheme.colorScheme.error) }
    ButtonRow {
        if (canSave(state)) Quieter(UiText.ph(Placeholder.IMPORT_CSV), enabled = !state.busy) { t.importCsv() }
        Quieter(UiText.ph(Placeholder.EXPORT_BACKUP), enabled = !state.busy) { t.export(ExportKind.BACKUP) }
        Quieter(UiText.ph(Placeholder.EXPORT_CSV), enabled = !state.busy) { t.export(ExportKind.CSV) }
    }
}

/** Import and export as actions, for the vault's top bar and its menu; [answer] is what the last one said. */
internal class TransferActions(val importCsv: () -> Unit, val export: (ExportKind) -> Unit, private val said: androidx.compose.runtime.State<String?>) {
    val answer: String? get() = said.value
}

@Composable
internal fun rememberTransferActions(c: VaultContent): TransferActions {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val answer = remember(c) { mutableStateOf<String?>(null) }
    // The current app's import starts with its sheet: what the file may come from, the warning that it holds every
    // secret in plain text, and how to export from each source; only its "choose file" opens the picker.
    val drawnAsking = LocalFirstVaultView.current?.importAsked == true
    val asking = remember(c) { mutableStateOf(drawnAsking) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launchOvertakable {
                // Never read past the content's own cap for a CSV (CsvImport.MAX_BYTES).
                val picked = withContext(Dispatchers.IO) { PickedFiles.read(context, uri, CsvImport.MAX_BYTES.toLong()) }
                answer.value = when (picked) {
                    // The content zeroes the bytes once read.
                    is PickedFiles.Picked.Read -> transferSentence(c.importCsv(picked.bytes))
                    is PickedFiles.Picked.TooLarge -> csvTooLarge()
                    PickedFiles.Picked.NotRead -> UiText.ph(Placeholder.ATTACHMENT_NOT_READ).shown()
                }
            }
        }
    }
    if (asking.value) {
        ImportSourceDialog(
            onChoose = {
                asking.value = false
                ExternalExcursion.begin()
                picker.launch(arrayOf("text/csv", "text/comma-separated-values", "text/plain", "application/octet-stream"))
            },
            onCancel = { asking.value = false },
        )
    }
    return remember(c, picker) {
        TransferActions(
            importCsv = { asking.value = true },
            export = { kind -> scope.launchOvertakable { answer.value = transferSentence(c.openExport(kind)) } },
            said = answer,
        )
    }
}

/**
 * The current app's import sheet ("Import passwords (CSV)"), before the file picker: the sources a file may come from,
 * the warning about plain text in error colour, "How do I export from…?" (the shared export steps, closed each time it
 * opens), and "Choose file…" with Cancel.
 */
@Composable
internal fun ImportSourceDialog(onChoose: () -> Unit, onCancel: () -> Unit) {
    AlertDialog(
        onDismissRequest = onCancel,
        confirmButton = { TextButton(onClick = onChoose) { Say(UiText.ph(Placeholder.IMPORT_CHOOSE_FILE)) } },
        dismissButton = { TextButton(onClick = onCancel) { Say(CopyKey.CANCEL) } },
        title = { Say(UiText.ph(Placeholder.IMPORT_CSV)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Say(UiText.ph(Placeholder.IMPORT_SOURCES), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Gap(8)
                Say(UiText.ph(Placeholder.IMPORT_PLAIN_TEXT), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                var helpOpen by remember { mutableStateOf(false) }
                TextButton(onClick = { helpOpen = !helpOpen }) { Say(UiText.ph(if (helpOpen) Placeholder.IMPORT_HELP_HIDE else Placeholder.IMPORT_HELP)) }
                if (helpOpen) {
                    io.silencelen.andvari.core.client.ImportHelp.SOURCES.forEach { s ->
                        Text(s.label, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 6.dp))
                        s.steps.forEachIndexed { i, step -> Text("${i + 1}. $step", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 2.dp)) }
                        s.note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary, modifier = Modifier.padding(vertical = 2.dp)) }
                    }
                }
            }
        },
    )
}

/** The export's count: "1 item in this export" for one, "N items in this export" for every other number, none included. */
internal fun exportCountWords(count: Int): UiText =
    if (count == 1) UiText.ph(Placeholder.EXPORT_COUNT_ONE) else UiText.ph(Placeholder.EXPORT_COUNT, count.toString())

/** The import's own space line: shown while the content's check for a CSV import says it does not fit. */
internal fun importSpaceLine(state: ContentState): UiText? {
    val s = state.space ?: return null
    return if (s.forWhat == io.silencelen.andvari.core.app.content.SpaceFor.CSV_IMPORT && s.verdict == io.silencelen.andvari.core.app.content.SpaceVerdict.NOT_ENOUGH) {
        s.line?.let { UiText.of(it) }
    } else {
        null
    }
}

/**
 * The line for a copy that goes on although, by the sizes its files state, it may not fit: informational, whichever
 * copy it is for (an import, a copy into a vault, a move).
 */
internal fun declaredSpaceLine(state: ContentState): UiText? {
    val s = state.space ?: return null
    return if (s.verdict == io.silencelen.andvari.core.app.content.SpaceVerdict.NOT_ENOUGH_ON_DECLARED_SIZES) s.line?.let { UiText.of(it) } else null
}

/**
 * What a CSV over the content's cap says. The content's own sentence for it (`ImportCopy.TOO_LARGE`) is internal to
 * core, so this is a placeholder naming the cap until the content exposes it.
 */
internal fun csvTooLarge(): String = UiText.ph(Placeholder.IMPORT_TOO_LARGE, sizeText(CsvImport.MAX_BYTES.toLong())).shown()

private fun transferSentence(r: io.silencelen.andvari.core.app.ActionResult): String? = when (r) {
    is io.silencelen.andvari.core.app.ActionResult.Failed -> r.message
    is io.silencelen.andvari.core.app.ActionResult.NotDone -> r.message
    else -> null
}

@Composable
private fun Buckets(buckets: List<ImportBucketView>) {
    buckets.forEach { b ->
        Text(b.title + " (" + b.count + ")", style = MaterialTheme.typography.bodyMedium)
        if (b.names.isNotEmpty()) Text(b.names.joinToString(", "), style = MaterialTheme.typography.bodySmall)
    }
}

/**
 * The import's plan and its run, while the content holds it open ([ContentState.csvImport]), as the current app's
 * import dialog over the vault: its title, the plan (which scrolls), the import (or Try again) and Cancel. Neither
 * Cancel nor Back closes it while the import runs; once it is done, Close.
 */
@Composable
internal fun ImportDialog(c: VaultContent, state: ContentState, v: CsvImportView) {
    val scope = rememberCoroutineScope()
    val canRun = importCanRun(v)
    androidx.compose.material3.AlertDialog(
        onDismissRequest = { if (!v.busy) c.closeImport() },
        title = { Say(UiText.ph(Placeholder.IMPORT_CSV)) },
        text = {
            val plan = rememberScrollState()
            Column(Modifier.verticalScroll(plan)) { ImportView(c, state, v, plan) }
        },
        confirmButton = {
            if (canRun) {
                TextButton(onClick = { scope.launchOvertakable { c.confirmImport() } }, enabled = !v.busy && canSave(state) && v.toImport > 0) { Say(UiText.ph(importRunLabel(v))) }
            } else {
                TextButton(onClick = { c.closeImport() }) { Say(UiText.ph(Placeholder.CLOSE)) }
            }
        },
        dismissButton = if (canRun) ({ TextButton(onClick = { c.closeImport() }, enabled = !v.busy) { Say(CopyKey.CANCEL) } }) else null,
    )
}

/**
 * The import can be run from the dialog: before its first run, and again after a stop the content says a retry can
 * finish without duplicates. Not once it is done, and not after a stop that is not retryable (a refusal, or an import
 * kept on this device to be sent later): running it again there could add the same items twice.
 */
internal fun importCanRun(v: CsvImportView): Boolean = v.done == null && !v.kept && (v.error == null || v.retryable)

/**
 * The import's stop is a failure only where it is not [CsvImportView.kept]: an import kept on this device to be sent
 * later is said in the plain colour (section AX, sixth point), and no second run is offered ([importCanRun]).
 */
internal fun importStopIsFailure(v: CsvImportView): Boolean = !v.kept

/** "Try again" only after a stop; "Import" before the first run. */
internal fun importRunLabel(v: CsvImportView): Placeholder = if (v.error != null) Placeholder.TRY_AGAIN else Placeholder.IMPORT_CONFIRM

/**
 * The plan and its run, inside [ImportDialog]: what is read, into which vault, the counts, and how the run went. [scroll] is
 * that of the column it stands in; null where that does not scroll.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ImportView(c: VaultContent, state: ContentState, v: CsvImportView, scroll: ScrollState? = null) {
    val scope = rememberCoroutineScope()
    Text(v.source, style = MaterialTheme.typography.bodyMedium)
    v.note?.let { Say(UiText.Plain(it), color = MaterialTheme.colorScheme.error) }
    // Each vault is one radio, its row: the button is drawn inside it, so its name is read with it as one stop.
    v.vaultChoices.forEach { choice ->
        Row(Modifier.fillMaxWidth().selectable(selected = v.vaultId == choice.vaultId, enabled = !v.busy, role = Role.RadioButton) { scope.launchOvertakable { c.setImportVault(choice.vaultId) } }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            RadioButton(selected = v.vaultId == choice.vaultId, onClick = null, enabled = !v.busy, modifier = Modifier.minimumInteractiveComponentSize())
            ChoiceLines(vaultChoiceLines(choice), Modifier.weight(1f))
        }
    }
    if (v.vaultChoices.isEmpty()) Text(v.vaultName, style = MaterialTheme.typography.bodyMedium)
    Say(Placeholder.IMPORT_COUNT, v.toImport.toString())
    v.counts.forEach { Say(UiText.Plain(it)) }
    Buckets(v.buckets)
    // Short of space for this import (the content's early check on what this device last heard): its line, under the plan.
    importSpaceLine(state)?.let { Say(it, color = MaterialTheme.colorScheme.error) }
    v.errors.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
    v.progress?.let { Say(Placeholder.IMPORT_PROGRESS, it.done.toString(), it.total.toString()) }
    if (v.error == null && v.done == null) return
    // How the import stopped or ended comes after a press with no change of screen, and under a long plan it comes up below
    // what the dialog shows, where a screen reader is given nothing to read. So the dialog goes to what tells it, once, as it
    // comes: to both lines where they fit, else to where the first one starts, but always as far as the last one's first row.
    // A person who is moving the plan at that moment comes first: the dialog goes there once they let go. Then the lines are
    // drawn anew, and one of them is a polite live region, so it is said where it stands in view.
    val end = remember { BringIntoViewRequester() }
    val last = remember { BringIntoViewRequester() }
    val firstRow = with(LocalDensity.current) { Rect(0f, 0f, 1f, 24.sp.toPx()) }
    // The done line names the vault, so its words change where the vault is renamed: that is no new end.
    var inView by remember(v.error, v.done != null) { mutableStateOf(false) }
    LaunchedEffect(v.error, v.done != null) {
        onceLeftAlone(scroll) {
            end.bringIntoView()
            last.bringIntoView(firstRow)
        }
        inView = true
    }
    val told = Modifier.askLive(if (inView) LiveRegionMode.Polite else null)
    Column(Modifier.bringIntoViewRequester(end)) {
        key(inView) {
            v.error?.let { Say(UiText.Plain(it), color = if (importStopIsFailure(v)) MaterialTheme.colorScheme.error else androidx.compose.ui.graphics.Color.Unspecified, modifier = told) }
            // The done line is said only where no closing line follows it: two lines that come at one moment have no set order.
            v.done?.let { Say(UiText.Plain(it), if (importClosingLine(v) == null) told else Modifier) }
            importClosingLine(v)?.let { Say(UiText.Plain(it), told.bringIntoViewRequester(last)) }
        }
    }
}

/**
 * Runs [go], which takes a dialog's [column] to a line that has just come into it, once nobody is moving the column. A
 * finger on the column can stop that move on its way, and [go] returns then too. So it runs again once the finger is gone,
 * until nothing is left to move. Where the column does not scroll (null), it runs once.
 */
private suspend fun onceLeftAlone(column: ScrollState?, go: suspend () -> Unit) {
    do {
        column?.let { c -> snapshotFlow { c.isScrollInProgress }.first { !it } }
        val from = column?.value
        go()
    } while (column != null && (column.value != from || column.isScrollInProgress))
}

/**
 * The import screen's last line on the done step: when a row of the file that may hold something was not imported
 * ([CsvImportView.skipped] lists it above and [CsvImportView.advisesDelete] is false), the line that says to check those
 * rows before deleting the file; null otherwise.
 */
internal fun importClosingLine(v: CsvImportView): String? =
    if (v.done != null && !v.advisesDelete && v.skipped.isNotEmpty()) CsvImportView.NOT_IMPORTED_CLOSING else null

/**
 * The export screen, while the content holds it open ([ContentState.exporting]). The checks that need no file run
 * before the picker opens ([exportChoosePlace]); the file is made only after the person picked where it goes, and
 * written only into an empty document ([exportToPicked]): a document the person picked that already holds something
 * is left as it is. A CSV holds every password in plain text: the dialog warns first and asks for its own tick, which
 * every opening starts without and a saved file turns off again ([csvPlainTickAfter]).
 */
@Composable
internal fun ExportPanel(c: VaultContent, v: ExportView, copyStopped: Boolean = LocalRestoredStop.current) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var ack by remember(c, v.kind) { mutableStateOf(false) }
    var plainAck by remember(c, v.kind) { mutableStateOf(false) }
    var passphrase by remember(c, v.kind) { mutableStateOf("") }
    var confirm by remember(c, v.kind) { mutableStateOf("") }
    var writing by remember(c, v.kind) { mutableStateOf(false) }
    // The dialog's line for a press that came to nothing: a check stopped it before the picker opened, or no file was made
    // and the content gave no reason.
    var refusedBeforePick by remember(c, v.kind) { mutableStateOf<String?>(null) }
    // How the last export to a picked document ended, for the line that says so. The activity saves it: where the system
    // makes the activity anew, the dialog of the same export still knows it.
    var ended by rememberSaveable(c, v.kind, key = endKey(c, v.kind)) { mutableStateOf<ExportEnd?>(null) }
    // How many ends the dialog had to tell. Each one is told, also where its line has the words of the one before.
    var ends by remember(c, v.kind) { mutableStateOf(0) }

    /**
     * The picker was left, or the export it was opened for is over: one more end to tell. [end] is how the export ended. It is
     * null where the picker was left without a place, which the content's own line tells, and where no file was made and
     * nothing says why, which [line] tells. Null changes nothing where an export before it left a file that may still hold
     * what was written: the line about that file stands until a later export ends with something else to tell.
     */
    fun over(end: ExportEnd?, line: String? = null) {
        if (end != null || ended != ExportEnd.FAILED_NOT_CLEARED) {
            ended = end
            refusedBeforePick = line
        }
        ends++
    }
    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri == null) {
            c.exportNotSaved(false)
            over(null)
            return@rememberLauncherForActivityResult
        }
        writing = true
        scope.launchOvertakable {
            try {
                // The backup passphrase goes as two CharArrays, which the content zeroes on every path; the fields are
                // emptied once it has them, so the screen holds no copy past the file being made.
                val typed = if (v.kind == ExportKind.CSV) {
                    CharArray(0) to CharArray(0)
                } else {
                    val p = passphrase.toCharArray()
                    val k = confirm.toCharArray()
                    passphrase = ""
                    confirm = ""
                    p to k
                }
                // A backup is streamed through the app's own cache folder (what an earlier run left there goes first).
                val places = if (v.kind == ExportKind.BACKUP) {
                    withContext(Dispatchers.IO) { AndroidBackupPlaces(context.cacheDir).also { runCatching { it.sweep() } } }
                } else {
                    null
                }
                val end = exportToPicked(c, v.kind, ack, plainAck, typed.first, typed.second, ResolverPickedDocument(context, uri), places)
                plainAck = csvPlainTickAfter(plainAck, end)
                if (end == ExportEnd.NOT_MADE && !tellsWhyNoneWasMade(c.state.exporting?.error)) over(null, ExportCopy.NOT_SAVED) else over(end)
            } finally {
                writing = false
            }
        }
    }
    // The current app's export is a dialog over the screen it was asked from: its title, what goes into the file, the
    // way out, and the main action, which picks where the file goes. While a file is being made, the way out waits.
    val idle = !v.busy && !writing
    val stop = refusedBeforePick?.let { UiText.Plain(it) }
        ?: ended?.takeIf { v.error != null || it == ExportEnd.FAILED_NOT_CLEARED }?.let { exportEndLine(it, v.kind) }?.let { UiText.ph(it) }
    AlertDialog(
        onDismissRequest = { if (idle) c.closeExport() },
        title = { Say(UiText.ph(if (v.kind == ExportKind.CSV) Placeholder.EXPORT_CSV else Placeholder.EXPORT_BACKUP)) },
        text = {
            val column = rememberScrollState()
            Column(Modifier.verticalScroll(column)) {
                ExportBody(c, v, copyStopped, ack, { ack = it }, plainAck, { plainAck = it },
                    passphrase, { passphrase = it }, confirm, { confirm = it }, writing, stop, ends, column)
            }
        },
        confirmButton = {
            TextButton(enabled = idle && exportPressAllowed(v, ack, plainAck), onClick = {
                refusedBeforePick = exportChoosePlace(v, ack, plainAck, passphrase, confirm) { name ->
                    ExternalExcursion.begin()
                    saver.launch(name)
                }
                if (refusedBeforePick != null) ends++
            }) { Say(UiText.ph(Placeholder.EXPORT_CHOOSE_PLACE)) }
        },
        dismissButton = { TextButton(enabled = idle, onClick = { c.closeExport() }) { Say(CopyKey.CANCEL) } },
    )
}

/**
 * The export dialog's main action. The checks that need no file run first (for a CSV, the plain-text warning's tick
 * [plainAck] is given and the formula cells shown are ticked; the backup passphrase is set, typed the same twice and
 * strong enough), so the picker, which makes the new document, never opens for an export the content would refuse.
 * Their refusal is the content's own line, returned for the dialog to show; nothing launches. Once they pass, the
 * picker opens through [launch] with the file's dated name, and null is returned. While the export is busy nothing
 * launches. The backup asks for no plain-text tick.
 */
internal fun exportChoosePlace(v: ExportView, ack: Boolean, plainAck: Boolean, passphrase: String, confirm: String, launch: (String) -> Unit): String? {
    if (v.busy) return null
    val refusal = when {
        v.kind == ExportKind.CSV -> when {
            !plainAck -> ExportCopy.CSV_PLAIN_TICK_NEEDED
            v.formulaCells.isNotEmpty() && !ack -> ExportCopy.FORMULA_ACK_NEEDED
            else -> null
        }
        passphrase.isEmpty() -> ExportCopy.PASSPHRASE_REQUIRED
        passphrase != confirm -> ExportCopy.PASSPHRASES_DIFFER
        Strength.estimateStrength(passphrase) < Strength.BACKUP_FLOOR -> ExportCopy.PASSPHRASE_WEAK
        else -> null
    }
    if (refusal == null) launch(exportSuggestedName(v.kind, LocalDate.now()))
    return refusal
}

/**
 * The main action can be pressed only once every tick the dialog shows is ticked: for a CSV, the plain-text warning's
 * tick [plainAck], and the formula tick [ack] where formula cells are shown. The backup shows neither. [exportChoosePlace]
 * and the content still refuse behind it.
 */
internal fun exportPressAllowed(v: ExportView, ack: Boolean, plainAck: Boolean): Boolean =
    v.kind != ExportKind.CSV || (plainAck && (v.formulaCells.isEmpty() || ack))

/** The plain-text tick once an export that started with it at [before] ended as [end]: a saved file asks again. */
internal fun csvPlainTickAfter(before: Boolean, end: ExportEnd): Boolean = before && end != ExportEnd.SAVED

/** The name the picker suggests: the file's own dated name, so an earlier export is not the place offered by default. */
internal fun exportSuggestedName(kind: ExportKind, day: LocalDate): String =
    if (kind == ExportKind.CSV) "andvari-export-$day.csv" else "andvari-backup-$day.andvari"

/** How an export into the document the person picked ended. */
internal enum class ExportEnd {
    /** Written once, read back the same, and kept. */
    SAVED,

    /** The content made no file: the screen says why, or only that nothing was saved. A picked document still empty goes. */
    NOT_MADE,

    /** The document could not be opened for writing, or what it holds could not be read: nothing was written. */
    NOT_OPENED,

    /** The document already holds something: nothing is written into it, and it is left as it was. */
    PICKED_NOT_EMPTY,

    /** The write did not finish, or read back different: the new document was emptied and removed. */
    FAILED_REMOVED,

    /** As [FAILED_REMOVED], but the document is known to be still there: it is left emptied. */
    FAILED_LEFT_EMPTY,

    /** As [FAILED_REMOVED], but whether the emptied document was removed cannot be told. */
    FAILED_REMOVAL_UNKNOWN,

    /** The write did not finish, and the new document could not be emptied: it may still hold part of the file. */
    FAILED_NOT_CLEARED,
}

/** Tells this process from an earlier one, whose saved state the system can hand to this one. */
private val thisProcess = java.util.UUID.randomUUID()

/**
 * The name under which the activity saves how an export of [kind] from [c] ended. An activity made anew finds it by that
 * name as long as [c] is the content that is open. A later process, another content and the other kind of export each have
 * a name of their own.
 */
private fun endKey(c: VaultContent, kind: ExportKind): String = "how the export ended: $kind, ${System.identityHashCode(c)}, $thisProcess"

/**
 * The dialog's line for [end] of a [kind] export where it is not the content's own; null where the content's line is
 * the one.
 */
internal fun exportEndLine(end: ExportEnd, kind: ExportKind): Placeholder? = when (end) {
    ExportEnd.PICKED_NOT_EMPTY -> Placeholder.EXPORT_PICKED_NOT_EMPTY
    ExportEnd.FAILED_REMOVED -> Placeholder.EXPORT_NEW_FILE_FAILED_REMOVED
    ExportEnd.FAILED_LEFT_EMPTY -> Placeholder.EXPORT_NEW_FILE_FAILED_LEFT_EMPTY
    ExportEnd.FAILED_REMOVAL_UNKNOWN -> Placeholder.EXPORT_NEW_FILE_FAILED_REMOVAL_UNKNOWN
    ExportEnd.FAILED_NOT_CLEARED ->
        if (kind == ExportKind.CSV) Placeholder.EXPORT_NEW_FILE_FAILED_NOT_CLEARED_CSV else Placeholder.EXPORT_NEW_FILE_FAILED_NOT_CLEARED
    ExportEnd.SAVED, ExportEnd.NOT_MADE, ExportEnd.NOT_OPENED -> null
}

/**
 * Whether the content's line [error] says why it made no file. Its two lines about writing never do: they come only after a
 * file was made or the picker was left, so one that stands here is about an earlier export.
 */
private fun tellsWhyNoneWasMade(error: String?): Boolean = error != null && error != ExportCopy.WRITE_FAILED && error != ExportCopy.READ_BACK_FAILED

/**
 * Everything the export does once the person picked [doc]: the content makes the file (every check first), then it is
 * written only into an empty document, once, read back and compared, and its bytes zeroed, off the main thread and
 * finished even if the screen goes meanwhile. A document that already holds something is never opened for writing and
 * never removed. Only a document that holds nothing may be removed: the picker's new one, when the content made no
 * file, or after a write that did not finish (emptied first). A CSV is made only with the plain-text tick [plainAck]
 * as the dialog holds it, besides the formula tick [ack]. [p] and [k], the backup passphrase typed twice, are zeroed
 * on every path.
 */
internal suspend fun exportToPicked(
    c: VaultContent, kind: ExportKind, ack: Boolean, plainAck: Boolean, p: CharArray, k: CharArray, doc: PickedDocument,
    /** Where a backup is streamed ([backupToPicked]); null: made in memory, as a stand-in content makes it. */
    places: io.silencelen.andvari.core.client.BackupPlaces? = null,
): ExportEnd {
    if (kind == ExportKind.BACKUP && places != null) return backupToPicked(c, p, k, doc, places)
    // The content is made on the content's own thread, as every content call is; a backup's heavy work (key derivation,
    // encryption, its own check) already runs on the content's Default dispatcher.
    val file = if (kind == ExportKind.CSV) {
        p.fill(0.toChar())
        k.fill(0.toChar())
        c.csvFile(ack, plainAck)
    } else {
        c.backupFileChars(p, k)
    }
    if (file == null) {
        // Nothing to write (the screen says why); a document that is still empty is the picker's new one, and goes.
        withContext(Dispatchers.IO) { runCatching { doc.removeIfStillEmpty() } }
        return ExportEnd.NOT_MADE
    }
    val (end, name) = withContext(NonCancellable + Dispatchers.IO) {
        try {
            val e = when (runCatching { doc.holdsBytes() }.getOrNull()) {
                null -> ExportEnd.NOT_OPENED
                true -> ExportEnd.PICKED_NOT_EMPTY
                false -> {
                    var cleanUp = ExportEnd.FAILED_NOT_CLEARED
                    when (writeAndCheck(
                        open = { doc.openForWriting("wt") },
                        readBack = { doc.openForReading() },
                        delete = { cleanUp = emptyAndRemove(doc) },
                        bytes = file.bytes,
                    )) {
                        ExportWrite.SAVED -> ExportEnd.SAVED
                        ExportWrite.NOT_OPENED -> ExportEnd.NOT_OPENED
                        ExportWrite.NOT_WRITTEN, ExportWrite.DIFFERS -> cleanUp
                    }
                }
            }
            e to (if (e == ExportEnd.SAVED) runCatching { doc.name() }.getOrNull() else null)
        } finally {
            file.bytes.fill(0)
        }
    }
    return ended(c, end, name ?: file.fileName)
}

/** Tells the content how an export into the picked document ended, [name] being the file's; [end] back. */
private fun ended(c: VaultContent, end: ExportEnd, name: String): ExportEnd {
    when (end) {
        // The picker does not say which folder it was; the content's sentence names the file only.
        ExportEnd.SAVED -> c.exportSaved(name, "")
        // The content's own line then says that the file was removed. Only at this end is that known.
        ExportEnd.FAILED_REMOVED -> c.exportNotSaved(true)
        ExportEnd.FAILED_LEFT_EMPTY, ExportEnd.FAILED_REMOVAL_UNKNOWN, ExportEnd.FAILED_NOT_CLEARED,
        ExportEnd.NOT_MADE, ExportEnd.NOT_OPENED, ExportEnd.PICKED_NOT_EMPTY -> c.exportNotSaved(false)
    }
    return end
}

/**
 * [exportToPicked]'s backup, streamed: the content writes the backup into a file of the app's own cache and checks it
 * there, every file part against the file as fetched ([VaultContent.backupInto]); then, as for any export, it is
 * written only into an empty document, once, in runs, read back and compared run by run ([writeAndCheckFrom]), and a
 * write that did not finish empties and removes the new document. The cache file is deleted on every path. [p] and [k]
 * are zeroed by the content.
 */
private suspend fun backupToPicked(c: VaultContent, p: CharArray, k: CharArray, doc: PickedDocument, places: io.silencelen.andvari.core.client.BackupPlaces): ExportEnd {
    val made = c.backupInto(p, k, places)
    if (made == null) {
        // Nothing to write (the screen says why); a document that is still empty is the picker's new one, and goes.
        withContext(Dispatchers.IO) { runCatching { doc.removeIfStillEmpty() } }
        return ExportEnd.NOT_MADE
    }
    val (end, name) = withContext(NonCancellable + Dispatchers.IO) {
        try {
            val e = when (runCatching { doc.holdsBytes() }.getOrNull()) {
                null -> ExportEnd.NOT_OPENED
                true -> ExportEnd.PICKED_NOT_EMPTY
                false -> {
                    val source = runCatching { made.source() }.getOrNull()
                    if (source == null) {
                        ExportEnd.NOT_OPENED
                    } else {
                        var cleanUp = ExportEnd.FAILED_NOT_CLEARED
                        when (writeAndCheckFrom(
                            open = { doc.openForWriting("wt") },
                            readBack = { doc.openForReading() },
                            delete = { cleanUp = emptyAndRemove(doc) },
                            source = source,
                        )) {
                            ExportWrite.SAVED -> ExportEnd.SAVED
                            ExportWrite.NOT_OPENED -> ExportEnd.NOT_OPENED
                            ExportWrite.NOT_WRITTEN, ExportWrite.DIFFERS -> cleanUp
                        }
                    }
                }
            }
            e to (if (e == ExportEnd.SAVED) runCatching { doc.name() }.getOrNull() else null)
        } finally {
            made.delete()
        }
    }
    return ended(c, end, name ?: exportSuggestedName(ExportKind.BACKUP, LocalDate.now()))
}

/**
 * Empty a document whose write did not finish, then remove it if it now holds nothing, and say how that ended: not
 * cleared unless it is known to hold nothing; once emptied, removed, known still there, or not known.
 */
private fun emptyAndRemove(doc: PickedDocument): ExportEnd {
    val opened = runCatching { doc.openForWriting("wt")?.use { true } ?: false }.getOrDefault(false)
    if (!opened || runCatching { doc.holdsBytes() }.getOrNull() != false) return ExportEnd.FAILED_NOT_CLEARED
    if (runCatching { doc.removeIfStillEmpty() }.getOrDefault(false)) return ExportEnd.FAILED_REMOVED
    return when (runCatching { doc.stillThere() }.getOrNull()) {
        true -> ExportEnd.FAILED_LEFT_EMPTY
        false -> ExportEnd.FAILED_REMOVED
        null -> ExportEnd.FAILED_REMOVAL_UNKNOWN
    }
}

/**
 * What an export's vault line draws, in order: the vault's name and its count, then, on the line under it, who owns the
 * vault, as every vault choice draws it ([vaultOwnerLine]), so a vault another person named like one of the person's own
 * still reads as theirs before its items go into a file.
 */
internal fun exportVaultLines(v: ExportVaultView): List<String> = listOfNotNull(v.name + " (" + v.itemCount + ")", vaultOwnerLine(v.owner))

/** What the export dialog shows: the vaults and their counts, the warnings, and the CSV's or the backup's own fields. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ExportBody(
    c: VaultContent,
    v: ExportView,
    /** The copy is stopped at a jump of the server's counter ([backupFilesTickShown]). */
    copyStopped: Boolean,
    ack: Boolean,
    onAck: (Boolean) -> Unit,
    /** The plain-text warning's tick, the dialog's own; a CSV only. */
    plainAck: Boolean,
    onPlainAck: (Boolean) -> Unit,
    passphrase: String,
    onPassphrase: (String) -> Unit,
    confirm: String,
    onConfirm: (String) -> Unit,
    writing: Boolean,
    /** The dialog's own line for how the export stopped, said in place of the content's; null: the content's. */
    stop: UiText? = null,
    /** How many ends there were to tell; the last one is told by [stop] or by the content's line. */
    ends: Int,
    /** The scroll of the column the body stands in. */
    column: ScrollState,
) {
    v.offlineNote?.let { Say(UiText.Plain(it)) }
    // Each tick below is its whole row, the box drawn inside it, so its words (the vault's name and its owner's line) are
    // read with it as one stop.
    v.vaults.forEach { vault ->
        val enabled = !vault.personal && !v.busy
        Row(Modifier.fillMaxWidth().toggleable(value = vault.included, enabled = enabled, role = Role.Checkbox, onValueChange = { c.setExportVault(vault.vaultId, it) }).padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = vault.included, onCheckedChange = null, enabled = enabled, modifier = Modifier.minimumInteractiveComponentSize())
            ChoiceLines(exportVaultLines(vault), Modifier.weight(1f))
        }
    }
    Say(exportCountWords(v.count))
    Buckets(v.warnings)
    if (v.kind == ExportKind.CSV && v.formulaCells.isNotEmpty()) {
        v.formulaCells.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
        Row(Modifier.fillMaxWidth().toggleable(value = ack, role = Role.Checkbox, onValueChange = onAck), verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = ack, onCheckedChange = null, modifier = Modifier.minimumInteractiveComponentSize())
            Text(ExportCopy.FORMULA_ACK)
        }
    }
    if (v.kind == ExportKind.CSV) {
        // Every password goes in plain text: the warning, then its own tick, above the main action. The warning is its
        // own paragraph, 8 dp under what comes before it, in plain ink.
        Say(UiText.Plain(ExportCopy.CSV_PLAIN_WARNING), Modifier.padding(top = 8.dp), color = MaterialTheme.colorScheme.onSurface)
        Row(Modifier.fillMaxWidth().toggleable(value = plainAck, role = Role.Checkbox, onValueChange = onPlainAck), verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = plainAck, onCheckedChange = null, modifier = Modifier.minimumInteractiveComponentSize())
            Text(ExportCopy.CSV_PLAIN_TICK)
        }
    }
    if (v.kind == ExportKind.BACKUP) {
        if (backupFilesTickShown(v, copyStopped)) {
            Row(Modifier.fillMaxWidth().toggleable(value = v.includeAttachments, enabled = !v.busy, role = Role.Checkbox, onValueChange = { c.setExportAttachments(it) }), verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = v.includeAttachments, onCheckedChange = null, enabled = !v.busy, modifier = Modifier.minimumInteractiveComponentSize())
                // Every file goes in (the backup is streamed, with no total): the size is every file's, none left out for it.
                Say(Placeholder.EXPORT_FILES, sizeText(v.attachmentBytesAll))
            }
        }
        SecretField(UiText.ph(Placeholder.EXPORT_PASSPHRASE).shown(), passphrase) { onPassphrase(it) }
        SecretField(UiText.ph(Placeholder.EXPORT_PASSPHRASE_AGAIN).shown(), confirm) { onConfirm(it) }
    }
    // How the export stopped or ended comes after a press with no change of screen. Its line is the last one of a
    // column that scrolls, so it can come up below what the dialog shows, where a screen reader is given nothing to
    // read. So at each end the dialog goes to the line, once nobody is moving the column, and then draws it anew as a
    // polite live region: it is said where it stands in view. After the picker, an end often comes before this window
    // is in front again, and a screen reader reads the change of window over it. The line then waits until the window
    // has been in front for a second, and the dialog goes to it once more: the keyboard may have come up by then.
    val words = stop?.shown() ?: v.error ?: v.done
    val place = remember { BringIntoViewRequester() }
    val window = LocalWindowInfo.current
    // Read below as it is by then: a wait for the window can last until the next file is being made.
    val working by rememberUpdatedState(v.busy || writing)
    // Whether the line may be said. It holds for this end and these words: once the next file is being made, or other
    // words stand here with no new end, the line is no live region.
    var said by remember(ends, working, words) { mutableStateOf(false) }
    LaunchedEffect(ends, words != null) {
        do {
            val inFront = window.isWindowFocused
            onceLeftAlone(column) { if (words != null && !working) place.bringIntoView() }
            if (words == null || working) return@LaunchedEffect
            if (!inFront) {
                snapshotFlow { window.isWindowFocused }.first { it }
                delay(1_000L)
            }
        } while (!inFront)
        said = true
    }
    val told = Modifier.bringIntoViewRequester(place).askLive(if (said) LiveRegionMode.Polite else null)
    key(said) {
        (stop ?: v.error?.let { UiText.Plain(it) })?.let { Say(it, told, color = MaterialTheme.colorScheme.error) }
        // The line of a file saved before can still stand under why a later one was not: it is not said beside that.
        v.done?.let { Say(UiText.Plain(it), if (stop == null && v.error == null) told else Modifier) }
    }
    if (v.busy || writing) Say(Placeholder.WORKING)
}

/**
 * The open account's copy is stopped at a jump of the server's change counter ([restoredStopHolds]), for the backup
 * screen wherever it opens; provided around the signed-in screens, false everywhere else.
 */
internal val LocalRestoredStop = androidx.compose.runtime.staticCompositionLocalOf { false }

/** The account's copy is stopped at a jump of the server's change counter: the shared code hands its lines. */
internal fun restoredStopHolds(account: io.silencelen.andvari.core.app.AccountSnapshot): Boolean = account.restoredStop.isNotEmpty()

/**
 * The backup's tick for attached files, and the names left out under it, are drawn: for a backup, unless the copy is
 * stopped at a jump of the server's counter, which fetches no file from its server. The export starts with the tick off,
 * so a tick that is not drawn leaves every file out. A forked or offline copy keeps the tick.
 */
internal fun backupFilesTickShown(v: ExportView, copyStopped: Boolean): Boolean = v.kind == ExportKind.BACKUP && !copyStopped

/** What writing an export file came to. */
internal enum class ExportWrite {
    /** The place could not be opened for writing; nothing was written. */
    NOT_OPENED,

    /** The write failed; the caller's clean-up ran. */
    NOT_WRITTEN,

    /** It was written but did not read back the same (or could not be read back); the caller's clean-up ran. */
    DIFFERS,

    /** Written once and read back the same. */
    SAVED,
}

/**
 * [writeAndCheck] from a file, for a streamed backup: [source] (ciphertext only) is written once through [open] in runs
 * of 1 MiB, read back through [readBack] and compared run by run (never more than its length plus one byte); [delete]
 * cleans up after a write or a comparison that failed. Blocking: call it off the main thread.
 */
internal fun writeAndCheckFrom(open: () -> OutputStream?, readBack: () -> InputStream?, delete: () -> Unit, source: io.silencelen.andvari.core.client.BackupSource): ExportWrite {
    val out = runCatching { open() }.getOrNull() ?: return ExportWrite.NOT_OPENED
    val wrote = runCatching {
        out.use { o ->
            var at = 0L
            while (at < source.size) {
                val n = minOf(source.size - at, COPY_RUN.toLong()).toInt()
                o.write(source.read(at, n))
                at += n
            }
        }
    }
    if (wrote.isFailure) {
        delete()
        return ExportWrite.NOT_WRITTEN
    }
    val same = runCatching { readBack()?.use { sameAs(it, source) } ?: false }.getOrDefault(false)
    if (!same) {
        delete()
        return ExportWrite.DIFFERS
    }
    return ExportWrite.SAVED
}

/** Whether [input] holds exactly [source]'s bytes: compared run by run, never read past [source]'s length plus one byte. */
private fun sameAs(input: InputStream, source: io.silencelen.andvari.core.client.BackupSource): Boolean {
    val buf = ByteArray(COPY_RUN)
    var at = 0L
    while (at < source.size) {
        val n = minOf(source.size - at, COPY_RUN.toLong()).toInt()
        var got = 0
        while (got < n) {
            val r = input.read(buf, got, n - got)
            if (r < 0) return false
            got += r
        }
        val want = source.read(at, n)
        for (i in 0 until n) if (buf[i] != want[i]) return false
        at += n
    }
    return input.read() == -1
}

/** The run in which a streamed backup is copied into the picked document and compared. */
private const val COPY_RUN = 1024 * 1024

/**
 * Write [bytes] once through [open], read them back through [readBack] (never more than their own length plus one)
 * and compare; [delete] cleans up after a write or a comparison that failed (the export writes only into an empty
 * document, and its clean-up empties that document and removes it only once it holds nothing). Blocking: call it off
 * the main thread.
 * The read-back copy is zeroed; [bytes] are the caller's to zero.
 */
internal fun writeAndCheck(open: () -> OutputStream?, readBack: () -> InputStream?, delete: () -> Unit, bytes: ByteArray): ExportWrite {
    val out = runCatching { open() }.getOrNull() ?: return ExportWrite.NOT_OPENED
    if (runCatching { out.use { it.write(bytes) } }.isFailure) {
        delete()
        return ExportWrite.NOT_WRITTEN
    }
    val back = runCatching { readBack()?.use { PickedFiles.readAtMost(it, bytes.size) } }.getOrNull()
    val same = back != null && back.contentEquals(bytes)
    back?.fill(0)
    if (!same) {
        delete()
        return ExportWrite.DIFFERS
    }
    return ExportWrite.SAVED
}
