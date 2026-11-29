package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.ExtensionUnlock
import io.silencelen.andvari.core.app.FillUnlockRecord
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.QuickEnrolResult
import io.silencelen.andvari.core.app.QuickUnlockResult
import io.silencelen.andvari.core.app.QuickUnlockState
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.pin.PinStore
import io.silencelen.andvari.core.client.session.QuickUnlockKeeper
import io.silencelen.andvari.core.client.session.TestKeyWrap
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.ClientPolicy
import io.silencelen.andvari.core.model.wire.SignupMode
import io.silencelen.andvari.core.model.wire.SignupPolicy
import io.silencelen.andvari.core.model.wire.WireError
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The app's side of the record it hands its extensions ([FillUnlockRecord], decided on 24 November 2026): it is there
 * exactly while the app's own quick unlock could run for the kept session, it holds the ruled fields and nothing else,
 * it goes on every road that ends quick unlock, and the app never reads it back. Over the real engine.
 */
class FillUnlockRecordTest {
    private val crypto = createCryptoProvider()

    /** Every bed of this class: after each case, the app's road read none of their record stores ([theAppsRoadReadNothing]). */
    private val beds = ArrayList<FillUnlockRig>()

    private fun rig(alsoAt: List<String> = emptyList()) = FillUnlockRig(crypto, alsoAt).also { beds += it }

    /** (C5) Over every bed of A1 to A7 and C1 to C3: the app's road never called the record store's read. */
    @AfterTest fun theAppsRoadReadNothing() {
        for (b in beds) assertEquals(0, b.record.reads, "the app read the record store")
    }

    private fun FillUnlockRig.assertThere(why: String): FillUnlockRecord {
        val r = assertNotNull(shared(), "the record is there: $why")
        assertEquals(app.keeper.session!!.userId, r.userId, why)
        return r
    }

    private fun FillUnlockRig.assertGone(why: String) = assertNull(record.bytes, "no record: $why")

    private fun ClientPolicy.text() = WireJson.json.encodeToString(ClientPolicy.serializer(), this)

    private fun FillUnlockRig.policy(allows: Boolean) =
        ClientPolicy(emptyMap(), KdfParams.DEFAULT, 300, 30, allows, 3600, 30, 1, 1, instance.now, SignupPolicy(SignupMode.OPEN, false, true, 0), false)

    private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    /**
     * (A1) An extension that is handed more than it needs could leak it. Signed in with quick unlock turned on: the
     * record is there, and its JSON has exactly the ruled keys, with the values the app's own records hold. No token,
     * no key and nothing of the password is in it.
     */
    @Test fun theRecordHoldsExactlyTheRuledFields() = runBlocking<Unit> {
        val r = rig()
        r.signUp()
        r.assertGone("quick unlock is not on yet")
        assertEquals(QuickEnrolResult.DONE, r.app.settings.turnOnQuickUnlock(r.app.snapshot.account!!.quickUnlock))
        val bytes = assertNotNull(r.record.bytes, "the record is written once quick unlock is on")
        val o = WireJson.json.parseToJsonElement(bytes.decodeToString()).jsonObject
        assertEquals(
            setOf(
                "v", "kind", "origin", "userId", "emailNorm", "slot", "sealed", "stampWallMs", "stampMonotonicMs", "stampBootRefMs",
                "stampBootId", "highWaterWallMs", "offlineCacheAllowed", "policyFetchedAtMs",
            ),
            o.keys,
        )
        val s = r.app.keeper.session!!
        val sealed = WireJson.json.parseToJsonElement(r.secure.get(QuickUnlockKeeper.KEY_SEALED)!!).jsonObject
        val stamp = WireJson.json.parseToJsonElement(r.state.get(QuickUnlockKeeper.KEY_STAMP)!!).jsonObject
        val policy = r.app.policies.get(s.origin)!!
        assertEquals(FillUnlockRecord.VERSION.toLong(), o["v"]!!.jsonPrimitive.long)
        assertEquals(FillUnlockRecord.KIND, o.text("kind"))
        assertEquals(s.origin, o.text("origin"))
        assertEquals(s.userId, o.text("userId"))
        assertEquals("alice@example.com", o.text("emailNorm"))
        assertEquals(sealed.text("slot"), o.text("slot"))
        assertEquals(sealed.text("sealed"), o.text("sealed"))
        assertEquals(stamp["wallMs"]!!.jsonPrimitive.long, o["stampWallMs"]!!.jsonPrimitive.long)
        assertEquals(stamp["monotonicMs"]!!.jsonPrimitive.long, o["stampMonotonicMs"]!!.jsonPrimitive.long)
        assertEquals(stamp["bootRefMs"]!!.jsonPrimitive.long, o["stampBootRefMs"]!!.jsonPrimitive.long)
        assertEquals(stamp.text("bootId"), o.text("stampBootId"))
        assertEquals(r.state.get(QuickUnlockKeeper.KEY_HIGH_WATER)!!.toLong(), o["highWaterWallMs"]!!.jsonPrimitive.long)
        assertEquals("true", o["offlineCacheAllowed"]!!.jsonPrimitive.content)
        assertEquals(policy.fetchedAtMs, o["policyFetchedAtMs"]!!.jsonPrimitive.long)
        val text = bytes.decodeToString()
        assertFalse(text.contains("at-${s.deviceId}") || text.contains("rt-${s.deviceId}"), "no token")
    }

