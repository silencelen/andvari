package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.InstanceCardState
import io.silencelen.andvari.core.app.InstanceSnapshot
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The roads that end the session from inside the open vault, on the iPhone: none can be taken while an item's editor
 * stands, so nothing typed there is lost by one of them without its own leave question. Settings (and with it its
 * sign-out and the account's deletion) opens only from the vault's list; the server card's "Forget this server" is drawn
 * off while an editor stands. Each road is shown to be there without an editor first, so that its absence over one is
 * the editor's doing.
 */
class IphoneSignOutRoadsOverEditorTest {
    private class Bed(forked: Boolean = false) {
        val api: FakeAppApi = fake(FakeScene.VAULTS)
        val m: IphoneTrustModel = model(api)
        val bank: String

        init {
            // These cases are of the roads and the editor, not of the ask: it is off.
            api.askOff()
            assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: the vault is open")
            val f = assertNotNull(api.fakeContent, "the bed: the vault's content")
            bank = f.seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Bank", "rowan-k", "k7-held-word", "")
            m.onSnapshot(api.snapshot)
            if (forked) fork()
        }

        /** The editor standing on an item's page now; null for none. */
        fun editor(): IphoneTrustModel.ItemEditor? = m.itemOnShow.value?.editor

        /** Bank's page, with no editor. */
        fun page() {
            m.openItem(bank)
            assertEquals(bank, m.itemOnShow.value?.itemId, "the bed: Bank's page")
        }

        /** Bank's page and its editor, opened and changed: the editor's number. */
        fun editWithChange(): Long {
            page()
            m.openItemEditor(bank)
            val n = assertNotNull(editor(), "the bed: Bank's editor stands").number
            m.editorChanged(n)
            return n
        }

        /** A new item's editor, opened from the list. */
        fun adding() {
            m.openAddingItem("note")
            assertNotNull(m.addingItem, "the bed: the new item's editor stands")
        }

        /** The server this phone is signed in to stops at a fork: its card offers "Forget this server". */
        fun fork() {
            api.script.cardForked()
            m.onSnapshot(api.snapshot)
        }

        /** The server's card on show, stopped. */
        fun stoppedCard(): InstanceSnapshot {
            val instance = assertNotNull(api.snapshot.instance, "the bed: the server's card")
            assertIs<InstanceCardState.Stopped>(instance.card, "the bed: the card is stopped")
            return instance
        }
    }

    @Test
    fun settingsAndTheSignOutInItOpenOnlyFromTheListNeverOverAnEditor() {
        // Without an editor, from the list: Settings opens.
        val list = Bed()
        list.m.openSettings()
        assertTrue(list.m.settingsHeld, "on the list, Settings opens")

        // Over an item's editor that holds a change: nothing opens, and the editor stands with its change.
        val editing = Bed()
        val n = editing.editWithChange()
        editing.m.openSettings()
        assertFalse(editing.m.settingsHeld, "Settings does not open over an editor that holds a change")
        assertEquals(n, assertNotNull(editing.editor(), "the editor still stands").number, "the same editor")
        assertEquals(AppPhase.UNLOCKED, editing.api.snapshot.phase, "still signed in")

        // Over a new item's editor: nothing opens either.
        val adding = Bed()
        adding.adding()
        adding.m.openSettings()
        assertFalse(adding.m.settingsHeld, "Settings does not open over a new item's editor")
        assertNotNull(adding.m.addingItem, "the new item's editor still stands")
    }

    @Test
    fun forgetThisServerOnTheCardIsDrawnOffWhileAnEditorStands() {
        // Without an editor, on Bank's page and on the list: the stopped card's "Forget this server" opens its question.
        val onPage = Bed()
        onPage.page()
        onPage.fork()
        val pageCard = onPage.stoppedCard()
        assertTrue(onPage.m.forgetServerOpens(pageCard), "on an item's page with no editor, the card's forget is there")
        onPage.m.askToForgetServer(pageCard)
        assertNotNull(onPage.m.forgetServerAsked.value, "and its question opens")
        val onList = Bed(forked = true)
        assertTrue(onList.m.forgetServerOpens(onList.stoppedCard()), "on the list, the card's forget is there")

        // Bank's editor with a change, then the card stops: its forget is drawn off, and a press opens nothing.
        val editing = Bed()
        val n = editing.editWithChange()
        editing.fork()
        val editingCard = editing.stoppedCard()
        assertEquals(n, assertNotNull(editing.editor(), "the bed: the editor still stands").number, "the bed: the same editor")
        assertFalse(editing.m.forgetServerOpens(editingCard), "the card's forget is drawn off over an editor")
        editing.m.askToForgetServer(editingCard)
        assertNull(editing.m.forgetServerAsked.value, "no question opens over the editor")
        assertEquals(AppPhase.UNLOCKED, editing.api.snapshot.phase, "nothing is forgotten")

        // A new item's editor: the same.
        val adding = Bed()
        adding.adding()
        adding.fork()
        val addingCard = adding.stoppedCard()
        assertNotNull(adding.m.addingItem, "the bed: the new item's editor still stands")
        assertFalse(adding.m.forgetServerOpens(addingCard), "the card's forget is drawn off over a new item's editor")
        adding.m.askToForgetServer(addingCard)
        assertNull(adding.m.forgetServerAsked.value, "no question opens over the new item's editor")
    }
}
