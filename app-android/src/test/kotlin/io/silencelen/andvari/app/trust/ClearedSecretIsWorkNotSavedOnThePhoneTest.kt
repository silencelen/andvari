package io.silencelen.andvari.app.trust

import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.ServerKind
import io.silencelen.andvari.core.app.content.LockCutKind
import io.silencelen.andvari.core.app.fake.FakeScenes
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
 * A secret set in an item opens in its editor kept: eight dots over an empty field. Typed over and emptied again, the
 * field is as empty as when it opened, but it is no longer kept, and a save would remove the secret. That is work not
 * saved like any other: a link opened from another app asks the editor's leave question first, and a lock that closes the
 * editor is said at the next unlock. A field the item has no secret for, typed in and emptied again, is as it was: the
 * link opens at once. Drawn in a phone's activity, the signed-in shell over the shared code's stand-in.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK], qualifiers = "w360dp-h3000dp")
class ClearedSecretIsWorkNotSavedOnThePhoneTest {
    private fun w(p: Placeholder): String = UiText.ph(p).shown()
    private val save = w(Placeholder.ITEM_SAVE).trim()
    private val password = w(Placeholder.ITEM_PASSWORD)
    private val notes = w(Placeholder.ITEM_NOTES)
    private val codeKey = w(Placeholder.ITEM_TOTP)
    private val question = w(Placeholder.ITEM_DISCARD_TITLE).trim()
    private val leave = w(Placeholder.ITEM_DISCARD).trim()
    private val keepEditing = w(Placeholder.ITEM_KEEP_EDITING).trim()

    private val drawn = mutableListOf<EditorUnderShell>()

    @After
    fun closeTheWindows() = drawn.forEach { it.close() }

    /** The shell with the editor of a login open that holds a password, and notes and a code key too where [every] is set. */
    private fun editor(every: Boolean): EditorUnderShell = EditorUnderShell { api, _ ->
        if (every) {
            val fake = assertNotNull(api.fakeContent, "rig: the vault is open")
            val id = fake.state.items.single { it.name == "Bank" }.itemId
            val filled = LoginInput("Bank", "rowan-k", "k7-held-word", emptyList(), "n7-held-word", "otpauth://totp/x?secret=GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ", false)
            assertEquals(ActionResult.Ok, runBlocking { fake.saveLogin(id, filled, null) }, "rig: the login holds all three")
        }
    }.also {
        drawn += it
        assertTrue(it.shows(save), "rig: the editor is open: ${it.lines()}")
    }

    /** The field labelled [label] typed in and emptied again, as a person clears it; [kept] says whether it opened kept. */
    private fun EditorUnderShell.clear(label: String, kept: Boolean) {
        assertEquals(if (kept) MASK else "", typedIn(label), "rig: how $label opens")
        assertTrue(type(label, "x"), "$label takes typing: ${lines()}")
        assertTrue(type(label, ""), "$label is emptied again: ${lines()}")
        assertEquals("", typedIn(label), "$label is drawn empty")
    }

    private fun EditorUnderShell.openALink() =
        act { m.openLink(api.script.connectInvite(api.script.addServer("https://vault.friends.example", "Friends", ServerKind.PRIVATE_SERVER), "Cy")) }

    @Test
    fun aLinkAsksFirstOverAPasswordClearedInItsEditorAndKeepEditingKeepsIt() {
        val s = editor(every = false)
        s.clear(password, kept = true)
        s.openALink()
        assertTrue(s.shows(question) && s.shows(leave), "the editor's own leave question comes first: ${s.lines()}")
        assertNull(s.api.snapshot.account?.opened, "no link page while it is asked")
        assertTrue(s.press(keepEditing), "the question offers Keep editing")
        assertFalse(s.shows(question), "Keep editing closes the question: ${s.lines()}")
        assertTrue(s.shows(save), "the editor stays: ${s.lines()}")
        assertEquals("", s.typedIn(password), "and the password stays cleared in it")
        assertNull(s.api.snapshot.account?.opened, "no link page: the link was dropped")
    }

    @Test
    fun aLockOverAnySecretClearedInItsEditorIsSaidAtTheNextUnlock() {
        for (field in listOf(password, notes, codeKey)) {
            val s = editor(every = true)
            s.clear(field, kept = true)
            s.act { s.api.lock() }
            assertFalse(s.shows(save), "control: the lock took the editor away: ${s.lines()}")
            runBlocking { s.api.unlock(assertNotNull(s.api.snapshot.locked, "control: locked"), FakeScenes.PASSWORD) }
            val cut = assertNotNull(s.api.fakeContent, "control: unlocked again").state.lockCut
            assertEquals(listOf(LockCutKind.EDIT to "Bank"), cut.map { it.kind to it.name }, "$field cleared: the next unlock says that the edit was not kept")
        }
    }

    @Test
    fun aFieldTheItemHasNoSecretForTypedInAndEmptiedAgainIsNoWork() {
        val s = editor(every = false)
        s.clear(notes, kept = false)
        s.openALink()
        assertFalse(s.shows(question), "nothing is asked: ${s.lines()}")
        assertNotNull(s.api.snapshot.account?.opened, "the link's page is on show at once")
    }
}