    /** Signed up, quick unlock on, and the record there. */
    private suspend fun FillUnlockRig.withRecord() {
        enrolled()
        assertThere("before the road")
    }

    /** (A2) A turn-off must take the extensions' way in with it. */
    @Test fun aTurnOffDeletesTheRecord() = runBlocking<Unit> {
        val r = rig()
        r.withRecord()
        r.app.settings.turnOffQuickUnlock(r.app.snapshot.account!!.quickUnlock)
        assertEquals(QuickUnlockState.OFF, r.app.snapshot.account!!.quickUnlock.state)
        r.assertGone("turned off")
    }

    /** (A2) A sign-out must take the extensions' way in with it. */
    @Test fun aSignOutDeletesTheRecord() = runBlocking<Unit> {
        val r = rig()
        r.withRecord()
        val out = r.app.signOut()
        if (out == PlainResult.UNSENT_NOT_CONFIRMED) assertEquals(PlainResult.DONE, r.app.signOutConfirmed(assertNotNull(r.app.signOutCheck())))
        else assertEquals(PlainResult.DONE, out)
        assertNull(r.app.keeper.session)
        r.assertGone("signed out")
    }

    /** (A2) A server that refuses the refresh ends the session there: the extensions' way in ends with it. */
    @Test fun aRefusedRefreshDeletesTheRecord() = runBlocking<Unit> {
        val r = rig()
        r.withRecord()
        r.transport.refreshAnswer = { WireResult.Refused(401, WireError("invalid_refresh", "x")) }
        r.transport.expired += "at-${r.app.keeper.session!!.deviceId}"
        r.app.keeper.clientFor(r.instance.origin).call(WireRoute.ACCOUNT_STATE_GET, authenticated = true) { it }
        assertTrue(r.app.keeper.session!!.endedByServer, "the server ended the session")
        r.assertGone("the server ended the session")
    }

    /** (A2) "Forget this server" must take the extensions' way in with it. */
    @Test fun aForgottenServerDeletesTheRecord() = runBlocking<Unit> {
        val r = rig()
        r.withRecord()
        assertEquals(PlainResult.DONE, r.app.instance.forgetServer(r.app.snapshot.instance!!))
        r.assertGone("the server was forgotten")
    }

    /** (A2) A followed move: a key sealed for the old address is no way in at the new one, here or in an extension. */
    @Test fun aFollowedMoveDeletesTheRecord() = runBlocking<Unit> {
        val moved = "https://moved.example"
        val r = rig(alsoAt = listOf(moved))
        r.withRecord()
        val s = r.instance
        s.cards += io.silencelen.andvari.core.trust.InstanceCard.sign(
            crypto, s.operatorSign,
            io.silencelen.andvari.core.trust.CardFields(
                s.instanceId, s.cards.size.toLong(), io.silencelen.andvari.core.trust.SignedFrame.hash(crypto, s.cards.last()), moved, "Home", s.kind,
                "99999999-9999-4999-8999-999999999999", Bytes.toB64(s.operatorSign.publicKey), s.recoveryFp, s.now - 10_000 + s.cards.size * 1_000L,
            ),
        )
        assertIs<io.silencelen.andvari.core.client.pin.CardStatus.Moved>((r.app.instance as EngineInstance).refresh())
        val card = assertIs<io.silencelen.andvari.core.app.InstanceCardState.Moved>(r.app.snapshot.instance!!.card)
        assertEquals(io.silencelen.andvari.core.app.MoveResult.DONE, r.app.instance.followMove(card))
        assertEquals(moved, r.app.keeper.session!!.origin)
        r.assertGone("the session moved")
    }

