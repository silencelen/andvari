package io.silencelen.andvari.core.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * The line of the sign-out's check over a copy stopped at a jump of the server's change counter (decided on 26 November
 * 2026): it counts the changes made on this device that the server does not have, as changes that go with this device's
 * copy, one or many; while locked it says that andvari cannot tell how many. A copy that is not stopped keeps its own
 * lines.
 */
class StoppedCopyCountLineTest {
    private fun check(count: Int?, stopped: Boolean) = SignOutCheck(count, false, "https://h.example", "u1", stopped)

    @Test fun aStoppedCopyCountsWhatGoesWithIt() {
        assertEquals(CopyKey.RESTORED_UNSENT_MANY, check(3, true).line?.key)
        assertEquals(listOf("3"), check(3, true).line?.values)
        assertEquals(CopyKey.RESTORED_UNSENT_ONE, check(1, true).line?.key)
        assertNull(check(0, true).line, "nothing to count")
    }

    @Test fun aStoppedCopyWhileLockedCannotCount() {
        assertEquals(CopyKey.RESTORED_UNSENT_UNKNOWN, check(null, true).line?.key)
    }

    @Test fun twin_aCopyNotStoppedKeepsItsLines() {
        assertEquals(CopyKey.SIGN_OUT_UNSENT_LOST, check(3, false).line?.key)
        assertEquals(CopyKey.SIGN_OUT_UNSENT_LOST, check(1, false).line?.key)
        assertEquals(CopyKey.SIGN_OUT_UNSENT_UNKNOWN, check(null, false).line?.key)
    }
}
