package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ExportFile
import io.silencelen.andvari.core.client.ExportPlanner
import io.silencelen.andvari.core.client.VaultItem
import io.silencelen.andvari.core.client.restore.BackupRestore
import io.silencelen.andvari.core.client.restore.RestoreOpening
import io.silencelen.andvari.core.crypto.CryptoProvider

/*
 * THE TEST SEAM of the backup writers' file references (core): the ONE file of these tests that names an API before it
 * exists.
 *
 * Every entry marked PLACEHOLDER is a guess at an API the change adds. Whoever builds it replaces the RIGHT-HAND SIDE of a
 * placeholder with the real call and changes nothing else, in this file or any other. Each entry says what it must MEAN;
 * a real API that cannot keep that meaning is a question for a written security review, not an edit. Entries marked
 * EXISTS TODAY name an API that exists at the commit the tests were written against.
 *
 * Rules for the mappings below (they are part of the tests):
 * - Nothing here may drop, merge, de-duplicate, sort or re-check a reference, an entry or a name: the mapping hands the
 *   product's own answer on as it is. What is left out and why is the product's decision, and that is what is tested.
 * - Never catch `Exception` or `Throwable` here: an unexpected exception must reach the test and fail it.
 */

/** Why a backup writer left one reference of an item out of the file. */
enum class WriterLeftOutReason {
    /**
     * The item's document names a file that the server binds to an item of ANOTHER vault (the served row of this item
     * does not list it): the file is never fetched for this item and never written under it.
     */
    OTHER_VAULT,

    /** The item's document names one file more than once: the file is written once, the extra reference is not. */
    DUPLICATE,
}

/** One reference a writer left out, as its result names it: the item's id, the file's name as the document gives it, why. */
data class WriterLeftOut(val itemId: String, val fileName: String, val reason: WriterLeftOutReason)

/**
 * What a plan of the attached files holds: each (item id, file id) it takes, in order; the names it leaves out for the
 * 64 MiB cap; and the references it leaves out by name for another reason ([leftOut]).
 */
class PlannedFiles(val pairs: List<Pair<String, String>>, val overCap: List<String>, val leftOut: List<WriterLeftOut>)

object BackupDupRefsTestSeam {
    /**
     * EXISTS TODAY: the restore's own acceptance of a file, as every app and the tool open one for a restore
     * ([BackupRestore.open]): null when it opens for a restore, otherwise the code it is refused with.
     */
    fun restoreRefusal(crypto: CryptoProvider, passphrase: String, bytes: ByteArray): String? =
        when (val o = BackupRestore.open(crypto, passphrase, bytes)) {
            is RestoreOpening.Opened -> null
            is RestoreOpening.NotOpened -> o.code
            RestoreOpening.IdRefused -> "id_refused"
        }

    /**
     * PLACEHOLDER W1: the shared planner of a backup's attached files ([ExportPlanner.planAttachments]) over [items] in
     * export order, where [bound] gives, per item id, the file ids the server binds to that item (the `attachmentIds` of
     * the item's served row; an item missing from the map has none). The plan takes each (item, file) at most once, and a
     * file only under an item it is bound to; a reference it does not take for either reason is in [PlannedFiles.leftOut]
     * with its reason, and counts nothing against the 64 MiB cap.
     *
     * Today's planner takes no bound lists: [bound] is ignored, and nothing is named.
     */
    fun plan(items: List<VaultItem>, bound: Map<String, List<String>>): PlannedFiles {
        val p = ExportPlanner.planAttachments(items) { id -> bound[id].orEmpty().toSet() }
        return PlannedFiles(p.included.map { it.item.itemId to it.ref.id }, p.overCap, p.leftOut.map(::named))
    }

    /**
     * PLACEHOLDER W2: what the writer of a backup file NAMES as left out, for the file [file] it just handed over from
     * [content] (the made file's own record of it, or the export state's, whichever the product makes the one place;
     * [crypto] and [passphrase] open the file if the product keeps the names in it). One entry per reference left out,
     * with the item's id, the file's name and the reason. Today no writer names either kind.
     */
    @Suppress("UNUSED_PARAMETER")
    fun writerLeftOut(content: EngineVaultContent, file: ExportFile, crypto: CryptoProvider, passphrase: String): List<WriterLeftOut> = file.leftOut.map(::named)

    private fun named(l: io.silencelen.andvari.core.client.PlanLeftOut): WriterLeftOut = WriterLeftOut(
        l.itemId, l.fileName,
        when (l.reason) {
            io.silencelen.andvari.core.client.PlanLeftOutReason.OTHER_VAULT -> WriterLeftOutReason.OTHER_VAULT
            io.silencelen.andvari.core.client.PlanLeftOutReason.DUPLICATE -> WriterLeftOutReason.DUPLICATE
        },
    )

    /**
     * PLACEHOLDER W3 (the source guard): the call by which a backup writer runs the RESTORE's own acceptance check on the
     * file it made, before it says the file was saved. Today the restore's check is reached only through
     * `BackupRestore.open(`; if the product exposes the arrangement check alone, its name is added here.
     */
    val ACCEPTANCE_CALL = Regex("""\bBackupRestore\s*\.\s*(open|arrangementProblem)\s*\(""")
}