    /** (A2) A platform key the platform invalidated (the biometrics changed): the record goes with the app's own. */
    @Test fun anInvalidatedKeyDeletesTheRecord() = runBlocking<Unit> {
        val r = rig()
        r.withRecord()
        r.app.lock()
        r.assertThere("locked, quick unlock on")
        r.wrap.next = TestKeyWrap.Next.INVALIDATED
        assertEquals(QuickUnlockResult.TURNED_OFF, r.app.quickUnlock(r.app.snapshot.locked!!))
        assertNull(r.secure.get(QuickUnlockKeeper.KEY_SEALED))
        r.assertGone("the key was invalidated")
    }

    /** (A2) Another account signing in on the device: the record is never the earlier account's; it is the new one's, or none. */
    @Test fun anotherAccountSigningInLeavesNoRecordOfTheEarlierOne() = runBlocking<Unit> {
        val r = rig()
        r.withRecord()
        val alice = r.app.keeper.session!!.userId
        val out = r.app.signOut()
        if (out == PlainResult.UNSENT_NOT_CONFIRMED) r.app.signOutConfirmed(assertNotNull(r.app.signOutCheck()))
        r.signUp("bob@example.com")
        val bob = r.app.keeper.session!!.userId
        assertNotEquals(alice, bob)
        r.assertGone("the new account has not turned quick unlock on")
        assertEquals(QuickEnrolResult.DONE, r.app.settings.turnOnQuickUnlock(r.app.snapshot.account!!.quickUnlock))
        val now = r.assertThere("the new account turned it on")
        assertEquals(bob, now.userId)
        assertEquals("bob@example.com", now.emailNorm)
    }

    /** (A3) A server that forbids keeping data on the device, read at the next opening: the record goes at once. */
    @Test fun aForbiddingPolicyReadAtTheNextOpeningDeletesTheRecord() = runBlocking<Unit> {
        val r = rig()
        r.withRecord()
        r.app.lock()
        r.assertThere("locked")
        r.keepSealedRecord()
        r.instance.override[WireRoute.CLIENT_POLICY] = WireResult.Ok(r.policy(allows = false).text(), 200)
        assertEquals(VaultUnlockResult.DONE, r.app.unlock(r.app.snapshot.locked!!, r.strong))
        assertFalse(r.app.policies.get(r.instance.origin)!!.offlineCacheAllowed, "the forbidding policy was read")
        r.assertGone("the policy forbids")
        r.sealedRecordLeft("the policy forbids")
    }

    /** Sealed record and stamp of the kept session, as quick unlock keeps them: what [sealedRecordLeft] puts back. */
    private var leftSealed: String? = null
    private var leftStamp: String? = null

    private fun FillUnlockRig.keepSealedRecord() {
        leftSealed = assertNotNull(secure.get(QuickUnlockKeeper.KEY_SEALED))
        leftStamp = assertNotNull(state.get(QuickUnlockKeeper.KEY_STAMP))
    }

    /**
     * The derivation's own gate, apart from the keeper's wipe: the sealed record and its stamp are put back (a wipe cut
     * short, or a store that kept them), and still no publish, in this process or at the next start, writes a record.
     */
    private fun FillUnlockRig.sealedRecordLeft(why: String) {
        secure.set(QuickUnlockKeeper.KEY_SEALED, assertNotNull(leftSealed))
        state.set(QuickUnlockKeeper.KEY_STAMP, assertNotNull(leftStamp))
        app.publish()
        assertGone("$why, with a sealed record left")
        restart()
        assertGone("$why, with a sealed record left, after a restart")
    }

