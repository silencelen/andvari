package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.LockCutKind
import io.silencelen.andvari.core.app.fake.FakeDesktopAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.client.CardData
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A secret set in an item opens in its editor kept: eight dots over an empty field. Typed over and emptied again, the
 * field is as empty as when it opened, but it is no longer kept, and a save would remove the secret. That is work not
 * saved like any other: the window's close asks the editor's leave question first, and a lock that closes the editor is
 * said at the next unlock. A field the item has no secret for, typed in and emptied again, is as it was, and so is a
 * secret only shown: the close goes on at once. Drawn in the kit's own window, the whole app over the shared code's
 * stand-in, through the nodes' own actions and the call the window's close and the menu's Quit make.
 */
class ClearedSecretIsWorkNotSavedTest {
    private fun w(p: Placeholder): String = UiText.ph(p).shown()
    private val edit = w(Placeholder.ITEM_EDIT_BUTTON)
    private val save = w(Placeholder.ITEM_SAVE)
    private val password = w(Placeholder.ITEM_PASSWORD)
    private val notes = w(Placeholder.ITEM_NOTES)
    private val codeKey = w(Placeholder.ITEM_TOTP)
    private val cardNumber = w(Placeholder.ITEM_CARD_NUMBER)
    private val cardCode = w(Placeholder.ITEM_CARD_CODE)
    private val leaveTitle = w(Placeholder.EDITOR_DISCARD_TITLE)
    private val keepEditing = w(Placeholder.EDITOR_KEEP_EDITING)

    private fun login() = ItemDoc(
        type = "login", name = "Bank of Rowan", notes = "n7-held-word",
        login = LoginData(username = "ana", password = "k7-held-word", totp = "otpauth://totp/x?secret=GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"),
    )

    private fun loginWithNoNotes() = ItemDoc(type = "login", name = "Bank of Rowan", login = LoginData(username = "ana", password = "k7-held-word"))

    private fun card() = ItemDoc(type = "card", name = "Card of Rowan", card = CardData(cardholderName = "Ana", number = "4242424242424242", securityCode = "7373"))

    private fun note() = ItemDoc(type = "note", name = "Note of Rowan", notes = "n7-held-word")

    /** The whole app drawn over an open vault that holds [doc]; [quits] counts the app's ends. */
    private inner class App(private val doc: ItemDoc) {
        val api: FakeDesktopAppApi = FakeScenes.desktopAt(FakeScene.VAULTS)
        val m: TrustModel
        val d: RestoreTestKit.Drawn
        var quits = 0

        init {
            assertNotNull(api.fakeContent, "bed: the vault is open").seed(FakeVaultContent.PERSONAL_VAULT_ID, doc)
            m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }).also { it.onSnapshot(api.snapshot) }
            m.quit = { quits++ }
            d = RestoreTestKit.Drawn { TrustApp(m, null, "log") }
        }

        /** The drawn lines once [text] is among them: redraws up to 20 times, then answers what is drawn. */
        fun showing(text: String): List<String> {
            var l = d.lines()
            var n = 0
            while (text !in l && n++ < 20) l = d.lines()
            return l
        }

        fun openTheEditor() {
            assertTrue(doc.name in showing(doc.name), "control: the item is listed: ${d.lines()}")
            assertTrue(d.press(doc.name), "its row opens it")
            assertTrue(edit in showing(edit), "control: Edit is drawn: ${d.lines()}")
            assertTrue(d.press(edit), "Edit takes the press")
            assertTrue(save in showing(save), "control: the editor is open: ${d.lines()}")
        }

        /** The field labelled [label] typed in and emptied again, as a person clears it. */
        fun clear(label: String) {
            assertTrue(d.type(label, "x"), "$label takes typing: ${d.lines()}")
            d.lines()
            assertTrue(d.type(label, ""), "$label is emptied again: ${d.lines()}")
            d.lines()
        }

        /** The kinds and names of what the next unlock says the lock cut short. */
        fun lockAndOpenAgain(): List<Pair<LockCutKind, String>> {
            api.lock()
            runBlocking { api.unlock(assertNotNull(api.snapshot.locked, "control: locked"), FakeScenes.PASSWORD) }
            return assertNotNull(api.fakeContent, "control: unlocked again").state.lockCut.map { it.kind to it.name }
        }

        /** The window's close goes on at once: nothing is asked and the app ends. */
        fun closesAtOnce(what: String) {
            m.askBeforeQuit()
            val held = m.leaveAsked.value != null
            val l = d.lines()
            assertTrue(quits == 1 && !held && leaveTitle !in l, "$what: expected the app ended at once with no question; instead: app ended $quits time(s), close held $held; drawn $l")
        }

        /** The window's close is held for the editor's leave question, and Keep editing keeps the editor. */
        fun closeIsAskedFirst(what: String) {
            m.askBeforeQuit()
            val held = m.leaveAsked.value != null
            assertTrue(quits == 0 && held, "$what: expected the close held for the leave question and the app not ended; instead: app ended $quits time(s), close held $held")
            val l = showing(leaveTitle)
            assertTrue(leaveTitle in l && keepEditing in l && save in l, "$what: the leave question is drawn over the editor: $l")
            assertTrue(d.pressLast(keepEditing), "Keep editing takes the press")
            val after = d.lines()
            assertTrue(quits == 0 && leaveTitle !in after && save in after, "Keep editing: the app not ended, the question gone, the editor open: app ended $quits time(s); drawn $after")
        }
    }

    private fun app(doc: ItemDoc, block: (App) -> Unit) {
        val a = App(doc)
        try {
            a.openTheEditor()
            block(a)
        } finally {
            a.d.close()
        }
    }

    @Test
    fun theWindowsCloseAsksFirstOverAPasswordClearedInItsEditor() = app(login()) { a ->
        a.clear(password)
        a.closeIsAskedFirst("the password cleared")
    }

    @Test
    fun aLockOverAnySecretClearedInItsEditorIsSaidAtTheNextUnlock() {
        val secrets = listOf(login() to password, login() to notes, login() to codeKey, card() to cardNumber, card() to cardCode, note() to notes)
        for ((doc, field) in secrets) app(doc) { a ->
            a.clear(field)
            assertEquals(listOf(LockCutKind.EDIT to doc.name), a.lockAndOpenAgain(), "a ${doc.type}, $field cleared: the next unlock says that the edit was not kept")
        }
    }

    @Test
    fun aFieldTheItemHasNoSecretForTypedInAndEmptiedAgainIsNoWork() = app(loginWithNoNotes()) { a ->
        a.clear(notes)
        a.closesAtOnce("empty notes typed in and emptied again")
    }

    @Test
    fun aPasswordOnlyShownIsNoWorkAndClearedAfterThatItIs() {
        fun App.show() {
            assertTrue(d.pressNamed(eyeButtonName(false, UiText.ph(Placeholder.ITEM_PASSWORD)).shown()), "the kept password's Show takes the press: ${d.lines()}")
            assertNotNull(api.snapshot.ask, "control: the ask is on show")
            api.answerAskWithPassword(FakeScenes.PASSWORD.toCharArray())
            assertTrue("k7-held-word" in showing("k7-held-word"), "control: the password fills its field after the yes: ${d.lines()}")
        }
        app(login()) { a ->
            a.show()
            a.closesAtOnce("the password only shown")
        }
        app(login()) { a ->
            a.show()
            assertTrue(a.d.type(password, ""), "the shown password is cleared")
            a.d.lines()
            a.closeIsAskedFirst("the shown password cleared")
        }
    }
}
