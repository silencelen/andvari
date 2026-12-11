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
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A holder an opening in memory made beside the account's records at rest: an opening that the policy allows carries its
 * records to rest, each kind written as it is or joined to what lies there, and lets it go. What cannot be carried (a
 * kind at rest that cannot be read, a write refused) stays in the holder, beside the records at rest, which the policy's
 * run is handed.
 */
class ContentStoresBesideUntilEmptyTest {
    private val crypto = createCryptoProvider()
    private val origin = "https://vault.example.com"
    private val alice = "55555555-5555-4555-8555-555555555555"

    private class Unreadable : FillSnapshotStore {
        override fun write(bytes: ByteArray) = false
        override fun read(): ByteArray? = throw IllegalStateException("cannot be read")
        override fun delete() {}
    }

    /** Files at rest that cannot be listed until [listable]; each file is put, read and removed as asked. */
    private class Unlistable : BlobStore, StrictBlobStore {
        val inner = InMemoryBlobs()
        var listable = false
        override fun put(id: String, bytes: ByteArray) = inner.put(id, bytes)
        override fun get(id: String) = inner.get(id)
        override fun delete(id: String) = inner.delete(id)
        override fun ids() = inner.ids()
        override fun clear() = inner.clear()
        override fun getOrThrow(id: String) = inner.get(id)
        override fun idsOrThrow(): List<String> = if (listable) inner.ids() else throw IllegalStateException("cannot be listed")
    }

    private class Disk : KeptStorage {
        val records = HashMap<String, FillSnapshotStore>()
        val blobSets = HashMap<String, BlobStore>()
        override fun record(name: String): FillSnapshotStore = records.getOrPut(name) { InMemoryFillSnapshots() }
        override fun blobs(name: String): BlobStore = blobSets.getOrPut(name) { InMemoryBlobs() }
        fun holds(): List<String> = records.filterValues { it is InMemoryFillSnapshots && it.bytes != null }.keys.sorted() + blobSets.filterValues { it.ids().isNotEmpty() }.keys.sorted()
    }

    private fun account(userId: String): OpenedAccount {
        val seed = ByteArray(32) { 4 }
        val identity = crypto.boxKeypairFromSeed(seed)
        val personal = "44444444-4444-4444-8444-444444444444"
        val genesis = VerifiedGenesis(GenesisFieldsRig.of(userId, Bytes.toB64(identity.publicKey), "instance", personal, 0), "00".repeat(32))
        return OpenedAccount(userId, ByteArray(32) { 1 }, identity, crypto.signKeypairFromSeed(seed), genesis, personal, ByteArray(32) { 7 })
    }

    private fun ContentStores.opening(allowed: Boolean) = keeping(account(alice), origin, offlineCacheAllowed = allowed)

    /** The records of one kind, read the same way for each kind. */
    private enum class Kind(val write: (ContentKeeping) -> Unit, val read: (ContentKeeping) -> ByteArray?) {
        MOVES({ it.moves.write(byteArrayOf(1)) }, { it.moves.read() }),
        KEPT_SAVES({ it.keptSaves.write(byteArrayOf(1)) }, { it.keptSaves.read() }),
        FILES({ it.files.put("f1", byteArrayOf(1)) }, { it.files.get("f1") }),
        APPLIED({ it.applied.write(byteArrayOf(1)) }, { it.applied.read() }),
    }

    /** Records at rest of [kinds] by an opening at rest; then an opening in memory beside them; then an allowed one. */
    private fun bed(vararg kinds: Kind): Pair<Disk, ContentStores> {
        val disk = Disk()
        val stores = ContentStores(crypto, disk, InMemorySaveQueue())
        val atRest = stores.opening(allowed = true)
        kinds.forEach { it.write(atRest) }
        stores.opening(allowed = false)
        assertTrue(stores.inMemory(origin, alice), "the opening beside the records at rest is in memory")
        return disk to stores
    }

    /** The course of the fault: the run is handed the save kept at rest after an allowed opening between. */
    @Test fun theRunIsHandedTheSaveAtRestAfterAnAllowedOpening() {
        val (disk, stores) = bed(Kind.KEPT_SAVES)
        val allowed = stores.opening(allowed = true)
        assertContentEquals(byteArrayOf(1), allowed.keptSaves.read(), "the allowed opening reads the save at rest")
        val run = stores.keepingForWipe(account(alice), origin)
        assertContentEquals(byteArrayOf(1), run.keptSaves.read(), "the run is handed the save kept at rest")
        stores.drop(origin, alice, CopyDeletion.POLICY_FORBIDS_OFFLINE_COPY)
        assertEquals(emptyList(), disk.holds(), "the removal takes it")
    }

