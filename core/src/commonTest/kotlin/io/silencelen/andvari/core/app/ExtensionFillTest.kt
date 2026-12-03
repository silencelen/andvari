package io.silencelen.andvari.core.app

import io.silencelen.andvari.core.app.content.ContentFillSnapshot
import io.silencelen.andvari.core.app.content.FillSnapshotItem
import io.silencelen.andvari.core.app.engine.FillUnlockRig
import io.silencelen.andvari.core.client.CardData
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.onboard.VaultKeySeal
import io.silencelen.andvari.core.client.session.KeyWrapPrepare
import io.silencelen.andvari.core.client.session.TestClocks
import io.silencelen.andvari.core.client.session.TestKeyWrap
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.ios.IosHostChoices
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The extensions' side of the record the app hands them ([ExtensionFill] over [FillUnlockRecord], decided on 24
 * November 2026): the gates before any prompt, the platform key's release, the fill snapshot opened with the released
 * key alone, the fill, the queued save, and what it never does (write the record, touch the fill snapshot, destroy a
 * platform key, send anything). Over in-memory stores and one [TestKeyWrap], which plays the shared platform key; the
 * end-to-end case and those of the app's own records run over the real engine.
 */
class ExtensionFillTest {
    private val crypto = createCryptoProvider()
    private val day = 24L * 60 * 60 * 1000

    // ---- the bed: an account's key sealed under the platform key, and its fill snapshot ----

    private val origin = "https://vault.example.com"
    private val userId = "0b0b0b0b-0000-4000-8000-000000000001"
    private val loginId = "11111111-1111-4111-8111-111111111111"
    private val cardId = "22222222-2222-4222-8222-222222222222"
    private val vaultId = "33333333-3333-4333-8333-333333333333"
    private val totpSecret = "JBSWY3DPEHPK3PXP"

    private inner class Bed(val recordOrigin: String = origin, val recordUser: String = userId) {
        val wrap = TestKeyWrap()
        val clocks = TestClocks()
        val record = FillUnlockRig.WatchedStore()
        val fill = InMemoryFillSnapshots()
        val queue = InMemorySaveQueue()
        val uvk = ByteArray(32) { (it * 7 + 3).toByte() }
        val slot = "andvari.ovh.test.qk"
        val sealed: ByteArray

        init {
            val aad = "andvari/ovh|quick-unlock|$recordOrigin|$recordUser".encodeToByteArray()
            val prepared = assertIs<KeyWrapPrepare.Prepared>(runBlocking { wrap.prepare(slot, aad) })
            sealed = assertNotNull(prepared.sealer.seal(uvk))
            wrap.prompts = 0
            fill.write(snapshot(origin, userId))
            record.write(record().encode())
        }

        fun record(
            v: Int = FillUnlockRecord.VERSION, kind: String = FillUnlockRecord.KIND, o: String = recordOrigin, u: String = recordUser,
            slot: String = this.slot, sealed: String = Bytes.toB64(this.sealed),
            stampWallMs: Long = clocks.wall, stampMonotonicMs: Long = clocks.mono, stampBootId: String? = clocks.boot,
            highWaterWallMs: Long = clocks.wall, offlineCacheAllowed: Boolean = true, policyFetchedAtMs: Long = clocks.wall,
        ) = FillUnlockRecord(
            v, kind, o, u, "alice@example.com", slot, sealed, stampWallMs, stampMonotonicMs, stampWallMs - stampMonotonicMs, stampBootId,
            highWaterWallMs, offlineCacheAllowed, policyFetchedAtMs,
        )

        fun snapshot(at: String, user: String): ByteArray {
            val items = listOf(
                FillSnapshotItem(loginId, vaultId, 1, 1, ItemDoc("login", "Bank", login = LoginData("ana", "pw-bank", listOf("https://bank.test"), totpSecret))),
                FillSnapshotItem(cardId, vaultId, 1, 1, ItemDoc("card", "Visa", card = CardData("Ana", "4242424242424242", "07", "31", "123"))),
            )
            return VaultKeySeal.seal(crypto, uvk, user, ContentFillSnapshot.PURPOSE, ContentFillSnapshot(origin = at, userId = user, items = items, writtenAtMs = 1).encode())
        }

        fun extension(): ExtensionFill = ExtensionFill(crypto, record, fill, queue, wrap, clocks)

        fun put(r: FillUnlockRecord) {
            record.write(r.encode())
        }
    }

    private fun ExtensionFill.fillsNothing(why: String) {
        assertEquals(emptyList(), logins(listOf("bank.test")), why)
        assertNull(credential(loginId), why)
        assertEquals(emptyList(), cards(), why)
        assertNull(cardField(cardId, "number"), why)
        assertNull(oneTimeCode(loginId), why)
        assertFalse(matches(loginId, listOf("bank.test")), why)
    }

