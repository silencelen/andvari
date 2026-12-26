package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AttachmentRules
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.content.EditorDraftBed.Companion.DEVICE_ID
import io.silencelen.andvari.core.app.content.EditorDraftBed.Companion.NAME
import io.silencelen.andvari.core.app.content.EditorDraftBed.Companion.OLD_PASSWORD
import io.silencelen.andvari.core.app.content.EditorDraftBed.Companion.ORIGIN
import io.silencelen.andvari.core.app.content.EditorDraftBed.Companion.SITE
import io.silencelen.andvari.core.app.content.EditorDraftBed.Companion.USERNAME
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.client.items.DurableCache
import io.silencelen.andvari.core.client.items.FakeItemServer
import io.silencelen.andvari.core.client.items.ItemEngine
import io.silencelen.andvari.core.client.items.ItemRig
import io.silencelen.andvari.core.client.items.ItemTransport
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.onboard.OpenedAccount
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.model.wire.Mutation
import io.silencelen.andvari.core.model.wire.MutationOp
import io.silencelen.andvari.core.model.wire.PushResponse
import io.silencelen.andvari.core.trust.GenesisFieldsRig
import io.silencelen.andvari.core.trust.VerifiedGenesis
import kotlinx.coroutines.CompletableDeferred
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/**
 * The bed of the scenes where the weak-password offer's push outlives its answer ([OfferLateArrivalEndsOnceTest]):
 * [EditorDraftBed]'s bed, one account on this device with the real item engine under the real content
 * ([EngineVaultContent]) and the app's own stores ([ContentStores]), except that its engine, and the one after each
 * unlock, talks to the rig's fake server through [wire] ([LateAnswerWire]) instead of straight to it. The rig's own
 * engine, built straight over the fake, takes the first pull and is not used after it.
 *
 * [durable]: the copy is kept at rest (a durable queue: a put the server does not answer waits in it), and the policy
 * allows it. Otherwise the copy dies with the session and the policy forbids keeping data on this device: a put the
 * server does not answer fails and leaves the queue, while the host keeps the content's records in its memory.
 */
internal class LateAnswerBed(val durable: Boolean) {
    val r: ItemRig = if (durable) ItemRig(DurableCache()) else ItemRig()

    /** What stands between this device's engine and the rig's fake server. */
    val wire = LateAnswerWire(r.server)
    private val stores = ContentStores(r.crypto, null, InMemorySaveQueue())
    private var account = unlock()

    /** The item engine of this unlock, over [wire]. */
    var engine: ItemEngine = engineOverTheWire()
        private set
    var c: EngineVaultContent

    init {
        r.server.echo = true
        r.server.journal = true
        c = content(engine)
    }

    private inner class Host : ContentHost {
        override fun wallMs(): Long = r.now
        override fun attachmentLimits() = AttachmentRules.limits(null, null)
        override fun origin(): String = ORIGIN
        override fun userId(): String = r.userId
        override fun accountId(): String = "0123456789abcdef0123456789abcdef"
        override fun backupKdfParams(): KdfParams? = null
        override fun offlineCacheAllowed(): Boolean = durable
    }

    /** One unlock of the same account: the same keys, a new object. */
    private fun unlock(): OpenedAccount {
        val seed = ByteArray(32) { 4 }
        val identity = r.crypto.boxKeypairFromSeed(seed)
        val genesis = VerifiedGenesis(GenesisFieldsRig.of(r.userId, Bytes.toB64(identity.publicKey), "instance", r.personal, 0), "00".repeat(32))
        return OpenedAccount(r.userId, ByteArray(32) { 1 }, identity, r.crypto.signKeypairFromSeed(seed), genesis, r.personal, ByteArray(32) { 7 })
    }

    /** An item engine over the rig's copy, keys and gate, as the rig's own after a restart, sending through [wire]. */
    private fun engineOverTheWire(): ItemEngine = ItemEngine(wire, r.source, r.gate, r.cache, r.userId, r.crypto, { r.now })

    private fun content(engine: ItemEngine): EngineVaultContent =
        EngineVaultContent(engine.also { it.sendDevice = { DEVICE_ID } }, r.crypto, Host(), stores.keeping(account, ORIGIN, offlineCacheAllowed = durable)).also { it.gate = TestOnlyOpenGate }

    /**
     * The lock as the app interface runs it: an open editor that holds work not saved is noted, the content closes, then
     * the item engine of this unlock, then the account's keys are wiped.
     */
    fun lock() {
        c.editorAtLock()
        c.close()
        engine.close()
        account.wipe()
    }

    /** The next unlock: the account's keys again, and the engine started anew over the same copy, stores and wire. */
    fun unlockAgain() {
        account = unlock()
        engine = engineOverTheWire()
        c = content(engine)
    }

    /** A login named [name] ([NAME] unless given) the server holds and this device takes at a sync: [OLD_PASSWORD]. Its id. */
    suspend fun serveLogin(name: String = NAME): String {
        val id = r.id()
        val doc = ItemDoc(type = "login", name = name, login = LoginData(username = USERNAME, password = OLD_PASSWORD, uris = listOf(SITE)))
        r.server.itemRows[id] = r.itemRow(id, r.personal, r.personalKey, doc, rev = ++r.server.rev)
        assertEquals(ActionResult.Ok, c.syncQuietly(), "bed: this device syncs")
        assertEquals(name, c.itemDetail(id)?.name, "bed: this device holds the login")
        return id
    }

    /** The login as the server holds it now. */
    fun serverDoc(itemId: String): ItemDoc {
        val row = assertNotNull(r.server.itemRows[itemId], "the server holds the login")
        return r.codec.open(r.personalKey, row)
    }
}

/**
 * A test-local wire in front of the rig's fake server: every call goes to the server as it is, except the next push that
 * carries a put of the login [arm] names. That push is kept and does not reach the server: its client waits on the
 * wire's gate until [timeOut], then gets no answer, as at a timeout ([NoAnswerKind.TIMEOUT]), while the server has not
 * read it. [arrivesLate] hands the kept push to the server later, as a request the server reads only then.
 */
internal class LateAnswerWire(private val server: FakeItemServer) : ItemTransport by server {
    private var armed: String? = null
    private var kept: List<Mutation>? = null
    private val gate = CompletableDeferred<Unit>()

    /** Complete once a push is kept, its client waiting on the gate. */
    val held = CompletableDeferred<Unit>()

    /** True once the client of the kept push got its timeout. */
    var timedOut = false
        private set

    /** The next push that carries a put of [itemId] is kept. */
    fun arm(itemId: String) {
        armed = itemId
    }

    /** The client of the kept push stops waiting: it gets its timeout. */
    fun timeOut() {
        gate.complete(Unit)
    }

    override suspend fun push(mutations: List<Mutation>): WireResult<PushResponse> {
        val login = armed
        if (login == null || mutations.none { it.itemId == login && it.op == MutationOp.PUT }) return server.push(mutations)
        armed = null
        kept = mutations
        held.complete(Unit)
        gate.await()
        timedOut = true
        return WireResult.NoAnswer(NoAnswerKind.TIMEOUT)
    }

    /** The kept push reaches the server now: the server's answer to it, which no client reads. */
    suspend fun arrivesLate(): WireResult<PushResponse> = server.push(checkNotNull(kept) { "no push was kept" })
}