    /**
     * (A3) A server that stops serving its policy cannot keep the extensions open past the rule's age by staying
     * silent; the app leaves the record as it is (freshness is the extension's to judge, on its own clock). The
     * extension's refusal is pinned in [io.silencelen.andvari.core.app.ExtensionFillTest].
     */
    @Test fun aServerThatWithholdsItsPolicyLeavesTheRecord() = runBlocking<Unit> {
        val r = rig()
        r.withRecord()
        val before = r.shared()!!.policyFetchedAtMs
        r.app.lock()
        r.instance.override[WireRoute.CLIENT_POLICY] = WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
        r.advance(8L * 24 * 60 * 60 * 1000)
        assertEquals(VaultUnlockResult.DONE, r.app.unlock(r.app.snapshot.locked!!, r.strong))
        r.app.lock()
        val now = r.assertThere("the kept policy still permits")
        assertEquals(before, now.policyFetchedAtMs, "the policy was not read again")
    }

    /** (A4) A server whose identity fails here (a damaged pin): the record goes. */
    @Test fun aDamagedPinDeletesTheRecord() = runBlocking<Unit> {
        val r = rig()
        r.withRecord()
        r.state.set(PinStore.KEY_PREFIX + r.instance.origin, "not a pin record")
        r.app.lock()
        r.assertGone("the pin is damaged")
    }

    /** (A4) A server whose pin is gone: the record goes. */
    @Test fun aMissingPinDeletesTheRecord() = runBlocking<Unit> {
        val r = rig()
        r.withRecord()
        PinStore(r.state).remove(r.instance.origin)
        r.app.lock()
        r.assertGone("no pin")
    }

    /** (A5) A session held as its server's operator opens nothing on this device: nor does an extension. */
    @Test fun noRecordForASessionHeldAsTheOperators() = runBlocking<Unit> {
        val r = rig()
        r.withRecord()
        r.app.lock()
        r.assertThere("locked")
        r.keepSealedRecord()
        val store = PinStore(r.state)
        store.put(store.get(r.instance.origin)!!.copy(operator = r.app.keeper.session!!.userId))
        assertEquals(VaultUnlockResult.DONE, r.app.unlock(r.app.snapshot.locked!!, r.strong))
        assertTrue(r.app.keeper.session!!.heldAsOperator)
        r.assertGone("held as the operator's")
        r.sealedRecordLeft("held as the operator's")
        assertTrue(r.app.keeper.session!!.heldAsOperator, "still held after the restart")
    }

    /** (A5) A session the server ended: no record, even where a sealed record were left. */
    @Test fun noRecordForASessionTheServerEnded() = runBlocking<Unit> {
        val r = rig()
        r.withRecord()
        r.keepSealedRecord()
        r.app.keeper.endedByServer(r.instance.origin)
        assertTrue(r.app.keeper.session!!.endedByServer)
        r.assertGone("ended by the server")
        r.sealedRecordLeft("ended by the server")
        assertTrue(r.app.keeper.session!!.endedByServer, "still ended after the restart")
    }

    /**
     * (A6, A7 ii) The record is written only when its bytes differ from what this process last wrote: a publish with
     * nothing changed writes nothing and deletes nothing. In the same bed, a change (a password unlock renews the stamp)
     * writes once.
     */
    @Test fun aPublishWithNothingChangedWritesNothing() = runBlocking<Unit> {
        val r = rig()
        r.withRecord()
        r.app.lock()
        val writes = r.record.writes
        val deletes = r.record.deletes
        repeat(3) { r.app.publish() }
        assertEquals(writes, r.record.writes, "nothing changed: no write")
        assertEquals(deletes, r.record.deletes, "nothing changed: no delete")
        r.advance(60_000)
        assertEquals(VaultUnlockResult.DONE, r.app.unlock(r.app.snapshot.locked!!, r.strong))
        assertTrue(r.record.writes > writes, "a renewed stamp is written")
        val after = r.record.writes
        repeat(3) { r.app.publish() }
        assertEquals(after, r.record.writes, "and nothing more while nothing changes")
    }

