package io.silencelen.andvari.app.trust

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.ServerKind
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame

/**
 * The answers to an open editor's leave question asked for a link from another app: the question is asked once, and holds
 * the link (not opened, not asked again at a snapshot); Keep editing drops the link for good; Leave, after the editor ended
 * as its own Leave ends it, opens it. A lock lets the editor go: what it held is forgotten, and a link afterwards opens at
 * once; a link held behind the question at the lock is kept and opens at the unlock, but a held press is dropped. A press
 * that opens a page of its own over the editor ([TrustModel.leaveEditorFirst]) waits the same way.
 */
class LinkOverEditorAnswersTest {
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
        fun link(origin: String = "https://vault.friends.example", name: String = "Friends"): String =
            api.script.connectInvite(api.script.addServer(origin, name, ServerKind.PRIVATE_SERVER), "Cy")

        /** The editor of [bank] drawn, holding work not saved, as the drawn editor tells the content the screens are handed. */
        fun editorWithWork(): VaultContent {
            val c = assertNotNull(m.content.value, "the bed: the content the screens are handed")
            c.openAttachmentDraft(bank)
            c.editorUnsaved(true)
            return c
        }

        fun opened() = api.snapshot.account?.opened
    }

    @Test
    fun aLinkOverUnsavedWorkRaisesTheEditorsQuestionAndIsHeld() {
        val b = Bed()
        b.editorWithWork()
        assertNull(b.m.leaveAsked.value, "the bed: no question before the link")
        b.m.openLink(b.link())
        assertNotNull(b.m.leaveAsked.value, "the editor's own leave question is asked")
        assertNotNull(b.m.heldLink, "the link is held behind it")
        assertNull(b.opened())
    }

    @Test
    fun theQuestionIsRaisedOnceAndTheLinkNotRunAgainAtLaterSnapshots() {
        val b = Bed()
        b.editorWithWork()
        b.m.openLink(b.link())
        val asked = assertNotNull(b.m.leaveAsked.value)
        repeat(3) { b.m.onSnapshot(b.api.snapshot) }
        assertSame(asked, b.m.leaveAsked.value, "the same question stands: not asked again at a snapshot")
        assertNull(b.opened(), "and the link is not opened while it is not answered")
    }

    @Test
    fun keepEditingDropsTheLinkForGood() {
        val b = Bed()
        val c = b.editorWithWork()
        b.m.openLink(b.link())
        b.m.keepEditing()
        assertNull(b.m.leaveAsked.value, "Keep editing closes the question")
        assertNull(b.opened(), "the link's page is not on show")
        assertNull(b.m.heldLink, "the link is dropped")
        b.m.onSnapshot(b.api.snapshot)
        assertNull(b.opened(), "nor does a later snapshot open it")
        // A later, different link over no work opens at once, and it alone.
        c.editorUnsaved(false)
        b.m.openLink(b.link("https://vault.other.example", "Other"))
        assertNotNull(b.opened(), "a later link with no work held opens at once")
        assertNull(b.m.leaveAsked.value, "with no question")
        assertNull(b.m.heldLink, "nothing is held any more")
    }

    @Test
    fun leaveEndsTheEditorThenOpensTheHeldLink() {
        val b = Bed()
        val c = b.editorWithWork()
        b.m.openLink(b.link())
        assertNotNull(b.m.leaveAsked.value)
        // Leave: the editor ends as its own Leave ends it (it tells the content it holds no work), then the road goes on.
        c.editorUnsaved(false)
        b.m.leaveAfterQuestion()
        assertNull(b.m.leaveAsked.value, "the question is answered")
        assertNotNull(b.opened(), "Leave opens the held link")
        assertNull(b.m.heldLink, "the link was used")
    }

    @Test
    fun leaveOpensTheHeldLinkEvenBeforeTheEditorSaidItEnded() {
        val b = Bed()
        b.editorWithWork()
        b.m.openLink(b.link())
        b.m.leaveAfterQuestion()
        assertNotNull(b.opened(), "Leave ends the editor's work in the model too: the link opens")
    }

    @Test
    fun aLockForgetsTheEditorsWorkAndALinkAfterTheUnlockOpensAtOnce() {
        val b = Bed()
        b.editorWithWork()
        b.api.lock()
        b.m.onSnapshot(b.api.snapshot)
        assertEquals(VaultUnlockResult.DONE, runBlocking { b.api.unlock(assertNotNull(b.api.snapshot.locked), FakeScenes.PASSWORD) })
        b.m.onSnapshot(b.api.snapshot)
        assertEquals(AppPhase.UNLOCKED, b.api.snapshot.phase, "the bed: open again")
        b.m.openLink(b.link())
        assertNull(b.m.leaveAsked.value, "no editor stands with work: no question")
        assertNotNull(b.opened(), "the link opens at once")
    }

    private fun Bed.unlock() {
        assertEquals(VaultUnlockResult.DONE, runBlocking { api.unlock(assertNotNull(api.snapshot.locked), FakeScenes.PASSWORD) })
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: open again")
    }

    @Test
    fun aLockLetsGoALinkHeldBehindTheQuestionAndItOpensAtTheUnlock() {
        val b = Bed()
        b.editorWithWork()
        val url = b.link()
        b.m.openLink(url)
        assertNotNull(b.m.leaveAsked.value)
        b.api.lock()
        b.m.onSnapshot(b.api.snapshot)
        assertNull(b.m.leaveAsked.value, "the lock let the editor go: no question waits")
        assertEquals(url, b.m.heldLink, "the link is kept for the unlock, as a link that comes while locked is")
        // The editor's screens go after the lock and say so: the link is only let go, not dropped.
        b.m.keepEditing()
        assertEquals(url, b.m.heldLink, "the editor going after the lock does not drop the link")
        assertNull(b.opened(), "nothing opens while locked")
        b.unlock()
        assertNull(b.m.leaveAsked.value, "no editor stands after the unlock: no question")
        assertNotNull(b.opened(), "the link opens at once after the unlock")
        assertNull(b.m.heldLink, "the link was used")
    }

    @Test
    fun theEditorGoingBeforeTheModelHearsOfTheLockKeepsTheLinkToo() {
        val b = Bed()
        b.editorWithWork()
        val url = b.link()
        b.m.openLink(url)
        assertNotNull(b.m.leaveAsked.value)
        b.api.lock()
        // The editor's screens go first (the lock drawn before the model's snapshot of it): the link is let go, kept.
        b.m.keepEditing()
        assertNull(b.m.leaveAsked.value)
        assertEquals(url, b.m.heldLink, "a lock come but not yet heard keeps the link too")
        b.m.onSnapshot(b.api.snapshot)
        assertEquals(url, b.m.heldLink)
        b.unlock()
        assertNotNull(b.opened(), "the link opens at once after the unlock")
    }

    @Test
    fun aLockDropsAPressHeldBehindTheQuestionItNeverRunsAfterTheUnlock() {
        val b = Bed()
        b.editorWithWork()
        var ran = 0
        b.m.leaveEditorFirst { ran++ }
        assertNotNull(b.m.leaveAsked.value, "the bed: the press waits behind the question")
        b.api.lock()
        b.m.onSnapshot(b.api.snapshot)
        assertNull(b.m.leaveAsked.value, "the lock let the editor go: no question waits")
        b.m.keepEditing()
        b.unlock()
        assertNull(b.m.leaveAsked.value, "nothing is asked after the unlock")
        b.m.leaveAfterQuestion()
        assertEquals(0, ran, "the press held at the lock never runs")
    }

    @Test
    fun aPressThatOpensAPageOfItsOwnWaitsTheSameWay() {
        val b = Bed()
        val c = b.editorWithWork()
        var ran = 0
        b.m.leaveEditorFirst { ran++ }
        assertEquals(0, ran, "over work not saved the press waits")
        assertNotNull(b.m.leaveAsked.value, "behind the editor's question")
        b.m.keepEditing()
        assertEquals(0, ran, "Keep editing: the press does nothing")
        b.m.leaveEditorFirst { ran++ }
        b.m.leaveAfterQuestion()
        assertEquals(1, ran, "Leave: the press goes on, once")
        b.m.leaveAfterQuestion()
        assertEquals(1, ran, "nothing held, nothing runs")
        c.editorUnsaved(false)
        b.m.leaveEditorFirst { ran++ }
        assertEquals(2, ran, "no work held: at once")
        assertNull(b.m.leaveAsked.value)
    }
}
