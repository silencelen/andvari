package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.STRONG
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cacheName
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cursor
import io.silencelen.andvari.core.app.engine.RestoredStopRig.login
import io.silencelen.andvari.core.app.engine.RestoredStopRig.signUp
import io.silencelen.andvari.core.app.engine.RestoredStopRig.unlock
import io.silencelen.andvari.core.client.items.ItemCacheNames
import io.silencelen.andvari.core.client.items.ItemStore
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.session.KeptPolicies
import io.silencelen.andvari.core.client.session.PolicyWipeMarks
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.ClientPolicy
import io.silencelen.andvari.core.model.wire.SignupMode
import io.silencelen.andvari.core.model.wire.SignupPolicy
import io.silencelen.andvari.core.model.wire.WireError
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The wipe of a counted copy, made at a later start or opening once the server's rules answer, removes what was counted:
 * the copy at rest, its file and its records at rest. What an opening of this process made in memory meanwhile (a save
 * kept to finish with its file) is not part of the count: it stays, the open content goes on reading and saving, and the
 * kept save is finished as any other. The wipe that follows the one attempt in the same process still takes everything,
 * since everything there was counted.
 *
 * The bed: a copy at rest with "Bank" synced and "Shop" waiting, locked; then the server's rules forbid copies and the
 * copy is counted (one change not sent), and the app is ended before the wipe.
 */
class EngineCountedWipeLeavesOpeningTest {
    private val crypto = createCryptoProvider()

    private suspend fun Env.shopWaits() {
        server.down = true
        assertEquals(ActionResult.Ok, assertNotNull(app.content).saveLogin(null, login("Shop"), null))
        app.lock()
    }

    private suspend fun shopWaiting(): Env {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        e.shopWaits()
        assertEquals(1, e.server.items.size, "Bank reached the server")
        return e
    }

    private fun forbidding(e: Env, lastJump: Long?) = ClientPolicy(
        emptyMap(), KdfParams.DEFAULT, 300, 30, false, 3600, 30, 1, 1, e.instance.now, SignupPolicy(SignupMode.OPEN, false, true, 0), false,
        lastJumpRev = lastJump,
    )

    /** [count] null: the control, the same rules and no counted mark. */
    private fun Env.ended(count: PolicyWipeMarks.Count? = PolicyWipeMarks.Count(1, 0, false)) {
        val (o, u) = account()
        KeptPolicies(state).record(o, forbidding(this, cursor()), instance.now)
        if (count != null) PolicyWipeMarks(state).counted(o, u, count)
        app.close()
        server.down = false
        server.offlineCache = false
        server.seen.clear()
    }

    private suspend fun Env.settled() = withTimeout(10_000) { app.policyWipe.running?.join(); app.policyWipe.counting?.join() }

    /** A login with a file, saved while the file cannot go up: kept to finish. */
    private suspend fun Env.keep(name: String) {
        val c = assertNotNull(app.content)
        val before = c.keptSavesWaiting() ?: 0
        c.openAttachmentDraft(null)
        assertEquals(ActionResult.Ok, c.addAttachment("a.bin", ByteArray(1) { 7 }))
        assertTrue(c.saveLogin(null, login(name), null) is ActionResult.Failed, "$name: the file could not go up")
        assertEquals(before + 1, c.keptSavesWaiting(), "$name: kept to finish")
    }

    private fun Env.prefix(): String = account().let { (o, u) -> ItemCacheNames.keptPrefix(crypto, o, u) }

    /** The account's kept records at rest that hold something: records by name, and files. */
    private fun Env.atRest(): List<String> {
        val p = prefix()
        return records.records.filter { (k, v) -> k.startsWith(p) && v.bytes != null }.keys.sorted() +
            records.blobs.filter { (k, v) -> k.startsWith(p) && v.ids().isNotEmpty() }.keys.sorted()
    }

    private fun Env.names(): List<String> = assertNotNull(app.content).state.items.map { it.name }.sorted()

    private fun Env.reads() = server.seen.count { it == WireRoute.CLIENT_POLICY }

    private fun Env.assertWiped(name: String, notSent: Int, what: String) {
        assertTrue(name in files.deleted, "$what: the counted copy is wiped (${server.seen})")
        assertNull(files.caches[name], "$what: its file is gone")
        assertEquals(emptyList(), atRest(), "$what: none of its records at rest stays")
        val (o, u) = account()
        assertNull(PolicyWipeMarks(state).mark(o, u), "$what: the mark ends")
        val n = PolicyWipeMarks(state).notices().single()
        assertEquals(notSent, n.count.notSent, "$what: the notice carries the counted number")
        assertEquals(0, n.count.unsure, what)
    }

    private fun Env.assertStillCounted(name: String, what: String) {
        val cache = assertNotNull(files.caches[name], "$what: the copy stays (deleted ${files.deleted})")
        assertFalse(name in files.deleted, "$what: nothing deleted")
        assertEquals(1, cache.pending().size, "$what: Shop still waits")
        assertNull(cache.clientState(ItemStore.RESTORED_STOP), "$what: not stopped")
        assertFalse(WireRoute.PUSH in server.seen, "$what: nothing sent ${server.seen}")
        val (o, u) = account()
        assertNotNull(assertNotNull(PolicyWipeMarks(state).mark(o, u), "$what: mark stays").count, "$what: still counted")
        assertEquals(emptyList(), PolicyWipeMarks(state).notices().map { it.userId }, "$what: no notice")
    }

