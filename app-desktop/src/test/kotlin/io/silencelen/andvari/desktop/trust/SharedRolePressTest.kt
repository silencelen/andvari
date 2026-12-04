package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.fake.FakeDesktopAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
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
import kotlin.test.assertTrue

/**
 * A shared vault this account holds as a reader and one it holds as a writer, on the vault's page as the window draws it,
 * over the stand-in: the reader's item says it may only be viewed and offers no Edit, and a save into that vault is
 * refused; the writer's item offers Edit, and what is typed in the drawn editor is saved by the drawn Save.
 */
class SharedRolePressTest {
    private val family = "00000000-0000-4000-8000-0000000000aa"
    private val work = "00000000-0000-4000-8000-0000000000bb"

    private val viewOnly = UiText.ph(Placeholder.VIEW_ONLY).shown()
    private val edit = UiText.ph(Placeholder.ITEM_EDIT_BUTTON).shown()
    private val save = UiText.ph(Placeholder.ITEM_SAVE).shown()
    private val username = UiText.ph(Placeholder.ITEM_USERNAME).shown()

    /** Unlocked over the stand-in, with Family held as a reader and Work as a writer, one login in each. */
    private fun unlocked(): Triple<FakeDesktopAppApi, TrustModel, FakeVaultContent> {
        val api = FakeScenes.desktopAt(FakeScene.LOCKED)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }).also { it.onSnapshot(api.snapshot) }
        m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
        val fake = assertNotNull(api.fakeContent)
        fake.addSharedVault(family, "Family", VaultAccess.ROLE_READER, VaultStanding.VERIFIED)
        fake.addSharedVault(work, "Work", VaultAccess.ROLE_WRITER, VaultStanding.VERIFIED)
        fake.seedLogin(family, "Wifi", "home", "made-up-2", "")
        fake.seedLogin(work, "Wiki", "ana", "made-up-3", "")
        m.onSnapshot(api.snapshot)
        return Triple(api, m, fake)
    }

    private fun FakeVaultContent.id(name: String) = state.items.single { it.name == name }.itemId

    /** The drawn lines once [text] is among them: redraws up to 20 times (no sleep), then answers what is drawn. */
    private fun RestoreTestKit.Drawn.showing(text: String): List<String> {
        var l = lines()
        var n = 0
        while (text !in l && n++ < 20) l = lines()
        return l
    }

    @Test
    fun aReadersItemSaysViewOnlyOffersNoEditAndASaveIntoItsVaultIsRefused() {
        val (_, m, fake) = unlocked()
        val d = RestoreTestKit.Drawn { VaultItemsSection(m) }
        try {
            assertTrue("Wifi" in d.showing("Wifi"), "the reader's item is listed: ${d.lines()}")
            assertTrue(d.press("Wifi"), "its row opens it")
            val lines = d.showing(viewOnly)
            assertTrue(viewOnly in lines, "the item says it may only be viewed: $lines")
            assertFalse(edit in lines, "no Edit is drawn: $lines")
            assertFalse(d.press(edit), "and none takes a press")
        } finally {
            d.close()
        }
        val c = assertNotNull(m.content.value)
        val r = runBlocking { c.saveLogin(fake.id("Wifi"), LoginInput("Wifi", "changed", "made-up-2", listOf(""), "", "", false), family) }
        assertIs<ActionResult.Failed>(r, "a save into the vault held as a reader is refused")
        assertEquals("home", assertNotNull(c.itemDetail(fake.id("Wifi"))).username, "the reader's item is unchanged")
    }

    @Test
    fun aWritersItemOffersEditAndTheDrawnSaveWritesWhatWasTyped() {
        val (_, m, fake) = unlocked()
        val d = RestoreTestKit.Drawn { VaultItemsSection(m) }
        try {
            assertTrue("Wiki" in d.showing("Wiki"), "the writer's item is listed: ${d.lines()}")
            assertTrue(d.press("Wiki"), "its row opens it")
            val lines = d.showing(edit)
            assertTrue(edit in lines, "Edit is drawn: $lines")
            assertFalse(viewOnly in lines, "nothing says view only: $lines")
            assertTrue(d.press(edit), "Edit takes the press")
            assertTrue(save in d.showing(save), "the editor is open: ${d.lines()}")
            assertTrue(d.type(username, "ana-at-work"), "the username field takes typing")
            assertTrue(d.press(save), "Save takes the press")
            d.lines()
        } finally {
            d.close()
        }
        val c = assertNotNull(m.content.value)
        assertEquals("ana-at-work", assertNotNull(c.itemDetail(fake.id("Wiki"))).username, "what was typed is saved in the writer's vault")
    }
}
