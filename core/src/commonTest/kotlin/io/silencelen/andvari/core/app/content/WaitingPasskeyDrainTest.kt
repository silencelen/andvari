package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AttachmentRules
import io.silencelen.andvari.core.app.InMemoryBlobs
import io.silencelen.andvari.core.app.InMemoryFillSnapshots
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.PasskeyQueue
import io.silencelen.andvari.core.app.QueuedPasskey
import io.silencelen.andvari.core.app.SaveKeyPublication
import io.silencelen.andvari.core.app.SaveQueueStore
import io.silencelen.andvari.core.client.PasskeyRecord
import io.silencelen.andvari.core.client.items.DurableCache
import io.silencelen.andvari.core.client.items.ItemEngine
import io.silencelen.andvari.core.client.items.ItemRig
import io.silencelen.andvari.core.client.items.VaultAccess
import io.silencelen.andvari.core.client.items.VaultStanding
import io.silencelen.andvari.core.client.onboard.OpenedAccount
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.crypto.P256
import io.silencelen.andvari.core.trust.GenesisFieldsRig
import io.silencelen.andvari.core.trust.VerifiedGenesis
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The app's reading of the passkeys the AutoFill extension made: each one of this account goes into the personal vault,
 * and its waiting entry goes only once the vault holds it as the server took it. Everything else stays byte for byte.
 */
class WaitingPasskeyDrainTest {
    private val queue = InMemorySaveQueue()
    private val applied = InMemoryFillSnapshots()
    private val seed = ByteArray(32) { 4 }

    /** The waiting store, which notes how many writes the server had taken when each entry was removed. */
    private class Waiting(val pushes: () -> Int) : SaveQueueStore {
        val store = InMemorySaveQueue()
        val removals = ArrayList<Pair<String, Int>>()
        /** Called with each removed entry's id before it goes. */
        var onRemove: (String) -> Unit = {}
        val map get() = store.map
        override fun publication(): ByteArray? = store.publication()
        override fun publish(bytes: ByteArray?) = store.publish(bytes)
        override fun entries(): Map<String, ByteArray> = store.entries()
        override fun add(id: String, bytes: ByteArray): Boolean = store.add(id, bytes)
        override fun remove(id: String) {
            removals += id to pushes()
            onRemove(id)
            store.remove(id)
        }
        override fun clear() = store.clear()
        override fun count(): Int = store.count()
    }

    private fun unlock(r: ItemRig): OpenedAccount {
        val identity = r.crypto.boxKeypairFromSeed(seed)
        val genesis = VerifiedGenesis(GenesisFieldsRig.of(r.userId, Bytes.toB64(identity.publicKey), "instance", r.personal, 0), "00".repeat(32))
        return OpenedAccount(r.userId, ByteArray(32) { 1 }, identity, r.crypto.signKeypairFromSeed(seed), genesis, r.personal, ByteArray(32) { 7 })
    }

    private class TestHost(val r: ItemRig) : ContentHost {
        override fun wallMs(): Long = r.now
        override fun attachmentLimits() = AttachmentRules.limits(null, null)
        override fun origin(): String = ORIGIN
        override fun userId(): String = r.userId
        override fun accountId(): String = "0123456789abcdef0123456789abcdef"
        override fun backupKdfParams(): KdfParams? = null
        override fun offlineCacheAllowed(): Boolean = true
    }

    private fun content(r: ItemRig, waiting: Waiting, account: OpenedAccount = unlock(r), engine: ItemEngine = r.engine): EngineVaultContent {
        r.server.echo = true
        return EngineVaultContent(
            engine, r.crypto, TestHost(r),
            ContentKeeping(account, InMemoryFillSnapshots(), InMemoryFillSnapshots(), InMemoryBlobs(), applied, queue, passkeys = waiting),
        )
    }

    private fun publication(r: ItemRig, user: String = r.userId, origin: String = ORIGIN): ByteArray = Json.encodeToString(
        SaveKeyPublication.serializer(),
        SaveKeyPublication(origin = origin, userId = user, identityPub = Bytes.toB64(r.crypto.boxKeypairFromSeed(seed).publicKey)),
    ).encodeToByteArray()

