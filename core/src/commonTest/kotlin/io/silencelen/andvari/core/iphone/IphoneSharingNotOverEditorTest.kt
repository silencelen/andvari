package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Sharing, and so the Links page under it with its scan and its paste of an invite, never opens over an editor that holds
 * typing: not over an item's editor, not over a new item's editor ([IphoneTrustModel.openSharing] refuses while either
 * stands). With no editor it opens, so the refusals are of the editor and of nothing else in the bed.
 */
class IphoneSharingNotOverEditorTest {
    private class Bed {
        val crashes = Crashes()
        val api = fake(FakeScene.VAULTS)
        val m: IphoneTrustModel = model(api, crashes)
        val bank: String

        init {
            // These cases are of Sharing and the editor, not of the ask: it is off.
            api.askOff()
            assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: the vault is open")
            val f = assertNotNull(api.fakeContent, "the bed: the vault's content")
            bank = f.seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Bank", "rowan-k", "k7-held-word", "")
            m.onSnapshot(api.snapshot)
        }

        /** Bank's page and its editor, opened, with typing in it: the editor's number. */
        fun itemEditorTyped(): Long {
            m.openItem(bank)
            assertEquals(bank, m.itemOnShow.value?.itemId, "the bed: Bank's page")
            m.openItemEditor(bank)
            val n = assertNotNull(m.itemOnShow.value?.editor, "the bed: Bank's editor stands").number
            m.editorChanged(n)
            return n
        }

        /** A new login's editor, opened, with typing in it: the editor's number. */
        fun newItemEditorTyped(): Long {
            m.openAddingItem("login")
            val n = assertNotNull(m.addingItem, "the bed: the new item's editor stands").number
            m.editorChanged(n)
            return n
        }
    }

    /** The control: with no editor, the same bed opens Sharing. */
    @Test
    fun withNoEditorSharingOpens() {
        val b = Bed()
        assertNull(b.m.itemOnShow.value, "the bed: no item's page")
        assertNull(b.m.addingItem, "the bed: no new item's editor")
        b.m.openSharing()
        assertTrue(b.m.sharingHeld, "Sharing opens from the list")
        b.crashes.none()
    }

    /** Attack: Sharing opened over an item's editor holding typing, from where the Links page takes a scanned or pasted invite. */
    @Test
    fun sharingDoesNotOpenOverAnItemsEditorHoldingTyping() {
        val b = Bed()
        val n = b.itemEditorTyped()
        b.m.openSharing()
        // Red without the item's check in openSharing's guard (itemFlow.value != null): nothing else there refuses.
        assertFalse(b.m.sharingHeld, "no Sharing page over the item's editor")
        assertEquals(n, b.m.itemOnShow.value?.editor?.number, "the same editor stands, its typing with it")
        b.crashes.none()
    }

    /** Attack: Sharing opened over a new item's editor holding typing. */
    @Test
    fun sharingDoesNotOpenOverANewItemsEditorHoldingTyping() {
        val b = Bed()
        val n = b.newItemEditorTyped()
        b.m.openSharing()
        // Red without the new item's check in openSharing's guard (adding != null): no item's page stands to refuse it.
        assertFalse(b.m.sharingHeld, "no Sharing page over the new item's editor")
        assertEquals(n, b.m.addingItem?.number, "the same new item's editor stands, its typing with it")
        b.crashes.none()
    }
}
