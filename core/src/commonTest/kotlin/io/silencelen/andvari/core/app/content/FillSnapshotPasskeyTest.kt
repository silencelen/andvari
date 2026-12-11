package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AttachmentRules
import io.silencelen.andvari.core.app.InMemoryBlobs
import io.silencelen.andvari.core.app.InMemoryFillSnapshots
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.client.PasskeyRecord
import io.silencelen.andvari.core.client.items.ItemResult
import io.silencelen.andvari.core.client.items.ItemRig
import io.silencelen.andvari.core.client.items.LogHeadStamp
import io.silencelen.andvari.core.client.items.VaultStanding
import io.silencelen.andvari.core.client.onboard.OpenedAccount
import io.silencelen.andvari.core.client.onboard.VaultKeyReader
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.model.wire.SyncItem
import io.silencelen.andvari.core.trust.GenesisFieldsRig
import io.silencelen.andvari.core.trust.VerifiedGenesis
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The passkeys in the fill snapshot: exactly the records the content would offer to the system (the personal vault's
 * typed ES256 records, one per credential id), sealed with the rest; every other login is written without one, and no
 * snapshot is written while the policy forbids keeping data on this device.
 */
class FillSnapshotPasskeyTest {
    private val uvk = ByteArray(32) { 1 }
    private val origin = "https://vault.example.com"

    private class Host(val r: ItemRig, var allowed: Boolean = true) : ContentHost {
        override fun wallMs(): Long = r.now
        override fun attachmentLimits() = AttachmentRules.limits(null, null)
        override fun origin(): String = "https://vault.example.com"
        override fun userId(): String = r.userId
        override fun accountId(): String = "0123456789abcdef0123456789abcdef"
        override fun backupKdfParams(): KdfParams? = null
        override fun offlineCacheAllowed(): Boolean = allowed
    }

    private val cred = "Y3JlZC1vbmUtc2l4dGVlbg"
    private val otherCred = "Y3JlZC10d28tc2l4dGVlbg"
    private val mineDer = "TUlORS1LRVktQllURVM"
    private val oursDer = "T1VSUy1LRVktQllURVM"
    private val wrongDer = "V1JPTkctS0VZLUJZVEVT"

    private fun record(id: String = cred, at: Long = 1_000L, der: String = mineDer) = PasskeyRecord(
        credentialId = id, rpId = "example.com", rpName = "Example", userHandle = "dXNlci1oYW5kbGU", userName = "ana@example.com",
        userDisplayName = "Ana", alg = -7, privateKey = der, createdAt = at,
    )

    private fun login(name: String, pk: PasskeyRecord?, extras: Map<String, JsonElement> = emptyMap()) = ItemDoc(
        type = "login", name = name,
        login = LoginData(username = "ana", password = "pw-1", uris = listOf("https://example.com"), passkey = pk, extras = extras),
    )

    private fun personalRow(r: ItemRig, id: String, d: ItemDoc, rev: Long, updatedAt: Long = rev): SyncItem =
        r.itemRow(id, r.personal, r.personalKey, d, rev = rev).copy(updatedAt = updatedAt)

    private fun account(r: ItemRig): OpenedAccount {
        val seed = ByteArray(32) { 4 }
        val identity = r.crypto.boxKeypairFromSeed(seed)
        val genesis = VerifiedGenesis(GenesisFieldsRig.of(r.userId, Bytes.toB64(identity.publicKey), "instance", r.personal, 0), "00".repeat(32))
        return OpenedAccount(r.userId, uvk.copyOf(), identity, r.crypto.signKeypairFromSeed(seed), genesis, r.personal, ByteArray(32) { 7 })
    }

    private class Rig(val r: ItemRig, val host: Host, val fill: InMemoryFillSnapshots, val account: OpenedAccount, val c: EngineVaultContent)

    /** The rig's account with [personal] rows in its personal vault and, when [shared] is not empty, a shared vault holding them. */
    private fun rig(personal: List<(ItemRig) -> SyncItem>, shared: List<(ItemRig) -> SyncItem> = emptyList(), allowed: Boolean = true): Rig {
        val r = ItemRig()
        val sharedRows = shared.map { it(r) }
        if (sharedRows.isNotEmpty()) {
            r.keys.put(r.shared, r.sharedKey, "owner", VaultStanding.VERIFIED, LogHeadStamp(3, "ab".repeat(32)))
            r.server.queue.add(r.response(r.server.rev + 1, vaults = listOf(r.vaultRow(r.shared, r.sharedKey, "shared", "Personal")), grants = listOf(r.grantRow(r.shared, "owner")), items = sharedRows))
            runBlocking { check(r.engine.sync() is ItemResult.Ok) }
        }
        val personalRows = personal.map { it(r) }
        for (row in personalRows + sharedRows) r.server.itemRows[row.itemId] = row
        r.server.queue.add(r.response(maxOf(r.server.rev, 50L) + 1, items = personalRows))
        runBlocking { check(r.engine.sync() is ItemResult.Ok) }
        r.server.echo = true
        val host = Host(r, allowed)
        val fill = InMemoryFillSnapshots()
        val a = account(r)
        val keeping = ContentKeeping(a, InMemoryFillSnapshots(), InMemoryFillSnapshots(), InMemoryBlobs(), InMemoryFillSnapshots(), InMemorySaveQueue(), fill)
        val c = EngineVaultContent(r.engine, r.crypto, host, keeping)
        runBlocking { c.syncQuietly() }
        return Rig(r, host, fill, a, c)
    }

    private fun plainText(s: Rig): String =
        assertNotNull(s.account.openUnderVaultKey(s.r.crypto, ContentFillSnapshot.PURPOSE, assertNotNull(s.fill.bytes))).decodeToString()