    private fun record(r: ItemRig, handle: ByteArray = byteArrayOf(1, 2, 3), rpId: String = "example.com") = PasskeyRecord(
        credentialId = Bytes.toB64(r.crypto.randomBytes(16)), rpId = rpId, userHandle = Bytes.toB64(handle), userName = "ana@example.com",
        alg = -7, privateKey = P256.generate().let { k -> k.pkcs8().let { b -> Bytes.toB64(b).also { b.fill(0) } }.also { k.wipe() } }, createdAt = 1L,
    )

    private fun put(r: ItemRig, w: Waiting, pk: PasskeyRecord, at: Long, pub: ByteArray = publication(r), id: String? = null) {
        val mint: () -> String = if (id == null) ({ PasskeyQueue.newId(r.crypto) }) else ({ id })
        assertEquals(null, PasskeyQueue.enqueueOrWhy(w, pub, r.crypto, pk, "https://example.com/join", at, mint))
    }

    private fun copyOf(w: Waiting): Map<String, List<Byte>> = w.map.mapValues { it.value.toList() }

    private fun offered(c: EngineVaultContent): List<String> = c.offerablePasskeys("example.com").map { it.credentialId }

    /** The changes waiting on the device for the server, by their ids. */
    private fun waitingChanges(r: ItemRig): List<String> = r.cache.pending().map { it.mutationId }

    /** Whether a login of the personal vault, as the server took it, shows exactly [pk] (its id and its key). */
    private fun shownAsTaken(r: ItemRig, pk: PasskeyRecord): Boolean = r.engine.items().any {
        it.vaultId == r.personal && it.itemId !in r.engine.pendingSyncItemIds() && r.engine.open(it.itemId)?.doc?.login?.passkey == pk
    }

    /** A personal vault as the drain itself sees it: what each save answers, and which passkeys the server has taken. */
    private class Vault(val answer: (PasskeyRecord) -> ActionResult = { ActionResult.Ok }) {
        val tried = ArrayList<String>()
        val taken = ArrayList<PasskeyRecord>()
        fun held(pk: PasskeyRecord): ContentPasskeys.Held = if (pk in taken) ContentPasskeys.Held.TAKEN else ContentPasskeys.Held.NO
        suspend fun save(pk: PasskeyRecord, site: String?): ActionResult {
            tried += pk.credentialId
            return answer(pk).also { if (it == ActionResult.Ok) taken += pk }
        }
    }

    private suspend fun drain(r: ItemRig, w: Waiting, v: Vault, held: (PasskeyRecord) -> ContentPasskeys.Held = { v.held(it) }) =
        ContentPasskeys(w, LocalRecords(unlock(r), r.crypto)).read(ORIGIN, { true }, held) { pk, site -> v.save(pk, site) }

    @Test
    fun aWaitingPasskey_standsInThePersonalVaultAfterTheFirstRead_andItsEntryGoesAfterTheWrite() = runBlocking<Unit> {
        val r = ItemRig()
        val w = Waiting { r.server.pushes.size }
        val pk = record(r)
        put(r, w, pk, r.now - 1_000)
        val before = r.server.pushes.size
        val c = content(r, w)
        assertEquals(ActionResult.Ok, c.refresh())
        assertTrue(w.map.isEmpty())
        assertEquals(listOf(pk.credentialId), offered(c))
        val item = c.state.items.single()
        assertEquals(r.personal, c.itemDetail(item.itemId)!!.vaultId)
        assertEquals(pk, r.engine.open(item.itemId)?.doc?.login?.passkey)
        // The entry went only once the server held the write.
        val (_, pushesAtRemoval) = w.removals.single()
        assertTrue(pushesAtRemoval > before, "removed at $pushesAtRemoval pushes, $before before")
    }