    private fun ExtensionFill.fillsTheBed(why: String) {
        assertEquals(listOf("Bank"), logins(listOf("bank.test")).map { it.name }, why)
        assertTrue(logins(listOf("bank.test")).single().matches, why)
        assertTrue(matches(loginId, listOf("bank.test")), why)
        assertEquals("pw-bank", credential(loginId)?.password, why)
        assertEquals(listOf("Visa"), cards().map { it.name }, why)
        assertEquals("4242424242424242", cardField(cardId, "number"), why)
        assertNotNull(oneTimeCode(loginId), why)
    }

    /** A genuine record within its gates: ready, and exactly one prompt opens the fill. */
    private suspend fun Bed.opensWithOnePrompt(why: String) {
        val ext = extension()
        assertIs<ExtensionAvailability.Ready>(ext.availability(), why)
        val prompts = wrap.prompts
        assertEquals(ExtensionUnlock.Unlocked, ext.unlock(), why)
        assertEquals(prompts + 1, wrap.prompts, why)
        ext.fillsTheBed(why)
        ext.close()
    }

    // ---- E1, and the extension halves of A3 and A7 (i), over the real engine ----

    /**
     * (E1) End to end, over the real engine: the app signs in, turns on quick unlock, saves a login and a card and syncs;
     * the extension, over the same stores and platform key, unlocks with one prompt and fills that login and that card,
     * and gives a one-time code; it queues a save while the app is locked, with no prompt; at the app's next unlock the
     * content applies the save and lists it.
     */
    @Test fun theExtensionFillsWhatTheAppSavedAndItsSaveIsAppliedAtTheNextUnlock() = runBlocking<Unit> {
        val r = FillUnlockRig(crypto)
        r.enrolled()
        r.app.lock()
        assertEquals(VaultUnlockResult.DONE, r.app.unlock(r.app.snapshot.locked!!, r.strong))
        val c = assertNotNull(r.app.content)
        assertEquals(ActionResult.Ok, c.saveLogin(null, LoginInput("Bank", "ana", "pw-bank", listOf("https://bank.test"), "", totpSecret, false), null))
        assertEquals(ActionResult.Ok, c.saveCard(null, CardInput("Visa", "Ana", "4242424242424242", "07", "31", "123", "", "", false), null))
        c.syncQuietly()
        r.app.lock()
        assertNotNull(r.fill.bytes, "the app wrote the fill snapshot")
        val ext = r.extension()
        val ready = assertIs<ExtensionAvailability.Ready>(ext.availability())
        assertEquals("alice@example.com", ready.emailNorm)
        val prompts = r.wrap.prompts
        assertEquals(ExtensionUnlock.Unlocked, ext.unlock())
        assertEquals(prompts + 1, r.wrap.prompts, "one prompt")
        val bank = ext.logins(listOf("bank.test")).single { it.name == "Bank" }
        assertTrue(bank.matches)
        assertEquals("pw-bank", ext.credential(bank.itemId)?.password)
        val visa = ext.cards().single { it.name == "Visa" }
        assertEquals("4242424242424242", ext.cardField(visa.itemId, "number"))
        assertNotNull(ext.oneTimeCode(bank.itemId))
        ext.close()

        val saver = r.extension()
        assertEquals(SaveQueued.QUEUED, saver.queueSave("https://shop.test/login", "ana", "pw-shop", "autofill"))
        assertEquals(prompts + 1, r.wrap.prompts, "the save needed no prompt")
        assertEquals(AppPhase.LOCKED, r.app.snapshot.phase)
        assertEquals(VaultUnlockResult.DONE, r.app.unlock(r.app.snapshot.locked!!, r.strong))
        assertNotNull(r.app.content).syncQuietly()
        val applied = assertNotNull(r.app.content).state.appliedSaves
        assertEquals(listOf("shop.test"), applied.map { it.host }, "the content applied the save and lists it")
    }

