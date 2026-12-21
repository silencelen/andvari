package io.silencelen.andvari.app.trust

import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.ServerKind
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A link opened from another app over an item's editor holding a typed change, as the phone draws it: the editor's own
 * leave question comes first, the editor and what was typed still drawn under it. Keep editing keeps both and drops the
 * link (no link page, and no question again at a later snapshot); a link opened again and answered with Leave ends the
 * editor and shows the link's page. The editor ended by its Save while a link is held drops the link too.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK], qualifiers = "w360dp-h3000dp")
class LinkOverEditorScreenTest {
    private val nameLabel = UiText.ph(Placeholder.ITEM_NAME).shown()
    private val save = UiText.ph(Placeholder.ITEM_SAVE).shown().trim()
    private val question = UiText.ph(Placeholder.ITEM_DISCARD_TITLE).shown().trim()
    private val leave = UiText.ph(Placeholder.ITEM_DISCARD).shown().trim()
    private val keepEditing = UiText.ph(Placeholder.ITEM_KEEP_EDITING).shown().trim()
    private val add = UiText.ph(Placeholder.ITEM_ADD).shown().trim()

    // The way out the link's page always draws last ([OpenedInviteView]): Done after a connection made, else Cancel.
    private val linkCancel = UiText.of(CopyKey.CANCEL).shown().trim()
    private val linkDone = UiText.ph(Placeholder.DONE).shown().trim()

    private val drawn = mutableListOf<EditorUnderShell>()

    @After
    fun closeTheWindows() = drawn.forEach { it.close() }

    private fun EditorUnderShell.link(origin: String, name: String): String =
        api.script.connectInvite(api.script.addServer(origin, name, ServerKind.PRIVATE_SERVER), "Cy")

    private fun EditorUnderShell.linkPageDrawn(): Boolean = shows(linkCancel) || shows(linkDone)

    @Test
    fun aLinkOverATypedChangeAsksFirstKeepEditingKeepsTheWorkAndLeaveOpensTheLink() {
        val s = EditorUnderShell().also { drawn += it }
        assertTrue(s.shows(save), "rig: the editor is open: ${s.lines()}")
        assertTrue(s.type(nameLabel, "Bank of Rowan"), "rig: the Name is typed into")

        s.act { s.m.openLink(s.link("https://vault.friends.example", "Friends")) }
        assertTrue(s.shows(question) && s.shows(leave), "the editor's own leave question comes first: ${s.lines()}")
        assertNull(s.api.snapshot.account?.opened, "no link page while it is asked")
        assertTrue(s.shows(save), "the editor is still drawn under the question: ${s.lines()}")
        assertEquals("Bank of Rowan", s.typedIn(nameLabel), "and what was typed in it")

        assertTrue(s.press(keepEditing), "the question offers Keep editing")
        assertFalse(s.shows(question), "Keep editing closes the question: ${s.lines()}")
        assertEquals("Bank of Rowan", s.typedIn(nameLabel), "the typed Name stays")
        assertNull(s.api.snapshot.account?.opened, "no link page: the link was dropped")
        s.act { }
        assertNull(s.api.snapshot.account?.opened, "nor at a later snapshot")
        assertTrue(s.shows(save), "the editor stays: ${s.lines()}")

        // Dropped, not only let go: typed into again (and drawn) and told at a later snapshot, the editor holds work, so a
        // link still waiting would be asked for again there.
        assertTrue(s.type(nameLabel, "Bank of Rowan, kept"), "the editor takes typing after Keep editing")
        assertEquals("Bank of Rowan, kept", s.typedIn(nameLabel), "what is typed after Keep editing is drawn")
        s.act { }
        assertFalse(s.shows(question), "the question does not come back: the link was dropped: ${s.lines()}")
        assertNull(s.api.snapshot.account?.opened, "and no link page")

        s.act { s.m.openLink(s.link("https://vault.others.example", "Others")) }
        assertTrue(s.shows(question) && s.shows(leave), "a link again: the question again: ${s.lines()}")
        assertFalse(s.linkPageDrawn(), "rig: the link page's way out is not drawn over the editor: ${s.lines()}")
        assertTrue(s.press(leave), "the question offers Leave")
        s.act { }
        assertNotNull(s.api.snapshot.account?.opened, "Leave: the link's page is on show")
        assertTrue(s.linkPageDrawn(), "the link's page is drawn, its way out last: ${s.lines()}")
        assertFalse(s.shows(save), "the editor ended: ${s.lines()}")
        assertFalse(s.shows(question), "the question is gone: ${s.lines()}")
    }

    @Test
    fun theEditorEndedByItsSaveWhileALinkIsHeldDropsTheLink() {
        val s = EditorUnderShell().also { drawn += it }
        assertTrue(s.shows(save), "rig: the editor is open: ${s.lines()}")
        assertFalse(s.shows(add), "rig: the vault's page is not drawn under the editor: ${s.lines()}")
        assertTrue(s.type(nameLabel, "Bank of Rowan"), "rig: the Name is typed into")

        s.act { s.m.openLink(s.link("https://vault.friends.example", "Friends")) }
        assertTrue(s.shows(question) && s.shows(leave), "the editor's own leave question comes first: ${s.lines()}")
        assertNull(s.api.snapshot.account?.opened, "no link page while it is asked")

        // The editor goes by its Save (pressed through its own action) while the link waits behind the question.
        assertTrue(s.press(save), "the editor's Save takes the press")
        s.act { }
        assertEquals("Bank of Rowan", s.m.content.value?.state?.items?.firstOrNull { it.itemId == s.bank }?.name, "Save ended the editor: the item holds the saved Name")
        assertTrue(s.shows(add), "the vault's page is drawn in the editor's place: ${s.lines()}")
        assertFalse(s.shows(save), "the editor is gone: ${s.lines()}")
        s.act { }
        assertFalse(s.shows(question), "the question went with the editor and does not come back: ${s.lines()}")
        assertNull(s.api.snapshot.account?.opened, "the held link was dropped: no link page")
        assertFalse(s.linkPageDrawn(), "nor its page drawn: ${s.lines()}")
    }
}
