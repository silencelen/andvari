package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.BlobStore
import io.silencelen.andvari.core.app.FillSnapshotStore
import io.silencelen.andvari.core.app.InMemoryBlobs
import io.silencelen.andvari.core.app.InMemoryFillSnapshots
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.client.items.CopyDeletion
import io.silencelen.andvari.core.client.items.ItemCacheNames
import io.silencelen.andvari.core.client.onboard.OpenedAccount
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.trust.GenesisFieldsRig
import io.silencelen.andvari.core.trust.VerifiedGenesis
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The carry of a holder's records to rest at an opening that the policy allows, where a write is refused part-way: the
 * kept saves and the files they name cross together or not at all, each kind that was refused stays in the holder once,
 * the list of automatic saves is back at rest at every allowed opening and never grows, and the cap of the list holds
 * after a join.
 */
class ContentStoresCarryToRestTest {
    private val crypto = createCryptoProvider()
    private val origin = "https://vault.example.com"
    private val alice = "55555555-5555-4555-8555-555555555555"

    /** Files that refuse a put of the ids in [refused]. */
    private class Blobs : BlobStore {
        val inner = InMemoryBlobs()
        val refused = HashSet<String>()
        var puts = 0
        var lists = 0
        override fun put(id: String, bytes: ByteArray): Boolean {
            if (id in refused) return false
            puts++
            return inner.put(id, bytes)
        }
        override fun get(id: String): ByteArray? = inner.get(id)
        override fun delete(id: String) = inner.delete(id)
        override fun ids(): List<String> = inner.ids().also { lists++ }
        override fun clear() = inner.clear()
    }

    private class Disk : KeptStorage {
        val records = HashMap<String, InMemoryFillSnapshots>()
        val blobSets = HashMap<String, Blobs>()
        override fun record(name: String): FillSnapshotStore = records.getOrPut(name) { InMemoryFillSnapshots() }
        override fun blobs(name: String): BlobStore = blobSets.getOrPut(name) { Blobs() }
        fun holds(): List<String> = records.filterValues { it.bytes != null }.keys.sorted() + blobSets.filterValues { it.inner.ids().isNotEmpty() }.keys.sorted()
    }

    private fun account(userId: String): OpenedAccount {
        val seed = ByteArray(32) { 4 }
        val identity = crypto.boxKeypairFromSeed(seed)
        val personal = "44444444-4444-4444-8444-444444444444"
        val genesis = VerifiedGenesis(GenesisFieldsRig.of(userId, Bytes.toB64(identity.publicKey), "instance", personal, 0), "00".repeat(32))
        return OpenedAccount(userId, ByteArray(32) { 1 }, identity, crypto.signKeypairFromSeed(seed), genesis, personal, ByteArray(32) { 7 })
    }

    private val prefix get() = ItemCacheNames.keptPrefix(crypto, origin, alice)
    private fun ContentStores.opening(allowed: Boolean) = keeping(account(alice), origin, offlineCacheAllowed = allowed)
    private fun ContentStores.run() = keepingForWipe(account(alice), origin)
    private fun ContentStores.removal() = drop(origin, alice, CopyDeletion.POLICY_FORBIDS_OFFLINE_COPY)
    private fun bounded(block: () -> Unit) = runBlocking { withTimeout(30_000) { block() } }

    private fun Disk.rec(kind: String) = records.getOrPut(prefix + kind) { InMemoryFillSnapshots() }
    private fun Disk.files() = blobSets.getOrPut(prefix + ContentStores.FILES) { Blobs() }

    private fun autoList(vararg records: String, held: List<String> = emptyList()) =
        """{"records":[${records.joinToString(",") { "\"$it\"" }}],"held":[${held.joinToString(",") { "\"$it\"" }}]}""".encodeToByteArray()

    private fun ByteArray?.records(): List<String> =
        Json.parseToJsonElement(assertNotNull(this, "a list").decodeToString()).jsonObject.getValue("records").jsonArray.map { it.jsonPrimitive.content }

    private fun ByteArray?.held(): List<String> =
        Json.parseToJsonElement(assertNotNull(this, "a list").decodeToString()).jsonObject.getValue("held").jsonArray.map { it.jsonPrimitive.content }

    private fun Disk.refused(kind: String) = InMemoryFillSnapshots().also { it.refuse = true; records[prefix + kind] = it }
    private fun Disk.rest(kind: String): ByteArray? = records[prefix + kind]?.bytes