    @Test
    fun aLockedAccount_aContentNotYetRead_andAStoppedContent_leaveEveryEntryAndWriteNothing() = runBlocking<Unit> {
        val r = ItemRig()
        val w = Waiting { r.server.pushes.size }
        put(r, w, record(r), r.now - 1_000)
        val kept = copyOf(w)
        val pushes = r.server.pushes.size

        // Not yet read since the unlock.
        val fresh = content(r, w)
        fresh.readSaveQueue()
        assertEquals(kept, copyOf(w))
        assertEquals(pushes, r.server.pushes.size)

        // Locked after its read.
        val account = unlock(r)
        val c = content(r, w, account)
        r.server.offline = true
        c.syncQuietly()
        r.server.offline = false
        account.wipe()
        c.readSaveQueue()
        c.refresh()
        assertEquals(kept, copyOf(w))
        assertEquals(pushes, r.server.pushes.size)

        // Stopped here.
        val stopped = r.restarted().also { it.halt() }
        val s = content(r, w, engine = stopped)
        s.reload()
        s.refresh()
        s.readSaveQueue()
        assertEquals(kept, copyOf(w))
        assertEquals(pushes, r.server.pushes.size)
        assertTrue(w.removals.isEmpty())
    }

    @Test
    fun entriesOfAnotherAccountAndOfAnotherServer_stayByteForByte_besideOneOfOursThatIsSaved() = runBlocking<Unit> {
        val r = ItemRig()
        val w = Waiting { r.server.pushes.size }
        put(r, w, record(r), r.now - 3_000, publication(r, user = OTHER_USER))
        put(r, w, record(r), r.now - 2_000, publication(r, origin = OTHER_ORIGIN))
        val others = copyOf(w)
        val ours = record(r)
        put(r, w, ours, r.now - 1_000)
        val c = content(r, w)
        assertEquals(ActionResult.Ok, c.refresh())
        assertEquals(listOf(ours.credentialId), offered(c))
        assertEquals(others, copyOf(w))
    }

    @Test
    fun anEntryOursByItsOutsideButBrokenInside_isKept_andTheNextIsStillSaved() = runBlocking<Unit> {
        val r = ItemRig()
        val w = Waiting { r.server.pushes.size }
        val pub = r.crypto.boxKeypairFromSeed(seed).publicKey
        val json = Json { encodeDefaults = true }
        fun outside(sealed: ByteArray) = json.encodeToString(QueuedPasskey.serializer(), QueuedPasskey(origin = ORIGIN, userId = r.userId, sealed = Bytes.toB64(sealed))).encodeToByteArray()
        assertTrue(w.add("p-" + "0".repeat(32), outside(r.crypto.sealTo(pub, "{}".encodeToByteArray()))))
        assertTrue(w.add("p-" + "1".repeat(32), outside(r.crypto.randomBytes(80))))
        val broken = copyOf(w)
        val good = record(r)
        put(r, w, good, r.now - 1_000, id = "p-" + "f".repeat(32))
        val c = content(r, w)
        assertEquals(ActionResult.Ok, c.refresh())
        assertEquals(listOf(good.credentialId), offered(c))
        assertEquals(broken, copyOf(w))
    }

    @Test
    fun aReadOnlyPersonalVault_keepsTheEntry_untilALaterReadCanWriteIt() = runBlocking<Unit> {
        val r = ItemRig()
        val w = Waiting { r.server.pushes.size }
        val c = content(r, w)
        c.syncQuietly()
        r.keys.put(r.personal, r.personalKey, VaultAccess.ROLE_OWNER, VaultStanding.FROZEN)
        val pk = record(r)
        put(r, w, pk, r.now - 1_000)
        val kept = copyOf(w)
        c.readSaveQueue()
        assertEquals(kept, copyOf(w))
        assertTrue(offered(c).isEmpty())
        r.keys.put(r.personal, r.personalKey)
        assertEquals(ActionResult.Ok, c.refresh())
        assertTrue(w.map.isEmpty())
        assertEquals(listOf(pk.credentialId), offered(c))
    }

