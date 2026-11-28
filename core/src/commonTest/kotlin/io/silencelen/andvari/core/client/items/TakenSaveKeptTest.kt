package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.client.VaultCache
import io.silencelen.andvari.core.client.VaultItem
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.sqliteVaultCache
import io.silencelen.andvari.core.model.WireItem
import io.silencelen.andvari.core.model.wire.Mutation
import io.silencelen.andvari.core.model.wire.MutationResult
import io.silencelen.andvari.core.model.wire.PushResponse
import io.silencelen.andvari.core.newTempDir
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A save the server took is written into the device's copy in the same transaction that takes it out of the queue
 * (decided on 2026-11-23): a save taken just before the server failed, or before the server was put back from a backup,
 * is then still held on the device, though no pull follows to bring it.
 */
class TakenSaveKeptTest {
    @Test
    fun aSaveTheServerTookIsHeldOnTheDeviceThoughNoPullFollows() = runBlocking<Unit> {
        val r = ItemRig(DurableCache())
        // The server takes the save and then answers nothing more: the pull after it never comes.
        r.server.offlineAfterNextPush = true
        val id = r.engine.save(null, r.doc.copy(name = "saved just before the failure")).ok().itemId
        val taken = r.server.itemRows.getValue(id).rev
        assertTrue(r.engine.pendingSyncItemIds().isEmpty(), "taken: nothing waits in the queue")
        val held = assertNotNull(r.engine.item(id), "held on the device though no pull brought it")
        assertEquals("saved just before the failure", held.doc.name)
        assertEquals(taken, held.rev, "at the number the server gave it")
        assertEquals(taken, r.engine.envelopes().single { it.itemId == id }.rev, "and its envelope is in the store, at rest")
        r.engine.envelopes().single { it.itemId == id }.let { row ->
            assertEquals(r.now, row.createdAt, "the taken row's createdAt is the device's clock")
            assertEquals(r.now, row.updatedAt, "the taken row's updatedAt is the device's clock")
            assertFalse(row.conflict, "the taken row is no conflict")
        }

        // An edit the server took, and a delete, the same way.
        r.server.offline = false
        r.engine.sync().ok()
        r.server.offlineAfterNextPush = true
        r.engine.save(id, r.doc.copy(name = "edited"), r.personal).ok()
        assertEquals("edited", r.engine.item(id)?.doc?.name)
        assertEquals(r.server.itemRows.getValue(id).rev, r.engine.item(id)?.rev)
        r.engine.envelopes().single { it.itemId == id }.let { row ->
            assertEquals(r.now, row.createdAt, "the edit's taken row: createdAt")
            assertEquals(r.now, row.updatedAt, "the edit's taken row: updatedAt")
            assertFalse(row.conflict, "the edit's taken row is no conflict")
        }
        r.server.offline = false
        r.engine.sync().ok()
        r.server.offlineAfterNextPush = true
        r.engine.remove(id).ok()
        assertNull(r.engine.item(id), "a delete the server took is applied at once")
        assertTrue(r.engine.envelopes().none { it.itemId == id }, "its row is gone")
        assertNotNull(r.cache.clientState(ItemStore.TRASH_PREFIX + id), "and its last envelope is kept for the trash, as a served tombstone keeps it")
    }

    @Test
    fun aDeleteTakenWithNoNumberDropsTheRowToo() = runBlocking<Unit> {
        val r = ItemRig(DurableCache())
        r.server.echo = true // a pull serves every stored row above the cursor, as the real server does
        val id = r.engine.save(null, r.doc.copy(name = "the server lost it")).ok().itemId
        r.engine.sync().ok()
        assertNotNull(r.engine.item(id), "held, as served")
        // A server that no longer holds the item (one put back from a backup older than the save) takes the delete with
        // no number: there was nothing to delete.
        r.server.itemRows.remove(id)
        r.server.offlineAfterNextPush = true
        r.engine.remove(id).ok()
        assertTrue(r.engine.pendingSyncItemIds().isEmpty(), "taken")
        assertNull(r.engine.item(id), "the delete is applied at once")
        assertTrue(r.engine.envelopes().none { it.itemId == id }, "its row is gone, though the server gave no number")
        assertNotNull(r.cache.clientState(ItemStore.TRASH_PREFIX + id), "its last envelope is kept for the trash")
    }

    @Test
    fun aRestartAfterATakenSaveStillHoldsIt() = runBlocking<Unit> {
        val path = newTempDir("andvari-taken") + "/vault.db"
        val r = ItemRig(sqliteVaultCache(path, "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"))
        r.server.offlineAfterNextPush = true
        val id = r.engine.save(null, r.doc.copy(name = "taken")).ok().itemId
        r.cache.close()
        val again = sqliteVaultCache(path, r.userId)
        val engine = ItemEngine(r.server, r.keys, r.gate, again, r.userId, r.crypto, { r.now })
        engine.hydrate()
        assertEquals("taken", engine.item(id)?.doc?.name, "the taken version is at rest, so a restart reads it")
        again.close()
    }