    /** A save of the allowed opening between is kept at rest: the run is handed it, and nothing waits in memory. */
    @Test fun theAllowedOpeningsSaveIsKeptAtRest() {
        val (disk, stores) = bed(Kind.KEPT_SAVES)
        stores.opening(allowed = true).keptSaves.write(byteArrayOf(2))
        assertContentEquals(byteArrayOf(2), stores.keepingForWipe(account(alice), origin).keptSaves.read(), "the run: the save at rest")
        stores.drop(origin, alice, CopyDeletion.POLICY_FORBIDS_OFFLINE_COPY)
        assertEquals(emptyList(), disk.holds())
        assertNull(stores.opening(allowed = false).keptSaves.read(), "nothing waits in memory")
        assertTrue(!stores.holdsKeptInMemory(origin, alice))
    }

    /** Every kind alone at rest is the allowed opening's, the empty holder let go. */
    @Test fun everyKindAtRestIsTheAllowedOpenings() {
        for (kind in Kind.entries) {
            val (_, stores) = bed(kind)
            val allowed = stores.opening(allowed = true)
            assertContentEquals(byteArrayOf(1), kind.read(allowed), "$kind: the allowed opening reads it at rest")
            assertContentEquals(byteArrayOf(1), kind.read(stores.keepingForWipe(account(alice), origin)), "$kind: the run is handed it")
        }
    }

    /** A record at rest that cannot be read is not nothing: the holder stays beside. */
    @Test fun aRecordAtRestThatCannotBeReadKeepsTheHolderBeside() {
        val (disk, stores) = bed()
        val prefix = ItemCacheNames.keptPrefix(crypto, origin, alice)
        disk.records[prefix + ContentStores.KEPT_SAVES] = Unreadable()
        stores.opening(allowed = true).keptSaves.write(byteArrayOf(2))
        val run = stores.keepingForWipe(account(alice), origin)
        assertTrue(runCatching { run.keptSaves.read() }.isFailure, "the run is handed the record at rest, unreadable as it is")
    }

    private val prefix get() = ItemCacheNames.keptPrefix(crypto, origin, alice)

    /** A holder with [kinds] (each its own bytes) beside nothing at rest: the run removed what was there. */
    private fun holderAfterRemoval(vararg kinds: Kind): Pair<Disk, ContentStores> {
        val (disk, stores) = bed(Kind.KEPT_SAVES)
        stores.drop(origin, alice, CopyDeletion.POLICY_FORBIDS_OFFLINE_COPY)
        assertEquals(emptyList(), disk.holds(), "removed")
        val beside = stores.opening(allowed = false)
        kinds.forEach { it.write(beside) }
        return disk to stores
    }

    /** After a removal: the holder's records, each kind as it is, lie at rest after an allowed opening; a started app finds them. */
    @Test fun afterARemovalTheAllowedOpeningCarriesTheHolderToRest() {
        val (disk, stores) = holderAfterRemoval(*Kind.entries.toTypedArray())
        val allowed = stores.opening(allowed = true)
        assertTrue(!stores.inMemory(origin, alice), "the holder is gone")
        for (kind in Kind.entries) assertContentEquals(byteArrayOf(1), kind.read(allowed), "$kind: the allowed opening reads it at rest")
        assertEquals(4, disk.holds().size, "every kind at rest")
        val started = ContentStores(crypto, disk, InMemorySaveQueue()).opening(allowed = true)
        for (kind in Kind.entries) assertContentEquals(byteArrayOf(1), kind.read(started), "$kind: a started app finds it")
    }

