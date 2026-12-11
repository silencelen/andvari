package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AttachmentRules
import io.silencelen.andvari.core.app.InMemoryBlobs
import io.silencelen.andvari.core.app.InMemoryFillSnapshots
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.client.InMemoryVaultCache
import io.silencelen.andvari.core.client.items.FakeItemServer
import io.silencelen.andvari.core.client.items.ItemEngine
import io.silencelen.andvari.core.client.items.ItemRig
import io.silencelen.andvari.core.client.items.ItemTransport
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.onboard.OpenedAccount
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.model.wire.Mutation
import io.silencelen.andvari.core.model.wire.PushResponse
import io.silencelen.andvari.core.trust.GenesisFieldsRig
import io.silencelen.andvari.core.trust.VerifiedGenesis
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * An import whose batches the server answers `applied` but with no number for any item: nothing of it can be written
 * into the copy at once (a taken version is written only at the number the server gave it), so when the pull after the
 * last batch gets no answer, the import is done and its line says the items are listed later. The next answered sync
 * lists them.
 */
class ImportTakenWithNoNumberTest {
    private class TestHost(val r: ItemRig) : ContentHost {
        override fun wallMs(): Long = r.now
        override fun attachmentLimits() = AttachmentRules.limits(null, null)
        override fun origin(): String = "https://vault.example.com"
        override fun userId(): String = r.userId
        override fun accountId(): String = "0123456789abcdef0123456789abcdef"
        override fun backupKdfParams(): KdfParams? = null
        override fun offlineCacheAllowed(): Boolean = true
    }

    /** [inner], with every result of a push answer stripped of its number. */
    private class NoNumbers(val inner: FakeItemServer) : ItemTransport by inner {
        override suspend fun push(mutations: List<Mutation>): WireResult<PushResponse> {
            val a = inner.push(mutations)
            if (a !is WireResult.Ok) return a
            return WireResult.Ok(PushResponse(a.value.rev, a.value.results.map { it.copy(newItemRev = null) }), 200)
        }
    }

    private fun unlock(r: ItemRig): OpenedAccount {
        val seed = ByteArray(32) { 4 }
        val identity = r.crypto.boxKeypairFromSeed(seed)
        val genesis = VerifiedGenesis(GenesisFieldsRig.of(r.userId, Bytes.toB64(identity.publicKey), "instance", r.personal, 0), "00".repeat(32))
        return OpenedAccount(r.userId, ByteArray(32) { 1 }, identity, r.crypto.signKeypairFromSeed(seed), genesis, r.personal, ByteArray(32) { 7 })
    }

    private val rows = (1..450).joinToString("") { "Site $it,https://s$it.test,user$it,pw$it,\n" }

    @Test
    fun anImportTakenWithNoNumbersWhoseLastPullGetsNoAnswerIsDoneAndSaysItsItemsAreListedLater() = runBlocking<Unit> {
        val r = ItemRig(InMemoryVaultCache())
        r.server.echo = true
        r.server.journal = true
        val engine = ItemEngine(NoNumbers(r.server), r.keys, r.gate, r.cache, r.userId, r.crypto, { r.now })
        val c = EngineVaultContent(engine, r.crypto, TestHost(r), ContentKeeping(unlock(r), InMemoryFillSnapshots(), InMemoryFillSnapshots(), InMemoryBlobs(), InMemoryFillSnapshots(), InMemorySaveQueue(), InMemoryFillSnapshots()))
        c.syncQuietly()
        assertEquals(ActionResult.Ok, c.importCsv("name,url,username,password,note\n$rows".encodeToByteArray()))
        var pushes = 0
        r.server.hold = { route -> if (route == "push" && ++pushes == 3) r.server.offlineAfterNextPush = true }
        assertEquals(ActionResult.Ok, c.confirmImport())
        r.server.hold = null
        assertEquals(3, r.server.pushes.size, "the three batches landed")
        assertEquals(450, r.server.itemRows.size)
        val view = c.state.csvImport!!
        assertNull(view.error, view.error)
        assertEquals(0, c.state.items.size, "taken with no number: nothing is written into the copy at once")
        assertTrue(engine.pendingSyncItemIds().isEmpty(), "and nothing waits in the queue")
        assertEquals(ContentCopy.importDoneListedLater(450, view.vaultName), view.done, "done, and listed later")
        r.server.offline = false
        assertEquals(ActionResult.Ok, c.syncQuietly())
        assertEquals(450, c.state.items.size, "the next sync lists them")
    }
}
