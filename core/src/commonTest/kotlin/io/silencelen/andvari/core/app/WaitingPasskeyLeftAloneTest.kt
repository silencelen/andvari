package io.silencelen.andvari.core.app

import io.silencelen.andvari.core.app.content.CaughtLoginsGo
import io.silencelen.andvari.core.app.content.ContentHost
import io.silencelen.andvari.core.app.content.ContentKeeping
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.content.EngineVaultContent
import io.silencelen.andvari.core.client.PasskeyRecord
import io.silencelen.andvari.core.client.items.CopyDeletion
import io.silencelen.andvari.core.client.items.ItemRig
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
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Waiting passkeys lie in a store of their own: nothing that ages, reads, counts or empties the queue of caught logins
 * touches them, however old they are, and they never count against that queue's bounds.
 */
class WaitingPasskeyLeftAloneTest {
    private val queue = InMemorySaveQueue()
    private val waiting = InMemorySaveQueue()
    private val seed = ByteArray(32) { 4 }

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

    private fun content(r: ItemRig): EngineVaultContent {
        r.server.echo = true
        return EngineVaultContent(r.engine, r.crypto, TestHost(r), ContentKeeping(unlock(r), InMemoryFillSnapshots(), InMemoryFillSnapshots(), InMemoryBlobs(), InMemoryFillSnapshots(), queue))
    }

    private fun publicationFor(r: ItemRig, user: String): ByteArray = Json.encodeToString(
        SaveKeyPublication.serializer(),
        SaveKeyPublication(origin = ORIGIN, userId = user, identityPub = Bytes.toB64(r.crypto.boxKeypairFromSeed(seed).publicKey)),
    ).encodeToByteArray()

    private fun record(r: ItemRig) = PasskeyRecord(
        credentialId = Bytes.toB64(r.crypto.randomBytes(16)), rpId = "example.com", userHandle = Bytes.toB64(byteArrayOf(1, 2, 3)), userName = "ana@example.com",
        alg = -7, privateKey = P256.generate().let { k -> k.pkcs8().let { b -> Bytes.toB64(b).also { b.fill(0) } }.also { k.wipe() } }, createdAt = 1L,
    )

    private fun held(): Map<String, String> = waiting.map.mapValues { it.value.decodeToString() }

    @Test
    fun anOldWaitingPasskey_outlivesAgeingReadingAndEveryRoadThatEmptiesTheLoginQueue() = runBlocking<Unit> {
        val r = ItemRig()
        val c = content(r)
        c.syncQuietly()
        val own = assertNotNull(queue.key, "the key the extensions seal to is published")
        val long = r.now - 3 * SaveQueue.MAX_AGE_MS
        assertNull(PasskeyQueue.enqueueOrWhy(waiting, own, r.crypto, record(r), "https://example.com/join", long))
        assertNull(PasskeyQueue.enqueueOrWhy(waiting, publicationFor(r, OTHER_USER), r.crypto, record(r), null, long))
        // Beside them: an old login of another account, and a fresh one of this account.
        queue.publish(publicationFor(r, OTHER_USER))
        assertEquals(SaveQueued.QUEUED, SaveQueue.enqueue(queue, r.crypto, "https://shop.test/login", "bo", "pw", long, "safari"))
        queue.publish(own)
        assertEquals(SaveQueued.QUEUED, SaveQueue.enqueue(queue, r.crypto, "https://shop.test/login", "ana", "pw", r.now, "safari"))
        val before = held()
        assertEquals(2, before.size)

        SaveQueue.ageOthers(queue, r.crypto, queue.entries(), ORIGIN, r.userId, r.now)
        assertEquals(1, queue.map.size, "the other account's old login aged out")
        assertEquals(before, held(), "after the ageing")

        c.readSaveQueue()
        assertTrue(queue.map.isEmpty(), "the login was read")
        assertEquals(before, held(), "after the content's read")

        val roads = CopyDeletion.entries.flatMap { why -> (CaughtLoginsGo.entries + listOf(null)).map { why to it } }
        for ((why, caught) in roads) {
            queue.publish(own)
            assertEquals(SaveQueued.QUEUED, SaveQueue.enqueue(queue, r.crypto, "https://shop.test/login", "ana", "pw", r.now, "safari"))
            ContentStores(r.crypto, null, queue, uses = InMemorySaveQueue()).drop(ORIGIN, r.userId, why, caught)
            assertEquals(before, held(), "after $why with $caught")
        }

        // The login queue's counts and bounds: a full set of waiting passkeys takes none of its room, nor it theirs.
        val logins = InMemorySaveQueue().also { it.publish(own) }
        val passkeys = InMemorySaveQueue()
        var tries = 0
        while (passkeys.map.size < PasskeyQueue.MAX_ENTRIES && tries++ < 2 * PasskeyQueue.MAX_ENTRIES) {
            assertNull(PasskeyQueue.enqueueOrWhy(passkeys, own, r.crypto, record(r), null, r.now))
        }
        assertEquals(PasskeyQueue.MAX_ENTRIES, passkeys.count())
        assertEquals(0, logins.count())
        repeat(SaveQueue.MAX_ENTRIES) { assertNull(SaveQueue.enqueueOrWhy(logins, r.crypto, "https://shop.test/login", "ana", "pw", r.now, "safari")) }
        assertEquals(SaveQueue.MAX_ENTRIES, logins.count())
        assertEquals(PasskeyQueue.MAX_ENTRIES, passkeys.count())
    }

    private companion object {
        const val ORIGIN = "https://vault.example.com"
        const val OTHER_USER = "0b0b0b0b-0000-4000-8000-000000000002"
    }
}