    /**
     * (A3, the extension's half) A server that stops serving its policy cannot keep the extension open by staying
     * silent: once the kept policy is older than the rule's age by the extension's own clock, it refuses before any
     * prompt.
     */
    @Test fun aServerThatWithholdsItsPolicyIsRefusedByTheExtensionOnceThePolicyIsOld() = runBlocking<Unit> {
        val r = FillUnlockRig(crypto)
        r.enrolled()
        r.app.lock()
        assertIs<ExtensionAvailability.Ready>(r.extension().availability(), "within the rule's age")
        r.instance.override[WireRoute.CLIENT_POLICY] = WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
        r.advance(8 * day)
        assertNotNull(r.shared(), "the app left the record")
        val ext = r.extension()
        val prompts = r.wrap.prompts
        assertEquals(ExtensionGate.POLICY_STALE, assertIs<ExtensionAvailability.Refused>(ext.availability()).gate)
        assertEquals(ExtensionGate.POLICY_STALE, assertIs<ExtensionUnlock.Refused>(ext.unlock()).gate)
        assertEquals(prompts, r.wrap.prompts, "nothing is prompted")
        ext.fillsNothing("refused")
    }

    /**
     * (A7 i, the extension's half) Quick unlock was turned off and the app stopped before the record was deleted: the
     * extension's unlock over the record left behind answers that the key is gone, destroys nothing and fills nothing.
     */
    @Test fun meanwhileTheExtensionAnswersKeyGoneAndDestroysNothing() = runBlocking<Unit> {
        val r = FillUnlockRig(crypto)
        r.enrolled()
        r.app.lock()
        // The policy is known from this opening on: the content writes the fill snapshot.
        assertEquals(VaultUnlockResult.DONE, r.app.unlock(r.app.snapshot.locked!!, r.strong))
        assertEquals(ActionResult.Ok, assertNotNull(r.app.content).saveLogin(null, LoginInput("Bank", "ana", "pw-bank", listOf("https://bank.test"), "", "", false), null))
        r.app.lock()
        val before = r.extension()
        assertEquals(ExtensionUnlock.Unlocked, before.unlock(), "the record opened before the turn-off")
        before.close()
        r.app.quick!!.turnOff()
        assertNotNull(r.shared(), "the app stopped before it deleted the record")
        val destroyed = r.wrap.destroyed.toList()
        val ext = r.extension()
        assertEquals(ExtensionUnlock.KeyGone, ext.unlock())
        assertEquals(destroyed, r.wrap.destroyed, "the extension destroyed nothing")
        ext.fillsNothing("the key is gone")
    }

    // ---- E2 to E8 ----

    /** (E2) A record that names another account or another origin than the fill snapshot's opens nothing. */
    @Test fun aRecordOfAnotherAccountOrOriginOpensNothing() = runBlocking<Unit> {
        Bed().opensWithOnePrompt("the record of the snapshot's account at its origin")
        for (bed in listOf(Bed(recordUser = "0b0b0b0b-0000-4000-8000-000000000002"), Bed(recordOrigin = "https://other.example.com"))) {
            val ext = bed.extension()
            assertIs<ExtensionAvailability.Ready>(ext.availability(), "its gates hold")
            assertEquals(ExtensionUnlock.FillCopyUnreadable, ext.unlock(), "the key opens, the snapshot does not")
            ext.fillsNothing("another account or origin")
            assertTrue(bed.wrap.destroyed.isEmpty())
            assertNotNull(bed.fill.bytes, "the snapshot is left as it is")
        }
    }

    /**
     * A record whose origin or account is outside the grammar (the joining character in either, an account that is not a
     * uuid, an origin with a path) has no associated data: it is as no record, with no prompt and nothing released,
     * filled or destroyed, and nothing crosses to the caller as a throw. Each is sealed under the key for its own fields,
     * so the key wrap would have opened it. Beside them, the genuine record opens.
     */
    @Test fun aRecordWhoseFieldsFailTheGrammarIsAsNoRecord() = runBlocking<Unit> {
        Bed().opensWithOnePrompt("the genuine record")
        for (bed in listOf(Bed(recordOrigin = "$origin|x"), Bed(recordUser = "x|$userId"), Bed(recordUser = "alice"), Bed(recordOrigin = "$origin/"))) {
            val why = "${bed.recordOrigin} ${bed.recordUser}"
            val ext = bed.extension()
            assertEquals(ExtensionGate.NOTHING_TO_FILL, assertIs<ExtensionAvailability.Refused>(ext.availability(), why).gate, why)
            assertEquals(ExtensionGate.NOTHING_TO_FILL, assertIs<ExtensionUnlock.Refused>(ext.unlock(), why).gate, why)
            assertEquals(0, bed.wrap.prompts, "$why: no prompt")
            assertTrue(bed.wrap.released.isEmpty(), "$why: no key released")
            assertTrue(bed.wrap.destroyed.isEmpty(), "$why: nothing destroyed")
            ext.fillsNothing(why)
            ext.close()
        }
    }

