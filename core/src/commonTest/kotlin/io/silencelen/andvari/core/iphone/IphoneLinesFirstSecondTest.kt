package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.engine.EditorDropRig
import io.silencelen.andvari.core.app.engine.EngineAppApi
import io.silencelen.andvari.core.app.engine.unlockAgain
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A line about lost work is told once, and its Close puts it away for good. A touch that lands just as the line comes to
 * where it stands was meant for what stood there before: the second touch of a double tap on another line's Close, or on a
 * question's answer, or a touch meant for an editor that has just gone. So for a second its Close does nothing, and after that it
 * acts at once. Over the real engine; only the test moves the clock.
 */
class IphoneLinesFirstSecondTest {
    /** The app as the iPhone reads it, with the item [gone] no longer there, as where another device deleted it. */
    private class ItemGone(private val app: EngineAppApi) : AppApi by app {
        var gone: String? = null
        private var from: VaultContent? = null
        private var made: VaultContent? = null

        override val content: VaultContent?
            get() = app.content?.let { now ->
                if (now !== from) {
                    from = now
                    made = Without(now)
                }
                made
            }

        private inner class Without(private val inner: VaultContent) : VaultContent by inner {
            override fun itemDetail(itemId: String) = if (itemId == gone) null else inner.itemDetail(itemId)
        }
    }

    private class Phone(private val api: AppApi) {
        var now = 60_000L
        val crashes = Crashes()
        val m = model(api, crashes, { now })
        private val screens = IphoneScreens(m, crashes.scope, {})

        fun rows(): List<IphoneRow> {
            m.onSnapshot(api.snapshot)
            return ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        }

        private fun notice(): List<IphoneRow> = rows().filter { it.id.startsWith("${IphoneVaultRows.CONTENT_NOTICE}.") }

        /** What the vault's own notice says, line by line; nothing where none stands. */
        fun lines(): List<String> = notice().filterIsInstance<IphoneRow.Line>().map { it.text.shown() }

        /** A touch on the Close that stands [after] milliseconds from now. */
        fun close(after: Long) {
            now += after
            assertIs<IphoneRow.Press>(notice().single { it.id.endsWith(".close") }).tap.press(emptyMap())
        }
    }

    /** The line of an editor lost at the app's end, left standing in the vault that is open. */
    private suspend fun EditorDropRig.withALine() {
        open()
        editingBank(addFile = false, removeFile = false)
        restart()
        unlockAgain()
    }

    private val lostAtRest = listOf(CopyKey.EDITOR_LOST_AT_REST.english)
    private val itemGone = listOf(CopyKey.ITEM_GONE_EDITOR_NOT_KEPT.english)

    /** Attack: the second touch of a double tap on one line's Close puts away the line that came up in its place. */
    @Test
    fun theSecondTouchOfADoubleTapLeavesTheNextLine() = EditorDropRig.bounded {
        val w = EditorDropRig()
        w.withALine()
        val e = w.editingBank(addFile = false, removeFile = false)
        val b = Phone(w.app)
        assertEquals(lostAtRest, b.lines(), "the bed: the older line stands")
        e.content.editorItemGone()
        b.close(after = 5_000)
        assertEquals(itemGone, b.lines(), "the bed: the next one came up in its place")
        b.close(after = 200)
        assertEquals(itemGone, b.lines(), "the second touch, 200 ms later, leaves it")
        b.close(after = 800)
        assertEquals(emptyList(), b.lines(), "its own Close, a second after it came up, puts it away")
        b.crashes.none()
    }

    /** Attack: the item goes elsewhere under its editor, and a touch meant for the editor puts away the line that says so. */
    @Test
    fun aTouchMeantForTheEditorLeavesTheLineThatFollowsIt() = EditorDropRig.bounded {
        val w = EditorDropRig()
        w.open()
        assertEquals(ActionResult.Ok, w.content.saveLogin(null, w.login("Bank"), null), "the bed: Bank is saved")
        val bank = w.content.state.items.single { it.name == "Bank" }.itemId
        val api = ItemGone(w.app)
        val b = Phone(api)
        b.m.openItem(bank)
        b.m.openItemEditor(bank)
        b.m.editorChanged(assertNotNull(b.m.itemOnShow.value?.editor, "the bed: Bank's editor stands").number)
        assertTrue(b.rows().any { it.id.startsWith(IphoneItemEditRows.ROOT) }, "the bed: the editor is drawn")
        b.now += 30_000
        api.gone = bank
        assertEquals(itemGone, b.lines(), "the bed: the editor went, and the line stands")
        b.close(after = 200)
        assertEquals(itemGone, b.lines(), "a touch 200 ms later leaves it")
        b.close(after = 800)
        assertEquals(emptyList(), b.lines(), "its own Close, a second after it came up, puts it away")
        b.crashes.none()
    }

    /** Attack: a line read on the list is put away on an item's page by a touch meant for a row of the list. */
    @Test
    fun onAnotherPageItsFirstSecondBeginsAgain() = EditorDropRig.bounded {
        val w = EditorDropRig()
        w.withALine()
        val b = Phone(w.app)
        assertEquals(lostAtRest, b.lines(), "the bed: the line stands on the list")
        b.now += 5_000
        b.m.openItem(w.content.state.items.single { it.name == "Bank" }.itemId)
        assertTrue(b.rows().any { it.id == IphoneItemRows.BACK }, "the bed: Bank's page")
        assertEquals(lostAtRest, b.lines(), "the bed: the line stands there too")
        b.close(after = 200)
        assertEquals(lostAtRest, b.lines(), "a touch 200 ms after the page opened leaves it")
        b.close(after = 800)
        assertEquals(emptyList(), b.lines(), "its Close, a second after the page opened, puts it away")
        b.crashes.none()
    }

    /** Attack: the second touch on Keep editing goes through the question that has just closed and puts the line away. */
    @Test
    fun afterAQuestionOverThePageItsFirstSecondBeginsAgain() = EditorDropRig.bounded {
        val w = EditorDropRig()
        w.withALine()
        val b = Phone(w.app)
        val bank = w.content.state.items.single { it.name == "Bank" }.itemId
        b.m.openItem(bank)
        b.m.openItemEditor(bank)
        val editor = assertNotNull(b.m.itemOnShow.value?.editor, "the bed: Bank's editor stands").number
        b.m.editorChanged(editor)
        b.m.askLeaveItemEditor(bank, editor)
        assertTrue(b.rows().any { it is IphoneRow.Ask && it.over }, "the bed: the question stands over the editor")
        assertEquals(lostAtRest, b.lines(), "the bed: the line stands there too")
        b.now += 5_000
        b.m.keepItemEditor(bank, editor)
        assertTrue(b.rows().none { it is IphoneRow.Ask }, "the bed: the question is closed")
        b.close(after = 200)
        assertEquals(lostAtRest, b.lines(), "a touch 200 ms after the question closed leaves it")
        b.close(after = 800)
        assertEquals(emptyList(), b.lines(), "its Close, a second after the question closed, puts it away")
        b.crashes.none()
    }

    /** The opposite: rows read again on the same page never put off the Close. */
    @Test
    fun rowsReadAgainOnTheSamePageDoNotBeginItAgain() = EditorDropRig.bounded {
        val w = EditorDropRig()
        w.withALine()
        val b = Phone(w.app)
        repeat(5) {
            assertEquals(lostAtRest, b.lines(), "the bed: the line stands")
            b.now += 200
        }
        b.close(after = 0)
        assertEquals(emptyList(), b.lines(), "its Close, a second after it was first drawn, puts it away")
        b.crashes.none()
    }
}
