package io.silencelen.andvari.core.app

import io.silencelen.andvari.core.app.content.ContentFillSnapshot
import io.silencelen.andvari.core.app.content.FillSnapshotItem
import io.silencelen.andvari.core.app.engine.FillUnlockRig
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.client.PasskeyRecord
import io.silencelen.andvari.core.client.onboard.VaultKeySeal
import io.silencelen.andvari.core.client.passkey.PasskeyRequestFault
import io.silencelen.andvari.core.client.session.KeyWrapPrepare
import io.silencelen.andvari.core.client.session.TestClocks
import io.silencelen.andvari.core.client.session.TestKeyWrap
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.crypto.P256
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.crypto.passkey.AuthenticatorData
import io.silencelen.andvari.core.crypto.passkey.Cbor
import io.silencelen.andvari.core.crypto.passkey.CborValue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A passkey the AutoFill extension makes ([ExtensionFill.makePasskey]): only while the fill is open, sealed to the
 * account's published key as a waiting entry of its own kind ([PasskeyQueue]) before the site gets any answer, and no
 * attestation is handed out unless that entry was written.
 */
class ExtensionFillMakePasskeyTest {
    private val crypto = createCryptoProvider()
    private val identity = crypto.boxKeypairFromSeed(ByteArray(32) { 5 })
    private val stranger = crypto.boxKeypairFromSeed(ByteArray(32) { 6 })
    private val loginId = "11111111-1111-4111-8111-111111111111"
    private val vaultId = "33333333-3333-4333-8333-333333333333"
    private val heldId = ByteArray(16) { (it + 5).toByte() }
    private val handle = byteArrayOf(1, 2, 3, 4)
    private val hash = ByteArray(32) { (it * 3).toByte() }

    private fun publication(user: String = USER, origin: String = ORIGIN): ByteArray =
        Json.encodeToString(SaveKeyPublication.serializer(), SaveKeyPublication(origin = origin, userId = user, identityPub = Bytes.toB64(identity.publicKey)))
            .encodeToByteArray()

    /** An entry built by hand around [inside], sealed to the account's key, with [outerUser] on its outside. */
    private fun handMade(inside: WaitingPasskey, outerUser: String = USER): ByteArray {
        val plain = Json.encodeToString(WaitingPasskey.serializer(), inside).encodeToByteArray()
        val sealed = crypto.sealTo(identity.publicKey, plain)
        return Json.encodeToString(QueuedPasskey.serializer(), QueuedPasskey(origin = ORIGIN, userId = outerUser, sealed = Bytes.toB64(sealed))).encodeToByteArray()
    }

    private fun opener(priv: ByteArray, pub: ByteArray): (ByteArray) -> ByteArray = { sealed -> crypto.sealOpen(pub, priv, sealed) }

    private fun sample(userName: String = "ana@example.com") = PasskeyRecord(
        credentialId = Bytes.toB64(ByteArray(16) { 9 }), rpId = SITE, rpName = "Example", userHandle = Bytes.toB64(handle), userName = userName,
        userDisplayName = "Ana", alg = -7, privateKey = P256.generate().let { k -> k.pkcs8().let { b -> Bytes.toB64(b).also { b.fill(0) } }.also { k.wipe() } },
        createdAt = NOW,
    )