    /**
     * The removal's holder with the list r1, then save 2 and move 3 from a forbidding opening; [refuse] kinds at rest
     * refuse writes; an allowed opening carries what it can. Returns the disk and the stores.
     */
    private fun holderBesideTheListAtRest(vararg refuse: String): Pair<Disk, ContentStores> {
        val disk = Disk()
        val stores = ContentStores(crypto, disk, InMemorySaveQueue())
        stores.opening(allowed = true).applied.write(autoList("r1"))
        stores.run()
        stores.removal()
        assertTrue(stores.inMemory(origin, alice), "the removal's holder holds the list")
        stores.opening(allowed = false).also {
            it.keptSaves.write(byteArrayOf(2))
            it.moves.write(byteArrayOf(3))
        }
        refuse.forEach { disk.refused(it) }
        stores.opening(allowed = true)
        assertTrue(stores.inMemory(origin, alice), "the holder stays")
        assertEquals(listOf("r1"), disk.rest(ContentStores.APPLIED).records(), "the list carried to rest")
        return disk to stores
    }

    /**
     * The second file's put is refused: nothing is lost or doubled; the saves stay in the holder with both files, so a save
     * never names a file that is not beside it; a run between counts nothing of the holder; the next opening carries all.
     */
    @Test fun theSecondFileRefusedKeepsTheSavesAndFilesInTheHolder() {
        val disk = Disk()
        val stores = ContentStores(crypto, disk, InMemorySaveQueue())
        stores.opening(allowed = false).also {
            it.keptSaves.write(byteArrayOf(5))
            it.files.put("f1", byteArrayOf(1))
            it.files.put("f2", byteArrayOf(2))
        }
        val files = disk.blobSets.getOrPut(prefix + ContentStores.FILES) { Blobs() }
        files.refused += "f2"
        val first = stores.opening(allowed = true)
        assertTrue(stores.inMemory(origin, alice), "the holder stays")
        assertContentEquals(byteArrayOf(5), first.keptSaves.read(), "the opening reads its save in the holder")
        assertEquals(setOf("f1", "f2"), first.files.ids().toSet(), "with both files")
        assertNull(disk.rec(ContentStores.KEPT_SAVES).bytes, "no save record at rest")
        val stray = files.inner.ids()
        val run = stores.run()
        assertNull(run.keptSaves.read(), "the run is handed no save")
        stores.removal()
        assertEquals(emptyList(), files.inner.ids(), "the removal takes the stray file")
        files.refused.clear()
        val next = stores.opening(allowed = true)
        assertTrue(!stores.inMemory(origin, alice), "carried: stray at rest before was $stray")
        assertContentEquals(byteArrayOf(5), next.keptSaves.read())
        assertEquals(setOf("f1", "f2"), next.files.ids().toSet())
    }

    /**
     * A holder the removal made (not beside the records at rest) that takes a save and a file from a forbidding opening,
     * and whose file is refused at an allowed one: the list of automatic saves is carried, the save and the file stay in
     * the holder together, and the next allowed opening carries both.
     */
    @Test fun aPartialCarryOfARemovalsHolderKeepsTheSaveWithItsFile() {
        val disk = Disk()
        val stores = ContentStores(crypto, disk, InMemorySaveQueue())
        stores.opening(allowed = true).applied.write(autoList("r1"))
        stores.run()
        stores.removal()
        assertTrue(stores.inMemory(origin, alice), "the removal's holder holds the list")
        stores.opening(allowed = false).also {
            it.keptSaves.write(byteArrayOf(5))
            it.files.put("f1", byteArrayOf(1))
        }
        val files = disk.files()
        files.refused += "f1"
        val first = stores.opening(allowed = true)
        assertTrue(stores.inMemory(origin, alice), "the holder stays")
        assertEquals(listOf("r1"), disk.rest(ContentStores.APPLIED).records(), "the list is carried to rest")
        assertContentEquals(byteArrayOf(5), first.keptSaves.read(), "the opening reads its save in the holder")
        assertEquals(setOf("f1"), first.files.ids().toSet(), "with its file")
        assertNull(disk.rest(ContentStores.KEPT_SAVES), "no save record at rest")
        assertEquals(emptyList(), files.inner.ids(), "no file at rest")
        files.refused.clear()
        val next = stores.opening(allowed = true)
        assertFalse(stores.inMemory(origin, alice), "carried whole and let go")
        assertContentEquals(byteArrayOf(5), next.keptSaves.read())
        assertEquals(setOf("f1"), next.files.ids().toSet())
        assertEquals(listOf("r1"), next.applied.read().records(), "the list stays once")
    }