    /** The files at rest refuse the second kind's write: nothing lost, nothing doubled; the next allowed opening carries the rest. */
    @Test fun aRefusedWriteKeepsTheRestInTheHolder() {
        val (disk, stores) = holderAfterRemoval(Kind.KEPT_SAVES, Kind.MOVES)
        val moves = InMemoryFillSnapshots().also { it.refuse = true }
        disk.records[prefix + ContentStores.MOVES] = moves
        val first = stores.opening(allowed = true)
        assertTrue(stores.inMemory(origin, alice), "the holder stays with what was not written")
        assertContentEquals(byteArrayOf(1), first.moves.read(), "its moves")
        assertNull(first.keptSaves.read(), "not its saves: they are at rest")
        assertContentEquals(byteArrayOf(1), stores.keepingForWipe(account(alice), origin).keptSaves.read(), "the saves at rest, once")
        assertNull(stores.keepingForWipe(account(alice), origin).moves.read(), "no moves at rest")
        moves.refuse = false
        val next = stores.opening(allowed = true)
        assertTrue(!stores.inMemory(origin, alice), "the next allowed opening carries the rest")
        assertContentEquals(byteArrayOf(1), next.moves.read())
        assertContentEquals(byteArrayOf(1), next.keptSaves.read())
    }

    /** A kind at rest that cannot be read is not written over: the holder keeps that kind and stays beside. */
    @Test fun aKindAtRestThatCannotBeReadKeepsTheHoldersOwn() {
        val (disk, stores) = holderAfterRemoval(Kind.KEPT_SAVES, Kind.MOVES)
        var writes = 0
        disk.records[prefix + ContentStores.KEPT_SAVES] = object : FillSnapshotStore {
            override fun write(bytes: ByteArray): Boolean = true.also { writes++ }
            override fun read(): ByteArray? = throw IllegalStateException("cannot be read")
            override fun delete() {}
        }
        val allowed = stores.opening(allowed = true)
        assertEquals(0, writes, "nothing written over it")
        assertTrue(stores.inMemory(origin, alice), "the holder stays beside")
        assertContentEquals(byteArrayOf(1), allowed.keptSaves.read(), "with its saves")
        assertNull(allowed.moves.read(), "its moves are at rest")
        assertTrue(runCatching { stores.keepingForWipe(account(alice), origin).keptSaves.read() }.isFailure, "the run is handed the record at rest")
    }

    /** Moves at rest and in the holder: joined, the holder's standing for the same move. */
    @Test fun movesAreJoinedTheHoldersStanding() {
        val records = LocalRecords(account(alice), crypto)
        fun move(gesture: String) = KeptMove(KeptGesture(gesture, "i", "v", 1, "t", "n", false, emptyList()))
        fun ContentKeeping.store() = ContentMoves.SealedStore(moves, records) {}
        val (_, stores) = bed()
        stores.opening(allowed = true).store().save(mapOf("a" to move("rest-a"), "b" to move("rest-b")))
        stores.opening(allowed = false).store().save(mapOf("a" to move("mine-a"), "c" to move("mine-c")))
        val allowed = stores.opening(allowed = true)
        assertTrue(!stores.inMemory(origin, alice), "carried")
        val joined = assertIs<KeptRead.Read<Map<String, KeptMove>>>(allowed.store().load()).value
        assertEquals(mapOf("a" to "mine-a", "b" to "rest-b", "c" to "mine-c"), joined.mapValues { it.value.gesture.gestureId })
    }

    /** The list of automatic saves at rest and in the holder: joined, every record and every hold once. */
    @Test fun theListOfAutomaticSavesIsJoined() {
        val (_, stores) = bed()
        stores.opening(allowed = true).applied.write("""{"records":["r1","r2"],"held":["h1"]}""".encodeToByteArray())
        stores.opening(allowed = false).applied.write("""{"records":["r3"],"held":["h1","h2"]}""".encodeToByteArray())
        val allowed = stores.opening(allowed = true)
        assertTrue(!stores.inMemory(origin, alice), "carried")
        val o = Json.parseToJsonElement(assertNotNull(allowed.applied.read()).decodeToString()).jsonObject
        assertEquals(listOf("r1", "r2", "r3"), o.getValue("records").jsonArray.map { it.jsonPrimitive.content })
        assertEquals(listOf("h1", "h2"), o.getValue("held").jsonArray.map { it.jsonPrimitive.content })
    }

