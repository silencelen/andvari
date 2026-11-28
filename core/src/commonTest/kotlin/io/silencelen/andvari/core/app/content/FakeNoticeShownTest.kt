package io.silencelen.andvari.core.app.content

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The stand-in follows the engine: what a lock cut short is told at each next opening ([FakeVaultContent.reopened])
 * until the app reports its notice shown ([VaultContent.noticeShown]), with the same counts; a report marks only the
 * notice it names.
 */
class FakeNoticeShownTest {
    private fun counts(c: VaultContent) = c.state.lockCut.map { Triple(it.kind, it.done, it.total) }

    @Test fun aLineIsToldAgainAtEachOpeningUntilItsNoticeIsReported() {
        val c = FakeVaultContent()
        c.raiseLockCut(LockCutKind.CSV_IMPORT, "", "", 200, 201)
        val token = assertNotNull(c.state.noticeToken)
        assertEquals(ContentNoticeKind.LOCK, c.state.noticeKind)
        c.close()
        c.noticeShown(token)
        val r = c.reopened()
        assertEquals(listOf(Triple(LockCutKind.CSV_IMPORT, 200, 201)), counts(r), "told again, the same counts")
        val t = assertNotNull(r.state.noticeToken)
        assertTrue(t != token, "a new notice, a new token")
        r.noticeShown(token)
        r.close()
        val r2 = r.reopened()
        assertEquals(listOf(Triple(LockCutKind.CSV_IMPORT, 200, 201)), counts(r2), "an earlier opening's token marked nothing")
        r2.noticeShown(assertNotNull(r2.state.noticeToken))
        r2.noticeShown(assertNotNull(r2.state.noticeToken))
        r2.close()
        assertNull(r2.reopened().state.noticeKind, "reported: not told again")
    }

    @Test fun aReopeningBeforeTheCloseGivesTheLineBackOnce() {
        val c = FakeVaultContent()
        c.raiseLockCut(LockCutKind.CSV_IMPORT, "", "", 200, 201)
        val r = c.reopened()
        c.close()
        assertEquals(listOf(Triple(LockCutKind.CSV_IMPORT, 200, 201)), counts(r), "nothing counted twice")
        r.close()
        assertEquals(listOf(Triple(LockCutKind.CSV_IMPORT, 200, 201)), counts(r.reopened()), "nor at the next")
    }

    @Test fun aReportOfAnEarlierNoticeLeavesTheLaterLineToBeTold() {
        val c = FakeVaultContent()
        c.raiseLockCut(LockCutKind.CSV_IMPORT, "", "", 200, 201)
        val a = assertNotNull(c.state.noticeToken)
        c.raiseLockCut(LockCutKind.SAVE, "Late", "", 0, 0)
        assertEquals(listOf(LockCutKind.SAVE), c.state.lockCut.map { it.kind }, "in between, the notice holds the later line alone")
        c.noticeShown(a)
        c.close()
        assertEquals(listOf(LockCutKind.SAVE), c.reopened().state.lockCut.map { it.kind }, "the later line is told; the reported one is not")
    }
}
