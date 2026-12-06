package io.silencelen.andvari.core.app

import io.silencelen.andvari.core.app.content.ContentFillSnapshot
import io.silencelen.andvari.core.app.content.FillSnapshotItem
import io.silencelen.andvari.core.app.engine.FillUnlockRig
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.client.PasskeyRecord
import io.silencelen.andvari.core.client.onboard.VaultKeySeal
import io.silencelen.andvari.core.client.passkey.PasskeyGetOutcome
import io.silencelen.andvari.core.client.session.KeyWrapPrepare
import io.silencelen.andvari.core.client.session.TestClocks
import io.silencelen.andvari.core.client.session.TestKeyWrap
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.P256
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.crypto.passkey.AuthenticatorData
import io.silencelen.andvari.core.crypto.passkey.ClientData
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A passkey sign-in from the fill snapshot ([ExtensionFill.passkeys], [ExtensionFill.signPasskey]): only while the fill
 * is open, only for the record's own site and a request that allows it, with the user-verified flag taken from the
 * caller alone; the signature verifies under the record's public key.
 */
class ExtensionFillPasskeyTest {
    private val crypto = createCryptoProvider()
    private val origin = "https://vault.example.com"
    private val userId = "0b0b0b0b-0000-4000-8000-000000000001"
    private val loginId = "11111111-1111-4111-8111-111111111111"
    private val vaultId = "33333333-3333-4333-8333-333333333333"
    private val site = "example.com"
    private val idBytes = ByteArray(16) { (it + 5).toByte() }
    private val handleBytes = byteArrayOf(9, 8, 7, 6)
    private val hash = ByteArray(32) { (it * 3).toByte() }

    private val key = P256.generate()
    private val pkcs8Text = key.pkcs8().let { b -> Bytes.toB64(b).also { b.fill(0) } }
    private val publicKey = key.publicKey

    private inner class Bed {
        val wrap = TestKeyWrap()
        val clocks = TestClocks()
        val record = FillUnlockRig.WatchedStore()
        val fill = InMemoryFillSnapshots()
        val queue = InMemorySaveQueue()
        val uvk = ByteArray(32) { (it * 7 + 3).toByte() }
        val slot = "andvari.ovh.test.qk"

        init {
            val aad = "andvari/ovh|quick-unlock|$origin|$userId".encodeToByteArray()
            val prepared = assertIs<KeyWrapPrepare.Prepared>(runBlocking { wrap.prepare(slot, aad) })
            val sealed = assertNotNull(prepared.sealer.seal(uvk))
            val pk = PasskeyRecord(
                credentialId = Bytes.toB64(idBytes), rpId = site, userHandle = Bytes.toB64(handleBytes), userName = "ana@example.com",
                alg = -7, privateKey = pkcs8Text, createdAt = 1_000L,
            )
            val items = listOf(FillSnapshotItem(loginId, vaultId, 1, 1, ItemDoc("login", "Example", login = LoginData(username = "ana", uris = listOf("https://example.com"), passkey = pk))))
            fill.write(VaultKeySeal.seal(crypto, uvk, userId, ContentFillSnapshot.PURPOSE, ContentFillSnapshot(origin = origin, userId = userId, items = items, writtenAtMs = 1).encode()))
            val now = clocks.wall
            record.write(
                FillUnlockRecord(
                    FillUnlockRecord.VERSION, FillUnlockRecord.KIND, origin, userId, "alice@example.com", slot, Bytes.toB64(sealed), now, clocks.mono,
                    now - clocks.mono, clocks.boot, now, true, now,
                ).encode(),
            )
        }

        fun opened(): ExtensionFill {
            val ext = ExtensionFill(crypto, record, fill, queue, wrap, clocks)
            assertEquals(ExtensionUnlock.Unlocked, runBlocking { ext.unlock() })
            return ext
        }
    }

