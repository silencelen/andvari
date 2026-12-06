package io.silencelen.andvari.core.app

import io.silencelen.andvari.core.app.content.CaughtLoginsGo
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.engine.FillUnlockRig
import io.silencelen.andvari.core.client.items.CopyDeletion
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.ClientPolicy
import io.silencelen.andvari.core.model.wire.SignupMode
import io.silencelen.andvari.core.model.wire.SignupPolicy
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * How the app reads the queue of uses the AutoFill extension fills: one read takes at most [UseQueue.MAX_ENTRIES] of the
 * account's own entries and leaves the rest for the next; an entry that is no use, or a use the app will not record
 * (another account's inside, an empty or over-long item id, a time below zero), is removed without recording anything and
 * leaves the queue of saves as it is; a sign-out takes the waiting uses as it takes the waiting saves, and a policy that
 * forbids keeping data on the device takes neither.
 */
class UseQueueReadRulesTest {
    private val crypto = createCryptoProvider()
    private val minute = 60_000L
    private val json = Json { encodeDefaults = true }
    private val otherAccount = "0b0b0b0b-0000-4000-8000-0000000000ff"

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

    private fun own(r: FillUnlockRig): SaveKeyPublication = assertNotNull(SaveQueue.decodePublication(r.queue.publication()))

    /** An entry whose inside is [inside], sealed to the account's own published key, the account's own name outside. */
    private fun sealRaw(r: FillUnlockRig, inside: String): ByteArray {
        val key = own(r)
        val sealed = crypto.sealTo(Bytes.fromB64(key.identityPub), inside.encodeToByteArray())
        return json.encodeToString(
            QueuedSave.serializer(),
            QueuedSave(origin = key.origin, userId = key.userId, sealed = Bytes.toB64(sealed), caughtAtMs = r.clocks.wall),
        ).encodeToByteArray()
    }

    /** The inside of a use as text, for the account itself unless [userId] says another. */
    private fun useText(r: FillUnlockRig, itemId: String, at: Long, userId: String? = null): String {
        val key = own(r)
        return json.encodeToString(QueuedUse.serializer(), QueuedUse(origin = key.origin, userId = userId ?: key.userId, itemId = itemId, usedAtMs = at))
    }

    /** A use written as the extension writes one, sealed to [key] (the account's published key unless given). */
    private fun plant(r: FillUnlockRig, itemId: String, atMs: Long, key: ByteArray? = r.queue.publication()): Boolean =
        UseQueue.enqueue(r.uses, key, crypto, itemId, atMs)

    private fun keyOf(r: FillUnlockRig, userId: String): ByteArray {
        val key = own(r)
        return Json.encodeToString(
            SaveKeyPublication.serializer(),
            SaveKeyPublication(origin = key.origin, userId = userId, identityPub = key.identityPub),
        ).encodeToByteArray()
    }

    /**
     * A caught login waits in the queue of saves beside [entry] in the queue of uses; after the app's read the entry is
     * gone, no use is recorded for [id], and the caught login was read once.
     */
    private suspend fun assertEntryGoesAndSavesAreRead(name: String, entry: (FillUnlockRig, String) -> ByteArray) {
        val (r, id) = bed()
        val ext = r.extension()
        assertEquals(ExtensionUnlock.Unlocked, ext.unlock())
        ext.queueSave("https://shop.test", "ana", "pw-shop", "autofill")
        ext.close()
        r.uses.map[name] = entry(r, id)
        val c = opened(r)
        c.syncQuietly()
        assertNull(c.lastUse(id), "$name records nothing")
        assertTrue(r.uses.map.isEmpty(), "$name is removed: ${r.uses.map.keys}")
        assertEquals(1, c.state.appliedSaves.size + c.state.pendingSaves.size, "$name leaves the caught login to be read")
    }

    // One read takes 200 own entries; a product line that takes more, or takes fewer, or drops the rest, fails this
    // (the `taken >= UseQueue.MAX_ENTRIES` break of the reader).
    @Test fun oneReadTakesTwoHundredOwnEntriesAndTheNextReadTakesTheRest() = runBlocking<Unit> {
        val (r, id) = bed()
        val step = 2 * minute
        val base = r.clocks.wall - 300 * step
        for (i in 0 until 260) r.uses.map["u-flood-${i.toString().padStart(3, '0')}"] = sealRaw(r, useText(r, id, base + i * step))
        val c = opened(r)
        assertEquals(60, r.uses.map.size, "the read that came with the unlock took 200 and left 60")
        assertEquals(base + 199 * step, c.lastUse(id))
        c.syncQuietly()
        assertTrue(r.uses.map.isEmpty(), "the next read took the rest")
        assertEquals(base + 259 * step, c.lastUse(id), "no use was lost")
    }

    // An entry of the account's own that is not an entry: the reader's decode step removes it (the `sealed == null` branch).
    @Test fun anEntryThatIsNoEntryAtAllRecordsNothingAndGoes() = runBlocking<Unit> {
        assertEntryGoesAndSavesAreRead("u-junk") { _, _ -> "not json at all".encodeToByteArray() }
    }

    // An empty entry is no entry either (same branch).
    @Test fun anEmptyEntryRecordsNothingAndGoes() = runBlocking<Unit> {
        assertEntryGoesAndSavesAreRead("u-empty") { _, _ -> ByteArray(0) }
    }

    // The size bound of an entry: the `bytes.size > UseQueue.MAX_ENTRY_BYTES` line makes it unreadable, so it goes.
    @Test fun anOversizeEntryRecordsNothingAndGoes() = runBlocking<Unit> {
        assertEntryGoesAndSavesAreRead("u-huge") { _, _ -> ByteArray(UseQueue.MAX_ENTRY_BYTES + 1) { 'a'.code.toByte() } }
    }

    // An inside that names another account: `it.userId == userId` of [UseQueue.decode].
    @Test fun anInsideThatNamesAnotherAccountRecordsNothingAndGoes() = runBlocking<Unit> {
        assertEntryGoesAndSavesAreRead("u-otheraccount") { r, id -> sealRaw(r, useText(r, id, r.clocks.wall, userId = otherAccount)) }
    }

    // A blank item id: the `itemId.isNotBlank()` of [UseQueue.decode].
    @Test fun aBlankItemIdRecordsNothingAndGoes() = runBlocking<Unit> {
        assertEntryGoesAndSavesAreRead("u-blank") { r, _ -> sealRaw(r, useText(r, "  ", r.clocks.wall)) }
    }

    // An item id over the longest: the `itemId.length <= MAX_ID_CHARS` of [UseQueue.decode].
    @Test fun anOverLongItemIdRecordsNothingAndGoes() = runBlocking<Unit> {
        assertEntryGoesAndSavesAreRead("u-long") { r, _ -> sealRaw(r, useText(r, "x".repeat(UseQueue.MAX_ID_CHARS + 1), r.clocks.wall)) }
    }

    // A time below zero: the `usedAtMs >= 0` of [UseQueue.decode].
    @Test fun aTimeBelowZeroRecordsNothingAndGoes() = runBlocking<Unit> {
        assertEntryGoesAndSavesAreRead("u-below-zero") { r, id -> sealRaw(r, useText(r, id, -1L)) }
    }

    // The smallest time there is: the same line, at the far end.
    @Test fun theSmallestTimeRecordsNothingAndGoes() = runBlocking<Unit> {
        assertEntryGoesAndSavesAreRead("u-smallest") { r, id -> sealRaw(r, useText(r, id, Long.MIN_VALUE)) }
    }

    // A sign-out takes the account's own waiting uses with its own waiting saves (the `dropUses` filter of the drop);
    // another account's waiting uses stay, as its waiting saves do, for its own next sign-in.
    @Test fun aSignOutTakesTheAccountsOwnWaitingUsesAsItTakesItsWaitingSaves() = runBlocking<Unit> {
        val (r, id) = bed()
        opened(r)
        // Entries of another account, which no read of this account's takes, so that only a sign-out could empty them.
        assertTrue(plant(r, id, r.clocks.wall, keyOf(r, otherAccount)))
        assertTrue(plant(r, id, r.clocks.wall, keyOf(r, "0b0b0b0b-0000-4000-8000-0000000000fd")))
        val others = r.uses.map.keys.toSet()
        assertTrue(plant(r, id, r.clocks.wall))
        r.queue.map["s-waiting"] = sealRaw(r, "x")
        assertEquals(3, r.uses.map.size)
        val out = r.app.signOut()
        if (out == PlainResult.UNSENT_NOT_CONFIRMED) assertEquals(PlainResult.DONE, r.app.signOutConfirmed(assertNotNull(r.app.signOutCheck())))
        assertEquals(others, r.uses.map.keys.toSet(), "the account's own use went, the other accounts' wait")
        assertTrue("s-waiting" !in r.queue.map, "the account's own waiting save went: ${r.queue.map.keys}")
    }

    // The account's end takes that account's uses only (the `dropUses` filter of the drop): another account's wait.
    @Test fun anAccountsEndTakesItsOwnWaitingUsesAndNoOthers() = runBlocking<Unit> {
        val (r, id) = bed()
        val key = own(r)
        assertTrue(plant(r, id, r.clocks.wall))
        assertTrue(plant(r, id, r.clocks.wall, keyOf(r, otherAccount)))
        assertEquals(2, r.uses.map.size)
        ContentStores(crypto, null, r.queue, uses = r.uses).drop(key.origin, key.userId, CopyDeletion.ACCOUNT_DELETED, CaughtLoginsGo.THE_ACCOUNTS)
        assertEquals(1, r.uses.map.size, "the other account's use waits")
        val left = Json.parseToJsonElement(r.uses.map.values.single().decodeToString()).toString()
        assertTrue(left.contains(otherAccount))
    }

    // A policy that forbids keeping data takes neither the waiting saves nor the waiting uses (the
    // `why != POLICY_FORBIDS_OFFLINE_COPY` condition around both clears in the drop).
    @Test fun aPolicyThatForbidsKeepingDataLeavesTheWaitingUsesAndSaves() = runBlocking<Unit> {
        val (r, id) = bed()
        val key = own(r)
        assertTrue(plant(r, id, r.clocks.wall))
        val ext = r.extension()
        assertEquals(ExtensionUnlock.Unlocked, ext.unlock())
        ext.queueSave("https://shop.test", "ana", "pw-shop", "autofill")
        ext.close()
        assertEquals(1, r.uses.map.size)
        assertEquals(1, r.queue.map.size)
        val stores = ContentStores(crypto, null, r.queue, uses = r.uses)
        stores.drop(key.origin, key.userId, CopyDeletion.POLICY_FORBIDS_OFFLINE_COPY, CaughtLoginsGo.ALL)
        assertEquals(1, r.uses.map.size, "the waiting use stays")
        assertEquals(1, r.queue.map.size, "the waiting save stays")
        assertNotNull(r.queue.publication(), "the key stays published")
        // And a sign-out of the same stores does take them, so the case above does not pass for want of a wipe.
        stores.drop(key.origin, key.userId, CopyDeletion.SIGNED_OUT, CaughtLoginsGo.THE_ACCOUNTS)
        assertTrue(r.uses.map.isEmpty())
        assertTrue(r.queue.map.isEmpty())
    }

    // Under such a policy the app still reads the queue of uses, as it reads the queue of saves, and records the use.
    @Test fun underAPolicyThatForbidsKeepingDataTheAppStillReadsTheUses() = runBlocking<Unit> {
        val (r, id) = bed()
        val at = r.clocks.wall - 5 * minute
        r.instance.override[WireRoute.CLIENT_POLICY] = WireResult.Ok(forbidding(r).text(), 200)
        val c = opened(r)
        assertFalse(r.app.policies.get(r.instance.origin)?.offlineCacheAllowed ?: true, "the forbidding policy was read")
        c.syncQuietly()
        assertEquals(1, c.state.items.size, "the items are there before the use waits")
        assertTrue(plant(r, id, at))
        c.syncQuietly()
        assertEquals(at, c.lastUse(id))
        assertTrue(r.uses.map.isEmpty(), "left ${r.uses.map.keys}")
    }

    private fun forbidding(r: FillUnlockRig) =
        ClientPolicy(emptyMap(), KdfParams.DEFAULT, 300, 30, false, 3600, 30, 1, 1, r.instance.now, SignupPolicy(SignupMode.OPEN, false, true, 0), false)

    private fun ClientPolicy.text() = WireJson.json.encodeToString(ClientPolicy.serializer(), this)
}
