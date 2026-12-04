package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.InMemoryBlobs
import io.silencelen.andvari.core.app.InMemoryFillSnapshots
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.login
import io.silencelen.andvari.core.app.engine.RestoredStopRig.unlock
import io.silencelen.andvari.core.client.items.ItemCacheNames
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull

/**
 * A kept save that the server already holds is never put over its item again, whatever a newer edit did to the item
 * since: the record is taken again after an end of the app (with the switch off, or read where it lies with it on), and
 * the save goes under the change id it was first sent under, which the server answers from what it holds.
 */
class KeptSaveReplayByChangeIdTest {
    private val crypto = createCryptoProvider()

    private enum class Newer { REMOVED_THE_FILE, CHANGED_A_FIELD }

    /**
     * A kept save with a new file lands; a newer edit follows ([newer]); the app ends with the save's record still there
     * as it was before it landed; the next opening (the switch [off] or on) takes it again. Answers the item's files and
     * name on the server, and how many changes the server took in that last opening.
     */
    private suspend fun replayed(newer: Newer, off: Boolean): Triple<List<String>, String, Int> {
        val before = RestoredStopRig.env(crypto).also { it.server.fileMaxBytes = 1_000_000 }
        before.copyAtRest()
        val c = assertNotNull(before.app.content)
        val id = c.state.items.single { it.name == "Bank" }.itemId
        c.openAttachmentDraft(id)
        assertEquals(ActionResult.Ok, c.addAttachment("a.txt", "bytes of a".encodeToByteArray()))
        assertIs<ActionResult.Failed>(c.saveLogin(id, login("Bank"), null), "bed: the files get no answer, the save is kept")
        val prefix = before.account().let { (o, u) -> ItemCacheNames.keptPrefix(crypto, o, u) }
        val left = before.records.records.filterKeys { it.startsWith(prefix) }.mapValues { it.value.read() }
        val leftFiles = before.records.blobs.filterKeys { it.startsWith(prefix) }.mapValues { (_, b) -> b.ids().associateWith { b.get(it)!! } }
        before.server.filesAnswer = true
        before.app.lock()
        before.unlock()
        val c2 = assertNotNull(before.app.content)
        assertEquals(ActionResult.Ok, c2.syncQuietly())
        assertEquals(0, c2.keptSavesWaiting(), "bed: the kept save landed")
        when (newer) {
            Newer.REMOVED_THE_FILE -> {
                val fid = before.server.items.first { it.itemId == id }.attachmentIds.single()
                c2.openAttachmentDraft(id)
                c2.removeAttachment(fid)
                assertEquals(ActionResult.Ok, c2.saveLogin(id, login("Bank"), null))
                assertEquals(ActionResult.Ok, c2.syncQuietly())
                assertEquals(emptyList(), before.server.items.first { it.itemId == id }.attachmentIds, "bed: the newer edit took the file off")
            }
            Newer.CHANGED_A_FIELD -> {
                assertEquals(ActionResult.Ok, c2.saveLogin(id, login("Bank2"), null))
                assertEquals(ActionResult.Ok, c2.syncQuietly())
            }
        }
        val after = before.server.items.first { it.itemId == id }
        before.app.lock()
        before.app.close()
        // The end of the app came before the record left: it is there as it was before the save landed.
        left.forEach { (n, b) -> if (b != null) before.records.records.getOrPut(n) { InMemoryFillSnapshots() }.write(b) }
        leftFiles.forEach { (n, m) -> m.forEach { (fid, b) -> before.records.blobs.getOrPut(n) { InMemoryBlobs() }.put(fid, b) } }
        if (off) {
            before.consent.on = false
            before.records.setAside(prefix)
        }
        val e = RestoredStopRig.env(crypto, from = before)
        val taken = e.server.takenIds.size
        e.unlock()
        val c3 = assertNotNull(e.app.content)
        assertEquals(ActionResult.Ok, c3.syncQuietly())
        assertEquals(0, c3.keptSavesWaiting(), "the record is done")
        val now = e.server.items.first { it.itemId == id }
        assertEquals(after.rev, now.rev, "the item on the server is as the newer edit left it")
        return Triple(now.attachmentIds, c3.state.items.single { it.itemId == id }.name, e.server.takenIds.size - taken)
    }