    // ---- what each answer to a pushed change writes, against a held row ----

    /** [inner], with each result of a push answer rewritten by [rewrite] while it is set. */
    private class Rewriting(val inner: FakeItemServer) : ItemTransport by inner {
        var rewrite: ((MutationResult) -> MutationResult)? = null

        override suspend fun push(mutations: List<Mutation>): WireResult<PushResponse> {
            val a = inner.push(mutations)
            val f = rewrite ?: return a
            if (a !is WireResult.Ok) return a
            return WireResult.Ok(PushResponse(a.value.rev, a.value.results.map(f)), 200)
        }
    }

    /** A cache whose next write of an item fails, when armed. */
    private class FailsAtTheWrite(val d: VaultCache) : VaultCache by d {
        var failUpsert = false

        override fun upsertItem(wire: WireItem, item: VaultItem?) {
            if (failUpsert) {
                failUpsert = false
                throw IllegalStateException("the disk failed while the taken version was written")
            }
            d.upsertItem(wire, item)
        }
    }

    /** A copy that holds one item at rev 6, its cursor at 6; each change's push answer is rewritten as a case says. */
    private class Held(cache: VaultCache = DurableCache()) {
        val r = ItemRig(cache, firstPull = false)
        val server = Rewriting(r.server)
        val engine = ItemEngine(server, r.keys, r.gate, r.cache, r.userId, r.crypto, { r.now })
        val id = r.id()
        val heldRow = r.itemRow(id, r.personal, r.personalKey, r.doc.copy(name = "held"), rev = 6)

        init {
            r.server.queue.add(r.response(5, full = true, vaults = listOf(r.vaultRow(r.personal, r.personalKey, "personal", "Personal")), grants = listOf(r.personalGrant)))
            runBlocking { engine.sync().ok() }
            r.serve(heldRow)
            runBlocking { engine.sync().ok() }
            check(engine.item(id)?.rev == 6L && r.cache.cursor() == 6L)
        }

        fun row(itemId: String = id) = engine.envelopes().singleOrNull { it.itemId == itemId }

        fun queued(itemId: String = id): Boolean = r.cache.pending().any { it.itemId == itemId } || r.cache.stagedDenied().any { it.itemId == itemId }

        /** An edit of the held item, its push answered as [answer] says; the pull after it gets no answer. */
        fun edit(answer: (MutationResult) -> MutationResult) = runBlocking {
            server.rewrite = answer
            r.server.offlineAfterNextPush = true
            engine.save(id, r.doc.copy(name = "mine"), r.personal)
            server.rewrite = null
        }

        /** A delete of the held item, its push answered as [answer] says; the pull after it gets no answer. */
        fun delete(answer: (MutationResult) -> MutationResult) = runBlocking {
            server.rewrite = answer
            r.server.offlineAfterNextPush = true
            engine.remove(id)
            server.rewrite = null
        }

        fun assertHeldAsItWas(what: String) {
            val e = assertNotNull(row(), "$what: the held row stays")
            assertEquals(6L, e.rev, "$what: at its old number")
            assertEquals(heldRow.blob, e.blob, "$what: with the bytes it was served")
            assertEquals("held", engine.item(id)?.doc?.name, "$what: the held version shows")
            assertNull(r.cache.clientState(ItemStore.TRASH_PREFIX + id), "$what: nothing kept for the trash")
            assertEquals(6L, r.cache.cursor(), "$what: the cursor did not move")
        }
    }

    private fun answer(status: String, nr: Long?): (MutationResult) -> MutationResult = { it.copy(status = status, newItemRev = nr, serverItem = null) }

    /** Over SQLite: a failure while the taken version is written takes the dequeue back with it; nothing is lost. */
    @Test
    fun aFailureWhileTheTakenVersionIsWrittenLeavesTheChangeInTheQueueAtRest() {
        val path = newTempDir("andvari-taken-write") + "/vault.db"
        val cache = FailsAtTheWrite(sqliteVaultCache(path, "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"))
        val h = Held(cache)
        h.r.server.offlineAfterNextPush = true
        cache.failUpsert = true
        runCatching { runBlocking { h.engine.save(h.id, h.r.doc.copy(name = "mine"), h.r.personal) } }
        assertFalse(cache.failUpsert, "the write of the taken version was reached, and failed")
        assertTrue(h.r.server.itemRows.getValue(h.id).rev > 6, "the server took the change")
        cache.d.close()
        val again = sqliteVaultCache(path, h.r.userId)
        try {
            assertTrue(again.pending().any { it.itemId == h.id }, "the change was not lost: it waits in the queue at rest, to be sent again")
            assertEquals(6L, again.envelopes().single { it.itemId == h.id }.rev, "and the copy at rest still holds the old row")
        } finally {
            again.close()
        }
    }

