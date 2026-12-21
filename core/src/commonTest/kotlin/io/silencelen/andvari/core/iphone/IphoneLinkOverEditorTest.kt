package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AskAgainApi
import io.silencelen.andvari.core.app.InviteResult
import io.silencelen.andvari.core.app.ServerKind
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A link opened while the vault is open, over an item's editor on the iPhone: an editor that holds a change is not
 * replaced by the link's page; the link is not handed to the engine, and the editor's own leave question stands. An
 * editor with no change lets the link open at once, as before.
 */
class IphoneLinkOverEditorTest {
    /** The fake with its ask, counting the app links handed to the engine. */
    private class Counting(val fake: FakeAppApi) : AppApi by fake, AskAgainApi by fake {
        val opened = ArrayList<String>()

        override suspend fun openAppLink(url: String): InviteResult {
            opened += url
            return fake.openAppLink(url)
        }
    }

    private class Bed {
        val api = Counting(fake(FakeScene.VAULTS))
        val m: IphoneTrustModel = model(api)
        val bank: String

        init {
            // These cases are of the link and the editor, not of the ask: it is off.
            api.fake.askOff()
            assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: the vault is open")
            val f = assertNotNull(api.fake.fakeContent, "the bed: the vault's content")
            bank = f.seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Bank", "rowan-k", "k7-held-word", "")
            m.onSnapshot(api.snapshot)
        }

        /** A connect link to another server, as another app hands it over. */
        fun link(): String =
            api.fake.script.connectInvite(api.fake.script.addServer("https://vault.friends.example", "Friends", ServerKind.PRIVATE_SERVER), "Cy")

        /** The editor standing now; null for none. */
        fun editor(): IphoneTrustModel.ItemEditor? = m.itemOnShow.value?.editor

        /** Bank's page and its editor, opened: the editor's number. */
        fun edit(): Long {
            m.openItem(bank)
            assertEquals(bank, m.itemOnShow.value?.itemId, "the bed: Bank's page")
            m.openItemEditor(bank)
            return assertNotNull(editor(), "the bed: Bank's editor stands").number
        }
    }

    @Test
    fun aLinkWaitsBehindTheLeaveQuestionOfAnEditorThatHoldsAChange() {
        val b = Bed()
        val n = b.edit()
        b.m.editorChanged(n)
        b.m.openLink(b.link())
        b.m.onSnapshot(b.api.snapshot)
        assertTrue(b.api.opened.isEmpty(), "not handed to the engine over an editor holding a change: ${b.api.opened}")
        assertNull(b.api.snapshot.account?.opened, "no link page over the editor")
        val e = assertNotNull(b.editor(), "the editor stands, with its change")
        assertEquals(n, e.number, "the same editor")
        assertTrue(e.leaveAsked, "the editor's own leave question stands, the link waiting behind it")
    }

    @Test
    fun aLinkOverAnEditorWithNoChangeOpensAtOnce() {
        val b = Bed()
        b.edit()
        val link = b.link()
        b.m.openLink(link)
        assertEquals(listOf(link), b.api.opened, "nothing to lose: handed to the engine at once")
        assertNotNull(b.api.snapshot.account?.opened, "the link's page is on show")
    }
}