    /**
     * (A6) Anything in the shared storage can replace the record, so the app must never read it: a record of another
     * origin, another account, another slot, a fresher stamp and a permitting policy changes nothing of the app's quick
     * unlock, session, pins or policy, and the app's next write puts its own record back. The app reads the store not
     * once.
     */
    @Test fun theAppNeverReadsTheRecordBack() = runBlocking<Unit> {
        val r = rig()
        r.withRecord()
        val own = r.record.bytes!!.copyOf()
        val o = r.shared()!!
        r.app.lock()
        val status = r.app.quick!!.status()
        val session = r.app.keeper.session!!
        val pin = r.state.get(PinStore.KEY_PREFIX + r.instance.origin)
        val policy = r.app.policies.get(r.instance.origin)!!
        val planted = FillUnlockRecord(
            FillUnlockRecord.VERSION, FillUnlockRecord.KIND, "https://elsewhere.example", "77777777-7777-4777-8777-777777777777",
            "mallory@example.com", "andvari.ovh.other.qk", "AAAA", o.stampWallMs + 1_000_000, o.stampMonotonicMs, o.stampBootRefMs, o.stampBootId,
            o.highWaterWallMs + 1_000_000, true, r.instance.now + 1_000_000,
        ).encode()
        r.record.plant(planted)
        r.app.lock()
        assertEquals(VaultUnlockResult.DONE, r.app.unlock(r.app.snapshot.locked!!, r.strong))
        r.app.lock()
        r.restart()
        val after = r.app.quick!!.status()
        assertEquals(listOf(status.available, status.allowed, status.enrolled, status.usable), listOf(after.available, after.allowed, after.enrolled, after.usable))
        val s = r.app.keeper.session!!
        assertEquals(listOf(session.origin, session.userId, session.emailNorm), listOf(s.origin, s.userId, s.emailNorm))
        assertEquals(pin, r.state.get(PinStore.KEY_PREFIX + r.instance.origin))
        assertEquals(policy.offlineCacheAllowed, r.app.policies.get(r.instance.origin)!!.offlineCacheAllowed)
        assertEquals(QuickUnlockResult.DONE, r.app.quickUnlock(r.app.snapshot.locked!!), "the app's own quick unlock is the app's")
        val back = r.assertThere("the app's next write")
        assertEquals(s.origin, back.origin)
        assertEquals(o.slot, back.slot)
        assertFalse(back.encode().contentEquals(planted))
        assertTrue(r.record.writes > 0, "the app wrote it")
        assertEquals(0, r.record.reads, "the app never read it")
        assertFalse(own.isEmpty())
    }

    /**
     * (A7 i) Quick unlock was turned off (the platform key destroyed, the sealed record gone), and the app stopped before
     * the record was deleted: the next start deletes it. (What the extension answers meanwhile is pinned in
     * [io.silencelen.andvari.core.app.ExtensionFillTest].)
     */
    @Test fun aTurnOffCutShortIsSettledAtTheNextStart() = runBlocking<Unit> {
        val r = rig()
        r.withRecord()
        r.app.lock()
        r.app.quick!!.turnOff()
        r.assertThere("the app stopped before it was deleted")
        r.restart()
        r.assertGone("the next start deleted it")
        assertEquals(AppPhase.LOCKED, r.app.snapshot.phase)
    }

    /** (A7 ii) Enrolment wrote the sealed record and the app stopped before the record was written: the next start writes it. */
    @Test fun anEnrolmentCutShortIsWrittenAtTheNextStart() = runBlocking<Unit> {
        val r = rig()
        r.signUp()
        assertEquals(io.silencelen.andvari.core.client.session.QuickEnrolOutcome.ENROLLED, r.app.quick!!.enrol())
        r.assertGone("the app stopped before it was written")
        r.restart()
        val there = r.assertThere("the next start wrote it")
        assertEquals(r.app.keeper.session!!.origin, there.origin)
    }

    /**
     * Quick unlock turned on again after a turn-off, and the vault opened with the password: the turn-off took the stamp,
     * and a password unlock stamps anew, so the record is there again.
     */
    private suspend fun FillUnlockRig.onAgain() {
        assertEquals(QuickEnrolResult.DONE, app.settings.turnOnQuickUnlock(app.snapshot.account!!.quickUnlock))
        app.lock()
        assertEquals(VaultUnlockResult.DONE, app.unlock(app.snapshot.locked!!, strong))
        assertThere("turned on again")
    }

    /** Quick unlock turned off, with the store's next [failing] removals failing. */
    private suspend fun FillUnlockRig.turnOffWithFailingRemovals(failing: Int) {
        record.failDeletes = failing
        app.settings.turnOffQuickUnlock(app.snapshot.account!!.quickUnlock)
        assertEquals(QuickUnlockState.OFF, app.snapshot.account!!.quickUnlock.state)
    }