    private fun plain(s: Rig): ContentFillSnapshot = assertNotNull(ContentFillSnapshot.decode(plainText(s).encodeToByteArray()))

    private fun opened(s: Rig): FillSnapshotVault {
        val reader = VaultKeyReader(s.r.userId, uvk)
        val read = FillSnapshotVault.read(s.r.crypto, s.fill, origin, s.r.userId) { p, b -> reader.openUnderVaultKey(s.r.crypto, p, b) }
        return assertIs<FillSnapshotRead.Opened>(read).vault
    }

    private fun ContentFillSnapshot.passkeyOf(itemId: String): PasskeyRecord? = items.single { it.itemId == itemId }.doc.login?.passkey

    @Test
    fun aPersonalTypedRecordIsWritten_aSharedOneAndAnIllTypedValueAreNot() = runBlocking<Unit> {
        var mine = ""
        var ours = ""
        var wrong = ""
        val wrongValue = buildJsonObject {
            put("credentialId", otherCred); put("rpId", "example.com"); put("userHandle", "dXNlcg"); put("userName", "ana")
            put("privateKey", wrongDer); put("alg", "-7"); put("createdAt", 1_000L)
        }
        val s = rig(
            personal = listOf(
                { r -> personalRow(r, r.id().also { mine = it }, login("Mine", record()), rev = 20) },
                { r -> personalRow(r, r.id().also { wrong = it }, login("Wrong", null, mapOf("passkey" to wrongValue)), rev = 21) },
            ),
            shared = listOf({ r -> r.itemRow(r.id().also { ours = it }, r.shared, r.sharedKey, login("Ours", record(id = otherCred, at = 9_000L, der = oursDer)), rev = 22) }),
        )
        val snap = plain(s)
        assertEquals(record(), snap.passkeyOf(mine))
        assertNull(snap.passkeyOf(ours))
        assertNull(snap.passkeyOf(wrong))
        assertTrue(snap.items.single { it.itemId == wrong }.doc.login!!.extras.isEmpty())
        val text = plainText(s)
        assertFalse(oursDer in text)
        assertFalse(wrongDer in text)
        assertTrue(mineDer in text)
        // The bytes in the store are sealed: the record is nowhere in the clear.
        assertFalse(mineDer in assertNotNull(s.fill.bytes).decodeToString())

        val v = opened(s)
        assertEquals(s.c.offerablePasskeys("example.com"), v.passkeys("example.com"))
        assertEquals(listOf(mine), v.passkeys("example.com").map { it.itemId })
        assertEquals(emptyList(), v.passkeys("example.co"))
    }

    @Test
    fun twoPersonalLoginsWithOneCredentialId_onlyTheWinnersRecordIsWritten() = runBlocking<Unit> {
        var older = ""
        var newer = ""
        val s = rig(
            personal = listOf(
                { r -> personalRow(r, r.id().also { older = it }, login("Older", record(at = 1_000L, der = oursDer)), rev = 20, updatedAt = 900) },
                { r -> personalRow(r, r.id().also { newer = it }, login("Newer", record(at = 2_000L)), rev = 21, updatedAt = 100) },
            ),
        )
        val snap = plain(s)
        assertEquals(record(at = 2_000L), snap.passkeyOf(newer))
        assertNull(snap.passkeyOf(older))
        assertFalse(oursDer in plainText(s))
        assertEquals(listOf(newer), opened(s).passkeys("example.com").map { it.itemId })
    }

    @Test
    fun aPersonalRecordOfAnotherAlgorithm_isLeftOut_whileItsLoginStillFills() = runBlocking<Unit> {
        var other = ""
        val s = rig(personal = listOf({ r -> personalRow(r, r.id().also { other = it }, login("Other", record(der = wrongDer).copy(alg = -8)), rev = 20) }))
        val snap = plain(s)
        assertNull(snap.passkeyOf(other))
        val kept = assertNotNull(snap.items.single { it.itemId == other }.doc.login)
        assertEquals("pw-1", kept.password)
        assertEquals(listOf("https://example.com"), kept.uris)
        assertFalse(wrongDer in plainText(s))
        assertEquals(emptyList(), opened(s).passkeys("example.com"))
    }

    @Test
    fun theOfflineCopyForbidden_noSnapshot_andNoPasskeyIdentities_whileTheSignerStillOffers() = runBlocking<Unit> {
        var mine = ""
        val s = rig(personal = listOf({ r -> personalRow(r, r.id().also { mine = it }, login("Mine", record()), rev = 20) }), allowed = false)
        assertNull(s.fill.bytes)
        assertEquals(emptyList(), s.c.passkeyIdentities())
        assertEquals(listOf(mine), s.c.offerablePasskeys(null).map { it.itemId })

        s.host.allowed = true
        assertEquals(s.c.offerablePasskeys(null), s.c.passkeyIdentities())
        assertEquals(listOf(mine), s.c.passkeyIdentities().map { it.itemId })
    }

    @Test
    fun afterARemoval_theNextSnapshotHoldsNoRecordForThatLogin() = runBlocking<Unit> {
        var mine = ""
        val s = rig(personal = listOf({ r -> personalRow(r, r.id().also { mine = it }, login("Mine", record()), rev = 20) }))
        assertNotNull(plain(s).passkeyOf(mine))
        assertEquals(ActionResult.Ok, s.c.removePasskey(mine))
        assertNull(plain(s).passkeyOf(mine))
        assertFalse(mineDer in plainText(s))
        assertEquals(emptyList(), opened(s).passkeys("example.com"))
    }
}