    @Test
    fun aWriteOnlyQueuedOnTheDevice_keepsTheEntry_soTheNextProcessSeesThePasskeyOrItsEntry() = runBlocking<Unit> {
        val r = ItemRig()
        val w = Waiting { r.server.pushes.size }
        val c = content(r, w)
        c.syncQuietly()
        val pk = record(r)
        put(r, w, pk, r.now - 1_000)
        val kept = copyOf(w)
        r.server.offline = true
        c.readSaveQueue()
        assertEquals(kept, copyOf(w), "a write the server has not taken leaves the entry")

        // A new process over the same stores.
        val again = content(r, w, engine = r.restarted())
        again.reload()
        assertTrue(w.map.isNotEmpty() || pk.credentialId in offered(again))
        assertEquals(kept, copyOf(w))

        r.server.offline = false
        assertEquals(ActionResult.Ok, again.refresh())
        assertTrue(w.map.isEmpty())
        assertEquals(listOf(pk.credentialId), offered(again))
    }

    @Test
    fun aPasskeyTheVaultHoldsAlready_hasItsEntryRemoved_andNothingIsWritten() = runBlocking<Unit> {
        val r = ItemRig()
        val w = Waiting { r.server.pushes.size }
        val c = content(r, w)
        c.syncQuietly()
        val pk = record(r)
        assertEquals(ActionResult.Ok, c.savePasskey(pk, null, mustReachServer = false))
        val itemId = c.state.items.single().itemId
        val doc = r.engine.item(itemId)?.doc
        put(r, w, pk, r.now - 1_000)
        val pushes = r.server.pushes.size
        c.readSaveQueue()
        assertTrue(w.map.isEmpty())
        assertEquals(pushes, r.server.pushes.size)
        assertEquals(doc, r.engine.item(itemId)?.doc)
    }

    @Test
    fun twoWaitingPasskeysForOneUser_goOldestFirst_soTheNewerStands_andTheOlderIsInTheEarlierVersion() = runBlocking<Unit> {
        val r = ItemRig()
        val w = Waiting { r.server.pushes.size }
        val older = record(r)
        val newer = record(r)
        // The newer is listed first.
        put(r, w, newer, r.now - 1_000, id = "p-" + "0".repeat(32))
        put(r, w, older, r.now - 5_000, id = "p-" + "f".repeat(32))
        val c = content(r, w)
        assertEquals(ActionResult.Ok, c.refresh())
        assertTrue(w.map.isEmpty())
        val itemId = c.state.items.single().itemId
        assertEquals(newer, r.engine.open(itemId)?.doc?.login?.passkey)
        assertEquals(listOf(newer.credentialId), offered(c))
        assertEquals(ActionResult.Ok, c.openItemHistory(itemId))
        val earlier = assertNotNull(r.server.versions[itemId]).first()
        assertEquals(older, r.codec.openVersion(r.personalKey, r.personal, itemId, earlier).login?.passkey)
    }

    @Test
    fun aFullStoreWithStrayFiles_isListedAndDrainedWithoutRemovingOne() = runBlocking<Unit> {
        val r = ItemRig()
        val w = Waiting { r.server.pushes.size }
        val other = publication(r, user = OTHER_USER)
        repeat(501) { n -> assertTrue(w.add("p-" + n.toString(16).padStart(32, '0'), "{}".encodeToByteArray())) }
        assertTrue(w.add("stray", ByteArray(4)))
        assertTrue(w.add("p-" + "e".repeat(32), ByteArray(PasskeyQueue.MAX_ENTRY_BYTES + 1)))
        val kept = copyOf(w)
        assertEquals(503, kept.size)
        // Neither the extension's listing nor the app's read removes anything.
        assertEquals(io.silencelen.andvari.core.app.SaveNotQueued.QUEUE_FULL, PasskeyQueue.enqueueOrWhy(w, other, r.crypto, record(r), null, r.now))
        val c = content(r, w)
        c.refresh()
        c.readSaveQueue()
        assertEquals(kept, copyOf(w))
        assertTrue(w.removals.isEmpty())
    }

