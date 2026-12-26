package io.silencelen.andvari.app.trust

import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.core.app.AccountPrompt
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.PlainResult
import kotlinx.coroutines.runBlocking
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
 * A contact's new key is prompted above an item's editor (the account's lines stand on every page). Compare codes pressed
 * there over a typed change asks the editor's own leave question first, the editor and what was typed still drawn under
 * it; Keep editing keeps both, and no comparison opens. With vault health drawn over the editor (the editor not drawn, its
 * typing kept), the same question is asked over vault health, once, and stays one question as health closes. The Compare
 * codes of a vault shared with you, its sender's codes not compared, asks the same way. Leave opens the comparison's page.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK], qualifiers = "w360dp-h3000dp")
class CompareOverEditorScreenTest {
    private val nameLabel = UiText.ph(Placeholder.ITEM_NAME).shown()
    private val save = UiText.ph(Placeholder.ITEM_SAVE).shown().trim()
    private val question = UiText.ph(Placeholder.ITEM_DISCARD_TITLE).shown().trim()
    private val leave = UiText.ph(Placeholder.ITEM_DISCARD).shown().trim()
    private val keepEditing = UiText.ph(Placeholder.ITEM_KEEP_EDITING).shown().trim()
    private val compare = UiText.of(CopyKey.COMPARE_CODES).shown().trim()

    private val drawn = mutableListOf<EditorUnderShell>()

    @After
    fun closeTheWindows() = drawn.forEach { it.close() }

    /** Dana, a contact of this account, answers this account's connect link under a new key: the prompt stands. */
    private fun danaAnswersUnderANewKey(): EditorUnderShell = EditorUnderShell { api, m ->
        val dana = assertNotNull(api.script.unnamedDeviceAddsContact("Dana"), "rig: a contact")
        m.run({ links.createConnectLink(emptyList(), 60) })
        val link = assertNotNull(assertNotNull(api.snapshot.account).links).links.single()
        assertTrue(api.script.contactAnswersUnderNewKey(link, dana), "rig: the contact answers under a new key")
    }.also { drawn += it }

    /**
     * Eli, a contact made on another device of the account and confirmed here, whose codes were not compared, shares a
     * vault with this account: its prompt stands, with its own Compare codes.
     */
    private fun eliSharesAVault(): EditorUnderShell = EditorUnderShell { api, _ ->
        val eli = assertNotNull(api.script.otherDeviceAddsContact("Eli", "iPad"), "rig: a contact")
        eli.compared = false
        runBlocking { api.contacts.openContacts() }
        val row = assertNotNull(api.snapshot.account?.contacts, "rig: contacts open").contacts.first { it.label == "Eli" }
        api.contacts.closeContacts()
        assertEquals(PlainResult.DONE, runBlocking { api.contacts.confirmOnThisDevice(row) }, "rig: Eli confirmed here")
        assertNotNull(api.script.contactSharesVault(eli, "Holiday"), "rig: Eli shares a vault")
    }.also { drawn += it }

    /** After Leave: the comparison is open, and its page is drawn (its label, which [ComparePage] draws first). */
    private fun EditorUnderShell.comparisonDrawn() {
        val shown = assertNotNull(api.snapshot.account?.comparing, "Leave: the comparison opens")
        assertTrue(shows(shown.label), "the comparison's page is drawn: ${lines()}")
    }

    @Test
    fun compareCodesOverATypedChangeAsksFirstAndKeepEditingKeepsTheWork() {
        val s = danaAnswersUnderANewKey()
        assertNotNull(s.api.snapshot.account?.prompts?.filterIsInstance<AccountPrompt.KeyChanged>()?.singleOrNull(), "rig: the new key is prompted")
        assertTrue(s.shows(save), "rig: the editor is open: ${s.lines()}")
        assertTrue(s.shows(compare), "rig: the prompt's Compare codes is drawn above the editor: ${s.lines()}")
        assertTrue(s.type(nameLabel, "Bank of Rowan"), "rig: the Name is typed into")

        assertTrue(s.press(compare), "Compare codes takes the press")
        assertTrue(s.shows(question) && s.shows(leave), "the editor's own leave question comes first: ${s.lines()}")
        assertNull(s.api.snapshot.account?.comparing, "no comparison while it is asked")
        assertTrue(s.shows(save), "the editor is still drawn under the question: ${s.lines()}")
        assertEquals("Bank of Rowan", s.typedIn(nameLabel), "and what was typed in it")

        assertTrue(s.press(keepEditing), "the question offers Keep editing")
        assertFalse(s.shows(question), "Keep editing closes the question: ${s.lines()}")
        assertNull(s.api.snapshot.account?.comparing, "Keep editing: the press does nothing")
        assertTrue(s.shows(save), "the editor stays: ${s.lines()}")
        assertEquals("Bank of Rowan", s.typedIn(nameLabel), "the typed Name stays")
    }