    /** An open copy holding one passkey for [SITE], the saves' published key, and the waiting passkeys' own store. */
    private inner class Bed(keyed: Boolean = true, heldKey: String? = null, heldCredential: ByteArray = heldId) {
        val wrap = TestKeyWrap()
        val clocks = TestClocks()
        val record = FillUnlockRig.WatchedStore()
        val fill = InMemoryFillSnapshots()
        val saves = InMemorySaveQueue()
        val waiting = InMemorySaveQueue()
        val uvk = ByteArray(32) { (it * 7 + 3).toByte() }
        val slot = "andvari.ovh.test.qk"

        init {
            if (keyed) saves.publish(publication())
            val aad = "andvari/ovh|quick-unlock|$ORIGIN|$USER".encodeToByteArray()
            val prepared = assertIs<KeyWrapPrepare.Prepared>(runBlocking { wrap.prepare(slot, aad) })
            val sealed = assertNotNull(prepared.sealer.seal(uvk))
            val held = sample().let { it.copy(credentialId = Bytes.toB64(heldCredential), privateKey = heldKey ?: it.privateKey) }
            val items = listOf(FillSnapshotItem(loginId, vaultId, 1, 1, ItemDoc("login", "Example", login = LoginData(username = "ana", uris = listOf("https://example.com"), passkey = held))))
            fill.write(VaultKeySeal.seal(crypto, uvk, USER, ContentFillSnapshot.PURPOSE, ContentFillSnapshot(origin = ORIGIN, userId = USER, items = items, writtenAtMs = 1).encode()))
            val now = clocks.wall
            record.write(
                FillUnlockRecord(
                    FillUnlockRecord.VERSION, FillUnlockRecord.KIND, ORIGIN, USER, "alice@example.com", slot, Bytes.toB64(sealed), now, clocks.mono,
                    now - clocks.mono, clocks.boot, now, true, now,
                ).encode(),
            )
        }

        fun shut(store: SaveQueueStore = waiting): ExtensionFill = ExtensionFill(crypto, record, fill, saves, wrap, clocks, passkeys = store)

        fun opened(store: SaveQueueStore = waiting): ExtensionFill = shut(store).also { assertEquals(ExtensionUnlock.Unlocked, runBlocking { it.unlock() }) }

        fun held(): Map<String, String> = waiting.map.mapValues { it.value.decodeToString() }
    }

    private fun ExtensionFill.make(
        algorithms: List<Long> = listOf(-7L),
        excluded: List<ByteArray> = emptyList(),
        verified: Boolean = true,
        userName: String = "ana@example.com",
    ): PasskeyMade? = makePasskey(SITE, "Example", handle, userName, "Ana", algorithms, excluded, hash, verified, "https://example.com/join")

    private fun authData(attestation: ByteArray): ByteArray {
        val map = assertIs<CborValue.Map>(Cbor.decode(attestation))
        return assertIs<CborValue.Bytes>(map.entries.single { it.first == CborValue.Text("authData") }.second).value
    }

    @Test
    fun aWaitingPasskeyOpensOnlyForItsAccount_andOneOverTheSizeBoundIsRefused() {
        val store = InMemorySaveQueue()
        val record = sample()
        assertNull(PasskeyQueue.enqueueOrWhy(store, publication(), crypto, record, "https://example.com/join", NOW))
        val bytes = store.map.values.single()
        val opened = assertNotNull(PasskeyQueue.open(ORIGIN, USER, bytes, opener(identity.privateKey, identity.publicKey)))
        assertEquals(record, opened.passkey)
        assertEquals(record.privateKey, opened.passkey.privateKey)
        assertEquals("https://example.com/join", opened.site)
        assertEquals(NOW, opened.madeAtMs)
        assertNull(PasskeyQueue.open(ORIGIN, USER, bytes, opener(stranger.privateKey, stranger.publicKey)), "another key opens nothing")
        assertNull(PasskeyQueue.open(ORIGIN, OTHER_USER, bytes, opener(identity.privateKey, identity.publicKey)), "another account opens nothing")
        assertNull(PasskeyQueue.open("https://other.example.com", USER, bytes, opener(identity.privateKey, identity.publicKey)), "another server opens nothing")
        val before = store.map.mapValues { it.value.decodeToString() }
        val wide = sample(userName = "a".repeat(PasskeyQueue.MAX_ENTRY_BYTES))
        assertEquals(SaveNotQueued.NOT_TAKEN, PasskeyQueue.enqueueOrWhy(store, publication(), crypto, wide, null, NOW))
        assertEquals(before, store.map.mapValues { it.value.decodeToString() }, "nothing more was written")
    }

    @Test
    fun whileTheFillIsNotOpen_nothingIsMadeOrWritten() {
        val bed = Bed()
        assertNull(bed.shut().make())
        val ext = bed.opened()
        ext.close()
        assertNull(ext.make())
        assertTrue(bed.waiting.map.isEmpty())
    }

