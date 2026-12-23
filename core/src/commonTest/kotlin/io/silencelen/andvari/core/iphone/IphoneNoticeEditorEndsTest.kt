package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.content.LockNoticeEndsStates
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The content's notice of a lock ([IphoneVaultRows.noticeLines]) draws the ends of editors a close other than a lock
 * ended ([io.silencelen.andvari.core.app.content.ContentState.editorEnds]) as the notice says them: after what the lock
 * cut short, one line each, and an end with no line draws none.
 */
class IphoneNoticeEditorEndsTest {
    @Test
    fun aLockCutAndAServerEndAreTwoLinesTheCutFirst() {
        val st = LockNoticeEndsStates.cutAndEnd()
        val expected = listOf(st.lockCut.single().line, st.editorEnds.single().line)
        assertEquals(2, expected.count { it.isNotEmpty() }, "both lines are said")
        // Before this change, only the cut's line was drawn, and the end's line was dropped.
        assertEquals(expected, IphoneVaultRows.noticeLines(st), "the cut's line, then the end's line")
    }

    @Test
    fun twoServerEndsWithNoCutAreTwoLines() {
        val st = LockNoticeEndsStates.twoEnds()
        val expected = st.editorEnds.map { it.line }
        assertEquals(2, expected.toSet().size, "two different lines")
        assertEquals(st.notice, expected.joinToString(" "), "the notice says the same two lines")
        // Before this change, the whole notice was drawn as one line.
        assertEquals(expected, IphoneVaultRows.noticeLines(st), "one line per end")
    }

    @Test
    fun anEndWithNoLineDrawsNoneAndTheOrderStays() {
        val st = LockNoticeEndsStates.cutLinelessEndAndEnd()
        assertEquals("", st.editorEnds.first().line, "the first end has no line")
        // Before this change, only the cut's line was drawn.
        assertEquals(listOf(st.lockCut.single().line, st.editorEnds.last().line), IphoneVaultRows.noticeLines(st))
    }
}