    @Test
    fun aLoginWithTheSameCredentialIdAndAnotherKey_doesNotLetTheEntryGo_untilTheWaitingKeyIsWritten() = runBlocking<Unit> {
        val r = ItemRig()
        val w = Waiting { r.server.pushes.size }
        val c = content(r, w)
        c.syncQuietly()
        val pk = record(r)
        assertEquals(ActionResult.Ok, c.savePasskey(pk.copy(privateKey = record(r).privateKey), null, mustReachServer = false))
        val itemId = c.state.items.single().itemId
        put(r, w, pk, r.now - 1_000)
        val pushes = r.server.pushes.size
        val shownAtRemoval = ArrayList<Boolean>()
        w.onRemove = { shownAtRemoval += shownAsTaken(r, pk) }
        assertEquals(ActionResult.Ok, c.refresh())
        assertTrue(w.map.isEmpty())
        assertEquals(pk, r.engine.open(itemId)?.doc?.login?.passkey)
        assertEquals(listOf(true), shownAtRemoval)
        val (_, pushesAtRemoval) = w.removals.single()
        assertTrue(pushesAtRemoval > pushes, "removed at $pushesAtRemoval pushes, $pushes before")
    }

    @Test
    fun twoEntriesWithOneCredentialIdAndTwoKeys_eachGoOnlyOnceALoginShowsItsOwnKey() = runBlocking<Unit> {
        val r = ItemRig()
        val w = Waiting { r.server.pushes.size }
        val first = record(r)
        val second = first.copy(privateKey = record(r).privateKey)
        val own = mapOf(FIRST to first, SECOND to second)
        put(r, w, first, r.now - 2_000, id = FIRST)
        put(r, w, second, r.now - 1_000, id = SECOND)
        val shownAtRemoval = ArrayList<Pair<String, Boolean>>()
        w.onRemove = { id -> shownAtRemoval += id to shownAsTaken(r, own.getValue(id)) }
        val c = content(r, w)
        assertEquals(ActionResult.Ok, c.refresh())
        assertTrue(shownAtRemoval.all { it.second }, "removed while no login showed the entry's own key: $shownAtRemoval")
        assertTrue(w.map.isEmpty())
        assertEquals(second, r.engine.open(c.state.items.single().itemId)?.doc?.login?.passkey)
    }

    @Test
    fun laterDrainsWhileOffline_leaveTheEntryByteForByte_andAddNoChange() = runBlocking<Unit> {
        // A durable copy, as on a device: a write made offline waits in it.
        val r = ItemRig(DurableCache())
        val w = Waiting { r.server.pushes.size }
        val c = content(r, w)
        c.syncQuietly()
        put(r, w, record(r), r.now - 1_000)
        val kept = copyOf(w)
        r.server.offline = true
        c.readSaveQueue()
        val changes = waitingChanges(r)
        assertTrue(changes.isNotEmpty())
        repeat(2) { n ->
            c.readSaveQueue()
            assertEquals(kept, copyOf(w), "after drain ${n + 2}")
            assertEquals(changes, waitingChanges(r), "after drain ${n + 2}")
        }
        assertTrue(w.removals.isEmpty())
    }

    @Test
    fun twoWaitingPasskeysForOneUserOffline_addNoChangeAfterTheFirstDrain_andGoOldestFirstOnceOnline() = runBlocking<Unit> {
        val r = ItemRig(DurableCache())
        val w = Waiting { r.server.pushes.size }
        val c = content(r, w)
        c.syncQuietly()
        val older = record(r)
        val newer = record(r)
        put(r, w, newer, r.now - 1_000, id = FIRST)
        put(r, w, older, r.now - 5_000, id = SECOND)
        val kept = copyOf(w)
        r.server.offline = true
        c.readSaveQueue()
        val changes = waitingChanges(r)
        assertTrue(changes.isNotEmpty())
        assertEquals(kept, copyOf(w))
        repeat(2) { n ->
            c.readSaveQueue()
            assertEquals(changes, waitingChanges(r), "after drain ${n + 2}")
            assertEquals(kept, copyOf(w), "after drain ${n + 2}")
        }

        r.server.offline = false
        assertEquals(ActionResult.Ok, c.refresh())
        assertEquals(listOf(SECOND, FIRST), w.removals.map { it.first })
        assertTrue(w.map.isEmpty())
        val itemId = c.state.items.single().itemId
        assertEquals(newer, r.engine.open(itemId)?.doc?.login?.passkey)
        assertEquals(ActionResult.Ok, c.openItemHistory(itemId))
        val earlier = assertNotNull(r.server.versions[itemId]).first()
        assertEquals(older, r.codec.openVersion(r.personalKey, r.personal, itemId, earlier).login?.passkey)
    }

