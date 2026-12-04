package io.silencelen.andvari.core.app

import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.engine.FillUnlockRig
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A fill of the AutoFill extension queues a use of the item it filled ([ExtensionFill.queueUse]), sealed to the
 * account's published key, and the app records it at its next read of the queues: on the road a picked fill takes
 * ([VaultContent.recordFillPickedAt]), so a use is never later than now, a second use within a minute is the same use,
 * and an id outside the working set records nothing. Over the real engine and the App Group's stores in memory.
 */
class ExtensionFillUseQueueTest {
    private val crypto = createCryptoProvider()
    private val minute = 60_000L
    private val day = 24L * 60 * minute

    /** Signed up, quick unlock on, a login saved and synced, the app locked: the fill copy holds that login. */
    private suspend fun bed(): Pair<FillUnlockRig, String> {
        val r = FillUnlockRig(crypto)
        r.enrolled()
        r.app.lock()
        val c = opened(r)
        assertEquals(ActionResult.Ok, c.saveLogin(null, LoginInput("Bank", "ana", "pw-bank", listOf("https://bank.test"), "", "", false), null))
        c.syncQuietly()
        r.app.lock()
        val ext = r.extension()
        assertEquals(ExtensionUnlock.Unlocked, ext.unlock())
        val id = ext.logins(listOf("bank.test")).single { it.name == "Bank" }.itemId
        ext.close()
        return r to id
    }

    private suspend fun opened(r: FillUnlockRig): VaultContent {
        assertEquals(VaultUnlockResult.DONE, r.app.unlock(r.app.snapshot.locked!!, r.strong))
        return assertNotNull(r.app.content)
    }

    private fun VaultContent.lastUse(itemId: String): Long? = itemHealth()[itemId]?.lastUsedAt

    /** An entry written as an extension writes one, sealed to [key] (the account's published key unless given). */
    private fun plant(r: FillUnlockRig, itemId: String, atMs: Long, key: ByteArray? = r.queue.publication()): Boolean =
        UseQueue.enqueue(r.uses, key, crypto, itemId, atMs)

    private fun keyFor(r: FillUnlockRig, userId: String? = null, identityPub: String? = null): ByteArray {
        val own = assertNotNull(SaveQueue.decodePublication(r.queue.publication()))
        return Json.encodeToString(
            SaveKeyPublication.serializer(),
            SaveKeyPublication(origin = own.origin, userId = userId ?: own.userId, identityPub = identityPub ?: own.identityPub),
        ).encodeToByteArray()
    }

    @Test fun aFillQueuesAUseAndTheAppRecordsItAtTheTimeOfTheFill() = runBlocking<Unit> {
        val (r, id) = bed()
        val ext = r.extension()
        assertEquals(ExtensionUnlock.Unlocked, ext.unlock())
        assertNotNull(ext.credential(id))
        val filledAt = r.clocks.wall
        assertTrue(ext.queueUse(id))
        ext.close()
        assertEquals(1, r.uses.map.size)
        val entry = r.uses.map.values.single()
        val outside = Json.parseToJsonElement(entry.decodeToString()).jsonObject
        assertEquals(setOf("v", "origin", "userId", "sealed", "caughtAtMs"), outside.keys)
        assertFalse(entry.decodeToString().contains(id), "the item stays inside the seal")
        assertTrue(entry.size <= UseQueue.MAX_ENTRY_BYTES)

        r.advance(10 * minute)
        val c = opened(r)
        c.syncQuietly()
        assertEquals(filledAt, c.lastUse(id))
        assertTrue(r.uses.map.isEmpty(), "the entry is gone")
    }

    @Test fun anIdOutsideTheWorkingSetRecordsNothingAndItsEntryGoes() = runBlocking<Unit> {
        val (r, id) = bed()
        assertTrue(plant(r, "99999999-9999-4999-8999-999999999999", r.clocks.wall))
        val c = opened(r)
        c.syncQuietly()
        assertNull(c.itemHealth()["99999999-9999-4999-8999-999999999999"])
        assertNull(c.lastUse(id))
        assertTrue(r.uses.map.isEmpty())
    }

    @Test fun aTimeAfterNowIsRecordedAsNow() = runBlocking<Unit> {
        val (r, id) = bed()
        assertTrue(plant(r, id, r.instance.now + 3 * day))
        val c = opened(r)
        c.syncQuietly()
        val at = assertNotNull(c.lastUse(id))
        assertTrue(at <= r.instance.now)
        assertEquals(r.instance.now, at)
        assertTrue(r.uses.map.isEmpty())
    }