    /**
     * (C1) A removal the store failed once must not leave the extensions a way in until the record happens to change:
     * the next publish removes it. In the same bed, a removal that works at once needs no second try.
     */
    @Test fun aRemovalThatFailsOnceIsDoneAtTheNextPublish() = runBlocking<Unit> {
        val r = rig()
        r.withRecord()
        r.turnOffWithFailingRemovals(1)
        assertNotNull(r.record.bytes, "the removal failed: the record is still there")
        r.app.publish()
        r.assertGone("the next publish removed it")
        val deletes = r.record.deletes
        r.app.publish()
        assertEquals(deletes, r.record.deletes, "once gone, no further removal")

        r.onAgain()
        val before = r.record.deletes
        r.turnOffWithFailingRemovals(0)
        r.assertGone("a removal that works")
        val once = r.record.deletes
        assertTrue(once > before, "it was removed")
        r.app.publish()
        assertEquals(once, r.record.deletes, "a removal that worked is not tried again")
    }

    /**
     * (C2) A removal that keeps failing is tried again at each publish, and nothing else of the app changes for it: its
     * phase, its quick unlock and its session stay as they were. Once the store removes it, the trying stops.
     */
    @Test fun aRemovalThatKeepsFailingIsTriedAtEachPublish() = runBlocking<Unit> {
        val r = rig()
        r.withRecord()
        r.turnOffWithFailingRemovals(Int.MAX_VALUE)
        val phase = r.app.snapshot.phase
        val quick = r.app.snapshot.account!!.quickUnlock.state
        val session = r.app.keeper.session!!.userId
        val writes = r.record.writes
        val deletes = r.record.deletes
        repeat(3) { r.app.publish() }
        assertEquals(deletes + 3, r.record.deletes, "tried at each publish")
        assertEquals(writes, r.record.writes, "and nothing written")
        assertNotNull(r.record.bytes, "the store still fails")
        assertEquals(phase, r.app.snapshot.phase)
        assertEquals(quick, r.app.snapshot.account!!.quickUnlock.state)
        assertEquals(session, r.app.keeper.session!!.userId)
        r.record.failDeletes = 0
        r.app.publish()
        r.assertGone("the store removed it at last")
        val done = r.record.deletes
        r.app.publish()
        assertEquals(done, r.record.deletes, "and the trying stopped")
    }

    /**
     * (C3) Nothing changed after a removal: the next publishes write nothing and remove nothing. In the same bed, a
     * removal that failed is what makes a publish remove again.
     */
    @Test fun nothingChangedAfterARemovalWritesAndRemovesNothing() = runBlocking<Unit> {
        val r = rig()
        r.withRecord()
        r.turnOffWithFailingRemovals(0)
        r.assertGone("removed")
        val writes = r.record.writes
        val deletes = r.record.deletes
        repeat(3) { r.app.publish() }
        assertEquals(writes, r.record.writes, "nothing written")
        assertEquals(deletes, r.record.deletes, "nothing removed")

        r.onAgain()
        r.turnOffWithFailingRemovals(1)
        val failed = r.record.deletes
        r.app.publish()
        assertEquals(failed + 1, r.record.deletes, "after a failed removal, the next publish removes")
    }

    /** Signed out, confirmed when the app asks: no session is kept. */
    private suspend fun FillUnlockRig.signedOut() {
        val out = app.signOut()
        if (out == PlainResult.UNSENT_NOT_CONFIRMED) assertEquals(PlainResult.DONE, app.signOutConfirmed(assertNotNull(app.signOutCheck())))
        else assertEquals(PlainResult.DONE, out)
        assertNull(app.keeper.session)
    }