    @Test
    fun aSaveThatCannotBeMadeNow_keepsItsEntry_andTheNextIsNotTried() = runBlocking<Unit> {
        val r = ItemRig()
        val w = Waiting { r.server.pushes.size }
        val first = record(r)
        val next = record(r, handle = byteArrayOf(9), rpId = "other.example.com")
        put(r, w, first, r.now - 2_000)
        put(r, w, next, r.now - 1_000)
        val kept = copyOf(w)
        val v = Vault { ActionResult.NotDone(null) }
        drain(r, w, v)
        assertEquals(listOf(first.credentialId), v.tried)
        assertEquals(kept, copyOf(w))
        assertTrue(w.removals.isEmpty())
    }

    @Test
    fun aRefusedSave_keepsItsEntry_andHoldsBackNoLaterEntry() = runBlocking<Unit> {
        val r = ItemRig()
        val w = Waiting { r.server.pushes.size }
        val refused = record(r)
        val elsewhere = record(r, rpId = "other.example.com")
        val sameUser = record(r)
        put(r, w, refused, r.now - 3_000, id = FIRST)
        put(r, w, elsewhere, r.now - 2_000, id = SECOND)
        put(r, w, sameUser, r.now - 1_000, id = THIRD)
        val refusedEntry = copyOf(w).getValue(FIRST)
        val v = Vault { if (it == refused) ActionResult.Failed(ContentCopy.SOMETHING_WENT_WRONG) else ActionResult.Ok }
        drain(r, w, v)
        assertEquals(listOf(refused, elsewhere, sameUser).map { it.credentialId }, v.tried)
        assertEquals(mapOf(FIRST to refusedEntry), copyOf(w))
        assertEquals(listOf(SECOND, THIRD), w.removals.map { it.first })
    }

    @Test
    fun aThrowWhileJudgingOrSaving_endsTheDrain_removesNothing_andIsNotPassedOn() = runBlocking<Unit> {
        val r = ItemRig()
        val w = Waiting { r.server.pushes.size }
        val first = record(r)
        val next = record(r, handle = byteArrayOf(9))
        put(r, w, first, r.now - 2_000)
        put(r, w, next, r.now - 1_000)
        val kept = copyOf(w)

        // The vault's reading throws once.
        val v = Vault()
        var throws = 1
        drain(r, w, v) { pk -> if (throws-- > 0) throw IllegalStateException() else v.held(pk) }
        assertEquals(kept, copyOf(w))
        assertTrue(v.tried.isEmpty())
        assertTrue(w.removals.isEmpty())

        // A save that throws ends the drain the same way.
        val throwing = Vault { throw IllegalStateException() }
        drain(r, w, throwing)
        assertEquals(listOf(first.credentialId), throwing.tried)
        assertEquals(kept, copyOf(w))
        assertTrue(w.removals.isEmpty())

        // The next drain goes on as usual.
        drain(r, w, v)
        assertEquals(listOf(first, next).map { it.credentialId }, v.tried)
        assertTrue(w.map.isEmpty())
    }

    private companion object {
        const val FIRST = "p-aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        const val SECOND = "p-bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
        const val THIRD = "p-cccccccccccccccccccccccccccccccc"
        const val ORIGIN = "https://vault.example.com"
        const val OTHER_ORIGIN = "https://other.example.com"
        const val OTHER_USER = "dddddddd-dddd-4ddd-8ddd-dddddddddddd"
    }
}
