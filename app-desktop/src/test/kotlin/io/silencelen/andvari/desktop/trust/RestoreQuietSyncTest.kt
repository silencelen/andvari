package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.content.VaultSyncState
import io.silencelen.andvari.core.model.wire.WireErrors
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * After a restore that stored items, the desktop's open vault syncs once, quietly, so that its list shows them at once.
 * Three conditions on that sync:
 * 1. It is the vault's own sync nobody asked for ([VaultContent.syncQuietly], as a timer's or the event bell's), never
 *    the person's Sync now, and it reaches the server as any sync does.
 * 2. A quiet sync that fails or that the server refuses leaves the restore's end as it was: the same result, the same
 *    words on the page, nothing thrown; and it drops nothing: every item the run stored stays on the server and in this
 *    device's queue as it was, and the next sync lists them all.
 * 3. It runs once per restore, whether it passes or fails, and not again afterwards.
 *
 * Bed: [RestoreTestKit] (the real engine and restore over this computer's real stores, the test server with an item
 * plane). The open vault is handed to the restore through [Watched], which counts its syncs and passes each one on.
 */
internal class RestoreQuietSyncTest : RestoreTestKit() {
    /**
     * The open vault [inner], every call passed on as it is; [quiet] and [asked] count the syncs nobody asked for and the
     * person's own. While a quiet sync runs, [during] has been called and [after] is called once it returned. What the
     * restore's page showed when the sync began ([atSync]) and the items waiting to be sent then ([queuedAtSync]) are kept.
     */
    private class Watched(val inner: VaultContent) : VaultContent by inner {
        var quiet = 0
        var asked = 0
        val answers = ArrayList<ActionResult>()
        var during: () -> Unit = {}
        var after: () -> Unit = {}
        var flow: RestoreFlow? = null
        var atSync: RestoreFlow.View? = null
        var queuedAtSync: Int? = null

        override suspend fun syncQuietly(): ActionResult {
            quiet++
            atSync = flow?.views?.value
            queuedAtSync = inner.state.queued
            during()
            try {
                return inner.syncQuietly().also { answers += it }
            } finally {
                after()
            }
        }

        override suspend fun refresh(): ActionResult {
            asked++
            return inner.refresh()
        }
    }

    /** What one restore of [bytes] came to, through [c], and what it threw (null: nothing). */
    private class Ended(val f: RestoreFlow, val thrown: Throwable?)

    private fun restore(w: World, c: Watched, bytes: ByteArray): Ended {
        val f = RestoreFlow(w.api.restores, c, "family.andvari", bytes)
        c.flow = f
        open(f)
        assertEquals(RestoreFlow.Stage.PREVIEW, f.views.value.stage, "the file opens: ${f.views.value.said?.shown()}")
        return Ended(f, caught { f.confirm() })
    }

    private fun names(c: Watched) = c.inner.state.items.map { it.name }.sorted()

    @Test
    fun theQuietSyncIsTheVaultsOwnSyncNobodyAskedFor_andTheOpenListShowsWhatTheRestoreStored() {
        val w = world("quiet-path")
        val c = Watched(assertNotNull(w.m.content.value, "the vault is open"))
        val bytes = backup(3, familyItems = 0)
        assertEquals(emptyList(), names(c), "nothing is listed before the restore")
        val noticeBefore = c.inner.state.notice
        val e = restore(w, c, bytes)
        assertNull(e.thrown)
        assertEquals(1, c.quiet, "one sync nobody asked for: the vault's syncQuietly, which a timer or the event bell runs")
        assertEquals(0, c.asked, "never the person's Sync now, whose notice says it synced")
        assertEquals(listOf<ActionResult>(ActionResult.Ok), c.answers, "the vault's own sync reached the server and finished")
        assertEquals(RestoreFlow.Stage.ENDED, e.f.views.value.stage)
        assertEquals(3, assertNotNull(e.f.views.value.done).stored)
        assertEquals(VaultSyncState.SYNCED, c.inner.state.sync)
        assertEquals(listOf("A", "Item 2", "Item 3"), names(c), "the open list shows what the restore stored, at once")
        assertFalse(c.inner.state.syncing, "no sync is left running")
        assertFalse(c.inner.state.busy, "no busy state")
        assertEquals(noticeBefore, c.inner.state.notice, "no notice")
    }

