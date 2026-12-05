package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.AccountPrompt
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.RoleInVault
import io.silencelen.andvari.core.app.content.ContentCopy
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.fake.FakeDesktopAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.app.fake.FakeVault
import io.silencelen.andvari.core.client.items.VaultAccess
import io.silencelen.andvari.core.client.items.VaultStanding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A vault this account was added to, accepted on the desktop's invitation card, then read and written as the role the
 * owner gave: a reader's items are listed and open as view only, with no Edit and a refused save that sends nothing; a
 * writer's item is edited and saved through the drawn editor, and a new item can be saved into the vault; a change of
 * the role by the owner is followed at the next read, and the Edit press comes or goes with it.
 *
 * The stand-in keeps the account's list of vaults and the vault's content apart, where the engine joins them once its
 * read of an accepted vault is done; [readIn] plays that read, giving the content the accepted vault with the role the
 * account's row holds.
 */
class AcceptedVaultRolePressTest {
    private val viewOnly = UiText.ph(Placeholder.VIEW_ONLY).shown()
    private val edit = UiText.ph(Placeholder.ITEM_EDIT_BUTTON).shown()
    private val save = UiText.ph(Placeholder.ITEM_SAVE).shown()
    private val username = UiText.ph(Placeholder.ITEM_USERNAME).shown()

    private class Accepted(val api: FakeDesktopAppApi, val m: TrustModel, val vault: FakeVault, val vaultId: String) {
        val fake: FakeVaultContent get() = assertNotNull(api.fakeContent, "the vault is open")
    }