    @Test
    fun noPublishedKey_orAFullStore_isNotKept_andHandsOutNoAttestation() {
        val bare = Bed(keyed = false)
        val none = assertIs<PasskeyMade.NotKept>(bare.opened().make())
        assertEquals(SaveNotQueued.NO_PUBLISHED_KEY, none.reason)
        assertTrue(bare.waiting.map.isEmpty())
        val elsewhere = Bed(keyed = false).also { it.saves.publish(publication(OTHER_USER)) }
        assertEquals(SaveNotQueued.NO_PUBLISHED_KEY, assertIs<PasskeyMade.NotKept>(elsewhere.opened().make()).reason, "a key of another account")
        assertTrue(elsewhere.waiting.map.isEmpty())
        val full = Bed()
        repeat(PasskeyQueue.MAX_ENTRIES) { assertNull(PasskeyQueue.enqueueOrWhy(full.waiting, publication(), crypto, sample(), null, NOW)) }
        val before = full.held()
        assertEquals(SaveNotQueued.QUEUE_FULL, assertIs<PasskeyMade.NotKept>(full.opened().make()).reason)
        assertEquals(before, full.held())
    }

    @Test
    fun aStoreWhoseAddSaysNo_keepsNothing_andHandsOutNoAttestation() {
        val bed = Bed()
        val refusing = object : SaveQueueStore by bed.waiting {
            override fun add(id: String, bytes: ByteArray): Boolean = false
        }
        assertEquals(SaveNotQueued.FAULT, assertIs<PasskeyMade.NotKept>(bed.opened(refusing).make()).reason)
        assertTrue(bed.waiting.map.isEmpty())
        val throwing = object : SaveQueueStore by bed.waiting {
            override fun add(id: String, bytes: ByteArray): Boolean = throw IllegalStateException("disk")
        }
        assertEquals(SaveNotQueued.FAULT, assertIs<PasskeyMade.NotKept>(bed.opened(throwing).make()).reason)
        assertTrue(bed.waiting.map.isEmpty())
        val made = assertIs<PasskeyMade.Made>(bed.opened().make())
        assertEquals(1, bed.waiting.map.size)
        val opened = assertNotNull(PasskeyQueue.open(ORIGIN, USER, bed.waiting.map.values.single(), opener(identity.privateKey, identity.publicKey)))
        assertEquals(Bytes.toB64(made.credentialId), opened.passkey.credentialId)
    }

    @Test
    fun anExcludedHeldId_orNoEs256_writesNothing() {
        val bed = Bed()
        val ext = bed.opened()
        assertEquals(PasskeyMade.Excluded, ext.make(excluded = listOf(ByteArray(16) { 1 }, heldId.copyOf())))
        assertEquals(PasskeyMade.NotSupported, ext.make(algorithms = listOf(-257L, -8L)))
        assertEquals(PasskeyMade.NotSupported, ext.make(algorithms = emptyList()))
        assertTrue(bed.waiting.map.isEmpty())
        assertIs<PasskeyMade.Made>(ext.make(excluded = listOf(ByteArray(16) { 1 })))
    }

    @Test
    fun theVerifiedBitFollowsTheCallerBothWays() {
        val bed = Bed()
        val ext = bed.opened()
        val no = assertIs<PasskeyMade.Made>(ext.make(verified = false))
        val yes = assertIs<PasskeyMade.Made>(ext.make(verified = true))
        assertEquals(0, authData(no.attestationObject)[32].toInt() and AuthenticatorData.FLAG_UV)
        assertEquals(AuthenticatorData.FLAG_UV, authData(yes.attestationObject)[32].toInt() and AuthenticatorData.FLAG_UV)
        for (m in listOf(no, yes)) {
            assertContentEquals(AuthenticatorData.rpIdHash(SITE), authData(m.attestationObject).copyOfRange(0, 32))
            assertEquals(16, m.credentialId.size)
        }
        assertEquals(2, bed.waiting.map.size)
    }

    @Test
    fun aRecordThatDoesNotReadBackAsItself_isRefusedByTheCheck() {
        val record = sample()
        val id = assertNotNull(Bytes.fromB64Canonical(record.credentialId))
        val key = assertNotNull(Bytes.fromB64Canonical(record.privateKey))
        assertTrue(PasskeyQueue.readsBack(record, id, handle, key))
        assertFalse(PasskeyQueue.readsBack(record, ByteArray(16) { 8 }, handle, key), "another id")
        assertFalse(PasskeyQueue.readsBack(record, id, byteArrayOf(9), key), "another handle")
        assertFalse(PasskeyQueue.readsBack(record, id, handle, ByteArray(key.size)), "another key")
        assertFalse(PasskeyQueue.readsBack(record.copy(credentialId = ""), null, null, null), "an empty id")
        assertFalse(PasskeyQueue.readsBack(record.copy(userHandle = ""), null, null, null), "an empty handle")
        assertFalse(PasskeyQueue.readsBack(record.copy(privateKey = "*"), null, null, null), "a key that does not decode")
    }

