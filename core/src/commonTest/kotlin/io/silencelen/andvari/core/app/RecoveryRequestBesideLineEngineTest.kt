package io.silencelen.andvari.core.app

import io.silencelen.andvari.core.app.engine.RestoredStopRig
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.jumpNow
import io.silencelen.andvari.core.app.engine.RestoredStopRig.unlock
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.RecoveryRequestState
import io.silencelen.andvari.core.model.wire.RecoveryRequestSummary
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.ListSerializer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The alert over a request this device could not read, over the real engine (a copy at rest, the server's list of
 * requests served as a row it can read, or that row and one it cannot, or the unreadable one alone): the line follows
 * the rows listed, on a copy stopped at a jump of the change counter and on one that is not, and stays the same object
 * while nothing changes. Read by key and by object.
 */
class RecoveryRequestBesideLineEngineTest {
    private val crypto = createCryptoProvider()
    private val day = 86_400_000L

    private fun RestoredStopRig.Env.alert(): AccountPrompt.RecoveryRequest? =
        app.snapshot.account?.prompts?.filterIsInstance<AccountPrompt.RecoveryRequest>()?.singleOrNull()

    /** The list the server serves: one readable row, with an unreadable entry after it where [unreadableToo]. */
    private fun listJson(now: Long, unreadableToo: Boolean): String {
        val row = RecoveryRequestSummary("AAAAAAAAAAAAAAAAAAAAAA", RecoveryRequestState.HOLDING, now - day - 60_000, now - day, now + 6 * day, "windows")
        val listed = WireJson.json.encodeToString(ListSerializer(RecoveryRequestSummary.serializer()), listOf(row))
        return if (unreadableToo) listed.removeSuffix("]") + ",{\"requestId\":1}]" else listed
    }

    private val unreadableOnly = "[{\"requestId\":1}]"

    /** A copy at rest opened with the list served by [rows]; [stop] jumps the change counter so the copy is stopped. */
    private suspend fun served(rows: (now: Long) -> String, stop: Boolean): RestoredStopRig.Env {
        val e = RestoredStopRig.env(crypto)
        e.server.override[WireRoute.ACCOUNT_RECOVERY_REQUESTS] = WireResult.Ok(rows(e.instance.now), 200)
        e.copyAtRest()
        assertEquals(AppPhase.UNLOCKED, e.app.snapshot.phase)
        assertNotNull(e.alert(), "the alert is raised")
        if (stop) e.jumpNow()
        return e
    }

    @Test fun aStoppedCopyWithARowBesideAnUnreadableRequestSaysTheBesideLine() = runBlocking<Unit> {
        val e = served({ listJson(it, true) }, stop = true)
        val a = assertNotNull(e.alert())
        assertEquals(1, a.requests.size)
        assertTrue(a.stopped && a.unreadable)
        assertEquals(CopyKey.RECOVERY_REQUEST_UNREADABLE_STOPPED_BESIDE, a.unreadableLine)
        assertEquals(CopyKey.RECOVERY_REQUEST_CANCEL_OVER_STOP, a.stoppedLine)
        assertFalse(a.offersRecoverySettings)
    }

    @Test fun aStoppedCopyWithOnlyTheUnreadableRequestSaysTheEarlierLine() = runBlocking<Unit> {
        val a = assertNotNull(served({ unreadableOnly }, stop = true).alert())
        assertTrue(a.requests.isEmpty())
        assertEquals(CopyKey.RECOVERY_REQUEST_UNREADABLE_STOPPED, a.unreadableLine)
        assertNull(a.stoppedLine)
        assertFalse(a.offersRecoverySettings)
    }

    @Test fun aCopyThatIsNotStoppedSaysTheOpenLineWithTheWayToSettingsBesideARow() = runBlocking<Unit> {
        val a = assertNotNull(served({ listJson(it, true) }, stop = false).alert())
        assertEquals(1, a.requests.size)
        assertFalse(a.stopped)
        assertEquals(CopyKey.RECOVERY_REQUEST_UNREADABLE, a.unreadableLine)
        assertTrue(a.offersRecoverySettings)
        assertNull(a.stoppedLine)
    }

    @Test fun aStoppedCopyWithNothingUnreadableSaysNoUnreadableLine() = runBlocking<Unit> {
        val a = assertNotNull(served({ listJson(it, false) }, stop = true).alert())
        assertEquals(1, a.requests.size)
        assertFalse(a.unreadable)
        assertNull(a.unreadableLine)
        assertEquals(CopyKey.RECOVERY_REQUEST_CANCEL_OVER_STOP, a.stoppedLine)
    }

    /** The row is cancelled and the list read again holds only the unreadable request: the earlier line returns, on a new object. */
    @Test fun cancellingTheRowBesideAnUnreadableRequestBringsTheEarlierLineBackOnANewAlert() = runBlocking<Unit> {
        val e = served({ listJson(it, true) }, stop = true)
        val before = assertNotNull(e.alert())
        assertEquals(CopyKey.RECOVERY_REQUEST_UNREADABLE_STOPPED_BESIDE, before.unreadableLine)
        e.server.override[WireRoute.ACCOUNT_RECOVERY_REQUESTS] = WireResult.Ok(unreadableOnly, 200)
        e.app.recovery.cancelRecoveryRequest(before.requests.single())
        val after = assertNotNull(e.alert(), "the unreadable request stays")
        assertNotSame(before, after, "the rows changed: a new object")
        assertTrue(after.requests.isEmpty(), "the row went")
        assertTrue(after.stopped, "still stopped")
        assertEquals(CopyKey.RECOVERY_REQUEST_UNREADABLE_STOPPED, after.unreadableLine)
        assertNull(after.stoppedLine)
    }

    /** The server drops the row between two openings: the next opening says the earlier line. */
    @Test fun aRowThatGoesBetweenTwoOpeningsBringsTheEarlierLineBack() = runBlocking<Unit> {
        val e = served({ listJson(it, true) }, stop = true)
        assertEquals(CopyKey.RECOVERY_REQUEST_UNREADABLE_STOPPED_BESIDE, assertNotNull(e.alert()).unreadableLine)
        e.server.override[WireRoute.ACCOUNT_RECOVERY_REQUESTS] = WireResult.Ok(unreadableOnly, 200)
        e.app.lock()
        e.unlock()
        val after = assertNotNull(e.alert())
        assertTrue(after.stopped, "still stopped after the unlock")
        assertTrue(after.requests.isEmpty(), "the row went")
        assertEquals(CopyKey.RECOVERY_REQUEST_UNREADABLE_STOPPED, after.unreadableLine)
    }

    /** A new snapshot with nothing changed in the alert's rows keeps the same alert object on show. */
    @Test fun theSameAlertStaysOnShowWhileNothingInItChanges() = runBlocking<Unit> {
        val e = served({ listJson(it, true) }, stop = true)
        val a1 = assertNotNull(e.alert())
        val s1 = e.app.snapshot
        assertNotNull(e.app.content).syncQuietly()
        e.app.instancePart.refresh()
        val s2 = e.app.snapshot
        assertNotSame(s1, s2, "the snapshot was made again")
        val a2 = assertNotNull(e.alert())
        assertSame(a1, a2)
        assertEquals(CopyKey.RECOVERY_REQUEST_UNREADABLE_STOPPED_BESIDE, a2.unreadableLine)
    }
}
