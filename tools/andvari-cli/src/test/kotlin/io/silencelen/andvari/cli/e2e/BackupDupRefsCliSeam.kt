package io.silencelen.andvari.cli.e2e

import io.silencelen.andvari.core.client.restore.RestorePreview
import io.silencelen.andvari.core.client.restore.RestoreResult

/*
 * THE TEST SEAM of a restore that keeps the rest of a file (the tool's tests): the ONE file of these tests that names an
 * API before it exists.
 *
 * Every entry marked PLACEHOLDER is a guess at an API the change adds. Whoever builds it replaces the RIGHT-HAND SIDE of a
 * placeholder with the real call and changes nothing else, in this file or any other. Each entry says what it must MEAN;
 * a real API that cannot keep that meaning is a question for a written security review, not an edit.
 *
 * Rules for the mappings below (they are part of the tests):
 * - The mapping hands the product's own list on as it is: nothing is added, dropped, merged, de-duplicated or sorted
 *   here, and no reason is worked out here from anything but the product's own reason for that entry.
 * - Each product reason maps to exactly ONE reason below. A product reason with no counterpart here is a question for
 *   a written security review, not a new entry.
 * - Never catch `Exception` or `Throwable` here.
 */

/** Why a restore left one attached file's entry (or reference) out while it restored the rest of the file. */
enum class FileLeftOutReason {
    /** The file names the same (item, file) pair more than once: the extra entry is left out (or every one of them). */
    DUPLICATE,

    /** One file id is carried under items of two vaults: the entries and references involved are left out, under both. */
    OTHER_VAULT,

    /** An entry under an item whose document does not name that file. */
    NOT_NAMED_BY_ITEM,

    /** An entry naming no part of the file (a part number below 1). */
    NO_SECTION,

    /** A part that does not open (its bytes damaged) or does not hold the size its entry names. */
    UNREADABLE_SECTION,

    /** A part the file does not hold: the file was cut short. */
    SECTION_MISSING,
}

/**
 * One attached file a restore left out, as its result names it: the item's id as the FILE gives it (never the new id),
 * the file's name as the entry or document gives it, or the part number of the entry (either may be null where the
 * product names the other), and why. Several entries for one item and file are allowed (one per entry left out).
 */
data class FileLeftOut(val itemId: String, val fileName: String?, val section: Int?, val reason: FileLeftOutReason)

object BackupDupRefsCliSeam {
    /**
     * PLACEHOLDER R1: what a restore's preview names as left out of [preview]'s file, file by file, before anything is
     * sent: every entry or reference it will leave out, with its reason. Today the preview counts only
     * ([io.silencelen.andvari.core.client.restore.RestoreLeftOut]) and names nothing.
     */
    fun leftOutFiles(preview: RestorePreview): List<FileLeftOut> = preview.filesLeftOut.map(::named)

    /**
     * PLACEHOLDER R2: what a finished run ([RestoreResult.Done]) names as left out, file by file, for the vaults it ran:
     * the same list as the preview's for those vaults, and, for a part found unreadable during the run, that part too.
     */
    fun leftOutFiles(done: RestoreResult.Done): List<FileLeftOut> = done.filesLeftOut.map(::named)

    private fun named(l: io.silencelen.andvari.core.client.restore.RestoreFileLeftOut): FileLeftOut = FileLeftOut(
        l.itemId, l.fileName, l.section,
        when (l.reason) {
            io.silencelen.andvari.core.client.restore.RestoreFileLeftOutReason.DUPLICATE -> FileLeftOutReason.DUPLICATE
            io.silencelen.andvari.core.client.restore.RestoreFileLeftOutReason.OTHER_VAULT -> FileLeftOutReason.OTHER_VAULT
            io.silencelen.andvari.core.client.restore.RestoreFileLeftOutReason.NOT_NAMED_BY_ITEM -> FileLeftOutReason.NOT_NAMED_BY_ITEM
            io.silencelen.andvari.core.client.restore.RestoreFileLeftOutReason.NO_SECTION -> FileLeftOutReason.NO_SECTION
            io.silencelen.andvari.core.client.restore.RestoreFileLeftOutReason.UNREADABLE_SECTION -> FileLeftOutReason.UNREADABLE_SECTION
            io.silencelen.andvari.core.client.restore.RestoreFileLeftOutReason.SECTION_MISSING -> FileLeftOutReason.SECTION_MISSING
        },
    )
}