    /**
     * (E3) A forged record: another slot gets no key, changed sealed bytes are refused, an origin or account id that
     * does not match what the key was bound to is refused by the key wrap, and a version or shape it does not know is
     * no record. Each fills nothing and destroys nothing.
     */
    @Test fun aForgedRecordFillsNothingAndDestroysNothing() = runBlocking<Unit> {
        val b = Bed()
        b.opensWithOnePrompt("the genuine record")
        val sealed = b.sealed
        val flipped = sealed.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }
        val forged = listOf(
            "another slot" to b.record(slot = "andvari.ovh.forged.qk"),
            "changed sealed bytes" to b.record(sealed = Bytes.toB64(flipped)),
            "shortened sealed bytes" to b.record(sealed = Bytes.toB64(sealed.copyOf(sealed.size - 1))),
            "another origin than the key's" to b.record(o = "https://other.example.com"),
            "another account than the key's" to b.record(u = "0b0b0b0b-0000-4000-8000-000000000002"),
        )
        for ((why, rec) in forged) {
            b.put(rec)
            val ext = b.extension()
            val answer = ext.unlock()
            assertTrue(answer == ExtensionUnlock.KeyGone || answer == ExtensionUnlock.FillCopyUnreadable, "$why: $answer")
            ext.fillsNothing(why)
            assertTrue(b.wrap.destroyed.isEmpty(), "$why: nothing destroyed")
            assertTrue(b.wrap.keys.containsKey(b.slot), "$why: the real key is kept")
        }
        val genuine = b.record().encode().decodeToString()
        val unknown = listOf(
            "a newer version" to b.record(v = 2).encode().decodeToString(),
            "another kind" to b.record(kind = "andvari-something-else").encode().decodeToString(),
            "an extra key" to genuine.dropLast(1) + ""","accessToken":"at-x"}""",
            "a key missing" to genuine.replace(""""emailNorm":"alice@example.com",""", ""),
            "not JSON" to "{{",
        )
        for ((why, text) in unknown) {
            b.record.write(text.encodeToByteArray())
            val ext = b.extension()
            val prompts = b.wrap.prompts
            assertEquals(ExtensionGate.NOTHING_TO_FILL, assertIs<ExtensionAvailability.Refused>(ext.availability(), why).gate, why)
            assertEquals(ExtensionGate.NOTHING_TO_FILL, assertIs<ExtensionUnlock.Refused>(ext.unlock(), why).gate, why)
            assertEquals(prompts, b.wrap.prompts, "$why: no prompt")
            ext.fillsNothing(why)
            assertTrue(b.wrap.destroyed.isEmpty())
        }
        b.put(b.record())
        b.opensWithOnePrompt("the genuine record again")
    }

    /**
     * (E4) Every gate refuses before any prompt: no strong biometric, a policy that forbids, a policy older than its age,
     * a stamp older than 30 days, a restart with no attested time, a wall clock set back below the high water. In the
     * same bed, the same record within its gates gets exactly one prompt.
     */
    @Test fun everyGateRefusesBeforeAnyPrompt() = runBlocking<Unit> {
        val b = Bed()
        b.opensWithOnePrompt("within its gates")
        val wall = b.clocks.wall
        val mono = b.clocks.mono
        fun reset() {
            b.clocks.wall = wall
            b.clocks.mono = mono
            b.clocks.boot = "boot-1"
            b.wrap.biometric = true
        }
        // The record is built after the clocks are reset, so no sub-case inherits the one before it (its boot id above all).
        suspend fun refuses(gate: ExtensionGate, why: String, rec: () -> FillUnlockRecord = { b.record() }, setUp: () -> Unit = {}) {
            reset()
            b.put(rec())
            setUp()
            val ext = b.extension()
            val prompts = b.wrap.prompts
            assertEquals(gate, assertIs<ExtensionAvailability.Refused>(ext.availability(), why).gate, why)
            assertEquals(gate, assertIs<ExtensionUnlock.Refused>(ext.unlock(), why).gate, why)
            assertEquals(prompts, b.wrap.prompts, "$why: no prompt")
            ext.fillsNothing(why)
        }
        refuses(ExtensionGate.NO_BIOMETRIC, "no strong biometric") { b.wrap.biometric = false }
        refuses(ExtensionGate.POLICY_FORBIDS, "a policy that forbids", { b.record(offlineCacheAllowed = false) })
        refuses(ExtensionGate.POLICY_STALE, "a policy older than its age", { b.record(policyFetchedAtMs = wall - 8 * day) })
        refuses(ExtensionGate.PASSWORD_DUE, "a stamp older than 30 days") {
            b.clocks.wall = wall + 31 * day
            b.clocks.mono = mono + 31 * day
            b.put(b.record(stampWallMs = wall, stampMonotonicMs = mono, policyFetchedAtMs = wall + 31 * day))
        }
        refuses(ExtensionGate.PASSWORD_DUE, "a restart with no attested time") { b.clocks.boot = "boot-2" }
        refuses(ExtensionGate.PASSWORD_DUE, "a wall clock set back below the high water", { b.record(highWaterWallMs = wall + 31 * day) }) {
            b.clocks.wall = wall + day
            b.clocks.mono = mono + day
        }
        // The high water alone refused it: the same record and clocks with the high water at the stamp are ready.
        reset()
        b.clocks.wall = wall + day
        b.clocks.mono = mono + day
        b.put(b.record(stampWallMs = wall, stampMonotonicMs = mono, highWaterWallMs = wall, policyFetchedAtMs = wall + day))
        assertIs<ExtensionAvailability.Ready>(b.extension().availability(), "the same boot, the stamp a day old: only the high water refused")
        b.clocks.wall = wall
        b.clocks.mono = mono
        b.clocks.boot = "boot-1"
        b.wrap.biometric = true
        b.put(b.record())
        b.opensWithOnePrompt("the same record within its gates, again")
    }

    /**
     * (E5) The owner's price: anything in the shared storage can forge a fresher stamp. The extension still opens
     * nothing without the platform key's release.
     */
    @Test fun aForgedFresherStampStillNeedsTheKeyWrap() = runBlocking<Unit> {
        val b = Bed()
        val wall = b.clocks.wall
        b.clocks.wall = wall + 40 * day
        b.clocks.mono += 40 * day
        b.put(b.record(stampWallMs = wall, stampMonotonicMs = b.clocks.mono - 40 * day, policyFetchedAtMs = b.clocks.wall))
        assertIs<ExtensionAvailability.Refused>(b.extension().availability(), "the real stamp is too old")
        b.put(b.record(policyFetchedAtMs = b.clocks.wall))
        for (next in listOf(TestKeyWrap.Next.CANCEL, TestKeyWrap.Next.REFUSE, TestKeyWrap.Next.INVALIDATED)) {
            b.wrap.next = next
            val ext = b.extension()
            val answer = ext.unlock()
            assertTrue(answer == ExtensionUnlock.Cancelled || answer == ExtensionUnlock.UseApp || answer == ExtensionUnlock.KeyGone, "$next: $answer")
            ext.fillsNothing("$next: no release")
        }
        assertTrue(b.wrap.destroyed.isEmpty())
        b.opensWithOnePrompt("with the release, the forged stamp opens: the release is the gate")
    }

    /**
     * (E6) Keys in memory: the array the platform released is zeroed before unlock returns; after close the fill answers
     * nothing and a second close changes nothing; a close while the prompt is up keeps nothing of the late release.
     */
    @Test fun theReleasedKeyIsZeroedAndACloseKeepsNothing() = runBlocking<Unit> {
        val b = Bed()
        val ext = b.extension()
        assertEquals(ExtensionUnlock.Unlocked, ext.unlock())
        ext.fillsTheBed("open")
        assertTrue(b.wrap.released.single().all { it == 0.toByte() }, "the released key was zeroed")
        ext.close()
        ext.fillsNothing("closed")
        ext.close()
        ext.fillsNothing("closed twice")

        val late = b.extension()
        val up = CompletableDeferred<Unit>()
        b.wrap.openUp = up
        val prompts = b.wrap.prompts
        val answer = async(start = CoroutineStart.UNDISPATCHED) { late.unlock() }
        assertEquals(prompts + 1, b.wrap.prompts, "the prompt is up")
        late.close()
        up.complete(Unit)
        assertEquals(ExtensionUnlock.Closed, answer.await())
        assertEquals(2, b.wrap.released.size, "the key was released late")
        assertTrue(b.wrap.released.last().all { it == 0.toByte() }, "the late release was zeroed")
        late.fillsNothing("closed while the prompt was up")
    }

    /**
     * (E7) The old app's data: its fill snapshot (version 1) is unreadable and fills nothing; a record in the shape of
     * its shared copy of the app's state is no record; an entry it queued, sealed to another account's key, is never
     * applied by the new app's content.
     */
    @Test fun theOldAppsDataIsNoRecordAndNoFill() = runBlocking<Unit> {
        val b = Bed()
        b.opensWithOnePrompt("the new snapshot")
        val newCopy = b.fill.bytes!!
        b.fill.write(
            """{"v":1,"origin":"$origin","userId":"$userId","email":"alice@example.com","keys":{"kdfSalt":"","kdfParams":{"ops":3,"memBytes":67108864},"wrappedUvk":"","encryptedIdentitySeed":"","identityPub":"","recoveryConfirmed":false},"vaults":[],"grants":[],"items":[],"writtenAtMs":1}"""
                .encodeToByteArray(),
        )
        val ext = b.extension()
        assertEquals(ExtensionUnlock.FillCopyUnreadable, ext.unlock())
        ext.fillsNothing("the old snapshot")
        b.fill.write(newCopy)

        b.record.write(
            """{"baseUrl":"$origin","userId":"$userId","email":"alice@example.com","deviceId":"d-1","cacheAllowed":true,"policyFetchedAt":${b.clocks.wall},"quickStamp":${b.clocks.wall},"pins":{}}"""
                .encodeToByteArray(),
        )
        val old = b.extension()
        val prompts = b.wrap.prompts
        assertEquals(ExtensionGate.NOTHING_TO_FILL, assertIs<ExtensionAvailability.Refused>(old.availability()).gate)
        assertEquals(ExtensionGate.NOTHING_TO_FILL, assertIs<ExtensionUnlock.Refused>(old.unlock()).gate)
        assertEquals(prompts, b.wrap.prompts)
        old.fillsNothing("the old shared state")
    }

    /** (E7) An entry the old app queued, sealed to another account's key, is never applied; the extension's own is. */
    @Test fun anEntryTheOldAppQueuedToAnotherKeyIsNeverApplied() = runBlocking<Unit> {
        val r = FillUnlockRig(crypto)
        r.enrolled()
        r.app.lock()
        val s = r.app.keeper.session!!
        val other = crypto.boxKeypairFromSeed(ByteArray(32) { 9 }).publicKey
        val inside = Json.encodeToString(
            CapturedLogin.serializer(),
            CapturedLogin(origin = s.origin, userId = s.userId, site = "https://old.test", username = "ana", password = "pw-old", capturedAtMs = r.instance.now, source = "safari"),
        )
        val entry = Json.encodeToString(QueuedSave.serializer(), QueuedSave(origin = s.origin, userId = s.userId, sealed = Bytes.toB64(crypto.sealTo(other, inside.encodeToByteArray()))))
        assertTrue(r.queue.add("s-old", entry.encodeToByteArray()))
        assertEquals(SaveQueued.QUEUED, r.extension().queueSave("https://shop.test/login", "ana", "pw-shop", "autofill"))
        assertEquals(VaultUnlockResult.DONE, r.app.unlock(r.app.snapshot.locked!!, r.strong))
        assertNotNull(r.app.content).syncQuietly()
        val st = assertNotNull(r.app.content).state
        assertEquals(listOf("shop.test"), st.appliedSaves.map { it.host }, "the extension's own save is applied")
        assertTrue(st.appliedSaves.none { it.host == "old.test" } && st.pendingSaves.none { it.host == "old.test" }, "the old entry is never applied")
    }

    /**
     * (E8) The queue's bounds hold from the extension, with no unlock: no published key is "no account"; a full queue,
     * an empty password or a field too long is refused; every save is an entry of its own.
     */
    @Test fun theQueuesBoundsHoldFromTheExtension() = runBlocking<Unit> {
        val b = Bed()
        val ext = b.extension()
        assertEquals(SaveQueued.NO_ACCOUNT, ext.queueSave("https://shop.test", "ana", "pw", "autofill"))
        val pub = crypto.boxKeypairFromSeed(ByteArray(32) { 5 }).publicKey
        b.queue.publish(Json.encodeToString(SaveKeyPublication.serializer(), SaveKeyPublication(origin = origin, userId = userId, identityPub = Bytes.toB64(pub))).encodeToByteArray())
        assertEquals(SaveQueued.QUEUED, ext.queueSave("https://shop.test", "ana", "pw", "autofill"))
        assertEquals(SaveQueued.QUEUED, ext.queueSave("https://shop.test", "ana", "pw", "autofill"))
        assertEquals(2, b.queue.entries().size, "every save is an entry of its own")
        assertEquals(SaveQueued.REFUSED, ext.queueSave("https://shop.test", "ana", "", "autofill"), "an empty password")
        assertEquals(SaveQueued.REFUSED, ext.queueSave("https://shop.test", "a".repeat(SaveQueue.MAX_FIELD_CHARS + 1), "pw", "autofill"), "a field too long")
        while (b.queue.entries().size < SaveQueue.MAX_ENTRIES) assertEquals(SaveQueued.QUEUED, ext.queueSave("https://shop.test", "ana", "pw", "safari"))
        assertEquals(SaveQueued.REFUSED, ext.queueSave("https://shop.test", "ana", "pw", "autofill"), "a full queue")
        assertEquals(0, b.wrap.prompts, "no unlock was needed")
    }

    // ---- a release that names its login: the prompt says which login is about to be used ----

    /** The reason the prompt shows for a name that is already clean. */
    private fun reasonFor(line: String): String = assertNotNull(IosHostChoices.namedUnlockReason(line), line)

    private fun c(code: Int): String = Char(code).toString()

    private fun ExtensionUnlock.shape(): String = if (this is ExtensionUnlock.Refused) "Refused($gate)" else toString()

    /** An unlock that names its login asks the key wrap to confirm, with a reason that holds the name; the plain unlock asks as before. */
    @Test fun anUnlockThatNamesItsLoginAsksForAConfirmationThatHoldsTheName() = runBlocking<Unit> {
        val b = Bed()
        val ext = b.extension()
        assertIs<ExtensionAvailability.Ready>(ext.availability())
        assertEquals(ExtensionUnlock.Unlocked, ext.unlockNaming("Bank"))
        assertEquals(1, b.wrap.prompts, "one prompt")
        assertEquals(1, b.wrap.confirmPrompts, "the prompt is a confirmation")
        val reason = assertNotNull(b.wrap.reasons.single(), "a reason was handed over")
        assertTrue("“Bank”" in reason, reason)
        assertEquals(reasonFor("Bank"), reason)
        assertTrue(b.wrap.released.single().all { it == 0.toByte() }, "the released key was zeroed")
        ext.fillsTheBed("opened by the naming unlock")
        ext.close()
        ext.fillsNothing("closed")

        b.opensWithOnePrompt("the plain unlock")
        assertEquals(1, b.wrap.confirmPrompts, "the plain unlock asks no confirmation")
        assertEquals(1, b.wrap.reasons.size, "the plain unlock hands no reason")
    }

    /** The reason is one constant with one place for the name, and the name goes into that place as it is given. */
    @Test fun theNamingReasonIsOneConstantWithOnePlaceForTheName() {
        assertEquals("Unlock andvari to use “Bank”", IosHostChoices.namedUnlockReason("Bank"))
        assertEquals(2, IosHostChoices.NAMED_UNLOCK_REASON.split(IosHostChoices.NAME_SLOT).size, "one place for the name")
        val asSlot = IosHostChoices.NAME_SLOT
        assertEquals(IosHostChoices.NAMED_UNLOCK_REASON, IosHostChoices.namedUnlockReason(asSlot), "a name that reads as the place is shown as it is")
    }

    /**
     * The name is cut before it reaches the prompt: control characters, line and paragraph separators, format characters
     * (direction marks, overrides and isolates, the zero-width ones, the tag characters) and halves of a pair are taken out,
     * and what is left is at most 60 characters, a pair counted as one and never split. A name of nothing else, or blank,
     * is refused before any prompt.
     */
    @Test fun theNameIsCutBeforeItReachesThePrompt() = runBlocking<Unit> {
        val b = Bed()
        val hidden = listOf(
            0x00, 0x09, 0x0A, 0x0D, 0x1B, 0x7F, 0x85, 0x9B, 0x2028, 0x2029, 0x00AD, 0x061C, 0x200B, 0x200C, 0x200D,
            0x200E, 0x200F, 0x202A, 0x202B, 0x202C, 0x202D, 0x202E, 0x2060, 0x2066, 0x2067, 0x2068, 0x2069, 0xFEFF,
        )
        val tag = charArrayOf(Char(0xDB40), Char(0xDC41)).concatToString()
        val face = charArrayOf(Char(0xD83D), Char(0xDE00)).concatToString()
        val cut = hidden.map { "Ba" + c(it) + "nk" to "Bank" } + listOf(
            "B" + hidden.joinToString("") { c(it) } + "ank" to "Bank",
            "Ba" + tag + "nk" to "Bank",
            "Ba" + c(0xD800) + "nk" to "Bank",
            "Bank" + c(0xDC00) to "Bank",
            c(0x202E) + "knaB" to "knaB",
            "x".repeat(100) to "x".repeat(60),
            "x".repeat(30) + c(0x200B).repeat(40) + "y".repeat(40) to "x".repeat(30) + "y".repeat(30),
            "x".repeat(59) + face + face to "x".repeat(59) + face,
            face.repeat(61) to face.repeat(60),
        )
        for ((name, shown) in cut) {
            val ext = b.extension()
            val confirms = b.wrap.confirmPrompts
            assertEquals(ExtensionUnlock.Unlocked, ext.unlockNaming(name), shown)
            assertEquals(confirms + 1, b.wrap.confirmPrompts, shown)
            assertEquals(reasonFor(shown), b.wrap.reasons.last(), shown)
            ext.close()
        }

        val prompts = b.wrap.prompts
        val confirms = b.wrap.confirmPrompts
        val refused = listOf("", hidden.joinToString("") { c(it) }, c(0x200E) + c(0x200B) + c(0x0A) + c(0x2028) + c(0xFEFF), tag, c(0xD800), "   ", " " + c(0x202E) + " ")
        for (name in refused) {
            val ext = b.extension()
            assertEquals(ExtensionGate.NOTHING_TO_FILL, assertIs<ExtensionUnlock.Refused>(ext.unlockNaming(name), "length ${name.length}").gate)
            assertNull(IosHostChoices.namedUnlockReason(name), "length ${name.length}")
            ext.fillsNothing("refused, length ${name.length}")
        }
        assertEquals(prompts, b.wrap.prompts, "no prompt for a name with nothing to show")
        assertEquals(confirms, b.wrap.confirmPrompts)
    }

    /**
     * Every gate and every answer of the plain unlock is the same on the naming road: the same answer, the same prompts
     * (each one a confirmation), and every released key zeroed; a close while the prompt is up keeps nothing.
     */
    @Test fun theNamingRoadAnswersAsThePlainUnlockAtEveryGate() = runBlocking<Unit> {
        val b = Bed()
        val wall = b.clocks.wall
        fun reset() {
            b.clocks.boot = "boot-1"
            b.wrap.biometric = true
            b.wrap.next = TestKeyWrap.Next.OK
            b.put(b.record())
            b.fill.write(b.snapshot(origin, userId))
        }
        suspend fun same(why: String, expected: String, setUp: () -> Unit) {
            reset()
            setUp()
            val before = b.wrap.prompts
            val plainExt = b.extension()
            val plain = plainExt.unlock()
            plainExt.close()
            val plainPrompts = b.wrap.prompts - before
            assertEquals(0, b.wrap.confirmPrompts, "$why: the plain unlock asks no confirmation")
            reset()
            setUp()
            val namedBefore = b.wrap.prompts
            val namedExt = b.extension()
            val confirms = b.wrap.confirmPrompts
            val named = namedExt.unlockNaming("Bank")
            assertEquals(expected, plain.shape(), "$why: the plain unlock")
            assertEquals(plain.shape(), named.shape(), "$why: the same answer")
            assertEquals(plainPrompts, b.wrap.prompts - namedBefore, "$why: the same prompts")
            assertEquals(plainPrompts, b.wrap.confirmPrompts - confirms, "$why: each one a confirmation")
            assertTrue(b.wrap.released.all { k -> k.all { it == 0.toByte() } }, "$why: every released key was zeroed")
            if (named != ExtensionUnlock.Unlocked) namedExt.fillsNothing(why)
            namedExt.close()
            b.wrap.confirmPrompts = 0
        }
        same("nothing to fill", "Refused(NOTHING_TO_FILL)") { b.record.plant(null) }
        same("no strong biometric", "Refused(NO_BIOMETRIC)") { b.wrap.biometric = false }
        same("a policy that forbids", "Refused(POLICY_FORBIDS)") { b.put(b.record(offlineCacheAllowed = false)) }
        same("a policy older than its age", "Refused(POLICY_STALE)") { b.put(b.record(policyFetchedAtMs = wall - 8 * day)) }
        same("a restart with no attested time", "Refused(PASSWORD_DUE)") { b.clocks.boot = "boot-2" }
        same("a cancelled prompt", "Cancelled") { b.wrap.next = TestKeyWrap.Next.CANCEL }
        same("a refused prompt", "UseApp") { b.wrap.next = TestKeyWrap.Next.REFUSE }
        same("an invalidated key", "KeyGone") { b.wrap.next = TestKeyWrap.Next.INVALIDATED }
        same("no fill snapshot", "FillCopyAbsent") { b.fill.bytes = null }
        same("a snapshot of another origin", "FillCopyUnreadable") { b.fill.write(b.snapshot("https://other.example.com", userId)) }
        same("within its gates", "Unlocked") {}

        reset()
        val late = b.extension()
        val up = CompletableDeferred<Unit>()
        b.wrap.openUp = up
        val released = b.wrap.released.size
        val answer = async(start = CoroutineStart.UNDISPATCHED) { late.unlockNaming("Bank") }
        late.close()
        up.complete(Unit)
        assertEquals(ExtensionUnlock.Closed, answer.await())
        assertEquals(released + 1, b.wrap.released.size, "the key was released late")
        assertTrue(b.wrap.released.last().all { it == 0.toByte() }, "the late release was zeroed")
        late.fillsNothing("closed while the prompt was up")
    }
}