    /** Nothing at rest: an allowed opening takes the holder up; and so after the run removed the records at rest. */
    @Test fun withNothingAtRestTheAllowedOpeningTakesTheHolderUp() {
        run {
            val (_, stores) = bed()
            stores.opening(allowed = true).keptSaves.write(byteArrayOf(2))
            assertContentEquals(byteArrayOf(2), stores.keepingForWipe(account(alice), origin).keptSaves.read(), "the run is handed the holder")
        }
        val (disk, stores) = bed(Kind.KEPT_SAVES, Kind.MOVES)
        stores.opening(allowed = true).keptSaves.write(byteArrayOf(2))
        assertContentEquals(byteArrayOf(1), stores.keepingForWipe(account(alice), origin).moves.read(), "the run: the records at rest")
        stores.drop(origin, alice, CopyDeletion.POLICY_FORBIDS_OFFLINE_COPY)
        assertEquals(emptyList(), disk.holds(), "removed")
        val next = stores.opening(allowed = true)
        assertNull(next.keptSaves.read(), "the allowed opening's save lay at rest and went with the run that saw it")
        assertNull(next.moves.read(), "and nothing else")
        val run = stores.keepingForWipe(account(alice), origin)
        assertNull(run.keptSaves.read(), "a later run is handed nothing")
        stores.drop(origin, alice, CopyDeletion.POLICY_FORBIDS_OFFLINE_COPY)
        assertNull(stores.opening(allowed = false).keptSaves.read(), "and its removal takes the holder")
    }

    private fun ContentStores.run() = keepingForWipe(account(alice), origin)
    private fun ContentStores.removal() = drop(origin, alice, CopyDeletion.POLICY_FORBIDS_OFFLINE_COPY)

    /** Moves at rest that refuse every write, put in place of what lies there. */
    private fun Disk.refusedMoves() = InMemoryFillSnapshots().also { it.refuse = true; records[prefix + ContentStores.MOVES] = it }

    /**
     * A holder the removal made for the list of automatic saves; a save (2) and a move (3) kept in it; then an allowed
     * opening whose moves' write is refused: the save is carried to rest, the move stays in the holder.
     */
    private fun partialCarryInTheRemovalsHolder(): Triple<Disk, ContentStores, InMemoryFillSnapshots> {
        val disk = Disk()
        val stores = ContentStores(crypto, disk, InMemorySaveQueue())
        stores.opening(allowed = true).applied.write("""{"records":["r1"],"held":[]}""".encodeToByteArray())
        stores.run()
        stores.removal()
        assertTrue(stores.inMemory(origin, alice), "the removal keeps the list in a holder")
        stores.opening(allowed = false).also {
            it.keptSaves.write(byteArrayOf(2))
            it.moves.write(byteArrayOf(3))
        }
        val moves = disk.refusedMoves()
        stores.opening(allowed = true)
        assertTrue(stores.inMemory(origin, alice), "the move stays in the holder")
        return Triple(disk, stores, moves)
    }

    /** The removal's holder, carried in part: the run is handed the save at rest, and the removal leaves the move to its opening. */
    @Test fun theRemovalsHolderCarriedInPartHandsTheRunTheSaveAtRest() {
        val (_, stores, _) = partialCarryInTheRemovalsHolder()
        assertContentEquals(byteArrayOf(2), stores.run().keptSaves.read(), "the run is handed the save carried to rest")
        stores.removal()
        val after = stores.opening(allowed = false)
        assertContentEquals(byteArrayOf(3), after.moves.read(), "the move waits in the holder")
        assertNull(after.keptSaves.read(), "the save went with the run that was handed it")
    }

    /** A holder whose first carry was refused whole, then carried in part: the run is handed the save at rest. */
    @Test fun aHolderRefusedWholeThenCarriedInPartHandsTheRunTheSaveAtRest() {
        val disk = Disk()
        val stores = ContentStores(crypto, disk, InMemorySaveQueue())
        stores.opening(allowed = false).also {
            it.keptSaves.write(byteArrayOf(2))
            it.moves.write(byteArrayOf(3))
        }
        disk.refusedMoves()
        val saves = InMemoryFillSnapshots().also { it.refuse = true; disk.records[prefix + ContentStores.KEPT_SAVES] = it }
        stores.opening(allowed = true)
        assertTrue(stores.inMemory(origin, alice), "nothing carried")
        assertContentEquals(byteArrayOf(2), stores.run().keptSaves.read(), "nothing at rest: the run is handed the holder")
        saves.refuse = false
        stores.opening(allowed = true)
        assertContentEquals(byteArrayOf(2), saves.bytes, "the save is carried to rest")
        assertContentEquals(byteArrayOf(2), stores.run().keptSaves.read(), "the run is handed the save at rest")
        stores.removal()
        assertContentEquals(byteArrayOf(3), stores.opening(allowed = false).moves.read(), "the move waits in the holder")
    }

