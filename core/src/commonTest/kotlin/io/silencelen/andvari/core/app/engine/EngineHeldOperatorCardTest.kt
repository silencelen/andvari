package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AccountPrompt
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.HeldOperatorAccount
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cache
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.jumpNow
import io.silencelen.andvari.core.app.engine.RestoredStopRig.login
import io.silencelen.andvari.core.app.engine.RestoredStopRig.signUp
import io.silencelen.andvari.core.app.engine.RestoredStopRig.unlock
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.RecoveryRequestState
import io.silencelen.andvari.core.model.wire.RecoveryRequestSummary
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.trust.CardFields
import io.silencelen.andvari.core.trust.InstanceCard
import io.silencelen.andvari.core.trust.SignedFrame
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.builtins.ListSerializer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The card of an account a phone holds as its server's operator says only what is true: what was not sent is counted only
 * where no push was in flight when the phone stopped using the account (one in flight may have been taken by the server,
 * so the card then says that it could not count), and "this phone kept no copy" only where no copy is at rest. Beside it,
 * the alert over a stopped copy whose request this device could not read offers no Cancel where there is no row to cancel.
 */
class EngineHeldOperatorCardTest {
    private val crypto = createCryptoProvider()

    /** A newer card names the signed-in account as its server's operator, and this phone checks it. */
    private suspend fun RestoredStopRig.Env.cardNamesMe(userId: String, signing: ByteArray) {
        val s = instance
        s.cards += InstanceCard.sign(
            crypto, s.operatorSign,
            CardFields(s.instanceId, s.cards.size.toLong(), SignedFrame.hash(crypto, s.cards.last()), s.origin, "Home", s.kind,
                userId, Bytes.toB64(signing), s.recoveryFp, s.now - 10_000 + s.cards.size * 1_000L),
        )
        app.instancePart.refresh()
    }

    /** The hook a case calls to hold the account now: the card check, with the account's id and signing key read while open. */
    private fun RestoredStopRig.Env.holder(): suspend () -> Unit {
        val u = assertNotNull(app.keeper.session).userId
        val signing = assertNotNull(app.keeper.established).account.signing.publicKey
        return { cardNamesMe(u, signing) }
    }

    private fun RestoredStopRig.Env.held(): HeldOperatorAccount =
        assertNotNull(assertIs<EntryScreen.FirstRun>(app.snapshot.entry, "on ${app.snapshot.entry}").heldAsOperator, "the account is held")

    /** A phone whose server's rules allow no copy, at its vault opened in memory. */
    private suspend fun noCopyPhone(): RestoredStopRig.Env {
        val e = RestoredStopRig.env(crypto)
        e.server.offlineCache = false
        e.signUp()
        e.app.lock()
        e.unlock()
        assertFalse(assertNotNull(e.app.vault).keptAtRest, "PRE: held in memory only")
        return e
    }

    // ---- A: the count ----

    /** The hold comes while the server holds the push, and the server takes the change: the card says it could not count. */
    @Test fun aHoldWhileThePushIsInFlightThatTheServerTakesIsNotCounted() = runBlocking<Unit> {
        val e = noCopyPhone()
        val hold = e.holder()
        val before = e.server.items.size
        e.server.during[WireRoute.PUSH] = { withTimeout(10_000) { hold() } }
        runCatching { assertNotNull(e.app.content).saveLogin(null, login("Shop"), null) }
        assertEquals(1, e.server.items.size - before, "PRE: the server took the change")
        val held = e.held()
        assertTrue(held.keptNoCopy)
        assertNull(held.unsentChanges, "not counted: the push was in flight")
        assertEquals(CopyKey.OPERATOR_HELD_ON_PHONE_NO_COPY_LOST_UNKNOWN, held.line.key)
    }

    /** The twin: a push in flight that the server then refuses is not counted either. */
    @Test fun aHoldWhileThePushIsInFlightThatTheServerRefusesIsNotCounted() = runBlocking<Unit> {
        val e = noCopyPhone()
        val hold = e.holder()
        e.server.denyPushes = true
        e.server.during[WireRoute.PUSH] = { withTimeout(10_000) { hold() } }
        runCatching { assertNotNull(e.app.content).saveLogin(null, login("Shop"), null) }
        val held = e.held()
        assertNull(held.unsentChanges, "not counted: the push was in flight")
        assertEquals(CopyKey.OPERATOR_HELD_ON_PHONE_NO_COPY_LOST_UNKNOWN, held.line.key)
    }