    /** Files go up again: the kept save is finished, and the server ends with its item and its file. */
    private suspend fun Env.finishes(items: Int, what: String) {
        server.filesAnswer = true
        app.lock()
        unlock()
        assertEquals(ActionResult.Ok, assertNotNull(app.content).syncQuietly(), what)
        assertEquals(0, assertNotNull(app.content).keptSavesWaiting(), "$what: the kept save is finished")
        assertEquals(items, server.items.size, "$what: the server holds the item")
        assertEquals(1, server.files.size, "$what: and its file")
    }

    /** Attack 1: the answer comes at the next opening, after a lock: the save kept meanwhile still waits, and is finished. */
    @Test fun theNextOpeningsAnswerLeavesTheSaveKeptMeanwhile() = runBlocking<Unit> {
        withTimeout(60_000) {
            val first = shopWaiting()
            val name = first.cacheName()
            first.ended()
            first.server.override[WireRoute.CLIENT_POLICY] = WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
            val e = RestoredStopRig.env(crypto, from = first)
            e.unlock()
            e.settled()
            e.assertStillCounted(name, "no answer at the start or the opening")
            assertFalse(assertNotNull(e.app.vault).keptAtRest, "the opening is in memory")
            e.keep("Doc")
            e.app.lock()
            e.server.override.remove(WireRoute.CLIENT_POLICY)
            e.unlock()
            e.settled()
            e.assertWiped(name, 1, "next opening")
            assertEquals(1, assertNotNull(e.app.content).keptSavesWaiting(), "Doc still waits")
            e.finishes(2, "next opening")
            assertEquals(0, e.app.snapshot.containedFaults)
        }
    }

    /** Attack 2: the late answer inside the same opening: the same, and the open content reads and saves afterwards. */
    @Test fun theSameOpeningsLateAnswerLeavesTheSaveAndTheContentWorks() = runBlocking<Unit> {
        withTimeout(60_000) {
            val first = shopWaiting()
            val name = first.cacheName()
            first.ended()
            val gate = CompletableDeferred<Unit>()
            first.server.during[WireRoute.CLIENT_POLICY] = { gate.await() }
            val e = RestoredStopRig.env(crypto, from = first)
            e.unlock()
            assertFalse(assertNotNull(e.app.vault).keptAtRest, "the opening is in memory")
            e.keep("Doc")
            gate.complete(Unit)
            e.settled()
            e.assertWiped(name, 1, "same opening")
            assertEquals(1, assertNotNull(e.app.content).keptSavesWaiting(), "Doc still waits")
            e.finishes(2, "same opening")
            assertEquals(ActionResult.Ok, assertNotNull(e.app.content).saveLogin(null, login("After"), null), "the content saves after the wipe")
            assertEquals(ActionResult.Ok, assertNotNull(e.app.content).syncQuietly())
            assertEquals(3, e.server.items.size, "After reached the server")
            assertEquals(listOf("After", "Bank", "Doc"), e.names(), "and the content reads it")
            e.app.lock()
            e.unlock()
            assertEquals(listOf("After", "Bank", "Doc"), e.names(), "after a lock")
            assertEquals(0, e.app.snapshot.containedFaults)
        }
    }

    /**
     * Attack 3: nothing of the counted copy stays at rest. A save kept to finish at rest before the count ("Old") goes with
     * the copy's file; nothing on the device opens the account without the server afterwards.
     */
    @Test fun nothingOfTheCountedCopyStaysAtRest() = runBlocking<Unit> {
        withTimeout(60_000) {
            val first = RestoredStopRig.env(crypto)
            first.copyAtRest()
            first.app.lock()
            first.app.close()
            val mid = RestoredStopRig.env(crypto, from = first)
            mid.unlock()
            assertTrue(assertNotNull(mid.app.vault).keptAtRest, "the copy at rest is open")
            mid.keep("Old")
            assertTrue(mid.atRest().isNotEmpty(), "Old is kept at rest: ${mid.records.records.keys}")
            mid.app.lock()
            val name = mid.cacheName()
            mid.ended()
            val e = RestoredStopRig.env(crypto, from = mid)
            e.settled()
            e.assertWiped(name, 1, "at the start")
            e.server.down = true
            if (e.app.unlock(e.app.snapshot.locked!!, STRONG) == VaultUnlockResult.DONE) {
                assertFalse(assertNotNull(e.app.vault).keptAtRest, "without the server no copy at rest opens")
                assertEquals(emptyList(), e.names(), "and nothing of the counted copy is read")
                e.app.lock()
            }
            e.server.down = false
            e.unlock()
            assertEquals(0, assertNotNull(e.app.content).keptSavesWaiting(), "Old went with the copy")
            assertEquals(ActionResult.Ok, assertNotNull(e.app.content).syncQuietly())
            assertEquals(listOf("Bank"), e.names())
        }
    }