    /** After a carry in part, an allowed opening that carries everything lets the holder go: all of it at rest, once. */
    @Test fun aLaterFullCarryLetsTheHolderGo() {
        val (disk, stores, moves) = partialCarryInTheRemovalsHolder()
        moves.refuse = false
        val next = stores.opening(allowed = true)
        assertTrue(!stores.inMemory(origin, alice), "the holder is let go")
        assertContentEquals(byteArrayOf(3), next.moves.read())
        assertContentEquals(byteArrayOf(2), next.keptSaves.read())
        val started = ContentStores(crypto, disk, InMemorySaveQueue()).opening(allowed = true)
        assertContentEquals(byteArrayOf(2), started.keptSaves.read(), "a started app finds the save")
        assertContentEquals(byteArrayOf(3), started.moves.read(), "and the move")
    }

    /** Once the records at rest hold nothing again, the holder carried in part is handed to the run, as one beside nothing. */
    @Test fun withNothingLeftAtRestTheHolderCarriedInPartIsTheRuns() {
        val (disk, stores, _) = partialCarryInTheRemovalsHolder()
        stores.run()
        stores.removal()
        assertEquals(emptyList(), disk.holds(), "the removal took the records at rest")
        // The list of automatic saves crossed the removal into the holder: kept there too, so that nothing lies at rest.
        disk.refused(ContentStores.APPLIED)
        stores.opening(allowed = true)
        assertTrue(stores.inMemory(origin, alice), "the move is refused again")
        assertContentEquals(byteArrayOf(3), stores.run().moves.read(), "the run is handed the holder")
        stores.removal()
        assertNull(stores.opening(allowed = false).moves.read(), "and its removal takes it")
    }

    /** Files at rest that cannot be listed: nothing is carried and nothing lost; the next allowed opening carries all. */
    @Test fun filesAtRestThatCannotBeListedCarryNothingUntilTheyCan() {
        val (disk, stores) = holderAfterRemoval(Kind.KEPT_SAVES, Kind.FILES)
        val files = Unlistable().also { disk.blobSets[prefix + ContentStores.FILES] = it }
        val first = stores.opening(allowed = true)
        assertTrue(stores.inMemory(origin, alice), "the holder stays")
        assertContentEquals(byteArrayOf(1), first.keptSaves.read(), "with its save")
        assertContentEquals(byteArrayOf(1), first.files.get("f1"), "and its file")
        assertEquals(emptyList(), disk.holds(), "nothing at rest")
        files.listable = true
        val next = stores.opening(allowed = true)
        assertTrue(!stores.inMemory(origin, alice), "the next allowed opening carries all")
        assertContentEquals(byteArrayOf(1), next.keptSaves.read())
        assertContentEquals(byteArrayOf(1), next.files.get("f1"))
        assertEquals(listOf("f1"), files.inner.ids(), "the file at rest once")
    }

    /** A list of automatic saves of [records] and [held]. */
    private fun autoList(vararg records: String, held: List<String> = emptyList()) =
        """{"records":[${records.joinToString(",") { "\"$it\"" }}],"held":[${held.joinToString(",") { "\"$it\"" }}]}""".encodeToByteArray()

    private fun ByteArray?.records(): List<String> =
        Json.parseToJsonElement(assertNotNull(this, "a list").decodeToString()).jsonObject.getValue("records").jsonArray.map { it.jsonPrimitive.content }

    private fun ByteArray?.held(): List<String> =
        Json.parseToJsonElement(assertNotNull(this, "a list").decodeToString()).jsonObject.getValue("held").jsonArray.map { it.jsonPrimitive.content }

    /** A record at rest of [kind] that refuses every write, put in place of what lies there. */
    private fun Disk.refused(kind: String) = InMemoryFillSnapshots().also { it.refuse = true; records[prefix + kind] = it }