    /** The twin: a change that waits with no push in flight is counted as one, as before (on a phone that keeps its copy). */
    @Test fun aChangeThatWaitsWithNoPushInFlightIsCountedAsOne() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val hold = e.holder()
        e.server.down = true
        runCatching { assertNotNull(e.app.content).saveLogin(null, login("Shop"), null) }
        e.server.down = false
        hold()
        val held = e.held()
        assertEquals(1, held.unsentChanges)
        assertEquals(CopyKey.OPERATOR_HELD_REMOVE_LOSES, held.removeLine.key)
        assertEquals("1", held.removeLine.values.last())
    }

    /** The twin: none waiting, none in flight: none, as before. */
    @Test fun nothingWaitingIsCountedAsNone() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        e.holder()()
        assertEquals(0, e.held().unsentChanges)
    }

    /**
     * The push is answered, a conflict whose displaced value the server left out, so the item's history is read before
     * the row is settled; the hold comes while that request is out. The server took the change: the card says it could not
     * count.
     */
    @Test fun aHoldBetweenThePushsAnswerAndItsSettlingIsNotCounted() = runBlocking<Unit> {
        val e = noCopyPhone()
        val hold = e.holder()
        val before = e.server.items.size
        e.server.omitDisplacedOnce = true
        e.server.during[WireRoute.ITEM_VERSIONS] = { withTimeout(10_000) { hold() } }
        withTimeout(30_000) { runCatching { assertNotNull(e.app.content).saveLogin(null, login("Shop"), null) } }
        assertTrue(WireRoute.ITEM_VERSIONS in e.server.seen, "PRE: the history was read before the row was settled")
        assertEquals(1, e.server.items.size - before, "PRE: the server took the change")
        val held = e.held()
        assertNull(held.unsentChanges, "not counted: the push's rows were not settled")
        assertEquals(CopyKey.OPERATOR_HELD_ON_PHONE_NO_COPY_LOST_UNKNOWN, held.line.key)
    }

    /** The twin: the hold comes after that push was settled, with one change still waiting: one. */
    @Test fun aHoldAfterTheConflictWasSettledWithOneChangeWaitingCountsOne() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val hold = e.holder()
        e.server.omitDisplacedOnce = true
        withTimeout(30_000) { runCatching { assertNotNull(e.app.content).saveLogin(null, login("Shop"), null) } }
        assertTrue(WireRoute.ITEM_VERSIONS in e.server.seen, "PRE: the history was read")
        val before = e.server.items.size
        e.server.down = true
        withTimeout(30_000) { runCatching { assertNotNull(e.app.content).saveLogin(null, login("Bank"), null) } }
        e.server.down = false
        hold()
        assertEquals(before, e.server.items.size, "PRE: the second change was not taken")
        val held = e.held()
        assertEquals(1, held.unsentChanges)
        assertEquals(CopyKey.OPERATOR_HELD_REMOVE_LOSES, held.removeLine.key)
        assertEquals("1", held.removeLine.values.last())
    }

    /** The ordinary course: a hold just after a push was answered and settled, nothing waiting: none. */
    @Test fun aHoldJustAfterASettledPushCountsNone() = runBlocking<Unit> {
        val e = noCopyPhone()
        val hold = e.holder()
        val before = e.server.items.size
        withTimeout(30_000) { runCatching { assertNotNull(e.app.content).saveLogin(null, login("Shop"), null) } }
        assertEquals(1, e.server.items.size - before, "PRE: the server took the change")
        hold()
        assertEquals(0, e.held().unsentChanges)
    }

    /** The ordinary course: a hold just after a push was answered and settled, one change waiting behind it: one. */
    @Test fun aHoldJustAfterASettledPushWithOneChangeWaitingCountsOne() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        val hold = e.holder()
        val before = e.server.items.size
        withTimeout(30_000) { runCatching { assertNotNull(e.app.content).saveLogin(null, login("Shop"), null) } }
        assertEquals(1, e.server.items.size - before, "PRE: the server took the first change")
        e.server.down = true
        withTimeout(30_000) { runCatching { assertNotNull(e.app.content).saveLogin(null, login("Bank"), null) } }
        e.server.down = false
        hold()
        val held = e.held()
        assertEquals(1, held.unsentChanges)
        assertEquals(CopyKey.OPERATOR_HELD_REMOVE_LOSES, held.removeLine.key)
        assertEquals("1", held.removeLine.values.last())
    }

    // ---- D: "kept no copy" only where no copy is at rest ----

    /** A copy at rest that the forbidding rules counted, its file's deletion failing; the vault is opened in memory. */
    private suspend fun countedNotWiped(deletionFails: Boolean): RestoredStopRig.Env {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        e.app.lock()
        e.server.offlineCache = false
        e.files.failDelete = deletionFails
        e.unlock()
        e.app.policyWipe.running?.join()
        val (o, u) = e.account()
        assertEquals(deletionFails, e.cache() != null, "PRE: the copy stays at rest only where its deletion failed")
        assertEquals(deletionFails, e.app.policyWipe.marked(o, u), "PRE: the wipe is still owed only where it was not made")
        return e
    }

    /** Open: the card says what a phone that keeps its copy says. */
    @Test fun aCountedCopyWhoseDeletionFailedIsNotKeptNoCopyOpen() = runBlocking<Unit> {
        val e = countedNotWiped(deletionFails = true)
        e.holder()()
        val held = e.held()
        assertFalse(held.keptNoCopy, "a copy is at rest")
        assertEquals(CopyKey.OPERATOR_HELD_ON_PHONE, held.line.key)
        assertEquals(CopyKey.OPERATOR_HELD_REMOVE_LOSES, held.removeLine.key)
    }

    /** Locked: the same. */
    @Test fun aCountedCopyWhoseDeletionFailedIsNotKeptNoCopyLocked() = runBlocking<Unit> {
        val e = countedNotWiped(deletionFails = true)
        val hold = e.holder()
        e.app.lock()
        hold()
        val held = e.held()
        assertFalse(held.keptNoCopy, "a copy is at rest")
        assertEquals(CopyKey.OPERATOR_HELD_ON_PHONE, held.line.key)
        assertEquals(CopyKey.OPERATOR_HELD_REMOVE_UNKNOWN, held.removeLine.key)
    }

    /** The twin: once the deletion succeeded, "kept no copy", open and locked, as before. */
    @Test fun onceTheDeletionSucceededTheCardSaysKeptNoCopy() = runBlocking<Unit> {
        val open = countedNotWiped(deletionFails = false)
        open.holder()()
        assertTrue(open.held().keptNoCopy)
        assertEquals(CopyKey.OPERATOR_HELD_REMOVE_NO_COPY, open.held().removeLine.key)
        val locked = countedNotWiped(deletionFails = false)
        val hold = locked.holder()
        locked.app.lock()
        hold()
        assertTrue(locked.held().keptNoCopy)
        assertEquals(CopyKey.OPERATOR_HELD_REMOVE_NO_COPY, locked.held().removeLine.key)
    }

    // ---- C: the alert over a stopped copy whose request cannot be read ----

    private fun RestoredStopRig.Env.alert(): AccountPrompt.RecoveryRequest? =
        app.snapshot.account?.prompts?.filterIsInstance<AccountPrompt.RecoveryRequest>()?.singleOrNull()

    /** A copy at rest whose server lists [rows] as the account's recovery requests (raw JSON), stopped at a jump afterwards. */
    private suspend fun stoppedBeside(rows: (now: Long) -> String): RestoredStopRig.Env {
        val e = RestoredStopRig.env(crypto)
        e.server.override[WireRoute.ACCOUNT_RECOVERY_REQUESTS] = WireResult.Ok(rows(e.instance.now), 200)
        e.copyAtRest()
        assertEquals(AppPhase.UNLOCKED, e.app.snapshot.phase)
        assertNotNull(e.alert(), "PRE: the alert is raised")
        e.jumpNow()
        return e
    }

    /** No row, only a request that cannot be read: only the line that says it can't be cancelled here stands. */
    @Test fun aStoppedCopysUnreadableRequestWithNoRowOffersNoCancelHere() = runBlocking<Unit> {
        val e = stoppedBeside { "[{\"requestId\":1}]" }
        val a = assertNotNull(e.alert())
        assertTrue(a.requests.isEmpty(), "PRE: no row")
        assertEquals(CopyKey.RECOVERY_REQUEST_UNREADABLE_STOPPED, a.unreadableLine)
        assertNull(a.stoppedLine, "no 'You can still cancel it here' with nothing to cancel")
    }

    /** The twin: with a row, both lines stand, as before. */
    @Test fun aStoppedCopysUnreadableRequestBesideARowSaysBoth() = runBlocking<Unit> {
        val day = 86_400_000L
        val e = stoppedBeside { now ->
            val row = RecoveryRequestSummary("AAAAAAAAAAAAAAAAAAAAAA", RecoveryRequestState.HOLDING, now - day - 60_000, now - day, now + 6 * day, "windows")
            WireJson.json.encodeToString(ListSerializer(RecoveryRequestSummary.serializer()), listOf(row)).removeSuffix("]") + ",{\"requestId\":1}]"
        }
        val a = assertNotNull(e.alert())
        assertEquals(1, a.requests.size, "PRE: one row")
        assertEquals(CopyKey.RECOVERY_REQUEST_UNREADABLE_STOPPED_BESIDE, a.unreadableLine)
        assertEquals(CopyKey.RECOVERY_REQUEST_CANCEL_OVER_STOP, a.stoppedLine)
    }
}
