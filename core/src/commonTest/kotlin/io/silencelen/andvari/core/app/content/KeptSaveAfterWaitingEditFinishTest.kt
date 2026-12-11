package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AttachmentRules
import io.silencelen.andvari.core.app.InMemoryBlobs
import io.silencelen.andvari.core.app.InMemoryFillSnapshots
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.items.DurableCache
import io.silencelen.andvari.core.client.items.ItemRig
import io.silencelen.andvari.core.client.onboard.OpenedAccount
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.model.wire.SyncItem
import io.silencelen.andvari.core.trust.GenesisFieldsRig
import io.silencelen.andvari.core.trust.VerifiedGenesis
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A save kept to finish (its new file's upload got no answer) made after a change of the same item that waits is the
 * later one: when the connection comes back, in any order of answers, the server ends with the kept save's content, once,
 * with its file, and nothing of it is sent twice. A kept save made before a later change of its item is the older one: the
 * later change's content, with the kept save's file. A record kept by a build before this rule reads as before.
 */
class KeptSaveAfterWaitingEditFinishTest {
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
        lateinit var id: String
        lateinit var fileId: String
    }

    /** A content over a restarted engine of the same copy and stores (the app opened again). */
    private fun Walk.reopen() {
        c.close()
        c = EngineVaultContent(r.restarted(), r.crypto, TestHost(r), ContentKeeping(unlock(r), s.moves, s.keptSaves, s.files, s.applied, s.queue))
    }

    /** "Bank" saved and synced; then, offline, the steps of [made] in their order ("W": a change that waits; "K": a kept save). */
    private fun walk(vararg made: String): Walk = runBlocking {
        val cache = DurableCache()
        val r = ItemRig(cache)
        r.server.echo = true
        val s = Stores()
        val w = Walk(r, cache, s)
        w.c = EngineVaultContent(r.engine, r.crypto, TestHost(r), ContentKeeping(unlock(r), s.moves, s.keptSaves, s.files, s.applied, s.queue))
        assertEquals(ActionResult.Ok, w.c.saveLogin(null, login("Bank"), null))
        w.id = w.c.state.items.single { it.name == "Bank" }.itemId
        r.server.offline = true
        for (step in made) when (step) {
            "W" -> {
                val name = if (made.indexOf("K") < made.indexOf("W")) "Bank later" else "Bank latest"
                assertEquals(ActionResult.Ok, w.c.saveLogin(w.id, login(name), null))
                assertTrue(cache.pending().any { it.itemId == w.id }, "the change waits")
            }
            "K" -> {
                w.c.openAttachmentDraft(w.id)
                assertEquals(ActionResult.Ok, w.c.addAttachment("note.txt", "one".encodeToByteArray()))
                w.fileId = assertNotNull(w.c.state.attachmentDraft).added.single().id
                assertNotEquals(ActionResult.Ok, w.c.saveLogin(w.id, login("Bank kept"), null))
                assertEquals(1, w.c.keptSavesWaiting(), "kept to finish")
                // The app is closed and opened again: the kept save stays, its editor does not.
                w.reopen()
            }
        }
        w
    }

    /**
     * The server holds [name]'s content once, naming the kept file, which it holds; the change that carries it was one
     * change (one id, taken once); nothing waits or stays kept. The file may go up again before a drain of the queue (the
     * same id and bytes, which changes nothing at the server).
     */
    private fun Walk.serverHolds(name: String) {
        val rows = r.server.itemRows.values.filter { !it.deleted }
        assertEquals(1, rows.size, "one item at the server: no conflict copy")
        val row = rows.single()
        assertEquals(id, row.itemId)
        assertTrue(!row.conflict, "not marked as a conflict")
        val doc: ItemDoc = r.codec.open(r.personalKey, row)
        assertEquals(name, doc.name)
        assertEquals("pw-$name", doc.login?.password)
        assertEquals(listOf(fileId), row.attachmentIds, "the kept file is on the item")
        assertTrue(r.server.attachments.containsKey(fileId), "and the server holds it")
        val carried = r.server.pushes.flatten().filter { m ->
            val up = m.item ?: return@filter false
            m.itemId == id && fileId in up.attachmentIds && r.codec.open(r.personalKey, SyncItem(m.itemId, m.vaultId, 0, 0, 0, false, false, up.formatVersion, up.attachmentIds, up.blob)).name == name
        }
        assertEquals(1, carried.map { it.mutationId }.distinct().size, "one change carried it with the file: ${carried.map { it.mutationId }}")
        println("ET2|$name|uploads of the kept file=${r.server.uploads.count { it == fileId }}|pushes carrying it=${carried.size}")
        assertTrue(cache.pending().isEmpty(), "nothing waits")
        assertEquals(0, c.keptSavesWaiting(), "nothing stays kept")
    }

    // ---- a change that waits, then a kept save: the kept save, in each order of answers ----

    /** The waiting row is sent first (the sync's push), then the kept save's upload and its item. */
    @Test fun theRowIsSentFirst_theKeptSave() = runBlocking<Unit> {
        val w = walk("W", "K")
        w.r.server.offline = false
        assertEquals(ActionResult.Ok, w.c.syncQuietly())
        assertEquals(ActionResult.Ok, w.c.syncQuietly())
        w.serverHolds("Bank kept")
    }

    /** The upload answers first: the push is answered with no result for the row, which still waits; then it lands. */
    @Test fun theUploadAnswersFirst_theKeptSave() = runBlocking<Unit> {
        val w = walk("W", "K")
        w.r.server.offline = false
        w.r.server.emptyResultsVaults += w.r.personal
        assertEquals(ActionResult.Ok, w.c.syncQuietly())
        assertTrue(w.r.server.uploads.contains(w.fileId), "the file went up")
        assertTrue(w.cache.pending().any { it.itemId == w.id }, "the item's change still waits")
        w.r.server.emptyResultsVaults.clear()
        assertEquals(ActionResult.Ok, w.c.syncQuietly())
        assertEquals(ActionResult.Ok, w.c.syncQuietly())
        w.serverHolds("Bank kept")
    }

    /** The waiting row is refused for good; the kept save's upload and item then go through. */
    @Test fun theRowIsRefused_theKeptSave() = runBlocking<Unit> {
        val w = walk("W", "K")
        w.r.server.offline = false
        // The first push (the waiting row) is refused for good; every later one is answered.
        w.r.server.rejectItems[w.id] = "item_too_large"
        var pushes = 0
        w.r.server.hold = { route -> if (route == "push" && ++pushes == 2) w.r.server.rejectItems.remove(w.id) }
        w.c.syncQuietly()
        w.r.server.hold = null
        w.r.server.rejectItems.remove(w.id)
        assertTrue(w.r.server.pushes.first().any { it.itemId == w.id && it.item != null }, "the waiting row was sent first")
        println("ET2|refused|rows after the first sync=${w.cache.queueInOrder().size}|pushes=${w.r.server.pushes.size}")
        assertEquals(ActionResult.Ok, w.c.syncQuietly())
        assertEquals(ActionResult.Ok, w.c.syncQuietly())
        w.serverHolds("Bank kept")
    }

    // ---- the other order: a kept save, then a later change that waits ----

    @Test fun aKeptSaveThenALaterEdit_theLaterEditWithTheFile() = runBlocking<Unit> {
        val w = walk("K", "W")
        w.r.server.offline = false
        assertEquals(ActionResult.Ok, w.c.syncQuietly())
        assertEquals(ActionResult.Ok, w.c.syncQuietly())
        w.serverHolds("Bank later")
    }

    // ---- the policy's one attempt before a copy's removal builds each kept save as the finish does ----

    /** The name [w]'s kept save goes out as in a policy's attempt, and whether it names the kept file. */
    private fun attemptOf(w: Walk): Pair<String, Boolean> {
        val put = assertNotNull(assertNotNull(w.c.keptChangesForAttempt()).single().put, "sealed")
        val up = assertNotNull(put.item)
        val doc = w.r.codec.open(w.r.personalKey, SyncItem(put.itemId, put.vaultId, 0, 0, 0, false, false, up.formatVersion, up.attachmentIds, up.blob))
        return doc.name to (w.fileId in up.attachmentIds)
    }

    @Test fun inThePolicysAttempt_aWaitingEditThenAKeptSave_theKeptSave() {
        assertEquals("Bank kept" to true, attemptOf(walk("W", "K")))
    }

    @Test fun inThePolicysAttempt_aKeptSaveThenALaterEdit_theLaterEditWithTheFile() {
        assertEquals("Bank later" to true, attemptOf(walk("K", "W")))
    }

    // ---- a record kept by a build before this rule ----

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    /**
     * The kept save's record made again by hand in the old form (without what waited when it was kept): it reads as before,
     * where any change of its item that waits, or a revision moved since, makes it the older one. Here the waiting change
     * lands first, so only the kept save's file goes onto it: the waiting change's content, with the file.
     */
    @Test fun aRecordOfAnOlderBuild_readsAsBefore() = runBlocking<Unit> {
        val w = walk("W", "K")
        val records = LocalRecords(unlock(w.r), w.r.crypto)
        val opened = records.open(LocalRecords.KEPT_SAVES, assertNotNull(w.s.keptSaves.bytes))
        val plain = (opened as Unsealed.Plain).bytes.decodeToString()
        val saves = json.parseToJsonElement(plain).jsonArray
        val newer = setOf("before", "beforeSeals")
        assertTrue(saves.all { s -> newer.all { it in s.jsonObject } }, "a record of this build names what waited: ${saves.map { it.jsonObject.keys }}")
        val older = JsonArray(saves.map { s -> JsonObject(s.jsonObject.filterKeys { it !in newer }) })
        assertTrue(w.s.keptSaves.write(assertNotNull(records.seal(LocalRecords.KEPT_SAVES, older.toString().encodeToByteArray()))))
        w.reopen()
        w.r.server.offline = false
        assertEquals(ActionResult.Ok, w.c.syncQuietly())
        assertEquals(ActionResult.Ok, w.c.syncQuietly())
        w.serverHolds("Bank latest")
    }
}