    /**
     * (C6) A store whose removal throws must not stop a turn-off, nor leave the record for good: the throw is a removal
     * that failed, the record stays, and the next publish removes it; then nothing more is tried. A removal that keeps
     * throwing, after a sign-out, is tried at each publish until the store removes it.
     */
    @Test fun aRemovalThatThrowsIsTriedAgain() = runBlocking<Unit> {
        val r = rig()
        r.withRecord()
        r.record.throwDeletes = 1
        r.app.settings.turnOffQuickUnlock(r.app.snapshot.account!!.quickUnlock)
        assertEquals(QuickUnlockState.OFF, r.app.snapshot.account!!.quickUnlock.state)
        assertNotNull(r.record.bytes, "the removal threw: the record is still there")
        r.app.publish()
        r.assertGone("the next publish removed it")
        val deletes = r.record.deletes
        r.app.publish()
        assertEquals(deletes, r.record.deletes, "once gone, no further removal")

        val k = rig()
        k.withRecord()
        k.record.throwDeletes = Int.MAX_VALUE
        k.signedOut()
        assertNotNull(k.record.bytes, "the removal threw: the record is still there")
        val tried = k.record.deletes
        repeat(3) { k.app.publish() }
        assertEquals(tried + 3, k.record.deletes, "a removal that keeps throwing is tried at each publish")
        k.record.throwDeletes = 0
        k.app.publish()
        k.assertGone("the store removed it at last")
    }

    /** The extension, over the record as the store holds it now: it releases no key, fills nothing and changes nothing in the store. */
    private suspend fun FillUnlockRig.extensionOpensNothing(why: String) {
        val released = wrap.released.size
        val writes = record.writes
        val deletes = record.deletes
        val held = assertNotNull(record.bytes, "$why: the record is still there").copyOf()
        val ext = extension()
        val unlock = ext.unlock()
        assertFalse(unlock is ExtensionUnlock.Unlocked, "$why: the extension opened the fill copy ($unlock)")
        assertEquals(released, wrap.released.size, "$why: no key was released")
        assertTrue(ext.logins(emptyList()).isEmpty(), "$why: nothing filled")
        assertTrue(ext.cards().isEmpty(), "$why: nothing filled")
        assertEquals(writes, record.writes, "$why: the extension wrote nothing")
        assertEquals(deletes, record.deletes, "$why: the extension removed nothing")
        assertTrue(held.contentEquals(record.bytes), "$why: the record is as it was")
        ext.close()
    }

    /**
     * (C7) A record that could not be removed must not let an extension in: after a turn-off and after a sign-out whose
     * every removal fails, and again after a restart, the extension releases no key, fills nothing and changes nothing
     * in the store. In the same bed, before the road, the extension's prompt over that record released the key.
     */
    @Test fun anExtensionOpensNothingFromARecordThatCouldNotBeRemoved() = runBlocking<Unit> {
        for (road in listOf("turn-off", "sign-out")) {
            val r = rig()
            r.withRecord()
            val before = r.wrap.released.size
            r.extension().let { ext ->
                ext.unlock()
                ext.close()
            }
            assertEquals(before + 1, r.wrap.released.size, "$road: before it, the extension's prompt released the key")
            r.record.failDeletes = Int.MAX_VALUE
            if (road == "turn-off") {
                r.app.settings.turnOffQuickUnlock(r.app.snapshot.account!!.quickUnlock)
                assertEquals(QuickUnlockState.OFF, r.app.snapshot.account!!.quickUnlock.state)
            } else {
                r.signedOut()
            }
            r.extensionOpensNothing(road)
            r.restart()
            r.extensionOpensNothing("$road, after a restart")
        }
    }

    /**
     * (C5) The app's road never reads the record store, while the extensions do: sign-up, quick unlock on, lock, quick
     * unlock, password unlock, a restart, turned off, a sign-out; the extension reads between them.
     */
    @Test fun theAppsRoadNeverReadsTheRecordStore() = runBlocking<Unit> {
        val r = rig()
        r.withRecord()
        r.app.lock()
        r.extension().availability()
        assertEquals(QuickUnlockResult.DONE, r.app.quickUnlock(r.app.snapshot.locked!!))
        r.app.lock()
        assertEquals(VaultUnlockResult.DONE, r.app.unlock(r.app.snapshot.locked!!, r.strong))
        r.restart()
        r.extension().availability()
        assertEquals(VaultUnlockResult.DONE, r.app.unlock(r.app.snapshot.locked!!, r.strong))
        r.app.settings.turnOffQuickUnlock(r.app.snapshot.account!!.quickUnlock)
        val out = r.app.signOut()
        if (out == PlainResult.UNSENT_NOT_CONFIRMED) r.app.signOutConfirmed(assertNotNull(r.app.signOutCheck()))
        assertTrue(r.record.extensionReads >= 2, "the extension read the record")
        assertEquals(0, r.record.reads, "the app never did")
    }
}
