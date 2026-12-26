package io.silencelen.andvari.app.trust

import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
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
 * A page with no bar of its own drawn over an open item editor (the deleted vaults, or an item's history standing alone:
 * both are drawn over the editor, and neither has a page of the vault's own) leaves the vault's own top bar standing,
 * with its Settings and Sharing. This pins that state as built, set here directly. Pressed there, each leaves the vault
 * page, and with it the editor: one holding typing keeps it, or asks its leave question first. Keep editing keeps the
 * typing and the editor's files and stays on the vault; Leave ends the editor and opens the page.
 * With no editor, or an editor that holds no work, Settings and Sharing open at once, as before.
 *
 * The new item's editor is opened through the screen images' seam ([FirstVaultView], a new login) as the vault's page is
 * first drawn, not by pressing Add, then Login: opening the editor through the seam is fine, because the Add menu is not
 * what these tests prove. The seam applies once, as the vault's page enters the composition, and no test that opens the
 * editor through it returns to the vault's page after leaving it. The test with no editor does not provide the seam.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK], qualifiers = "w360dp-h3000dp")
class BarPageOverEditorTest {
    private val settingsWord = UiText.ph(Placeholder.SETTINGS).shown().trim()
    private val sharingWord = UiText.ph(Placeholder.SHARING).shown().trim()
    private val twoStepTitle = UiText.ph(Placeholder.TWO_STEP_TITLE).shown().trim()
    private val add = UiText.ph(Placeholder.ITEM_ADD).shown().trim()
    private val nameLabel = UiText.ph(Placeholder.ITEM_NAME).shown()
    private val save = UiText.ph(Placeholder.ITEM_SAVE).shown().trim()
    private val question = UiText.ph(Placeholder.ITEM_DISCARD_TITLE).shown().trim()
    private val leave = UiText.ph(Placeholder.ITEM_DISCARD).shown().trim()
    private val keepEditing = UiText.ph(Placeholder.ITEM_KEEP_EDITING).shown().trim()
    private val historyBack = UiText.ph(Placeholder.ITEM_BACK).shown().trim()
    private val typed = "Rowan's new login"
    private val fileName = "lease.txt"

    private val drawn = mutableListOf<PageMoveShell>()

    @After
    fun closeTheWindows() = drawn.forEach { it.close() }

    /** The vault's page, opened on a new item's editor when [newItemEditor], else on its list. */
    private fun onTheVault(newItemEditor: Boolean): PageMoveShell = PageMoveShell(null, twoStepOpen = false, newItemEditor = newItemEditor).also { s ->
        drawn += s
        if (newItemEditor) {
            // The editor is drawn in place of the list, with its own page bar in place of the vault's top bar: that bar,
            // with Settings and Sharing, is checked once the history stands over the editor.
            assertTrue(s.shows(save), "the bed: the vault's page is drawn with the new item's editor open: ${s.lines()}")
        } else {
            assertTrue(s.shows(add), "the bed: the vault's list is drawn: ${s.lines()}")
            assertTrue(s.showsDescribed(settingsWord) && s.showsDescribed(sharingWord), "the bed: the vault's top bar offers Settings and Sharing")
        }
        assertFalse(s.shows(twoStepTitle) || s.shows(sharingWord), "the bed: neither Settings nor Sharing is drawn yet: ${s.lines()}")
    }

    /**
     * The new item's editor (a login), typed into when [typing], with a file added when [file]; then the history of
     * another item answers and stands alone over it, with the vault's top bar.
     */
    private fun editorUnderALoneHistory(s: PageMoveShell, typing: Boolean, file: Boolean = false) {
        // Opened through the seam as the vault's page was drawn, not by pressing Add, then Login: the Add menu is not what
        // these tests prove.
        assertTrue(s.newItemEditor, "the bed: the shell opened the vault's page on a new item's editor")
        assertTrue(s.shows(save), "the bed: the new item's editor is drawn: ${s.lines()}")
        if (typing) {
            assertTrue(s.type(nameLabel, typed), "the bed: the editor's Name is typed into")
            assertEquals(typed, s.typedIn(nameLabel), "the bed: the editor is drawn with what was typed")
        }
        if (file) {
            s.act { runBlocking { s.content.addAttachment(fileName, "the lease".encodeToByteArray()) } }
            assertEquals(listOf(fileName), s.addedFiles(), "the bed: a file is added in the editor")
        }
        s.act { runBlocking { s.content.openItemHistory(s.bank) } }
        assertNotNull(s.content.state.history, "the bed: Bank's history stands")
        assertFalse(s.shows(save), "the bed: the history is drawn over the editor: ${s.lines()}")
        assertTrue(s.showsDescribed(settingsWord) && s.showsDescribed(sharingWord), "the bed: the vault's top bar is drawn over the editor, with Settings and Sharing")
        assertFalse(s.shows(question), "the bed: no question yet: ${s.lines()}")
    }

    private fun PageMoveShell.addedFiles(): List<String>? = content.state.attachmentDraft?.added?.map { it.name }

    /** The editor's leave question is drawn, or the typing still stands: the history closed, the editor is drawn holding it. */
    private fun typingStandsOrAsked(s: PageMoveShell, pressed: String) {
        val drawnNow = s.lines()
        val asked = s.shows(question) && s.shows(leave)
        val kept = !asked && s.press(historyBack) && s.shows(save) && s.typedIn(nameLabel) == typed
        assertTrue(
            asked || kept,
            "$pressed pressed over an editor holding typing keeps the typing, or asks the editor's leave question first; " +
                "drawn instead (Settings on show: ${twoStepTitle in drawnNow}, Sharing on show: ${sharingWord in drawnNow}): $drawnNow",
        )
    }

    @Test
    fun settingsFromTheBarOverAnEditorHoldingTypingKeepsItOrAsksFirst() {
        val s = onTheVault(newItemEditor = true)
        editorUnderALoneHistory(s, typing = true)
        assertTrue(s.pressDescribed(settingsWord), "the bed: the bar's Settings takes the press")
        typingStandsOrAsked(s, "Settings")
    }

    @Test
    fun sharingFromTheBarOverAnEditorHoldingTypingKeepsItOrAsksFirst() {
        val s = onTheVault(newItemEditor = true)
        editorUnderALoneHistory(s, typing = true)
        assertTrue(s.pressDescribed(sharingWord), "the bed: the bar's Sharing takes the press")
        typingStandsOrAsked(s, "Sharing")
    }

    @Test
    fun keepEditingKeepsTheTypingAndTheFilesAndStaysOnTheVault() {
        val s = onTheVault(newItemEditor = true)
        editorUnderALoneHistory(s, typing = true, file = true)
        assertTrue(s.pressDescribed(settingsWord), "the bed: the bar's Settings takes the press")

        assertTrue(s.shows(question) && s.shows(leave), "the editor's leave question is drawn: ${s.lines()}")
        assertTrue(s.press(keepEditing), "the question offers Keep editing")
        assertFalse(s.shows(question), "Keep editing closes the question: ${s.lines()}")
        assertFalse(s.shows(twoStepTitle), "Settings is not opened: ${s.lines()}")
        assertEquals(listOf(fileName), s.addedFiles(), "the editor's file stays")
        assertTrue(s.press(historyBack), "the history's Back takes the press")
        assertTrue(s.shows(save), "the editor is drawn again: ${s.lines()}")
        assertEquals(typed, s.typedIn(nameLabel), "with what was typed")
    }

    @Test
    fun leaveEndsTheEditorAndOpensSharing() {
        val s = onTheVault(newItemEditor = true)
        editorUnderALoneHistory(s, typing = true, file = true)
        assertTrue(s.pressDescribed(sharingWord), "the bed: the bar's Sharing takes the press")

        assertTrue(s.shows(question) && s.shows(leave), "the editor's leave question is drawn: ${s.lines()}")
        assertTrue(s.press(leave), "the question offers Leave")
        s.act { }
        assertTrue(s.shows(sharingWord), "Leave: Sharing is drawn: ${s.lines()}")
        assertFalse(s.shows(question), "the question is gone: ${s.lines()}")
        assertNull(s.m.leaveAsked.value, "nothing waits behind the question any more")
        assertNull(s.content.state.attachmentDraft, "the editor ended: its files were given up")
    }

    @Test
    fun withNoEditorSettingsAndSharingOpenAtOnce() {
        val s = onTheVault(newItemEditor = false)
        assertTrue(s.pressDescribed(settingsWord), "the bed: the bar's Settings takes the press")
        assertTrue(s.shows(twoStepTitle), "Settings opens at once: ${s.lines()}")
        s.back()
        assertTrue(s.shows(add), "the bed: Back returned to the vault's list: ${s.lines()}")
        assertTrue(s.pressDescribed(sharingWord), "the bed: the bar's Sharing takes the press")
        assertTrue(s.shows(sharingWord), "Sharing opens at once: ${s.lines()}")
        assertFalse(s.shows(question), "with no question: ${s.lines()}")
    }

    @Test
    fun overAnEditorHoldingNoWorkSettingsOpensAtOnce() {
        val s = onTheVault(newItemEditor = true)
        editorUnderALoneHistory(s, typing = false)
        assertTrue(s.pressDescribed(settingsWord), "the bed: the bar's Settings takes the press")
        assertTrue(s.shows(twoStepTitle), "nothing to lose: Settings opens at once: ${s.lines()}")
        assertFalse(s.shows(question), "with no question: ${s.lines()}")
    }
}
