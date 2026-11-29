package io.silencelen.andvari.core.app

import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The alert over a request this device could not read, on a copy stopped at a jump of the server's change counter: where
 * a request this device could read is listed beside it, its line says "also"; where the unreadable one stands alone, the
 * line is the one that stood before. Read by key, from the prompt the stand-in hands and from the prompt's own model.
 */
class RecoveryRequestBesideLineTest {
    private fun FakeAppApi.prompt(): AccountPrompt.RecoveryRequest? =
        assertNotNull(snapshot.account).prompts.filterIsInstance<AccountPrompt.RecoveryRequest>().firstOrNull()

    private fun stoppedWithUnreadable(): FakeAppApi {
        val f = FakeScenes.at(FakeScene.VAULTS)
        val s = assertNotNull(f.session)
        s.account.helpListUnread = true
        f.publish()
        f.script.jumpStopsTheCopy()
        return f
    }

    /** Stopped, a readable row and an unreadable request: the "beside" line, the cancel line, no way to Settings. */
    @Test fun aStoppedCopyWithARowBesideAnUnreadableRequestSaysTheBesideLine() {
        val f = stoppedWithUnreadable()
        assertNotNull(f.script.someoneAsksOperator(AppPlatform.WINDOWS))
        val p = assertNotNull(f.prompt())
        assertEquals(1, p.requests.size, "a row")
        assertEquals(CopyKey.RECOVERY_REQUEST_UNREADABLE_STOPPED_BESIDE, p.unreadableLine)
        assertEquals(CopyKey.RECOVERY_REQUEST_CANCEL_OVER_STOP, p.stoppedLine)
        assertFalse(p.offersRecoverySettings, "no way to Settings")
    }

    /** Stopped, the unreadable request alone: the line that stood before, and no cancel line. */
    @Test fun aStoppedCopyWithOnlyTheUnreadableRequestKeepsTheOldLine() {
        val p = assertNotNull(stoppedWithUnreadable().prompt())
        assertTrue(p.requests.isEmpty())
        assertEquals(CopyKey.RECOVERY_REQUEST_UNREADABLE_STOPPED, p.unreadableLine)
        assertNull(p.stoppedLine)
    }

    /** The row goes while the unreadable request stays: the next alert says the old line again. */
    @Test fun whenTheRowGoesTheAlertSaysTheOldLineAgain() {
        val f = stoppedWithUnreadable()
        assertNotNull(f.script.someoneAsksOperator(AppPlatform.WINDOWS))
        assertEquals(CopyKey.RECOVERY_REQUEST_UNREADABLE_STOPPED_BESIDE, assertNotNull(f.prompt()).unreadableLine)
        assertNotNull(f.session).account.helpRequests.clear()
        f.publish()
        val after = assertNotNull(f.prompt())
        assertTrue(after.requests.isEmpty())
        assertEquals(CopyKey.RECOVERY_REQUEST_UNREADABLE_STOPPED, after.unreadableLine)
        assertNull(after.stoppedLine)
    }

    /** Not stopped, a row and an unreadable request: the line of an open copy and the way to Settings. */
    @Test fun aCopyThatIsNotStoppedKeepsTheOpenLineBesideARow() {
        val f = FakeScenes.at(FakeScene.VAULTS)
        assertNotNull(f.session).account.helpListUnread = true
        f.publish()
        assertNotNull(f.script.someoneAsksOperator(AppPlatform.WINDOWS))
        val p = assertNotNull(f.prompt())
        assertEquals(1, p.requests.size)
        assertEquals(CopyKey.RECOVERY_REQUEST_UNREADABLE, p.unreadableLine)
        assertTrue(p.offersRecoverySettings)
        assertNull(p.stoppedLine)
    }

    /** The model: a stopped line with no row keeps the old line; a row makes the beside line. */
    @Test fun theModelChoosesByTheRowsNotByTheStoppedLine() {
        val noRow = AccountPrompt.RecoveryRequest(emptyList(), unreadable = true, stoppedLine = CopyKey.RECOVERY_REQUEST_CANCEL_OVER_STOP, stopped = true)
        assertEquals(CopyKey.RECOVERY_REQUEST_UNREADABLE_STOPPED, noRow.unreadableLine)
        assertFalse(noRow.offersRecoverySettings)
    }

    /** Nothing unreadable, stopped, with a row: no line about an unreadable request. */
    @Test fun nothingUnreadableOnAStoppedCopyWithARowSaysNoUnreadableLine() {
        val f = FakeScenes.at(FakeScene.VAULTS)
        assertNotNull(f.session)
        f.publish()
        f.script.jumpStopsTheCopy()
        assertNotNull(f.script.someoneAsksOperator(AppPlatform.WINDOWS))
        val p = assertNotNull(f.prompt())
        assertEquals(1, p.requests.size)
        assertEquals(CopyKey.RECOVERY_REQUEST_CANCEL_OVER_STOP, p.stoppedLine)
        assertNull(p.unreadableLine)
    }
}
