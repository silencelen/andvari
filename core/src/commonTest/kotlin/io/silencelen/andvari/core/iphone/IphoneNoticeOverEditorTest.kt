package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountPrompt
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A press drawn above an item's editor, or a new item's editor, on the iPhone, whose page would stand in the editor's
 * place: Compare codes on a contact's changed key, and Finish on an unfinished move. Over an editor that holds a change,
 * the press does not open its page; the editor's own leave question stands, and Leave then opens the page.
 */
class IphoneNoticeOverEditorTest {
    private class Bed {
        val api: FakeAppApi = fake(FakeScene.VAULTS)
        val m: IphoneTrustModel = model(api)
        val bank: String

        init {
            // These cases are of the presses and the editor, not of the ask: it is off.
            api.askOff()
            assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: the vault is open")
            val f = assertNotNull(api.fakeContent, "the bed: the vault's content")
            bank = f.seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Bank", "rowan-k", "k7-held-word", "")
            m.onSnapshot(api.snapshot)
        }

        /** A contact's changed key: its prompt, as the snapshot holds it now. */
        fun keyChanged(): AccountPrompt.KeyChanged {
            assertNotNull(api.session, "the bed: a session").account.addContact("Kim", compared = false).keyChangeWaiting = true
            api.publish()
            m.onSnapshot(api.snapshot)
            return assertNotNull(api.snapshot.account?.prompts?.filterIsInstance<AccountPrompt.KeyChanged>()?.singleOrNull(), "the bed: one changed key")
        }

        /** A move of the shared vault stopped part-way: the number of its offer to finish. */
        fun moveUnfinished(): Long {
            assertNotNull(api.session, "the bed: a session").account.vaults.first().moveUnfinishedInto = "Elsewhere"
            api.publish()
            m.onSnapshot(api.snapshot)
            val move = assertNotNull(api.snapshot.account?.unfinishedMoves?.singleOrNull(), "the bed: one unfinished move")
            return m.unfinishedMoveNumber(move)
        }

        /** The editor standing now; null for none. */
        fun editor(): IphoneTrustModel.ItemEditor? = m.itemOnShow.value?.editor

        /** Bank's page and its editor, opened, with a change: the editor's number. */
        fun editWithAChange(): Long {
            m.openItem(bank)
            assertEquals(bank, m.itemOnShow.value?.itemId, "the bed: Bank's page")
            m.openItemEditor(bank)
            val n = assertNotNull(editor(), "the bed: Bank's editor stands").number
            m.editorChanged(n)
            return n
        }

        /** A new login's editor, opened, with a change: its number. */
        fun addWithAChange(): Long {
            m.openAddingItem("login")
            val n = assertNotNull(m.addingItem, "the bed: the new item's editor stands").number
            m.editorChanged(n)
            return n
        }

        fun seen(times: Int = 1) = repeat(times) { m.onSnapshot(api.snapshot) }
    }

    @Test
    fun compareCodesOverAnItemsEditorWithAChangeWaitsBehindItsQuestion() {
        val b = Bed()
        val p = b.keyChanged()
        val n = b.editWithAChange()
        b.m.openCompareForNewKeyAnswering(p) {}
        b.seen(2)
        val e = assertNotNull(b.editor(), "the editor stands, with its change")
        assertEquals(n, e.number, "the same editor")
        assertTrue(e.leaveAsked, "the editor's own leave question stands, the comparison waiting behind it")
        assertNull(b.api.snapshot.account?.comparing, "no comparison's page over the editor")
        // Leave: the editor goes, and the comparison the press asked for opens then.
        b.m.leaveItemEditor(b.bank, n)
        assertNull(b.editor(), "the editor went")
        assertEquals(p.userId, b.api.snapshot.account?.comparing?.userId, "the comparison of the changed key is on show after Leave")
    }

    @Test
    fun finishOverAnItemsEditorWithAChangeWaitsBehindItsQuestion() {
        val b = Bed()
        val move = b.moveUnfinished()
        val n = b.editWithAChange()
        b.m.finishUnfinishedMoveAnswering(move) {}
        b.seen(2)
        val e = assertNotNull(b.editor(), "the editor stands, with its change")
        assertEquals(n, e.number, "the same editor")
        assertTrue(e.leaveAsked, "the editor's own leave question stands, the move waiting behind it")
        assertNull(b.api.snapshot.account?.moving, "no move's page over the editor")
        b.m.leaveItemEditor(b.bank, n)
        assertNull(b.editor(), "the editor went")
        assertNotNull(b.api.snapshot.account?.moving, "the move's page is on show after Leave")
    }

    @Test
    fun compareCodesOverANewItemsEditorWithAChangeWaitsBehindItsQuestion() {
        val b = Bed()
        val p = b.keyChanged()
        val n = b.addWithAChange()
        b.m.openCompareForNewKeyAnswering(p) {}
        b.seen(2)
        val e = assertNotNull(b.m.addingItem, "the new item's editor stands, with its change")
        assertEquals(n, e.number, "the same editor")
        assertTrue(e.leaveAsked, "its leave question stands, the comparison waiting behind it")
        assertNull(b.api.snapshot.account?.comparing, "no comparison's page over the new item's editor")
        b.m.leaveAddingItem(n)
        assertNull(b.m.addingItem, "the new item's editor went")
        assertNotNull(b.api.snapshot.account?.comparing, "the comparison's page is on show after Leave")
    }

    @Test
    fun finishOverANewItemsEditorWithAChangeWaitsBehindItsQuestion() {
        val b = Bed()
        val move = b.moveUnfinished()
        val n = b.addWithAChange()
        b.m.finishUnfinishedMoveAnswering(move) {}
        b.seen(2)
        val e = assertNotNull(b.m.addingItem, "the new item's editor stands, with its change")
        assertEquals(n, e.number, "the same editor")
        assertTrue(e.leaveAsked, "its leave question stands, the move waiting behind it")
        assertNull(b.api.snapshot.account?.moving, "no move's page over the new item's editor")
        b.m.leaveAddingItem(n)
        assertNull(b.m.addingItem, "the new item's editor went")
        assertNotNull(b.api.snapshot.account?.moving, "the move's page is on show after Leave")
    }
}
