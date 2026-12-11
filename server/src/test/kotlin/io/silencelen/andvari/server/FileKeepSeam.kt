package io.silencelen.andvari.server

/**
 * The one place where the file keeping tests meet the server's own names. The tests in `FileKeep*Test.kt` and the
 * support in `FileKeepWorld.kt` call only what is here and the existing test kit, so a server change that renames a
 * job or a setting changes this file alone.
 *
 * Rules for this file: replace only the body of an entry, and keep what its comment says the entry MEANS. An entry
 * never filters, retries or repairs anything. Changing what an entry means needs a written security review.
 */
internal object FileKeepSeam {
    /**
     * Run the hourly file sweep once, now (spec 02 section 6): the job that removes the attachment rows and files
     * nothing keeps any more. It must be the very job the server schedules every hour, not a test copy.
     */
    fun sweepFiles(s: Services) {
        s.attachments.sweepOrphans()
    }

    /**
     * The grace a file keeps: one day after its release (the moment nothing stored names it any more), or one day after
     * its upload for a file no item ever named. The tests assert it is one day.
     */
    fun graceMs(s: Services): Long = s.attachments.orphanTtlMs

    /**
     * The janitor's cleanup of item tombstones at [nowMs]: the whole daily sweep, whose "item tombstones" step removes
     * tombstones older than [tombstoneRetentionMs]. It must be the job the server schedules, not a test copy.
     */
    fun cleanTombstones(s: Services, nowMs: Long) {
        s.janitor.sweep(nowMs)
    }

    /** How long an item tombstone is kept before the janitor's cleanup removes it (30 days). */
    val tombstoneRetentionMs: Long = Janitor.ITEM_TOMBSTONE_RETENTION_MS

    /** The janitor's purge of the vaults whose grace ended, at [nowMs]: the number of vaults it purged. */
    fun purgeDueVaults(s: Services, nowMs: Long): Long = s.janitor.purgeDueVaults(nowMs)

    /** How many earlier versions of one item the server keeps (10); the next put evicts the oldest. */
    val versionsKept: Int = Items.VERSIONS_KEPT

    /**
     * PLACEHOLDER. The name the server passes to `Services.raceHook` in the file sweep, once per file it removes, right
     * before that file leaves the disk (after the decision that it goes, on the same thread, in the same lock state as
     * the removal itself). It must become the name the change adds there. No server code passes this name today.
     */
    const val fileRemovalRacePoint: String = AttachmentStore.FILE_REMOVAL_POINT
}
