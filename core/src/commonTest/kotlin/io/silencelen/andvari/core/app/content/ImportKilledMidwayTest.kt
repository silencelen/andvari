package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AttachmentRules
import io.silencelen.andvari.core.app.InMemoryBlobs
import io.silencelen.andvari.core.app.InMemoryFillSnapshots
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.client.items.DurableCache
import io.silencelen.andvari.core.client.items.ItemRig
import io.silencelen.andvari.core.client.onboard.OpenedAccount
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.trust.GenesisFieldsRig
import io.silencelen.andvari.core.trust.VerifiedGenesis
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * An import of 450 logins on a copy kept at rest, which the process ends while its second push is on its way (no lock,
 * no close, nothing after the stop runs): at the next opening over the same stores, what it sealed into the send queue
 * is sent, each item once, and importing the same file again adds no item twice.
 */
class ImportKilledMidwayTest {
    private class TestHost(val r: ItemRig) : ContentHost {
        override fun wallMs(): Long = r.now
        override fun attachmentLimits() = AttachmentRules.limits(null, null)
        override fun origin(): String = "https://vault.example.com"
        override fun userId(): String = r.userId
        override fun accountId(): String = "0123456789abcdef0123456789abcdef"
        override fun backupKdfParams(): KdfParams? = null
        override fun offlineCacheAllowed(): Boolean = true
    }

    private fun unlock(r: ItemRig): OpenedAccount {
        val seed = ByteArray(32) { 4 }
        val identity = r.crypto.boxKeypairFromSeed(seed)
        val genesis = VerifiedGenesis(GenesisFieldsRig.of(r.userId, Bytes.toB64(identity.publicKey), "instance", r.personal, 0), "00".repeat(32))
        return OpenedAccount(r.userId, ByteArray(32) { 1 }, identity, r.crypto.signKeypairFromSeed(seed), genesis, r.personal, ByteArray(32) { 7 })
    }

    /** The content's stores, which outlive a process. */
    private class Stores {
        val moves = InMemoryFillSnapshots()
        val keptSaves = InMemoryFillSnapshots()
        val files = InMemoryBlobs()
        val applied = InMemoryFillSnapshots()
        val queue = InMemorySaveQueue()
        val unsaved = InMemoryFillSnapshots()
    }

    private fun content(r: ItemRig, s: Stores, restarted: Boolean): EngineVaultContent {
        r.server.echo = true
        r.server.journal = true
        val engine = if (restarted) r.restarted() else r.engine
        return EngineVaultContent(engine, r.crypto, TestHost(r), ContentKeeping(unlock(r), s.moves, s.keptSaves, s.files, s.applied, s.queue, s.unsaved))
    }

    /** The same export file each time it is read (a read zeroes the bytes it was given). */
    private fun file(): ByteArray =
        ("name,url,username,password,note\n" + (1..450).joinToString("") { "Site $it,https://s$it.test,user$it,pw$it,\n" }).encodeToByteArray()

    @Test
    fun anImportKilledInItsSecondPush_sendsWhatItSealedOnce_atTheNextOpening_andImportingAgainMakesNoDuplicates() = runBlocking<Unit> {
        val cache = DurableCache()
        val r = ItemRig(cache)
        val s = Stores()
        val a = content(r, s, restarted = false)
        a.syncQuietly()
        assertEquals(ActionResult.Ok, a.importCsv(file()))

        // The process ends as the second push goes out: that call never returns, and nothing after it runs.
        val entered = CompletableDeferred<Unit>()
        val never = CompletableDeferred<Unit>()
        var pushes = 0
        r.server.hold = { route ->
            if (route == "push" && ++pushes == 2) {
                entered.complete(Unit)
                never.await()
            }
        }
        CoroutineScope(Job()).launch(Dispatchers.Unconfined) { a.confirmImport() }
        entered.await()
        r.server.hold = null

        // Control: at the stop the server holds the first 200 items only, and the rest it sealed waits in the queue.
        assertEquals(1, r.server.pushes.size, "one push reached the server")
        val first = r.server.itemRows.keys.toSet()
        assertEquals(200, first.size, "the server holds the first 200 items")
        assertEquals((1..200).map { "Site $it" }.toSet(), r.server.pushes.single().map { r.pushedDoc(it).name }.toSet())
        val sealed = cache.pending().map { it.itemId }.toSet()
        assertTrue(sealed.size >= 200, "the second push's items are sealed in the queue: ${sealed.size}")
        assertTrue(sealed.none { it in first }, "nothing the server took waits")

        // The next opening, over the same stores.
        val b = content(r, s, restarted = true)
        assertEquals(ActionResult.Ok, b.syncQuietly())
        assertEquals(first + sealed, r.server.itemRows.keys.toSet(), "the first 200 and everything sealed are on the server")
        val sent = r.server.pushes.flatten().groupingBy { it.itemId }.eachCount()
        assertEquals(first.size + sealed.size, sent.size)
        assertEquals(emptyMap(), sent.filterValues { it != 1 }, "each item sent once")
        assertTrue(cache.pending().isEmpty(), "nothing waits")

        // Importing the same file again plans only what is not there yet, and adds no item twice.
        val held = b.state.items.size
        assertEquals(first.size + sealed.size, held, "the list shows what the server holds")
        assertEquals(ActionResult.Ok, b.importCsv(file()))
        val toImport = b.state.csvImport!!.toImport
        assertEquals(450 - held, toImport, "only the logins not there yet are planned")
        if (toImport > 0) assertEquals(ActionResult.Ok, b.confirmImport())
        assertEquals(450, r.server.itemRows.size, "no item twice on the server")
        assertEquals((1..450).map { "Site $it" }.toSet(), b.state.items.map { it.name }.toSet())
        assertEquals(450, b.state.items.size, "no duplicates in the list")
    }
}