    /** Two lists joined hold the cap of the records and of the holds, each hold once, the holder's own last. */
    @Test fun joinedListsHoldTheCap() = bounded {
        val rest = autoList(*Array(150) { "a$it" }, held = List(150) { "h$it" })
        val mine = autoList(*Array(150) { "b$it" }, "a0", held = List(150) { "h${it + 100}" })
        val joined = ContentSaves.joinedApplied(rest, mine)
        val records = joined.records()
        assertEquals(ContentSaves.MAX_LISTED, records.size, "the cap of the list")
        assertEquals("a0", records.last(), "the holder's own last")
        assertEquals((List(150) { "a$it" } + List(150) { "b$it" } + "a0").takeLast(ContentSaves.MAX_LISTED), records)
        val held = joined.held()
        assertEquals(ContentSaves.MAX_LISTED, held.size, "the cap of the holds")
        assertEquals(held.distinct(), held, "every hold once")
    }

    /** The list at rest and the holder's, joined across a removal, hold the cap: the holder's, the newer. */
    @Test fun listsJoinedAcrossTheRemovalHoldTheCap() = bounded {
        val disk = Disk()
        val stores = ContentStores(crypto, disk, InMemorySaveQueue())
        stores.opening(allowed = true).applied.write(autoList(*Array(200) { "a$it" }))
        stores.opening(allowed = false).applied.write(autoList(*Array(200) { "b$it" }))
        stores.removal()
        val crossed = stores.opening(allowed = false).applied.read().records()
        assertEquals(List(200) { "b$it" }, crossed, "the cap after the join: the holder's, the newer")
    }

    /**
     * A holder beside the list at rest whose save and move are refused at every allowed opening: at each turn the list is
     * back at rest once, the run is handed it and not the holder's records, the removal takes what lies at rest, and the
     * holder's save and move wait once.
     */
    @Test fun threeTurnsTheListDoesNotGrowAndTheHoldersRecordsStayOnce() = bounded {
        val (disk, stores) = holderBesideTheListAtRest(ContentStores.KEPT_SAVES, ContentStores.MOVES)
        repeat(3) { turn ->
            if (turn > 0) {
                stores.opening(allowed = true)
                assertTrue(stores.inMemory(origin, alice), "turn $turn: the holder stays")
                assertEquals(listOf("r1"), disk.rest(ContentStores.APPLIED).records(), "turn $turn: the list carried to rest once")
            }
            val run = stores.run()
            assertEquals(listOf("r1"), run.applied.read().records(), "turn $turn: the run is handed the list at rest")
            assertNull(run.keptSaves.read(), "turn $turn: the run is not handed the holder's save")
            assertNull(run.moves.read(), "turn $turn: nor its move")
            stores.removal()
            assertEquals(emptyList(), disk.holds(), "turn $turn: nothing at rest")
            val after = stores.opening(allowed = false)
            assertEquals(listOf("r1"), after.applied.read().records(), "turn $turn: the list's length stays")
            assertContentEquals(byteArrayOf(2), after.keptSaves.read(), "turn $turn: the save waits once")
            assertContentEquals(byteArrayOf(3), after.moves.read(), "turn $turn: the move waits once")
        }
    }

    /** Once the kinds at rest take writes again, the holder is carried whole and let go; the run then has everything once. */
    @Test fun afterTheTurnsTheHolderIsLetGoAndTheRunHasAllOnce() = bounded {
        val (disk, stores) = holderBesideTheListAtRest(ContentStores.KEPT_SAVES, ContentStores.MOVES)
        stores.run()
        stores.removal()
        disk.records.remove(prefix + ContentStores.KEPT_SAVES)
        disk.records.remove(prefix + ContentStores.MOVES)
        stores.opening(allowed = true)
        assertFalse(stores.inMemory(origin, alice), "the holder is let go")
        val run = stores.run()
        assertEquals(listOf("r1"), run.applied.read().records())
        assertContentEquals(byteArrayOf(2), run.keptSaves.read(), "the save handed to the run")
        assertContentEquals(byteArrayOf(3), run.moves.read(), "the move handed to the run")
        stores.removal()
        val after = stores.opening(allowed = false)
        assertEquals(listOf("r1"), after.applied.read().records())
        assertNull(after.keptSaves.read(), "nothing waits twice")
        assertNull(after.moves.read())
    }
}