    /** Attack 4, the control: with no counted mark, a save kept in the opening in memory survives a lock. */
    @Test fun controlWithoutACountedMarkTheKeptSaveSurvivesALock() = runBlocking<Unit> {
        withTimeout(60_000) {
            val first = shopWaiting()
            first.ended(count = null)
            val e = RestoredStopRig.env(crypto, from = first)
            e.unlock()
            e.settled()
            assertFalse(assertNotNull(e.app.vault).keptAtRest, "the opening is in memory")
            e.keep("Doc")
            e.app.lock()
            e.unlock()
            e.settled()
            assertEquals(1, assertNotNull(e.app.content).keptSavesWaiting(), "Doc still kept after a lock")
        }
    }

    /**
     * Attack 5: the wipe that follows the one attempt in the same process. A save kept to finish in this process's memory
     * over the copy at rest is counted by the attempt (its file cannot go up), and goes with the copy.
     */
    @Test fun theOneAttemptsWipeTakesTheSaveKeptInMemory() = runBlocking<Unit> {
        withTimeout(60_000) {
            val e = RestoredStopRig.env(crypto)
            e.signUp()
            e.app.lock()
            e.unlock()
            assertTrue(assertNotNull(e.app.vault).keptAtRest, "the copy is kept at rest")
            val (o, u) = e.account()
            assertFalse(e.app.stores.inMemory(o, u), "the allowed opening carried the first opening's holder to rest")
            e.keep("Doc")
            val name = e.cacheName()
            KeptPolicies(e.state).record(o, forbidding(e, null), e.instance.now)
            PolicyWipeMarks(e.state).owe(o, u)
            e.server.offlineCache = false
            e.app.policyWipe.startIfOwed()
            e.settled()
            assertTrue(name in e.files.deleted, "the copy is removed")
            val n = PolicyWipeMarks(e.state).notices().single()
            assertEquals(1, n.count.notSent, "Doc was counted as not sent")
            assertEquals(0, assertNotNull(e.app.content).keptSavesWaiting(), "and went with the copy")
            e.app.lock()
            e.unlock()
            assertEquals(0, assertNotNull(e.app.content).keptSavesWaiting(), "also after a lock")
        }
    }

    /** Attack 6: the notice after the counted wipe carries the numbers that were counted, not new ones. */
    @Test fun theWipeAfterTheAnswerCarriesTheCountedNumbers() = runBlocking<Unit> {
        withTimeout(30_000) {
            val first = shopWaiting()
            val name = first.cacheName()
            first.ended(PolicyWipeMarks.Count(3, 2, false))
            val e = RestoredStopRig.env(crypto, from = first)
            e.settled()
            assertTrue(name in e.files.deleted, "wiped")
            val n = PolicyWipeMarks(e.state).notices().single()
            assertEquals(3, n.count.notSent)
            assertEquals(2, n.count.unsure)
            assertFalse(n.count.cannotTell)
            assertFalse(WireRoute.PUSH in e.server.seen)
        }
    }

    /** Attack 6: an error answer to the counting read is no answer; no read again by itself; a later answer wipes. */
    @Test fun anErrorAnswerIsNoAnswer() = runBlocking<Unit> {
        withTimeout(60_000) {
            val first = shopWaiting()
            val name = first.cacheName()
            first.ended()
            first.server.override[WireRoute.CLIENT_POLICY] = WireResult.Refused(500, WireError("internal", "x"))
            val e = RestoredStopRig.env(crypto, from = first)
            e.settled()
            e.assertStillCounted(name, "refused at the start")
            assertEquals(1, e.reads(), "one read at the start: ${e.server.seen}")
            delay(300)
            assertEquals(1, e.reads(), "no read again by itself")
            e.unlock()
            e.settled()
            assertFalse(name in e.files.deleted, "refused at the opening: nothing deleted")
            e.server.override.remove(WireRoute.CLIENT_POLICY)
            e.app.lock()
            e.unlock()
            e.settled()
            e.assertWiped(name, 1, "the next opening with an answer")
        }
    }

    /** Attack 6: a counting read that times out is no answer; a later read with an answer wipes. */
    @Test fun aTimedOutReadIsNoAnswer() = runBlocking<Unit> {
        withTimeout(60_000) {
            val first = shopWaiting()
            val name = first.cacheName()
            first.ended()
            first.server.override[WireRoute.CLIENT_POLICY] = WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
            val e = RestoredStopRig.env(crypto, from = first)
            e.settled()
            e.assertStillCounted(name, "no answer at the start")
            e.server.override.remove(WireRoute.CLIENT_POLICY)
            e.app.policyWipe.requestMs = 200
            e.server.during[WireRoute.CLIENT_POLICY] = { awaitCancellation() }
            e.app.policyWipe.atStart()
            e.settled()
            e.assertStillCounted(name, "timed out")
            e.app.policyWipe.atStart()
            e.settled()
            e.assertWiped(name, 1, "an answer later")
        }
    }
}