    @Test
    fun aPublishedKeyOfThisAccountAtAnotherServer_isNotKept_andWritesNothing() {
        val bed = Bed(keyed = false).also { it.saves.publish(publication(origin = OTHER_ORIGIN)) }
        assertEquals(SaveNotQueued.NO_PUBLISHED_KEY, assertIs<PasskeyMade.NotKept>(bed.opened().make()).reason)
        assertTrue(bed.waiting.map.isEmpty())
    }

    @Test
    fun aMalformedRequest_isInvalid_andWritesNothing() {
        val bed = Bed()
        val ext = bed.opened()
        fun ask(rpId: String, userHandle: ByteArray): PasskeyMade? =
            ext.makePasskey(rpId, "Example", userHandle, "ana@example.com", "Ana", listOf(-7L), emptyList(), hash, true, null)
        assertEquals(PasskeyRequestFault.USER_HANDLE_SIZE, assertIs<PasskeyMade.Invalid>(ask(SITE, ByteArray(0))).fault)
        assertEquals(PasskeyRequestFault.USER_HANDLE_SIZE, assertIs<PasskeyMade.Invalid>(ask(SITE, ByteArray(65) { 1 })).fault)
        assertEquals(PasskeyRequestFault.RP_ID_EMPTY, assertIs<PasskeyMade.Invalid>(ask("", handle)).fault)
        assertTrue(bed.waiting.map.isEmpty())
        assertIs<PasskeyMade.Made>(ask(SITE, ByteArray(64) { 1 }))
    }

    @Test
    fun anIdAlreadyTaken_leavesTheStandingEntry_andTheNewOneGoesUnderAnotherId() {
        val bed = Bed()
        val standing = byteArrayOf(7, 7, 7)
        var tried = 0
        val taken = object : SaveQueueStore by bed.waiting {
            // The first id the call picks is taken at that moment by an entry already standing.
            override fun add(id: String, bytes: ByteArray): Boolean {
                tried++
                if (tried == 1) bed.waiting.map[id] = standing
                return bed.waiting.add(id, bytes)
            }
        }
        val made = assertIs<PasskeyMade.Made>(bed.opened(taken).make())
        assertEquals(2, tried)
        assertEquals(2, bed.waiting.map.size)
        val (firstId, firstBytes) = bed.waiting.map.entries.first().toPair()
        assertContentEquals(standing, firstBytes)
        val written = bed.waiting.map.filterKeys { it != firstId }.values.single()
        val opened = assertNotNull(PasskeyQueue.open(ORIGIN, USER, written, opener(identity.privateKey, identity.publicKey)))
        assertEquals(Bytes.toB64(made.credentialId), opened.passkey.credentialId)

        val store = InMemorySaveQueue()
        val held = "p-" + "0".repeat(32)
        store.map[held] = standing
        var minted = 0
        val always = PasskeyQueue.enqueueOrWhy(store, publication(), crypto, sample(), null, NOW) { minted++; held }
        assertEquals(SaveNotQueued.FAULT, always)
        assertEquals(SaveQueue.ID_ATTEMPTS, minted)
        assertEquals(1, store.map.size)
        assertContentEquals(standing, store.map.getValue(held))
    }

    @Test
    fun anotherAccountsWaitingPasskeys_doNotCountAgainstThisAccountsBound() {
        val bed = Bed()
        repeat(PasskeyQueue.MAX_ENTRIES) {
            assertNull(PasskeyQueue.enqueueOrWhy(bed.waiting, publication(OTHER_USER), crypto, sample(), null, NOW))
            assertNull(PasskeyQueue.enqueueOrWhy(bed.waiting, publication(origin = OTHER_ORIGIN), crypto, sample(), null, NOW))
        }
        val before = bed.held()
        assertIs<PasskeyMade.Made>(bed.opened().make())
        assertEquals(before.size + 1, bed.waiting.map.size)
        assertEquals(before, bed.held().filterKeys { it in before })
    }

