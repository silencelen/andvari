package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.BlobStore
import io.silencelen.andvari.core.app.FillSnapshotStore
import io.silencelen.andvari.core.app.InMemoryBlobs
import io.silencelen.andvari.core.app.InMemoryFillSnapshots
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.client.items.CopyDeletion
import io.silencelen.andvari.core.client.onboard.OpenedAccount
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.trust.GenesisFieldsRig
import io.silencelen.andvari.core.trust.VerifiedGenesis
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The wipe of a copy counted earlier ([ContentStores.dropAtRest]) removes the account's kept records at rest and leaves
 * what this process holds in memory for it: the records of an opening in memory and the notes of what a lock overtook.
 * The drop of every other end ([ContentStores.drop]) still takes the records in memory. The notes of what a lock
 * overtook stay through a sign-out and a policy's removal, with their record at rest, so that the next opening can
 * tell them; forgetting the server takes them.
 */
class ContentStoresDropAtRestTest {
    private val crypto = createCryptoProvider()
    private val origin = "https://vault.example.com"
    private val alice = "55555555-5555-4555-8555-555555555555"

    private class Disk : KeptStorage {
        val records = HashMap<String, InMemoryFillSnapshots>()
        val blobSets = HashMap<String, InMemoryBlobs>()
        override fun record(name: String): FillSnapshotStore = records.getOrPut(name) { InMemoryFillSnapshots() }
        override fun blobs(name: String): BlobStore = blobSets.getOrPut(name) { InMemoryBlobs() }
        fun holds(): List<String> = records.filterValues { it.bytes != null }.keys.sorted() + blobSets.filterValues { it.ids().isNotEmpty() }.keys.sorted()
    }

    private fun account(userId: String): OpenedAccount {
        val seed = ByteArray(32) { 4 }
        val identity = crypto.boxKeypairFromSeed(seed)
        val personal = "44444444-4444-4444-8444-444444444444"
        val genesis = VerifiedGenesis(GenesisFieldsRig.of(userId, Bytes.toB64(identity.publicKey), "instance", personal, 0), "00".repeat(32))
        return OpenedAccount(userId, ByteArray(32) { 1 }, identity, crypto.signKeypairFromSeed(seed), genesis, personal, ByteArray(32) { 7 })
    }

    private fun keep(k: ContentKeeping, b: Byte) {
        k.moves.write(byteArrayOf(b))
        k.keptSaves.write(byteArrayOf(b))
        k.files.put("f$b", byteArrayOf(b))
        k.applied.write(byteArrayOf(b))
    }

    /** Records at rest (1), then an opening in memory with its own (2) and a note of a save a lock overtook. */
    private fun bed(): Triple<Disk, ContentStores, ContentKeeping> {
        val disk = Disk()
        val stores = ContentStores(crypto, disk, InMemorySaveQueue())
        keep(stores.keeping(account(alice), origin, offlineCacheAllowed = true), 1)
        assertTrue(disk.holds().isNotEmpty())
        val open = stores.keeping(account(alice), origin, offlineCacheAllowed = false)
        keep(open, 2)
        open.unsaved.save("Doc")
        return Triple(disk, stores, open)
    }

    @Test fun theWipeOfACountedCopyTakesWhatIsAtRestAndLeavesWhatIsInMemory() {
        val (disk, stores, open) = bed()
        stores.dropAtRest(origin, alice)
        assertEquals(listOf(true), disk.holds().map { it.endsWith("-unsaved") }, "nothing at rest stays but the record of the notes")
        assertTrue(stores.inMemory(origin, alice), "the opening's records are still in memory")
        assertContentEquals(byteArrayOf(2), open.keptSaves.read(), "the open content's kept saves")
        assertContentEquals(byteArrayOf(2), open.moves.read(), "its kept moves")
        assertContentEquals(byteArrayOf(2), open.files.get("f2"), "its files")
        assertContentEquals(byteArrayOf(2), open.applied.read(), "its list of automatic saves")
        val again = stores.keeping(account(alice), origin, offlineCacheAllowed = false)
        assertContentEquals(byteArrayOf(2), again.keptSaves.read(), "the next opening in this process reads the same records")
        assertSame(open.unsaved, again.unsaved, "the notes of what a lock overtook stay")
        assertNotNull(again.unsaved.taken(), "and still say it")
        assertTrue(stores.holdsKeptInMemory(origin, alice))
    }

    @Test fun withNothingInMemoryTheListOfAutomaticSavesMovesThereAsBefore() {
        val disk = Disk()
        val stores = ContentStores(crypto, disk, InMemorySaveQueue())
        keep(stores.keeping(account(alice), origin, offlineCacheAllowed = true), 1)
        stores.dropAtRest(origin, alice)
        assertEquals(emptyList(), disk.holds())
        val k = stores.keeping(account(alice), origin, offlineCacheAllowed = false)
        assertContentEquals(byteArrayOf(1), k.applied.read(), "the list shown is taken across, in memory")
        assertNull(k.keptSaves.read(), "the kept saves at rest went")
    }

    @Test fun theDropOfEveryOtherEndStillTakesWhatIsInMemory() {
        // The policy's removal leaves what an opening in memory made beside the records at rest: it was not counted.
        run {
            val (disk, stores, open) = bed()
            stores.drop(origin, alice, CopyDeletion.POLICY_FORBIDS_OFFLINE_COPY)
            assertEquals(listOf(true), disk.holds().map { it.endsWith("-unsaved") }, "policy: nothing at rest stays but the record of the notes")
            assertNotNull(open.keptSaves.read(), "policy: the kept saves in memory stay")
            assertNotNull(stores.keeping(account(alice), origin, offlineCacheAllowed = false).keptSaves.read(), "policy: for the opening in memory")
            assertTrue(stores.holdsKeptInMemory(origin, alice), "policy")
        }
        for (why in listOf(CopyDeletion.SIGNED_OUT)) {
            val (disk, stores, open) = bed()
            stores.drop(origin, alice, why)
            assertEquals(listOf(true), disk.holds().map { it.endsWith("-unsaved") }, "$why: nothing at rest stays but the record of the notes")
            assertNull(open.keptSaves.read(), "$why: the kept saves in memory go")
            assertNull(open.moves.read(), "$why")
            assertNull(open.files.get("f2"), "$why")
            assertNotNull(open.unsaved.taken(), "$why: the notes of what a lock overtook stay")
            val k = stores.keeping(account(alice), origin, offlineCacheAllowed = false)
            assertNull(k.keptSaves.read(), "$why")
            assertFalse(stores.holdsKeptInMemory(origin, alice), "$why")
        }
        val (disk, stores, open) = bed()
        stores.drop(origin, alice, CopyDeletion.FORGOT_SERVER)
        assertEquals(emptyList(), disk.holds(), "forgetting the server leaves nothing at rest")
        assertNull(open.unsaved.taken(), "and takes the notes")
        assertNull(open.keptSaves.read(), "and the kept saves in memory")
    }
}