    /** Only `applied`, and `conflict` for a put, are a version the server took: any other answer writes nothing. */
    @Test
    fun aDeleteAnsweredConflictAndAnUnknownStatusLeaveTheRowAsItWas() {
        run {
            val h = Held()
            h.edit(answer("kept-somehow", 7L))
            h.assertHeldAsItWas("a put answered an unknown status")
            assertFalse(h.queued(), "an unknown status is definitive: out of the queue")
        }
        run {
            val h = Held()
            h.delete(answer("conflict", 8L))
            h.assertHeldAsItWas("a delete answered conflict")
            assertFalse(h.queued())
        }
        run {
            // An honest conflict: another device changed the item since; the delete lost, and the row stays.
            val h = Held()
            h.r.server.itemRows[h.id] = h.r.itemRow(h.id, h.r.personal, h.r.personalKey, h.r.doc.copy(name = "theirs"), rev = 7)
            h.r.server.rev = 7
            h.delete { it }
            h.assertHeldAsItWas("a delete the server answered conflict itself")
        }
        run {
            val h = Held()
            h.delete(answer("kept-somehow", 8L))
            h.assertHeldAsItWas("a delete answered an unknown status")
            assertFalse(h.queued())
        }
    }

    @Test
    fun aNewItemAppliedWithNoNumberZeroOrANegativeNumberGetsNoRow() = runBlocking<Unit> {
        for (nr in listOf<Long?>(null, 0L, -3L)) {
            val h = Held()
            h.server.rewrite = answer("applied", nr)
            h.r.server.offlineAfterNextPush = true
            val id = h.engine.save(null, h.r.doc.copy(name = "new")).ok().itemId
            h.server.rewrite = null
            assertNull(h.row(id), "a new item applied at $nr: no row is written under that number")
            assertNull(h.engine.item(id), "a new item applied at $nr: not shown as held")
            assertFalse(h.queued(id), "a new item applied at $nr: out of the queue")
            h.assertHeldAsItWas("beside a new item applied at $nr")
        }
    }

    @Test
    fun aDeleteAnsweredWithANumberNotAboveTheHeldRowKeepsTheRow() {
        for (nr in listOf(3L, 6L)) {
            val h = Held()
            h.delete(answer("applied", nr))
            h.assertHeldAsItWas("a delete applied at $nr")
            assertFalse(h.queued())
        }
    }

    /**
     * The same, when the copy holds the item's envelope but not its plaintext: the working set went while the push was on
     * the wire (a lock does that, or a failed pull's rebuild). The held item is then not there to compare, and the delete's
     * own test of the number against the envelope decides alone.
     */
    @Test
    fun aDeleteAnsweredAtANumberNotAboveAnEnvelopeHeldWithoutItsPlaintextKeepsTheEnvelope() {
        for (nr in listOf(3L, 6L)) {
            val h = Held()
            var plaintextGone = false
            h.delete {
                h.r.cache.evictDecrypted()
                plaintextGone = h.r.cache.getItem(h.id) == null
                answer("applied", nr)(it)
            }
            assertTrue(plaintextGone, "a delete applied at $nr: the answer came while only the envelope was held")
            val e = assertNotNull(h.row(), "a delete applied at $nr: the held envelope stays")
            assertEquals(6L, e.rev, "a delete applied at $nr: at its old number")
            assertEquals(h.heldRow.blob, e.blob, "a delete applied at $nr: with the bytes it was served")
            assertNull(h.r.cache.clientState(ItemStore.TRASH_PREFIX + h.id), "a delete applied at $nr: nothing kept for the trash")
            assertEquals(6L, h.r.cache.cursor(), "a delete applied at $nr: the cursor did not move")
            assertFalse(h.queued(), "a delete applied at $nr: out of the queue")
        }
    }

    /**
     * A delete answered `applied` at 0 or at a negative number is taken as one answered with no number: such a number is
     * no number, so the row goes and its last envelope is kept for the trash, as for a delete taken with no number.
     */
    @Test
    fun aDeleteAppliedAtZeroOrANegativeNumberDropsTheRowAsOneWithNoNumberDoes() {
        for (nr in listOf(0L, -3L)) {
            val h = Held()
            h.delete(answer("applied", nr))
            assertNull(h.row(), "a delete applied at $nr: its row is gone")
            assertNull(h.engine.item(h.id), "a delete applied at $nr: not shown as held")
            assertNotNull(h.r.cache.clientState(ItemStore.TRASH_PREFIX + h.id), "a delete applied at $nr: its last envelope is kept for the trash")
            assertEquals(6L, h.r.cache.cursor(), "a delete applied at $nr: the cursor did not move")
            assertFalse(h.queued(), "a delete applied at $nr: out of the queue")
        }
    }

    @Test
    fun aPutAnsweredWithANumberNotAboveTheHeldRowWritesNothing() {
        for (nr in listOf(3L, 6L)) {
            val h = Held()
            h.edit(answer("applied", nr))
            h.assertHeldAsItWas("a put applied at $nr")
            assertFalse(h.queued(), "a put applied at $nr: out of the queue")
        }
    }
}
