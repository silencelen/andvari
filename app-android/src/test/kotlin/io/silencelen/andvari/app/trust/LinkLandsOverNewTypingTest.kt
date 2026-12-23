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
 * A link from another app taken while the open item's editor held no work, typed into while the link's call runs: the
 * link's page then replaces the editor, and the vault's notice says the typing was not kept, naming the item. A link that
 * came over typing asks the editor's own leave question first; its Leave ends the editor, and nothing is said.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK], qualifiers = "w360dp-h3000dp")
class LinkLandsOverNewTypingTest {
    private val nameLabel = UiText.ph(Placeholder.ITEM_NAME).shown()
    private val save = UiText.ph(Placeholder.ITEM_SAVE).shown().trim()
    private val question = UiText.ph(Placeholder.ITEM_DISCARD_TITLE).shown().trim()
    private val leave = UiText.ph(Placeholder.ITEM_DISCARD).shown().trim()

    // The line's words around the item's name, as the shared code says it for an existing item.
    private val lineHead = CopyKey.LINK_OPENED_EDIT.english.substringBefore("{0}")
    private val lineTail = CopyKey.LINK_OPENED_EDIT.english.substringAfter("{0}")

    private val drawn = mutableListOf<EditorUnderShell>()

    @After
    fun closeTheWindows() = drawn.forEach { it.close() }

    private fun EditorUnderShell.link(origin: String, name: String): String =
        api.script.connectInvite(api.script.addServer(origin, name, ServerKind.PRIVATE_SERVER), "Cy")

    /** The vault's notice (the content's own words) as it stands now; empty with none. */
    private fun EditorUnderShell.notice(): String = m.content.value?.states?.value?.notice.orEmpty()

    private fun EditorUnderShell.saysTheLink(): Boolean = notice().let { it.contains(lineHead) && it.contains(lineTail) }

    @Test
    fun typingDuringTheLinksCallIsSaidAsTheLinkLandsAndTheLeaveQuestionsLeaveSaysNothing() {
        // The link is taken over an editor that holds no work, and its call is held while the person types.
        val typed = EditorUnderShell().also { drawn += it }
        assertTrue(typed.shows(save), "the bed: the editor is open: ${typed.lines()}")
        val url = typed.link("https://vault.friends.example", "Friends")
        typed.api.script.holdNext()
        typed.act { typed.m.openLink(url) }
        assertTrue(typed.api.script.holding, "the bed: the link's call is running")
        assertFalse(typed.shows(question), "the bed: no leave question, the editor held nothing as the link came: ${typed.lines()}")
        assertTrue(typed.type(nameLabel, "Bank of Rowan"), "the bed: the Name is typed into while the call runs")
        assertEquals("Bank of Rowan", typed.typedIn(nameLabel), "the bed: and the typing is drawn")
        assertFalse(typed.saysTheLink(), "the bed: nothing is said before the link lands: ${typed.notice()}")

        typed.act { typed.api.script.releaseHold() }
        assertNotNull(typed.api.snapshot.account?.opened, "the bed: the link landed, its page is on show")
        assertFalse(typed.shows(save), "the bed: the link's page replaced the editor: ${typed.lines()}")
        assertTrue(typed.saysTheLink(), "the vault's notice says the typing was not kept as the link opened: '${typed.notice()}'")
        assertTrue(typed.notice().contains(lineHead + "Bank"), "named for the item the editor showed: '${typed.notice()}'")

        // Control: a link over typing asks first; Leave ends the editor as its own Leave does, then the link opens.
        val asked = EditorUnderShell().also { drawn += it }
        assertTrue(asked.type(nameLabel, "Bank of Rowan"), "the bed: the Name is typed into")
        asked.act { asked.m.openLink(asked.link("https://vault.others.example", "Others")) }
        assertTrue(asked.shows(question) && asked.shows(leave), "the bed: the editor's own leave question comes first: ${asked.lines()}")
        assertTrue(asked.press(leave), "the bed: the question offers Leave")
        asked.act { }
        assertNotNull(asked.api.snapshot.account?.opened, "the bed: Leave opened the link's page")
        assertNotNull(asked.m.content.value, "the bed: the vault's content stands under the link's page")
        assertFalse(asked.saysTheLink(), "the person's own Leave is not said as a loss: '${asked.notice()}'")
        assertNull(asked.notice().takeIf { it.contains(lineHead.trim()) }, "no link line at all after Leave: '${asked.notice()}'")
    }
}
