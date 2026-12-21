package io.silencelen.andvari.app.trust

import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.core.app.InstanceCardState
import io.silencelen.andvari.core.app.fake.FakeScenes
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * After a followed move the account's lines ask for a new kit, above an item's editor (the account's lines stand on every
 * page). Its Make a new kit pressed there over a typed change asks the editor's own leave question first, the editor and
 * what was typed still drawn under it; Keep editing keeps both, and no kit page opens. Leave ends the editor, then the
 * press goes on.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK], qualifiers = "w360dp-h3000dp")
class KitOverEditorScreenTest {
    private val nameLabel = UiText.ph(Placeholder.ITEM_NAME).shown()
    private val save = UiText.ph(Placeholder.ITEM_SAVE).shown().trim()
    private val question = UiText.ph(Placeholder.ITEM_DISCARD_TITLE).shown().trim()
    private val leave = UiText.ph(Placeholder.ITEM_DISCARD).shown().trim()
    private val keepEditing = UiText.ph(Placeholder.ITEM_KEEP_EDITING).shown().trim()
    private val masterPassword = UiText.ph(Placeholder.PASSWORD_FIELD).shown()
    private val makeKit = UiText.ph(Placeholder.KIT_AFTER_MOVE_MAKE).shown().trim()

    private val drawn = mutableListOf<EditorUnderShell>()

    @After
    fun closeTheWindows() = drawn.forEach { it.close() }

    /** The account's server signed a move, and this phone followed it: a new kit is asked for. */
    private fun kitAskedAfterAMove(): EditorUnderShell = EditorUnderShell { api, m ->
        api.script.storeBuild = false
        api.script.cardMoved("https://vault.newhome.example")
        val moved = assertIs<InstanceCardState.Moved>(assertNotNull(api.snapshot.instance, "rig: the session's server").card, "rig: the move is on show")
        m.run({ instance.followMove(moved) })
    }.also { drawn += it }

    /** The kit is asked for above the open editor, a Name is typed into the editor, and the master password into the card. */
    private fun typedUnderTheKitCard(): EditorUnderShell {
        val s = kitAskedAfterAMove()
        assertNotNull(s.api.snapshot.account?.kitAfterMove, "rig: a new kit is asked for")
        assertNull(s.api.snapshot.account?.kit, "rig: no kit page yet")
        assertTrue(s.shows(save), "rig: the editor is open: ${s.lines()}")
        assertTrue(s.shows(makeKit), "rig: the card's Make a new kit is drawn above the editor: ${s.lines()}")
        assertTrue(s.type(nameLabel, "Bank of Rowan"), "rig: the Name is typed into")
        assertTrue(s.type(masterPassword, FakeScenes.PASSWORD), "rig: the master password is typed into the card")
        return s
    }

    @Test
    fun makeANewKitOverATypedChangeAsksFirstAndKeepEditingKeepsTheWork() {
        val s = typedUnderTheKitCard()

        assertTrue(s.press(makeKit), "Make a new kit takes the press")
        assertTrue(s.shows(question) && s.shows(leave), "the editor's own leave question comes first: ${s.lines()}")
        assertEquals(1, s.lines().count { it == question }, "asked once: ${s.lines()}")
        assertNull(s.api.snapshot.account?.kit, "no kit page while it is asked")
        assertTrue(s.shows(save), "the editor is still drawn under the question: ${s.lines()}")
        assertEquals("Bank of Rowan", s.typedIn(nameLabel), "and what was typed in it")

        assertTrue(s.press(keepEditing), "the question offers Keep editing")
        assertFalse(s.shows(question), "Keep editing closes the question: ${s.lines()}")
        s.act { }
        assertNull(s.api.snapshot.account?.kit, "Keep editing: no kit page")
        assertTrue(s.shows(save), "the editor stays: ${s.lines()}")
        assertEquals("Bank of Rowan", s.typedIn(nameLabel), "the typed Name stays")

        // Frames are drawn after Keep editing: a Name typed now shows in the editor. Only then are the absences read.
        assertTrue(s.type(nameLabel, "Bank of Rowan, kept"), "the editor takes typing after Keep editing")
        assertEquals("Bank of Rowan, kept", s.typedIn(nameLabel), "what is typed after Keep editing is drawn")
        s.act { }
        // The press did not run: a kit made ends the card's ask (makeKit), so the card and its Make a new kit still stand.
        assertNotNull(s.api.snapshot.account?.kitAfterMove, "Keep editing: a new kit is still asked for")
        assertTrue(s.shows(makeKit), "the card's Make a new kit still stands above the editor: ${s.lines()}")
        assertNull(s.api.snapshot.account?.kit, "nor a kit page at a later snapshot")
        assertFalse(s.shows(question), "nor is it asked again: ${s.lines()}")
    }

    @Test
    fun leaveEndsTheEditorThenTheKitIsMade() {
        val s = typedUnderTheKitCard()
        assertTrue(s.press(makeKit), "Make a new kit takes the press")
        assertTrue(s.press(leave), "the question offers Leave")
        s.act { }
        // The held press ran: only makeKit makes the kit's page, and a kit made ends the card's ask.
        assertNotNull(s.api.snapshot.account?.kit, "Leave: the kit is made, its page on show")
        assertNull(s.api.snapshot.account?.kitAfterMove, "Leave: a new kit is no longer asked for")
        assertFalse(s.shows(makeKit), "the card is gone with the ask: ${s.lines()}")
        assertFalse(s.shows(question), "the question is gone: ${s.lines()}")
        assertFalse(s.shows(save), "the editor ended: ${s.lines()}")
        assertNull(s.typedIn(nameLabel), "and what was typed in it with it: ${s.lines()}")
    }
}