    @Test fun anEntrySealedToAnotherKeyOrOfAnotherAccountIsNeverRecorded() = runBlocking<Unit> {
        val (r, id) = bed()
        val now = r.instance.now
        // Sealed to a key that is not the account's, under the account's own name outside: it does not open and goes.
        assertTrue(plant(r, id, now, keyFor(r, identityPub = Bytes.toB64(crypto.randomBytes(32)))))
        // Another account's: it waits for that account, and goes only by its age.
        assertTrue(plant(r, id, now, keyFor(r, userId = "0b0b0b0b-0000-4000-8000-0000000000ff")))
        assertTrue(plant(r, id, now - 31 * day, keyFor(r, userId = "0b0b0b0b-0000-4000-8000-0000000000fe")))
        assertEquals(3, r.uses.map.size)
        val c = opened(r)
        c.syncQuietly()
        assertNull(c.lastUse(id))
        assertEquals(1, r.uses.map.size, "the other account's recent entry waits; the old one and the unopened one go")
        val left = Json.parseToJsonElement(r.uses.map.values.single().decodeToString()).jsonObject
        assertEquals("\"0b0b0b0b-0000-4000-8000-0000000000ff\"", left["userId"].toString())
    }

    @Test fun whileTheAppIsLockedTheQueueIsLeftAsItIs() = runBlocking<Unit> {
        val (r, id) = bed()
        val ext = r.extension()
        assertEquals(ExtensionUnlock.Unlocked, ext.unlock())
        val filledAt = r.clocks.wall
        assertTrue(ext.queueUse(id))
        ext.close()
        r.app.returnedToForeground()
        assertEquals(AppPhase.LOCKED, r.app.snapshot.phase)
        assertEquals(1, r.uses.map.size, "nothing is read while locked")
        val c = opened(r)
        c.syncQuietly()
        assertEquals(filledAt, c.lastUse(id))
        assertTrue(r.uses.map.isEmpty())
    }

    @Test fun aFullQueueOrAFailingStoreDropsTheUseAndTheFillGoesOn() = runBlocking<Unit> {
        val (r, id) = bed()
        repeat(UseQueue.MAX_ENTRIES) { r.uses.map["u-planted-$it"] = ByteArray(8) }
        val ext = r.extension()
        assertFalse(ext.queueUse(id), "not open: nothing is written")
        assertEquals(ExtensionUnlock.Unlocked, ext.unlock())
        assertFalse(ext.queueUse(id))
        assertEquals(UseQueue.MAX_ENTRIES, r.uses.map.size)
        assertNotNull(ext.credential(id))
        ext.close()

        val failing = object : SaveQueueStore {
            override fun publication(): ByteArray? = error("no store")
            override fun publish(bytes: ByteArray?) = error("no store")
            override fun entries(): Map<String, ByteArray> = error("no store")
            override fun add(id: String, bytes: ByteArray): Boolean = error("no store")
            override fun remove(id: String) = error("no store")
            override fun clear() = error("no store")
            override fun count(): Int = error("no store")
        }
        val broken = ExtensionFill(crypto, r.record.forExtension, r.fill, r.queue, r.wrap, r.clocks, failing)
        assertEquals(ExtensionUnlock.Unlocked, broken.unlock())
        assertFalse(broken.queueUse(id))
        assertNotNull(broken.credential(id))
        broken.close()

        val throwsOnAdd = object : SaveQueueStore by InMemorySaveQueue() {
            override fun add(id: String, bytes: ByteArray): Boolean = error("no room")
        }
        val alsoBroken = ExtensionFill(crypto, r.record.forExtension, r.fill, r.queue, r.wrap, r.clocks, throwsOnAdd)
        assertEquals(ExtensionUnlock.Unlocked, alsoBroken.unlock())
        assertFalse(alsoBroken.queueUse(id))
        alsoBroken.close()
    }

    @Test fun anIdTheCopyDoesNotHoldQueuesNothing() = runBlocking<Unit> {
        val (r, _) = bed()
        val ext = r.extension()
        assertEquals(ExtensionUnlock.Unlocked, ext.unlock())
        assertFalse(ext.queueUse("99999999-9999-4999-8999-999999999999"))
        ext.close()
        assertTrue(r.uses.map.isEmpty())
    }

    @Test fun twoFillsOfOneItemWithinAMinuteAreOneUse() = runBlocking<Unit> {
        val (r, id) = bed()
        val ext = r.extension()
        assertEquals(ExtensionUnlock.Unlocked, ext.unlock())
        val first = r.clocks.wall
        assertTrue(ext.queueUse(id))
        r.advance(30_000L)
        assertTrue(ext.queueUse(id))
        ext.close()
        assertEquals(2, r.uses.map.size)
        r.advance(5 * minute)
        val c = opened(r)
        c.syncQuietly()
        assertEquals(first, c.lastUse(id))
        assertTrue(r.uses.map.isEmpty())
    }
}