    @Test fun aSaveThatLandedIsNotPutBackOverANewerEditThatRemovedItsFileWithTheSwitchOff() = runBlocking<Unit> {
        val (files, name, taken) = replayed(Newer.REMOVED_THE_FILE, off = true)
        assertEquals(emptyList(), files, "the removed file did not come back")
        assertEquals("Bank", name)
        assertEquals(0, taken, "the server took no change a second time")
    }

    @Test fun aSaveThatLandedIsNotPutBackOverANewerEditThatRemovedItsFileWithTheSwitchOn() = runBlocking<Unit> {
        val (files, _, taken) = replayed(Newer.REMOVED_THE_FILE, off = false)
        assertEquals(emptyList(), files, "the removed file did not come back")
        assertEquals(0, taken, "the server took no change a second time")
    }

    /**
     * With the switch off and a taken kept save held at rest, a new kept save of this run is in memory only: the record and
     * the files at rest keep just the taken one, so an end of the app then leaves the next opening that one alone; once it
     * is done nothing is left at rest.
     */
    @Test fun aNewKeptSaveOfTheRunStaysInMemoryWhileATakenOneIsHeldAtRest() = runBlocking<Unit> {
        val before = RestoredStopRig.env(crypto).also { it.server.fileMaxBytes = 1_000_000 }
        before.copyAtRest()
        val c = assertNotNull(before.app.content)
        val id = c.state.items.single { it.name == "Bank" }.itemId
        c.openAttachmentDraft(id)
        assertEquals(ActionResult.Ok, c.addAttachment("a.txt", "bytes of a".encodeToByteArray()))
        assertIs<ActionResult.Failed>(c.saveLogin(id, login("Bank"), null), "bed: kept")
        val prefix = before.account().let { (o, u) -> ItemCacheNames.keptPrefix(crypto, o, u) }
        before.app.lock()
        before.app.close()
        before.consent.on = false
        before.records.setAside(prefix)
        val e = RestoredStopRig.env(crypto, from = before)
        e.unlock()
        val c2 = assertNotNull(e.app.content)
        assertEquals(1, c2.keptSavesWaiting(), "bed: the taken save")
        val saves = prefix + io.silencelen.andvari.core.app.content.ContentStores.KEPT_SAVES
        val files = prefix + io.silencelen.andvari.core.app.content.ContentStores.FILES
        val takenFiles = assertNotNull(e.records.restBlobs[files], "bed: its file is held at rest").keys.toSet()
        c2.openAttachmentDraft(null)
        assertEquals(ActionResult.Ok, c2.addAttachment("b.txt", "bytes of b".encodeToByteArray()))
        assertIs<ActionResult.Failed>(c2.saveLogin(null, login("Shop"), null), "bed: a new save of this run is kept")
        assertEquals(2, c2.keptSavesWaiting())
        assertEquals<Set<String>?>(takenFiles, e.records.restBlobs[files]?.keys?.toSet(), "the new save's file is not at rest")
        assertEquals(2, e.records.blobs[files]?.ids()?.size, "it is in memory")
        val atRest = assertNotNull(e.records.rest[saves], "the taken record is still at rest")
        // The app ends here: the next opening finds at rest only what was taken.
        e.app.lock()
        e.app.close()
        e.records.records.remove(saves)
        e.records.blobs.remove(files)
        e.records.unread[saves] = atRest
        e.records.unreadBlobs[files] = e.records.restBlobs.getValue(files).toMap()
        e.records.rest.clear()
        e.records.restBlobs.clear()
        val next = RestoredStopRig.env(crypto, from = e)
        next.unlock()
        val c3 = assertNotNull(next.app.content)
        assertEquals(1, c3.keptSavesWaiting(), "only the taken save was at rest")
        next.server.filesAnswer = true
        next.app.lock()
        next.unlock()
        assertEquals(ActionResult.Ok, assertNotNull(next.app.content).syncQuietly())
        assertEquals(0, assertNotNull(next.app.content).keptSavesWaiting(), "the taken save is done")
        assertFalse(next.records.heldAtRest(prefix), "and nothing is left at rest")
    }

    @Test fun aSaveThatLandedIsNotPutBackOverANewerEditThatChangedAField() = runBlocking<Unit> {
        for (off in listOf(true, false)) {
            val (files, name, taken) = replayed(Newer.CHANGED_A_FIELD, off)
            assertEquals(1, files.size, "off=$off: the save's file stays")
            assertEquals("Bank2", name, "off=$off: the newer edit stays")
            assertEquals(0, taken, "off=$off: the server took no change a second time")
        }
    }
}
