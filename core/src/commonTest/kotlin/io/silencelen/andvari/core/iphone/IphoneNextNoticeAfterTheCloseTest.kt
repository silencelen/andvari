package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.engine.EditorDropRig
import io.silencelen.andvari.core.app.engine.unlockAgain
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * The line about an editor whose item was deleted elsewhere waits while an older line about lost work stands, and comes
 * up as soon as that one is reported shown. On the iPhone, the Close reports it, and it puts away only the notice it was
 * drawn with. So the line that waited stands until its own Close. Over the real engine.
 */
class IphoneNextNoticeAfterTheCloseTest {
    private class Phone(private val rig: EditorDropRig) {
        val crashes = Crashes()
        private var now = 0L
        private val m = model(rig.app, crashes, { now })
        private val screens = IphoneScreens(m, crashes.scope, {})

        private fun rows(): List<IphoneRow> {
            m.onSnapshot(rig.app.snapshot)
            return ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }.filter { it.id.startsWith(NOTICE) }
        }

        /** What the vault's own notice says, line by line; nothing where none stands. */
        fun lines(): List<String> = rows().filterIsInstance<IphoneRow.Line>().map { assertIs<IphoneText.Plain>(it.text, it.id).text }

        /** Its Close, a second after it is drawn: when it can put the notice away. */
        fun close() {
            val close = assertIs<IphoneRow.Press>(rows().single { it.id.endsWith(".close") })
            now += 1_000
            close.tap.press(emptyMap())
        }
    }

    /** Attack: the Close of an older line puts the next one away too, before the person could read it. */
    @Test
    fun aLineThatWaitedBehindAnOlderOneStandsAfterThatOnesClose() = EditorDropRig.bounded {
        val w = EditorDropRig()
        w.open()
        w.editingBank(addFile = false, removeFile = false)
        // The app ends with unsaved work in an editor, so the next start has a line of its own to say.
        w.restart()
        w.unlockAgain()
        val e = w.editingBank(addFile = false, removeFile = false)
        val b = Phone(w)
        val older = listOf(CopyKey.EDITOR_LOST_AT_REST.english)
        assertEquals(older, b.lines(), "the bed: the older line stands")
        e.content.editorItemGone()
        assertEquals(older, b.lines(), "the bed: the next one waits behind it")
        b.close()
        assertEquals(listOf(CopyKey.ITEM_GONE_EDITOR_NOT_KEPT.english), b.lines(), "after the older line's Close")
        b.close()
        assertEquals(emptyList(), b.lines(), "after its own Close")
        w.app.lock()
        w.unlockAgain()
        assertEquals(emptyList(), b.lines(), "both were told: nothing comes again")
        b.crashes.none()
    }

    /** The twin: where no other line waits, one Close leaves no notice. */
    @Test
    fun withNothingWaitingTheCloseLeavesNoNotice() = EditorDropRig.bounded {
        val w = EditorDropRig()
        w.open()
        w.editingBank(addFile = false, removeFile = false)
        w.restart()
        w.unlockAgain()
        val b = Phone(w)
        assertEquals(listOf(CopyKey.EDITOR_LOST_AT_REST.english), b.lines(), "the bed: a line stands")
        b.close()
        assertEquals(emptyList(), b.lines(), "closed")
        b.crashes.none()
    }

    private companion object {
        const val NOTICE = "${IphoneVaultRows.CONTENT_NOTICE}."
    }
}