    @Test
    fun openRefusesAnotherMagic_andAnInsideThatNamesAnotherAccount() {
        val open = opener(identity.privateKey, identity.publicKey)
        val good = WaitingPasskey(origin = ORIGIN, userId = USER, passkey = sample(), madeAtMs = NOW)
        assertNotNull(PasskeyQueue.open(ORIGIN, USER, handMade(good), open), "the hand-made form opens")
        assertNull(PasskeyQueue.open(ORIGIN, USER, handMade(good.copy(magic = "andvari-waiting-login-v1")), open), "another magic")
        assertNull(PasskeyQueue.open(ORIGIN, USER, handMade(good.copy(userId = OTHER_USER)), open), "another account inside")
        assertNull(PasskeyQueue.open(ORIGIN, USER, handMade(good.copy(origin = OTHER_ORIGIN)), open), "another server inside")
    }

    @Test
    fun aHeldIdIsExcluded_withoutItsKeyBeingRead() {
        // The held record's key does not decode: an exclusion that read the key would pass this record over.
        val bed = Bed(heldKey = "*")
        val ext = bed.opened()
        assertEquals(PasskeyMade.Excluded, ext.make(excluded = listOf(heldId.copyOf())))
        assertTrue(bed.waiting.map.isEmpty())
    }

    @Test
    fun anOfferWithAnOverLongId_isSkipped_andTheCreationIsStillKept() {
        val bed = Bed(heldCredential = ByteArray(1024) { 7 })
        val made = bed.opened().make()
        assertIs<PasskeyMade.Made>(made)
        assertEquals(1, bed.waiting.map.size)
    }

    @Test
    fun aSiteIdTheVaultWouldRefuse_isInvalid_beforeAnyKeyIsMade() {
        val bed = Bed()
        var drawn = 0
        val counting = object : CryptoProvider by crypto {
            override fun randomBytes(n: Int): ByteArray {
                drawn++
                return crypto.randomBytes(n)
            }
        }
        val ext = ExtensionFill(counting, bed.record, bed.fill, bed.saves, bed.wrap, bed.clocks, passkeys = bed.waiting)
        assertEquals(ExtensionUnlock.Unlocked, runBlocking { ext.unlock() })
        val before = drawn
        // An upper-case letter, a trailing dot, a last label of digits only, an empty label.
        for (rpId in listOf("Example.com", "example.com.", "example.123", "example..com")) {
            val made = ext.makePasskey(rpId, "Example", handle, "ana@example.com", "Ana", listOf(-7L), emptyList(), hash, true, null)
            assertEquals(PasskeyRequestFault.RP_ID_NOT_PLAIN, assertIs<PasskeyMade.Invalid>(made, rpId).fault, rpId)
        }
        assertEquals(before, drawn, "no credential id was drawn, so no key was made")
        assertTrue(bed.waiting.map.isEmpty(), "nothing waits for the app")
        assertTrue(bed.saves.map.isEmpty(), "nothing was queued to go anywhere")
        assertIs<PasskeyMade.Made>(ext.make())
        assertTrue(drawn > before, "a plain site id still makes a key")
        assertEquals(1, bed.waiting.map.size)
    }

    @Test
    fun anEmptySiteId_keepsItsOwnFault() {
        val bed = Bed()
        val made = bed.opened().makePasskey("", "Example", handle, "ana@example.com", "Ana", listOf(-7L), emptyList(), hash, true, null)
        assertEquals(PasskeyRequestFault.RP_ID_EMPTY, assertIs<PasskeyMade.Invalid>(made).fault)
        assertTrue(bed.waiting.map.isEmpty())
    }

    @Test
    fun theAttestationHandedOut_isBackupEligible_butNotYetBackedUp() {
        val bed = Bed()
        val ext = bed.opened()
        for (verified in listOf(true, false)) {
            val flags = authData(assertIs<PasskeyMade.Made>(ext.make(verified = verified)).attestationObject)[32].toInt()
            assertEquals(AuthenticatorData.FLAG_BE, flags and AuthenticatorData.FLAG_BE, "eligible for backup")
            assertEquals(0, flags and AuthenticatorData.FLAG_BS, "not backed up while it waits on this device")
        }
    }

    private companion object {
        const val ORIGIN = "https://vault.example.com"
        const val OTHER_ORIGIN = "https://other.example.com"
        const val USER = "0b0b0b0b-0000-4000-8000-000000000001"
        const val OTHER_USER = "0b0b0b0b-0000-4000-8000-000000000002"
        const val SITE = "example.com"
        const val NOW = 1_794_744_000_000L
    }
}