    /** A confirmed contact adds this account to a vault as [role]; the card's Accept is pressed; the vault's read completes with one login in it. */
    private fun accepted(role: RoleInVault): Accepted {
        val api = FakeScenes.desktopAt(FakeScene.VAULTS)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L })
        m.onSnapshot(api.snapshot)
        val sender = assertNotNull(api.script.otherDeviceAddsContact("Eli", "iPad"))
        runBlocking { api.contacts.openContacts() }
        val row = assertNotNull(api.snapshot.account?.contacts).contacts.first { it.label == "Eli" }
        api.contacts.closeContacts()
        assertEquals(PlainResult.DONE, runBlocking { api.contacts.confirmOnThisDevice(row) })
        val vault = assertNotNull(api.script.contactSharesVault(sender, "Holiday"))
        setRole(api, vault, role)
        val card = assertNotNull(
            assertNotNull(api.snapshot.account).prompts.filterIsInstance<AccountPrompt.IncomingVault>().firstOrNull { it.vaultName == "Holiday" },
            "the invitation is on show",
        )
        runBlocking { m.run({ vaults.acceptIncoming(card) }).join() }
        assertNull(m.saidOn(api.snapshot), "the accept is done")
        val a = Accepted(api, m, vault, card.vaultId)
        assertEquals(1, accountRows(a).size, "the accepted vault is listed")
        readIn(a)
        a.fake.seedLogin(a.vaultId, "Cabin door", "guest", "pw-a1", "")
        m.onSnapshot(api.snapshot)
        return a
    }

    /** The owner gives this account [role] in [vault]: the role the account's list of vaults holds for it. */
    private fun setRole(api: FakeDesktopAppApi, vault: FakeVault, role: RoleInVault) {
        vault.role = role
        api.script.changed()
    }

    /** The content's next read of the accepted vault: it holds the vault with the role the account's row holds now. */
    private fun readIn(a: Accepted) {
        val r = assertNotNull(a.vault.role, "the account holds a role in the vault")
        a.fake.addSharedVault(a.vaultId, "Holiday", if (r == RoleInVault.READER) VaultAccess.ROLE_READER else VaultAccess.ROLE_WRITER, VaultStanding.VERIFIED)
        a.m.onSnapshot(a.api.snapshot)
    }

    private fun accountRows(a: Accepted) = assertNotNull(a.api.snapshot.account).vaults.filter { it.vaultId == a.vaultId }

    private fun content(a: Accepted) = assertNotNull(a.m.content.value, "the content is open")

    private fun itemId(a: Accepted, name: String) = content(a).state.items.single { it.name == name }.itemId

    /** The drawn lines once [text] is among them: redraws up to 20 times (no sleep), then answers what is drawn. */
    private fun RestoreTestKit.Drawn.showing(text: String): List<String> {
        var l = lines()
        var n = 0
        while (text !in l && n++ < 20) l = lines()
        return l
    }

    /** The vault's page drawn afresh, the accepted vault's item opened: the lines its detail shows. */
    private fun openedItemLines(a: Accepted, name: String, waitFor: String): List<String> {
        val d = RestoreTestKit.Drawn { VaultItemsSection(a.m) }
        try {
            assertTrue(name in d.showing(name), "the item is listed: ${d.lines()}")
            assertTrue(d.press(name), "its row opens it")
            return d.showing(waitFor)
        } finally {
            d.close()
        }
    }

    @Test
    fun aReaderAfterAcceptingSeesTheItemListedAndOpenAsViewOnlyWithNoEditAndNoVaultForANewItem() {
        val a = accepted(RoleInVault.READER)
        assertFalse(accountRows(a).single().writable, "the account's row is not writable for a reader")
        val lines = openedItemLines(a, "Cabin door", viewOnly)
        assertTrue(viewOnly in lines, "the item says it may only be viewed: $lines")
        assertFalse(edit in lines, "no Edit is drawn: $lines")
        assertTrue("guest" in lines, "the item's username is shown: $lines")
        val c = content(a)
        val detail = assertNotNull(c.itemDetail(itemId(a, "Cabin door")), "the item opens")
        assertFalse(canDeleteState(detail, c.state), "neither Edit nor Delete is offered")
        assertTrue(c.vaultsForNewItems().none { it.vaultId == a.vaultId }, "a new item is not offered the reader's vault")
    }

    @Test
    fun aReadersSaveThatReachesTheSharedCodeAnywayIsRefusedWithTheReadOnlyLineAndNothingIsSent() {
        val a = accepted(RoleInVault.READER)
        a.fake.setOffline(true)
        val c = content(a)
        val id = itemId(a, "Cabin door")
        val r = runBlocking { c.saveLogin(id, LoginInput("Cabin door", "changed", "pw-a1", listOf(""), "", "", false), a.vaultId) }
        assertIs<ActionResult.Failed>(r, "an edit in the vault held as a reader is refused")
        assertEquals(ContentCopy.READ_ONLY, sentence(r), "the editor says the vault may only be viewed")
        val made = runBlocking { c.saveLogin(null, LoginInput("Gate", "guest", "pw-a1", listOf(""), "", "", false), a.vaultId) }
        assertEquals(ContentCopy.VAULT_NOT_WRITABLE, sentence(made), "a new item into the vault is refused with its own line")
        assertEquals(0, c.state.queued, "nothing waits to be sent")
        assertEquals("guest", assertNotNull(c.itemDetail(id)).username, "the item is unchanged")
        assertTrue(c.state.items.none { it.name == "Gate" }, "no new item was made")
    }

    @Test
    fun aWriterAfterAcceptingEditsTheItemInTheDrawnEditorAndTheChangeReadsBack() {
        val a = accepted(RoleInVault.WRITER)
        assertTrue(accountRows(a).single().writable, "the account's row is writable for a writer")
        val d = RestoreTestKit.Drawn { VaultItemsSection(a.m) }
        try {
            assertTrue("Cabin door" in d.showing("Cabin door"), "the item is listed: ${d.lines()}")
            assertTrue(d.press("Cabin door"), "its row opens it")
            val lines = d.showing(edit)
            assertTrue(edit in lines, "Edit is drawn: $lines")
            assertFalse(viewOnly in lines, "nothing says view only: $lines")
            assertTrue(d.press(edit), "Edit takes the press")
            assertTrue(save in d.showing(save), "the editor is open: ${d.lines()}")
            assertTrue(d.type(username, "host"), "the username field takes typing")
            assertTrue(d.press(save), "Save takes the press")
            d.lines()
        } finally {
            d.close()
        }
        val c = content(a)
        val detail = assertNotNull(c.itemDetail(itemId(a, "Cabin door")))
        assertEquals("host", detail.username, "what was typed is saved in the accepted vault")
        assertEquals(a.vaultId, c.state.items.single { it.name == "Cabin door" }.vaultId, "the item stays in that vault")
    }

    @Test
    fun aWriterAfterAcceptingIsOfferedTheVaultForANewItemAndTheNewItemIsSavedIntoIt() {
        val a = accepted(RoleInVault.WRITER)
        val c = content(a)
        assertTrue(c.vaultsForNewItems().any { it.vaultId == a.vaultId && !it.personal }, "the accepted vault is a choice for a new item")
        val r = runBlocking { c.saveLogin(null, LoginInput("Gate", "guest", "pw-a1", listOf(""), "", "", false), a.vaultId) }
        assertNull(sentence(r), "the save is done: $r")
        val row = c.state.items.single { it.name == "Gate" }
        assertEquals(a.vaultId, row.vaultId, "the new item is in the accepted vault")
        assertEquals("guest", assertNotNull(c.itemDetail(row.itemId)).username, "and reads back")
    }

    @Test
    fun aReaderMadeAWriterByTheOwnerIsOfferedEditAtTheNextRead() {
        val a = accepted(RoleInVault.READER)
        assertFalse(edit in openedItemLines(a, "Cabin door", viewOnly), "no Edit while a reader")
        setRole(a.api, a.vault, RoleInVault.WRITER)
        assertTrue(accountRows(a).single().writable, "the account's row follows the owner's change")
        readIn(a)
        val c = content(a)
        assertTrue(canDeleteState(assertNotNull(c.itemDetail(itemId(a, "Cabin door"))), c.state), "the item may now be changed")
        val lines = openedItemLines(a, "Cabin door", edit)
        assertTrue(edit in lines, "Edit is drawn after the change: $lines")
        assertFalse(viewOnly in lines, "nothing says view only: $lines")
        assertTrue(c.vaultsForNewItems().any { it.vaultId == a.vaultId }, "the vault is offered for a new item")
    }

    @Test
    fun aWriterMadeAReaderByTheOwnerLosesEditAtTheNextReadAndASaveIsRefused() {
        val a = accepted(RoleInVault.WRITER)
        assertTrue(edit in openedItemLines(a, "Cabin door", edit), "Edit while a writer")
        setRole(a.api, a.vault, RoleInVault.READER)
        assertFalse(accountRows(a).single().writable, "the account's row follows the owner's change")
        readIn(a)
        val lines = openedItemLines(a, "Cabin door", viewOnly)
        assertTrue(viewOnly in lines, "the item says it may only be viewed after the change: $lines")
        assertFalse(edit in lines, "no Edit is drawn after the change: $lines")
        val c = content(a)
        val id = itemId(a, "Cabin door")
        val r = runBlocking { c.saveLogin(id, LoginInput("Cabin door", "changed", "pw-a1", listOf(""), "", "", false), a.vaultId) }
        assertEquals(ContentCopy.READ_ONLY, sentence(r), "a save after the change is refused with the read-only line")
        assertEquals("guest", assertNotNull(c.itemDetail(id)).username, "the item is unchanged")
        assertTrue(c.vaultsForNewItems().none { it.vaultId == a.vaultId }, "the vault is no longer offered for a new item")
    }
}