    @Test
    fun compareCodesOfAVaultSharedWithYouOverATypedChangeAsksFirstAndLeaveOpensTheComparison() {
        val s = eliSharesAVault()
        val offered = assertNotNull(s.api.snapshot.account?.prompts?.filterIsInstance<AccountPrompt.IncomingVault>()?.singleOrNull(), "rig: the shared vault is prompted")
        assertFalse(offered.compared, "rig: Eli's codes were not compared, so the prompt offers Compare codes")
        assertTrue(s.api.snapshot.account?.prompts.orEmpty().none { it is AccountPrompt.KeyChanged }, "rig: no new key is prompted: the one Compare codes is the shared vault's")
        assertTrue(s.shows(save), "rig: the editor is open: ${s.lines()}")
        assertEquals(1, s.lines().count { it == compare }, "rig: the shared vault's Compare codes is drawn above the editor, once: ${s.lines()}")
        assertTrue(s.type(nameLabel, "Bank of Rowan"), "rig: the Name is typed into")

        assertTrue(s.press(compare), "Compare codes takes the press")
        assertTrue(s.shows(question) && s.shows(leave), "the editor's own leave question comes first: ${s.lines()}")
        assertNull(s.api.snapshot.account?.comparing, "no comparison while it is asked")
        assertTrue(s.shows(save), "the editor is still drawn under the question: ${s.lines()}")
        assertEquals("Bank of Rowan", s.typedIn(nameLabel), "and what was typed in it")

        assertTrue(s.press(keepEditing), "the question offers Keep editing")
        assertFalse(s.shows(question), "Keep editing closes the question: ${s.lines()}")
        // Frames are drawn after Keep editing: a Name typed now shows in the editor. Only then are the absences read.
        assertTrue(s.type(nameLabel, "Bank of Rowan, kept"), "the editor takes typing after Keep editing")
        assertEquals("Bank of Rowan, kept", s.typedIn(nameLabel), "what is typed after Keep editing is drawn")
        s.act { }
        assertNull(s.api.snapshot.account?.comparing, "Keep editing: the press does nothing")
        assertFalse(s.shows(question), "nor is it asked again: ${s.lines()}")
        assertTrue(s.shows(compare), "the prompt's Compare codes still stands: ${s.lines()}")

        assertTrue(s.press(compare), "Compare codes, pressed again")
        assertTrue(s.shows(question) && s.shows(leave), "the question again: ${s.lines()}")
        assertTrue(s.press(leave), "the question offers Leave")
        s.act { }
        s.comparisonDrawn()
        assertFalse(s.shows(question), "the question is gone: ${s.lines()}")
        assertFalse(s.shows(save), "the editor ended: ${s.lines()}")
    }

    /** The prompt stands, the editor holds a typed Name, and vault health is drawn over the editor (the editor not drawn). */
    private fun typedThenHealthOver(): EditorUnderShell {
        val s = danaAnswersUnderANewKey()
        assertTrue(s.shows(save), "rig: the editor is open: ${s.lines()}")
        assertTrue(s.type(nameLabel, "Bank of Rowan"), "rig: the Name is typed into")
        s.act { assertNotNull(s.m.content.value, "rig: the content on show").openHealth() }
        assertNotNull(s.m.content.value?.states?.value?.health, "rig: vault health is open")
        assertNull(s.typedIn(nameLabel), "rig: the editor is not drawn under vault health: ${s.lines()}")
        assertTrue(s.shows(compare), "rig: the prompt's Compare codes is drawn above vault health: ${s.lines()}")
        return s
    }

    private fun EditorUnderShell.closeHealth() = act { assertNotNull(m.content.value, "rig: the content on show").closeHealth() }

    @Test
    fun compareCodesPressedOverVaultHealthDrawnOverTheEditorAsksFirstAndKeepEditingKeepsTheWork() {
        val s = typedThenHealthOver()

        assertTrue(s.press(compare), "Compare codes takes the press")
        assertTrue(s.shows(question) && s.shows(leave), "the editor's own leave question shows over vault health: ${s.lines()}")
        assertEquals(1, s.lines().count { it == question }, "asked once: ${s.lines()}")
        assertNull(s.api.snapshot.account?.comparing, "no comparison while it is asked")

        assertTrue(s.press(keepEditing), "the question offers Keep editing")
        assertFalse(s.shows(question), "Keep editing closes the question: ${s.lines()}")
        assertNull(s.api.snapshot.account?.comparing, "Keep editing: the press does nothing")
        s.closeHealth()
        assertNull(s.api.snapshot.account?.comparing, "nor once vault health closes")
        assertFalse(s.shows(question), "and nothing is asked then: ${s.lines()}")
        assertTrue(s.shows(save), "the editor is drawn again: ${s.lines()}")
        assertEquals("Bank of Rowan", s.typedIn(nameLabel), "with the typed Name")
    }

    @Test
    fun aPressHeldOverVaultHealthIsAskedOnceWhenHealthClosesAndLeaveOpensTheComparison() {
        val s = typedThenHealthOver()
        assertTrue(s.press(compare), "Compare codes takes the press")
        assertTrue(s.shows(question), "the question shows over vault health: ${s.lines()}")

        // Vault health closes under the question (not by the person): the editor, drawn again, asks it, and only it.
        s.closeHealth()
        assertEquals(1, s.lines().count { it == question }, "one question, never two: ${s.lines()}")
        assertTrue(s.shows(save), "the editor is drawn under it: ${s.lines()}")
        assertEquals("Bank of Rowan", s.typedIn(nameLabel), "with the typed Name")
        assertNull(s.api.snapshot.account?.comparing, "no comparison while it is asked")

        assertTrue(s.press(leave), "the question offers Leave")
        s.act { }
        s.comparisonDrawn()
        assertFalse(s.shows(question), "the question is gone: ${s.lines()}")
        assertFalse(s.shows(save), "the editor ended: ${s.lines()}")
    }

    @Test
    fun leaveOverVaultHealthEndsTheEditorAndOpensTheComparison() {
        val s = typedThenHealthOver()
        assertTrue(s.press(compare), "Compare codes takes the press")
        assertTrue(s.press(leave), "the question over vault health offers Leave")
        s.act { }
        s.comparisonDrawn()
        assertFalse(s.shows(question), "the question is gone: ${s.lines()}")
        assertFalse(s.shows(save), "the editor ended: ${s.lines()}")
    }
}
