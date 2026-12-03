package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.AttachmentRules
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.client.items.DurableCache
import io.silencelen.andvari.core.client.items.ItemEngine
import io.silencelen.andvari.core.client.items.ItemNotice
import io.silencelen.andvari.core.client.items.ItemRig
import io.silencelen.andvari.core.client.items.VaultDeparture
import io.silencelen.andvari.core.client.items.Written
import io.silencelen.andvari.core.client.items.ok
import io.silencelen.andvari.core.crypto.KdfParams
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A held copy that holds changes not saved elsewhere has no end date: the expiry keeps it until those changes are saved
 * elsewhere or the person removes it. So the engine's view of it names no day ([io.silencelen.andvari.core.client.items.HeldVaultView.keepsUnsaved]),
 * and its line says it is kept while those changes wait ([CopyKey.HELD_KEPT_UNSAVED]) in place of the day
 * ([CopyKey.HELD_KEPT_UNTIL]). With nothing waiting, the line and the day are as before, and they come back once the
 * changes are saved elsewhere.
 *
 * Real: the content layer over the item engine. Stand-in: the item server, the vault keys and the session host.
 */
class HeldLineWhileUnsavedTest {
    private class Host(val r: ItemRig) : ContentHost {
        override fun timeZone(): TimeZone = TimeZone.UTC
        override fun wallMs(): Long = r.now
        override fun attachmentLimits() = AttachmentRules.limits(null, null)
        override fun origin(): String = "https://vault.example.com"
        override fun userId(): String = r.userId
        override fun accountId(): String = "0123456789abcdef0123456789abcdef"
        override fun backupKdfParams(): KdfParams? = null
        override fun openInvitationName(vaultId: String): String? = null
    }

    private class Bed(val r: ItemRig, val c: EngineVaultContent, val t0: Long)

    /**
     * A shared vault open here for writing with one served item. [edit]: one edit of it is made with no answer from the
     * server, so it waits; back online its push is denied and the same sync says the person was removed: the edit is
     * parked with the held copy (none without [edit]).
     */
    private fun removed(edit: Boolean): Bed = runBlocking {
        val r = ItemRig(DurableCache())
        val id = r.id()
        r.openShared(items = listOf(r.itemRow(id, r.shared, r.sharedKey, r.doc.copy(name = "Router"))))
        val c = EngineVaultContent(r.engine, r.crypto, Host(r))
        r.server.offline = true
        if (edit) assertEquals(Written.QUEUED, r.engine.save(id, r.doc.copy(name = "Router (edited)"), vaultId = r.shared).ok().outcome)
        r.server.offline = false
        r.server.denyVaults.add(r.shared)
        r.keys.onServed = { report -> if (r.shared in report.lostAccess) r.keys.depart(r.shared, VaultDeparture.REMOVED, keepKey = true) }
        r.server.queue.add(r.response(r.server.rev + 1, removed = listOf(r.shared)))
        val t0 = r.now
        r.engine.sync()
        c.refresh()
        assertEquals(if (edit) 1 else 0, r.engine.heldVaults().single().parkedCount)
        Bed(r, c, t0)
    }

    private fun day(ms: Long) = ContentCopy.day(ms, TimeZone.UTC)

    /** The ordinary line with its day, as before: the engine's view names the day, the line says it. */
    private fun Bed.assertDated(what: String) {
        val view = r.engine.heldVaults().single { it.vaultId == r.shared }
        assertFalse(view.keepsUnsaved, "$what: the view has its end date")
        assertEquals(t0 + ItemEngine.HOLDING_MS, view.expungeAt, "$what: the day")
        val row = c.state.held.single()
        assertFalse(row.keepsUnsaved, "$what: the row has its end date")
        assertEquals(ContentCopy.heldLine(ItemNotice.REMOVED, t0 + ItemEngine.HOLDING_MS), row.line, "$what: the ordinary line")
        assertTrue(day(t0 + ItemEngine.HOLDING_MS) in row.line, "$what: the line names the day: ${row.line}")
        assertFalse(CopyKey.HELD_KEPT_UNSAVED.english in row.line, "$what: ${row.line}")
    }

    @Test
    fun aHeldCopyWithAParkedChange_hasNoEndDate_andItsLineSaysItIsKeptWhileItWaits() = runBlocking<Unit> {
        val b = removed(edit = true)
        val view = b.r.engine.heldVaults().single()
        assertTrue(view.keepsUnsaved, "the engine offers no end date")
        val row = b.c.state.held.single()
        assertTrue(row.keepsUnsaved)
        assertEquals(ContentCopy.heldLine(ItemNotice.REMOVED, view.expungeAt, keepsUnsaved = true), row.line)
        assertTrue(CopyKey.HELD_KEPT_UNSAVED.english in row.line, row.line)
        assertFalse(day(b.t0 + ItemEngine.HOLDING_MS) in row.line, "no day is named: ${row.line}")
        // Past the day, the same.
        b.r.now += ItemEngine.HOLDING_MS + 1
        b.c.refresh()
        assertTrue(b.r.engine.heldVaults().single().keepsUnsaved)
        assertTrue(CopyKey.HELD_KEPT_UNSAVED.english in b.c.state.held.single().line)
    }

    @Test
    fun aHeldCopyWithNothingParked_keepsItsDayAndItsLine() {
        removed(edit = false).assertDated("nothing parked")
    }

    @Test
    fun onceItsItemsAreSavedElsewhere_theDateComesBack() = runBlocking<Unit> {
        val b = removed(edit = true)
        assertEquals(1, b.r.engine.rescueHeldToPersonal(b.r.shared).ok().copied)
        b.c.refresh()
        b.assertDated("saved elsewhere")
    }

    @Test
    fun theAddedAgainLineOfACopyWithUnsavedChangesNamesNoDay() {
        val at = 1_763_510_400_000L
        val unsaved = ContentCopy.heldLine(ItemNotice.REMOVED, at, addedAgain = true, vaultName = "Family", keepsUnsaved = true)
        assertEquals(ContentCopy.fillNames(CopyKey.HELD_ADDED_AGAIN_UNSAVED, ContentCopy.Slot("Family", named = true)), unsaved)
        assertFalse(day(at) in unsaved, unsaved)
        val dated = ContentCopy.heldLine(ItemNotice.REMOVED, at, addedAgain = true, vaultName = "Family")
        assertEquals(ContentCopy.fillNames(CopyKey.HELD_ADDED_AGAIN, ContentCopy.Slot("Family", named = true), ContentCopy.Slot(day(at), named = true)), dated)
        // The other reasons' lines, too: the sentence that names the day gives way, the reason stays.
        for (reason in listOf(ItemNotice.LEFT, ItemNotice.DELETED, ItemNotice.PURGED, ItemNotice.REMOVED)) {
            val line = ContentCopy.heldLine(reason, at, keepsUnsaved = true)
            assertTrue(CopyKey.HELD_KEPT_UNSAVED.english in line, line)
            assertFalse(day(at) in line, line)
        }
    }
}