    /**
     * The removal's holder holds the list, a save and a move; an allowed opening carries the list to rest and is refused
     * the save and the move, so the holder stays and holds no list. The removal then takes the list across from rest.
     */
    @Test fun theListCarriedToRestBesideAHolderThatStaysOutlastsTheRemoval() {
        val disk = Disk()
        val stores = ContentStores(crypto, disk, InMemorySaveQueue())
        stores.opening(allowed = true).applied.write(autoList("r1"))
        stores.run()
        stores.removal()
        stores.opening(allowed = false).also {
            it.keptSaves.write(byteArrayOf(2))
            it.moves.write(byteArrayOf(3))
        }
        disk.refused(ContentStores.KEPT_SAVES)
        disk.refused(ContentStores.MOVES)
        stores.opening(allowed = true)
        assertTrue(stores.inMemory(origin, alice), "the save and the move stay in the holder")
        assertEquals(listOf("r1"), (disk.records.getValue(prefix + ContentStores.APPLIED) as InMemoryFillSnapshots).bytes.records(), "the list carried to rest")
        assertEquals(listOf("r1"), stores.run().applied.read().records(), "the run is handed the list at rest")
        stores.removal()
        assertEquals(emptyList(), disk.holds(), "the removal took the records at rest")
        val after = stores.opening(allowed = false)
        assertContentEquals(byteArrayOf(2), after.keptSaves.read(), "the save waits")
        assertEquals(listOf("r1"), after.applied.read().records(), "the list the person was shown outlasts the removal")
    }

    /** A holder that stays with a list of its own, nothing of it at rest: the holder's list crosses, as before. */
    @Test fun aHoldersOwnListWithNoneAtRestCrossesTheRemoval() {
        val disk = Disk()
        val stores = ContentStores(crypto, disk, InMemorySaveQueue())
        stores.opening(allowed = true).applied.write(autoList("r1"))
        stores.run()
        stores.removal()
        stores.opening(allowed = false).also {
            it.keptSaves.write(byteArrayOf(2))
            it.moves.write(byteArrayOf(3))
        }
        disk.refused(ContentStores.APPLIED)
        disk.refused(ContentStores.MOVES)
        stores.opening(allowed = true)
        assertTrue(stores.inMemory(origin, alice), "the list and the move stay in the holder, the save is carried")
        assertContentEquals(byteArrayOf(2), stores.run().keptSaves.read(), "the run is handed the save at rest")
        stores.removal()
        assertEquals(emptyList(), disk.holds(), "the removal took the records at rest")
        val after = stores.opening(allowed = false)
        assertContentEquals(byteArrayOf(3), after.moves.read(), "the move waits")
        assertEquals(listOf("r1"), after.applied.read().records(), "the holder's list crosses")
    }

    /** No holder, a list at rest: it crosses the removal into memory, as before. */
    @Test fun aListAtRestWithNoHolderCrossesTheRemoval() {
        val disk = Disk()
        val stores = ContentStores(crypto, disk, InMemorySaveQueue())
        stores.opening(allowed = true).applied.write(autoList("r1", "r2"))
        assertTrue(!stores.inMemory(origin, alice), "no holder")
        stores.run()
        stores.removal()
        assertEquals(emptyList(), disk.holds(), "nothing left at rest")
        assertEquals(listOf("r1", "r2"), stores.opening(allowed = false).applied.read().records(), "the list at rest crosses")
    }

    /** A list at rest and one in a holder beside it: what crosses is the two joined, the list at rest first, every hold once. */
    @Test fun aListAtRestAndOneInTheHolderCrossJoined() {
        val (disk, stores) = bed()
        stores.opening(allowed = true).applied.write(autoList("r1", "r2", held = listOf("h1")))
        stores.opening(allowed = false).applied.write(autoList("r3", "r1", held = listOf("h1", "h2")))
        assertTrue(stores.inMemory(origin, alice), "the holder beside the list at rest")
        stores.removal()
        assertEquals(emptyList(), disk.holds(), "nothing left at rest")
        val crossed = stores.opening(allowed = false).applied.read()
        assertEquals(listOf("r1", "r2", "r3", "r1"), crossed.records(), "every record of both, the later r1 last")
        assertEquals(listOf("h1", "h2"), crossed.held(), "every hold once")
    }

    /** A list at rest that cannot be read, a holder with none: nothing is thrown, the copy goes, and no list crosses. */
    @Test fun aListAtRestThatCannotBeReadBesideAHolderWithNoneCrossesNothing() {
        val (disk, stores) = bed(Kind.KEPT_SAVES)
        stores.opening(allowed = false).moves.write(byteArrayOf(3))
        disk.records[prefix + ContentStores.APPLIED] = Unreadable()
        stores.removal()
        assertEquals(emptyList(), disk.holds(), "the copy at rest is taken")
        val after = stores.opening(allowed = false)
        assertContentEquals(byteArrayOf(3), after.moves.read(), "the holder's move waits")
        assertNull(after.applied.read(), "no list crosses")
    }
}