    /** What the end of one restore of [bytes] came to in a new world named [name], its quiet sync refused with [refusal]. */
    private class End(val words: List<String>, val stored: Int, val vaults: Int, val refused: Int, val carried: Int, val c: Watched, val e: Ended, val w: World)

    private fun endOf(name: String, bytes: ByteArray, refusal: Pair<Int, String>?): End {
        val w = world(name)
        val c = Watched(assertNotNull(w.m.content.value, "the vault is open"))
        c.during = { w.server.refuseAll = refusal }
        c.after = { w.server.refuseAll = null }
        val e = restore(w, c, bytes)
        val d = assertNotNull(e.f.views.value.done, "the restore ended: ${e.f.views.value.stop}")
        return End(e.f.page().texts, d.stored, d.vaults, d.refused.size, d.carried, c, e, w)
    }

    @Test
    fun aQuietSyncThatFailsOrIsRefused_leavesTheRestoresEndAndItsWordsAsTheyWere_andDropsNothing() {
        val bytes = backup(3, familyItems = 0)
        val passed = endOf("quiet-passed", bytes, null)
        assertNull(passed.e.thrown)
        assertEquals(listOf<ActionResult>(ActionResult.Ok), passed.c.answers)
        for ((name, refusal) in listOf("quiet-failed" to (503 to WireErrors.INTERNAL), "quiet-refused" to (429 to WireErrors.RATE_LIMITED))) {
            val end = endOf(name, bytes, refusal)
            val c = end.c
            val f = end.e.f
            assertEquals(1, c.quiet, "$name: the quiet sync ran")
            assertIs<ActionResult.Failed>(c.answers.single(), "$name: the quiet sync did not finish: ${c.answers}")
            assertNull(end.e.thrown, "$name: nothing is thrown out of the restore")
            assertEquals(RestoreFlow.Stage.ENDED, f.views.value.stage, name)
            assertSame(c.atSync, f.views.value, "$name: the restore's page is the one it showed when the sync began")
            assertSame(assertNotNull(c.atSync).done, f.views.value.done, "$name: the same result")
            assertEquals(passed.words, end.words, "$name: the end says what it says when the sync passes")
            assertEquals(listOf(passed.stored, passed.vaults, passed.refused, passed.carried), listOf(end.stored, end.vaults, end.refused, end.carried), name)
            assertEquals(3, end.stored, name)
            // Nothing dropped: the server holds every item the run stored, this device's queue is as it was when the sync
            // began, and the next sync, the server answering again, lists them all.
            assertEquals(3, personalItems(end.w), "$name: the server holds every item")
            assertEquals(c.queuedAtSync, c.inner.state.queued, "$name: this device's queue is as it was")
            assertEquals(ActionResult.Ok, runBlocking { c.inner.syncQuietly() }, name)
            assertEquals(listOf("A", "Item 2", "Item 3"), names(c), "$name: the next sync lists every item")
            assertEquals(0, c.inner.state.queued, "$name: nothing is left waiting")
        }
    }

    @Test
    fun aRestoreSyncsOnce_whetherThatSyncPassesOrFails_andNotAgainAfterwards() {
        for ((name, refusal) in listOf("quiet-once" to null, "quiet-once-failed" to (503 to WireErrors.INTERNAL))) {
            val w = world(name)
            val c = Watched(assertNotNull(w.m.content.value, "the vault is open"))
            c.during = { w.server.refuseAll = refusal }
            c.after = { w.server.refuseAll = null }
            val e = restore(w, c, backup(3, familyItems = 0))
            assertNull(e.thrown, name)
            assertEquals(1, c.quiet, "$name: one quiet sync for the restore")
            Thread.sleep(1_000)
            assertEquals(1, c.quiet, "$name: not again, and not in a loop")
            assertEquals(0, c.asked, name)
            assertTrue(c.answers.size == 1, "$name: ${c.answers}")
        }
    }
}