    private fun ExtensionFill.sign(rpId: String = site, allowed: List<ByteArray> = emptyList(), verified: Boolean = true, credentialId: String = Bytes.toB64(idBytes)) =
        signPasskey(loginId, credentialId, rpId, hash, allowed, verified)

    @Test
    fun aSiteThatDiffersByOneCharacter_orAnAllowListWithoutTheId_signsNothing() {
        val ext = Bed().opened()
        assertEquals(listOf(loginId), ext.passkeys(site).map { it.itemId })
        for (other in listOf("example.con", "exampl.com", "Example.com", "example.com.", "")) {
            assertEquals(emptyList(), ext.passkeys(other).map { it.itemId }, other)
            val out = ext.sign(rpId = other)
            assertFalse(out is PasskeyGetOutcome.Signed, other)
            assertFalse(pkcs8Text in out.toString(), other)
        }
        val elsewhere = ext.sign(allowed = listOf(ByteArray(16) { 1 }))
        assertFalse(elsewhere is PasskeyGetOutcome.Signed)
        assertFalse(pkcs8Text in elsewhere.toString())
        assertNull(ext.sign(credentialId = Bytes.toB64(ByteArray(16) { 1 })))
        assertNull(ext.signPasskey("44444444-4444-4444-8444-444444444444", Bytes.toB64(idBytes), site, hash, emptyList(), true))
        assertIs<PasskeyGetOutcome.Signed>(ext.sign(allowed = listOf(ByteArray(16) { 1 }, idBytes.copyOf())))
    }

    @Test
    fun theVerifiedBitFollowsTheCallerOnly_andTheSignatureVerifies() {
        val ext = Bed().opened()
        val offer = ext.passkeys(site).single()
        assertEquals(Bytes.toB64(idBytes), offer.credentialId)
        assertEquals(Bytes.toB64(handleBytes), offer.userHandle)
        assertEquals("ana@example.com", offer.userName)
        val no = assertIs<PasskeyGetOutcome.Signed>(ext.sign(verified = false))
        val yes = assertIs<PasskeyGetOutcome.Signed>(ext.sign(verified = true))
        assertEquals(0, no.authenticatorData[32].toInt() and AuthenticatorData.FLAG_UV)
        assertEquals(AuthenticatorData.FLAG_UV, yes.authenticatorData[32].toInt() and AuthenticatorData.FLAG_UV)
        for (s in listOf(no, yes)) {
            assertContentEquals(AuthenticatorData.rpIdHash(site), s.authenticatorData.copyOfRange(0, 32))
            assertTrue(publicKey.verify(ClientData.signedBytes(s.authenticatorData, hash), s.signature))
            assertFalse(publicKey.verify(ClientData.signedBytes(s.authenticatorData, ByteArray(32)), s.signature))
            assertContentEquals(idBytes, s.credentialId)
            assertContentEquals(handleBytes, s.userHandle)
        }
    }

    @Test
    fun aHashOf31Or33Bytes_signsNothing() {
        val ext = Bed().opened()
        for (size in listOf(31, 33)) {
            val out = ext.signPasskey(loginId, Bytes.toB64(idBytes), site, ByteArray(size) { (it * 3).toByte() }, emptyList(), true)
            assertFalse(out is PasskeyGetOutcome.Signed, "a hash of $size bytes")
            assertFalse(pkcs8Text in out.toString(), "a hash of $size bytes")
        }
        assertIs<PasskeyGetOutcome.Signed>(ext.sign())
    }

    @Test
    fun beforeTheUnlockAndAfterClose_nothingIsOfferedOrSigned() {
        val bed = Bed()
        val shut = ExtensionFill(crypto, bed.record, bed.fill, bed.queue, bed.wrap, bed.clocks)
        assertEquals(emptyList(), shut.passkeys(site))
        assertNull(shut.sign())
        val ext = bed.opened()
        assertIs<PasskeyGetOutcome.Signed>(ext.sign())
        ext.close()
        assertEquals(emptyList(), ext.passkeys(site))
        assertNull(ext.sign())
    }
}
