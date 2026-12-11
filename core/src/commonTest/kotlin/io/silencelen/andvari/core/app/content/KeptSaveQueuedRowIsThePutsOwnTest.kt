package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AttachmentRules
import io.silencelen.andvari.core.app.InMemoryBlobs
import io.silencelen.andvari.core.app.InMemoryFillSnapshots
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.client.items.DurableCache
import io.silencelen.andvari.core.client.items.ItemResult
import io.silencelen.andvari.core.client.items.ItemRig
import io.silencelen.andvari.core.client.items.Written
import io.silencelen.andvari.core.client.onboard.OpenedAccount
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.model.ItemUpload
import io.silencelen.andvari.core.model.Mutation
import io.silencelen.andvari.core.model.wire.SyncItem
import io.silencelen.andvari.core.trust.GenesisFieldsRig
import io.silencelen.andvari.core.trust.VerifiedGenesis
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Two saves of one item kept to finish (each new file's upload got no answer). When the first one's put is handed to the
 * durable queue, the later one takes only the row that put made as the person's own earlier change: an edit of the same
 * item queued while that put runs is not taken for it, and the later save meets that edit as it meets one queued after
 * the put returned.
 */
class KeptSaveQueuedRowIsThePutsOwnTest {
    private class Stores {
        val moves = InMemoryFillSnapshots()
        val keptSaves = InMemoryFillSnapshots()
        val files = InMemoryBlobs()
        val applied = InMemoryFillSnapshots()
        val queue = InMemorySaveQueue()
    }

    private fun unlock(r: ItemRig): OpenedAccount {
        val seed = ByteArray(32) { 4 }
        val identity = r.crypto.boxKeypairFromSeed(seed)
        val genesis = VerifiedGenesis(GenesisFieldsRig.of(r.userId, Bytes.toB64(identity.publicKey), "instance", r.personal, 0), "00".repeat(32))
        return OpenedAccount(r.userId, ByteArray(32) { 1 }, identity, r.crypto.signKeypairFromSeed(seed), genesis, r.personal, ByteArray(32) { 7 })
    }

    private class TestHost(val r: ItemRig) : ContentHost {
        override fun wallMs(): Long = r.now
        override fun attachmentLimits() = AttachmentRules.limits(null, null)
        override fun origin(): String = "https://vault.example.com"
        override fun userId(): String = r.userId
        override fun accountId(): String = "0123456789abcdef0123456789abcdef"
        override fun backupKdfParams(): KdfParams? = null
        override fun offlineCacheAllowed(): Boolean = true
    }

    private fun login(name: String) = LoginInput(name, "me", "pw-$name", listOf("https://example.com"), "", "", false)

    private class Walk(val r: ItemRig, val cache: DurableCache, val s: Stores) {
        lateinit var c: EngineVaultContent
        lateinit var account: OpenedAccount
        lateinit var id: String
        val fileIds = ArrayList<String>()
        val said = ArrayList<String>()
    }

    /** Every case runs under a bound: nothing here waits on anything, so a wait is a fault. */
    private fun <T> bounded(block: suspend () -> T): T = runBlocking { withTimeout(60_000) { block() } }

    private fun Walk.reopen() {
        c.close()
        account = unlock(r)
        c = EngineVaultContent(r.restarted(), r.crypto, TestHost(r), ContentKeeping(account, s.moves, s.keptSaves, s.files, s.applied, s.queue))
    }

    private fun Walk.kept(name: String) = bounded {
        val before = c.keptSavesWaiting() ?: 0
        c.openAttachmentDraft(id)
        assertEquals(ActionResult.Ok, c.addAttachment("note.txt", name.encodeToByteArray()))
        fileIds += assertNotNull(c.state.attachmentDraft).added.single().id
        assertNotEquals(ActionResult.Ok, c.saveLogin(id, login(name), null))
        assertEquals(before + 1, c.keptSavesWaiting(), "kept to finish")
    }

    /** "Bank" saved and synced; then, offline, two kept saves of Bank, each followed by the app opened again. */
    private fun twoKept(): Walk = bounded {
        val cache = DurableCache()
        val r = ItemRig(cache)
        r.server.echo = true
        r.server.checkAttachmentRefs = true
        val w = Walk(r, cache, Stores())
        w.account = unlock(r)
        w.c = EngineVaultContent(r.engine, r.crypto, TestHost(r), ContentKeeping(w.account, w.s.moves, w.s.keptSaves, w.s.files, w.s.applied, w.s.queue))
        assertEquals(ActionResult.Ok, w.c.saveLogin(null, login("Bank"), null))
        w.id = w.c.state.items.single { it.name == "Bank" }.itemId
        r.server.offline = true
        w.kept("Bank kept 1"); w.reopen()
        w.kept("Bank kept 2"); w.reopen()
        w
    }

    /**
     * An edit of Bank the person saved, queued as the engine queues one: the item as the device shows it (the change
     * that waits last), named [name], from the same base. Put straight into the durable queue, so that it can be made
     * inside a call the server takes, while the engine holds its own lock.
     */
    private fun Walk.queueEdit(name: String) {
        val waiting = cache.pending().last { it.itemId == id }
        val up = assertNotNull(waiting.item)
        val doc = r.codec.open(r.personalKey, SyncItem(id, r.personal, 0, 0, 0, false, false, up.formatVersion, up.attachmentIds, up.blob))
        val sealed = r.codec.seal(r.personalKey, r.personal, id, doc.copy(name = name))
        cache.enqueue(Mutation(EDIT_ROW, "put", id, r.personal, waiting.baseItemRev, ItemUpload(sealed.formatVersion, sealed.attachmentIds, sealed.blob)))
    }

    /**
     * The server answers, but not kept 1's put (the first push): it goes to the queue. [during]: the edit is queued
     * inside that push, after the finish read the queue and before its put returned. Otherwise the edit is queued at the
     * next call the server takes after that push, once the put returned.
     */
    private fun Walk.finishWithEdit(during: Boolean) {
        var pushes = 0
        var queued = false
        r.server.offline = false
        r.server.hold = { route ->
            val first = route == "push" && ++pushes == 1
            r.server.offline = first
            if (!queued && (if (during) first else pushes >= 1 && !first)) {
                assertTrue(cache.pending().any { it.itemId == id && it.mutationId != EDIT_ROW }, "kept 1's put is in the queue")
                queueEdit("Bank edit")
                queued = true
            }
            c.state.notice?.let { if (said.lastOrNull() != it) said += it }
        }
        bounded { repeat(3) { c.syncQuietly() } }
        assertTrue(queued, "the edit was queued")
    }

    private fun Walk.fileName(f: String): String = fileIds.indexOf(f).let { if (it < 0) "?" + f.take(6) else "f$it" }

    /** What the server and the device end with, and which saves were named with their files only. */
    private fun Walk.end(case: String): String {
        val rows = r.server.itemRows.values.filter { !it.deleted }.map { row ->
            "${r.codec.open(r.personalKey, row).name}(conflict=${row.conflict},files=${row.attachmentIds.map { fileName(it) }.sorted()})"
        }.sorted()
        val heard = (said + c.state.notice.orEmpty()).joinToString(" ")
        val named = listOf("Bank kept 1", "Bank kept 2").filter { heard.contains(ContentCopy.filesOnly(it, false)) || heard.contains(ContentCopy.filesOnly(it, true)) }
        val shown = c.state.items.filter { it.itemId == id }.map { it.name }
        val e = "server=$rows|shown=$shown|pending=${cache.pending().size}|kept=${c.keptSavesWaiting()}|filesOnly=$named"
        println("ET9|$case|$e|uploads=${r.server.uploads.map { fileName(it) }}|said=$said")
        return e
    }

    // ---- an edit queued while kept 1's put runs is not kept 1's row ----

    @Test fun anEditQueuedDuringThePut_isMetAsOneQueuedAfterIt() {
        val twin = twoKept().apply { finishWithEdit(during = false) }.end("edit-after")
        val w = twoKept().apply { finishWithEdit(during = true) }
        val fault = w.end("edit-during")
        assertEquals(twin, fault, "an edit queued during kept 1's put is met as one queued after it")
        val row = assertNotNull(w.r.server.itemRows[w.id])
        assertEquals("Bank edit", w.r.codec.open(w.r.personalKey, row).name, "the edit is not gone over by kept 2")
        assertEquals(w.fileIds.sorted(), row.attachmentIds.sorted(), "the files of both kept saves")
    }

    // ---- the twin without an edit ----

    @Test fun noEdit_theLaterSaveTakesThePutsRow() {
        val w = twoKept()
        var pushes = 0
        w.r.server.offline = false
        w.r.server.hold = { route -> w.r.server.offline = route == "push" && ++pushes == 1 }
        bounded { repeat(3) { w.c.syncQuietly() } }
        w.end("no-edit")
        assertFalse(w.r.server.itemRows.values.any { it.conflict }, "no conflict copy")
        val row = assertNotNull(w.r.server.itemRows[w.id])
        assertEquals("Bank kept 2", w.r.codec.open(w.r.personalKey, row).name, "the later save's content")
        assertEquals(w.fileIds.sorted(), row.attachmentIds.sorted(), "the files of both")
        for (f in w.fileIds) assertEquals(1, w.r.server.uploads.count { it == f }, "each file sent once")
        assertTrue(w.cache.pending().isEmpty(), "nothing waits")
        assertEquals(0, w.c.keptSavesWaiting(), "nothing stays kept")
    }

    // ---- a put that lands at once, and a put while locked ----

    @Test fun bothPutsLand_theLaterSaveWithBothFiles() {
        val w = twoKept()
        w.r.server.offline = false
        bounded { repeat(3) { w.c.syncQuietly() } }
        w.end("both-land")
        val row = assertNotNull(w.r.server.itemRows[w.id])
        assertEquals("Bank kept 2", w.r.codec.open(w.r.personalKey, row).name, "the later save's content")
        assertEquals(w.fileIds.sorted(), row.attachmentIds.sorted(), "the files of both")
        assertTrue(w.cache.pending().isEmpty(), "nothing waits")
        assertEquals(0, w.c.keptSavesWaiting(), "nothing stays kept")
    }

    /** The put says the row it made where it was handed to the queue, and no row where it landed at once. */
    @Test fun thePutSaysItsOwnRow() = bounded {
        val cache = DurableCache()
        val r = ItemRig(cache)
        val doc = ItemDoc(type = "login", name = "Bank", login = LoginData(username = "me", password = "pw"))
        val landed = (r.engine.save(null, doc, r.personal) as ItemResult.Ok).value
        assertEquals(Written.APPLIED, landed.outcome)
        assertEquals(null, landed.queued, "landed at once: no row")
        assertEquals(null, landed.queuedSealed, "landed at once: no row's envelope")
        r.server.offline = true
        val waits = (r.engine.save(landed.itemId, doc.copy(name = "Bank 2"), r.personal) as ItemResult.Ok).value
        assertEquals(Written.QUEUED, waits.outcome)
        val row = cache.pending().single { it.itemId == landed.itemId }
        assertEquals(row.mutationId, waits.queued, "the row the put made")
        assertEquals(row.item?.blob, waits.queuedSealed, "the envelope that row carries")
        assertEquals(null, waits.sealed, "not applied")
    }

    @Test fun lockedAtThePut_asToday() {
        val w = twoKept()
        var locked = false
        w.r.server.offline = false
        w.r.server.hold = { route ->
            if (route == "push" && !locked) {
                // Kept 1's put gets no answer and the app is closed in that wait.
                locked = true
                w.r.server.offline = true
                w.c.close()
            }
        }
        bounded { w.c.syncQuietly() }
        assertTrue(locked, "the account locked at kept 1's put")
        w.end("locked-at-put")
        assertTrue(w.cache.pending().any { it.itemId == w.id }, "kept 1's change waits in the queue")
        w.reopen()
        w.r.server.offline = false
        w.r.server.hold = null
        bounded { repeat(3) { w.c.syncQuietly() } }
        w.end("locked-after")
        val row = assertNotNull(w.r.server.itemRows[w.id])
        assertEquals("Bank kept 2", w.r.codec.open(w.r.personalKey, row).name, "the later save's content")
        assertEquals(w.fileIds.sorted(), row.attachmentIds.sorted(), "the files of both")
        assertTrue(w.cache.pending().isEmpty(), "nothing waits")
        assertEquals(0, w.c.keptSavesWaiting(), "nothing stays kept")
    }

    private companion object {
        const val EDIT_ROW = "e9e9e9e9-0000-4000-8000-000000000001"
    }
}
