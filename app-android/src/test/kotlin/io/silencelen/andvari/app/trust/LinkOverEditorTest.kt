package io.silencelen.andvari.app.trust

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.ServerKind
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * A link opened from another app while the vault is open, over an item's editor: an editor that holds work not saved is
 * not replaced by the link's page (its own leave question comes first), neither at the link nor at the next snapshot; an
 * editor that holds none, or one that has gone, lets the link open at once, as before. The editor is stood in for as the
 * drawn one tells the content the screens are handed: its draft opened, then its unsaved work reported (never a value).
 */
class LinkOverEditorTest {
    private class Bed {
        val api: FakeAppApi = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.VAULTS)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L })
        val bank: String

        init {
            m.onSnapshot(api.snapshot)
            assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: the vault is open")
            val f = assertNotNull(api.fakeContent, "the bed: the vault's content")
            bank = f.seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Bank", "rowan-k", "k7-held-word", "")
            m.onSnapshot(api.snapshot)
        }

        /** A connect link to another server, as another app hands it over. */
        fun link(): String = api.script.connectInvite(api.script.addServer("https://vault.friends.example", "Friends", ServerKind.PRIVATE_SERVER), "Cy")

        /** The editor of [itemId] drawn: its draft opened in the content the screens are handed, as the editor opens it. */
        fun editorOpen(itemId: String): VaultContent {
            val c = assertNotNull(m.content.value, "the bed: the content the screens are handed")
            c.openAttachmentDraft(itemId)
            return c
        }
    }

    @Test
    fun aLinkDoesNotReplaceAnEditorThatHoldsUnsavedWork() {
        val b = Bed()
        val c = b.editorOpen(b.bank)
        c.editorUnsaved(true)
        b.m.openLink(b.link())
        assertNull(b.api.snapshot.account?.opened, "no link page over an editor holding work: its leave question comes first")
        assertEquals(AppPhase.UNLOCKED, b.api.snapshot.phase)
        b.m.onSnapshot(b.api.snapshot)
        assertNull(b.api.snapshot.account?.opened, "nor at the next snapshot, while the question is not answered")
    }

    @Test
    fun aLinkOverAnEditorWithNoUnsavedWorkOpensAtOnce() {
        val b = Bed()
        b.editorOpen(b.bank)
        b.m.openLink(b.link())
        assertNotNull(b.api.snapshot.account?.opened, "nothing to lose: the link's page is on show")
    }

    @Test
    fun aLinkOpensAtOnceOnceTheEditorsWorkIsSavedOrItsDraftLetGo() {
        val saved = Bed()
        val c = saved.editorOpen(saved.bank)
        c.editorUnsaved(true)
        // A Save that was kept, or the editor's own Leave: the editor reports no unsaved work.
        c.editorUnsaved(false)
        saved.m.openLink(saved.link())
        assertNotNull(saved.api.snapshot.account?.opened, "no work held any more: the link's page is on show")

        val gone = Bed()
        val d = gone.editorOpen(gone.bank)
        d.editorUnsaved(true)
        // The editor went with its draft: no editor stands to ask.
        d.closeAttachmentDraft()
        gone.m.openLink(gone.link())
        assertNotNull(gone.api.snapshot.account?.opened, "no editor stands: the link's page is on show")
    }
}
