package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountPrompt
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AskAgainApi
import io.silencelen.andvari.core.app.ContactsApi
import io.silencelen.andvari.core.app.InviteResult
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.ServerKind
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The answers of the leave question that a link, or a press drawn above the editor, waits behind while an editor holds a
 * change, on the iPhone: Keep editing lets the road go for good and the editor keeps its change; Leave ends the editor
 * and the road runs once. The question is raised once, never over another ask or a generated password that waits for its
 * field. A lock keeps a held link for the unlock and drops a held press; the question closed any other way, or the
 * editor saved, drops both. The same for a new item's editor.
 */
class IphoneLinkOverEditorAnswersTest {
    /** The fake with its ask, counting the app links handed to the engine and each comparison opened for a new key. */
    private class Counting(val fake: FakeAppApi) : AppApi by fake, AskAgainApi by fake {
        val opened = ArrayList<String>()
        val compared = ArrayList<AccountPrompt.KeyChanged>()

        inner class Contacts(inner: ContactsApi) : ContactsApi by inner {
            override suspend fun openCompareForNewKey(prompt: AccountPrompt.KeyChanged): PlainResult {
                compared += prompt
                return fake.contacts.openCompareForNewKey(prompt)
            }
        }

        override val contacts: ContactsApi = Contacts(fake.contacts)

        override suspend fun openAppLink(url: String): InviteResult {
            opened += url
            return fake.openAppLink(url)
        }
    }

    private class Bed {
        val api = Counting(fake(FakeScene.VAULTS))
        val m: IphoneTrustModel = model(api)
        val bank: String
        private var servers = 0

        init {
            // These cases are of the link and the editor, not of the ask: it is off.
            api.fake.askOff()
            assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: the vault is open")
            val f = assertNotNull(api.fake.fakeContent, "the bed: the vault's content")
            bank = f.seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Bank", "rowan-k", "k7-held-word", "")
            m.onSnapshot(api.snapshot)
        }

        /** A connect link to another server, as another app hands it over; each call a different one. */
        fun link(): String {
            servers++
            val server = api.fake.script.addServer("https://vault$servers.friends.example", "Friends $servers", ServerKind.PRIVATE_SERVER)
            return api.fake.script.connectInvite(server, "Cy")
        }

        /** A contact's changed key: its prompt, as the snapshot holds it now. */
        fun keyChanged(): AccountPrompt.KeyChanged {
            assertNotNull(api.fake.session, "the bed: a session").account.addContact("Kim", compared = false).keyChangeWaiting = true
            api.fake.publish()
            m.onSnapshot(api.snapshot)
            return assertNotNull(api.snapshot.account?.prompts?.filterIsInstance<AccountPrompt.KeyChanged>()?.singleOrNull(), "the bed: one changed key")
        }

        /** Compare codes on [p], as its press asks it. */
        fun compare(p: AccountPrompt.KeyChanged) {
            m.openCompareForNewKeyAnswering(p) {}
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

        /** [link] opened, then the snapshot seen: the link waits behind the leave question. */
        fun waits(link: String) {
            m.openLink(link)
            m.onSnapshot(api.snapshot)
            assertTrue(api.opened.isEmpty(), "the bed: the link waits: ${api.opened}")
        }

        /** The lock, then the unlock with the password, each seen. */
        fun lockAndUnlock() {
            m.lock()
            seen()
            assertEquals(AppPhase.LOCKED, api.snapshot.phase, "the bed: locked")
            m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
            seen()
            assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: opened again")
        }

        fun seen(times: Int = 1) = repeat(times) { m.onSnapshot(api.snapshot) }
    }

    @Test
    fun keepEditingLetsTheLinkGoForGood() {
        val b = Bed()
        val n = b.editWithAChange()
        b.waits(b.link())
        assertTrue(assertNotNull(b.editor()).leaveAsked, "the question stands")
        b.m.keepItemEditor(b.bank, n)
        b.seen(3)
        assertTrue(b.api.opened.isEmpty(), "Keep editing: never handed to the engine: ${b.api.opened}")
        assertNull(b.api.snapshot.account?.opened, "no link page")
        val e = assertNotNull(b.editor(), "the editor stands")
        assertEquals(n, e.number, "the same editor")
        assertFalse(e.leaveAsked, "its question closed and not raised again")
        // The person leaves by the editor's own way back: the link that went does not come back.
        b.m.askLeaveItemEditor(b.bank, n)
        b.m.leaveItemEditor(b.bank, n)
        b.seen()
        assertNull(b.editor(), "the editor went")
        assertTrue(b.api.opened.isEmpty(), "the link let go of is not opened by a later Leave: ${b.api.opened}")
        // A later, different link with no editor holding a change opens at once.
        val later = b.link()
        b.m.openLink(later)
        assertEquals(listOf(later), b.api.opened, "a later link opens at once")
        assertNotNull(b.api.snapshot.account?.opened, "its page is on show")
    }

    @Test
    fun afterKeepEditingTheChangeStillStandsAndALaterLinkWaitsAgain() {
        val b = Bed()
        val n = b.editWithAChange()
        b.waits(b.link())
        b.m.keepItemEditor(b.bank, n)
        b.seen()
        // The change is still marked: a later link waits behind the question again.
        b.waits(b.link())
        val e = assertNotNull(b.editor(), "the editor stands")
        assertEquals(n, e.number, "the same editor")
        assertTrue(e.leaveAsked, "the question raised again for the later link")
    }

    @Test
    fun leaveEndsTheEditorAndOpensTheLink() {
        val b = Bed()
        val n = b.editWithAChange()
        val link = b.link()
        b.waits(link)
        b.m.leaveItemEditor(b.bank, n)
        assertNull(b.editor(), "the editor went")
        assertEquals(listOf(link), b.api.opened, "Leave: the link handed to the engine once")
        assertNotNull(b.api.snapshot.account?.opened, "the link's page is on show")
        b.seen(2)
        assertEquals(listOf(link), b.api.opened, "handed once only")
    }

    /**
     * Raised once: later snapshots leave the question and the road that waits behind it as they stand. A press that came
     * after the link took the link's place as the road; the link does not take it back at a snapshot, so Leave runs the
     * press, and the link, let go, opens after it (as on Android).
     */
    @Test
    fun theQuestionIsRaisedOnce() {
        val b = Bed()
        val p = b.keyChanged()
        val n = b.editWithAChange()
        val link = b.link()
        b.waits(link)
        val asked = assertNotNull(b.editor(), "the editor stands")
        assertTrue(asked.leaveAsked, "the question stands")
        b.compare(p)
        assertTrue(b.api.compared.isEmpty(), "the press waits behind the same question: ${b.api.compared}")
        val pressed = assertNotNull(b.editor(), "the editor stands")
        assertTrue(pressed.leaveAsked, "the question still stands")
        b.seen(4)
        assertSame(pressed, b.editor(), "later snapshots raise nothing again: the same editor, untouched")
        assertEquals(n, pressed.number, "the same editor")
        assertTrue(b.api.opened.isEmpty(), "and open nothing: ${b.api.opened}")
        b.m.leaveItemEditor(b.bank, n)
        assertNull(b.editor(), "the editor went")
        assertEquals(listOf(p), b.api.compared, "Leave runs the press that took the road, once")
        assertEquals(p.userId, b.api.snapshot.account?.comparing?.userId, "the comparison is on show")
        b.seen(2)
        assertEquals(listOf(link), b.api.opened, "the link let go opens after it, once")
        assertEquals(listOf(p), b.api.compared, "the press ran once only")
    }

    @Test
    fun aNewItemsEditorKeepEditingLetsTheLinkGo() {
        val b = Bed()
        val n = b.addWithAChange()
        b.waits(b.link())
        val asked = assertNotNull(b.m.addingItem, "the new item's editor stands")
        assertEquals(n, asked.number, "the same editor")
        assertTrue(asked.leaveAsked, "its leave question stands, the link waiting behind it")
        b.seen(3)
        assertSame(asked, b.m.addingItem, "raised once: later snapshots leave the editor untouched")
        b.m.keepAddingItem(n)
        b.seen(3)
        assertTrue(b.api.opened.isEmpty(), "Keep editing: never handed to the engine: ${b.api.opened}")
        val e = assertNotNull(b.m.addingItem, "the new item's editor stands")
        assertFalse(e.leaveAsked, "its question closed and not raised again")
        assertNull(b.api.snapshot.account?.opened, "no link page")
        // The editor's own Leave afterwards opens nothing; a later link then opens at once.
        b.m.askLeaveAddingItem(n)
        b.m.leaveAddingItem(n)
        b.seen()
        assertNull(b.m.addingItem, "the new item's editor went")
        assertTrue(b.api.opened.isEmpty(), "the link let go of is not opened by a later Leave: ${b.api.opened}")
        val later = b.link()
        b.m.openLink(later)
        assertEquals(listOf(later), b.api.opened, "a later link opens at once")
    }

    @Test
    fun aNewItemsEditorLeaveOpensTheLink() {
        val b = Bed()
        val n = b.addWithAChange()
        val link = b.link()
        b.waits(link)
        b.m.leaveAddingItem(n)
        assertNull(b.m.addingItem, "the new item's editor went")
        assertEquals(listOf(link), b.api.opened, "Leave: the link handed to the engine once")
        assertNotNull(b.api.snapshot.account?.opened, "the link's page is on show")
    }

    @Test
    fun aLinkThatArrivedWhileLockedOpensAtTheUnlock() {
        val b = Bed()
        b.editWithAChange()
        b.m.lock()
        b.seen()
        assertEquals(AppPhase.LOCKED, b.api.snapshot.phase, "the bed: locked")
        val link = b.link()
        b.m.openLink(link)
        b.seen()
        assertTrue(b.api.opened.isEmpty(), "nothing opened while locked: ${b.api.opened}")
        b.m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        b.seen()
        assertEquals(AppPhase.UNLOCKED, b.api.snapshot.phase, "the bed: opened again")
        assertNull(b.editor(), "the lock let the editor go")
        assertEquals(listOf(link), b.api.opened, "no editor holds a change after the unlock: the link opens at once")
        assertNotNull(b.api.snapshot.account?.opened, "the link's page is on show")
    }

    @Test
    fun aLinkHeldBehindTheQuestionAtTheLockOpensAtTheUnlock() {
        val b = Bed()
        b.editWithAChange()
        val link = b.link()
        b.waits(link)
        assertTrue(assertNotNull(b.editor()).leaveAsked, "the question stands, the link held behind it")
        b.m.lock()
        b.seen()
        assertEquals(AppPhase.LOCKED, b.api.snapshot.phase, "the bed: locked")
        assertTrue(b.api.opened.isEmpty(), "nothing opened while locked: ${b.api.opened}")
        b.m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        b.seen()
        assertEquals(AppPhase.UNLOCKED, b.api.snapshot.phase, "the bed: opened again")
        assertNull(b.editor(), "the lock let the editor go")
        assertEquals(listOf(link), b.api.opened, "the lock let the link go and kept it: it opens at the unlock, once")
        assertNotNull(b.api.snapshot.account?.opened, "the link's page is on show")
    }

    @Test
    fun aPressWithNothingUnsavedRunsAtOnce() {
        val b = Bed()
        val p = b.keyChanged()
        b.m.openItem(b.bank)
        b.m.openItemEditor(b.bank)
        assertNotNull(b.editor(), "the bed: Bank's editor stands, with no change")
        b.compare(p)
        assertEquals(listOf(p), b.api.compared, "nothing to lose: the press runs at once")
        assertEquals(p.userId, b.api.snapshot.account?.comparing?.userId, "the comparison is on show")
    }

    @Test
    fun keepEditingDropsAHeldPress() {
        val b = Bed()
        val p = b.keyChanged()
        val n = b.editWithAChange()
        b.compare(p)
        assertTrue(assertNotNull(b.editor()).leaveAsked, "the question stands, the press held behind it")
        b.m.keepItemEditor(b.bank, n)
        b.seen(3)
        val e = assertNotNull(b.editor(), "the editor stands")
        assertFalse(e.leaveAsked, "its question closed and not raised again")
        // The editor's own Leave afterwards runs nothing that was dropped.
        b.m.askLeaveItemEditor(b.bank, n)
        b.m.leaveItemEditor(b.bank, n)
        b.seen()
        assertNull(b.editor(), "the editor went")
        assertTrue(b.api.compared.isEmpty(), "Keep editing dropped the press: ${b.api.compared}")
        assertNull(b.api.snapshot.account?.comparing, "no comparison")
        // Pressed again with no editor, it opens at once.
        b.compare(p)
        assertEquals(listOf(p), b.api.compared, "a later press runs")
        assertNotNull(b.api.snapshot.account?.comparing, "the comparison is on show")
    }

    @Test
    fun leaveRunsAHeldPressExactlyOnce() {
        val b = Bed()
        val p = b.keyChanged()
        val n = b.editWithAChange()
        b.compare(p)
        b.seen(2)
        assertTrue(b.api.compared.isEmpty(), "held: ${b.api.compared}")
        b.m.leaveItemEditor(b.bank, n)
        assertNull(b.editor(), "the editor went")
        assertEquals(listOf(p), b.api.compared, "Leave: the press ran")
        assertEquals(p.userId, b.api.snapshot.account?.comparing?.userId, "the comparison is on show")
        b.m.leaveItemEditor(b.bank, n)
        b.seen(3)
        assertEquals(listOf(p), b.api.compared, "once only")
    }

    @Test
    fun aLockDropsAHeldPress() {
        val b = Bed()
        val p = b.keyChanged()
        b.editWithAChange()
        b.compare(p)
        assertTrue(assertNotNull(b.editor()).leaveAsked, "the question stands, the press held behind it")
        b.lockAndUnlock()
        b.seen(2)
        assertNull(b.editor(), "the lock let the editor go")
        assertTrue(b.api.compared.isEmpty(), "the press held at the lock never runs: ${b.api.compared}")
        assertNull(b.api.snapshot.account?.comparing, "no comparison after the unlock")
        val now = assertNotNull(b.api.snapshot.account?.prompts?.filterIsInstance<AccountPrompt.KeyChanged>()?.singleOrNull(), "the prompt stands")
        b.compare(now)
        assertEquals(listOf(now), b.api.compared, "pressed again after the unlock, it runs")
        assertNotNull(b.api.snapshot.account?.comparing, "the comparison is on show")
    }

    @Test
    fun aTripAwayThatDoesNotLockClosingTheQuestionDropsAHeldLink() {
        val b = Bed()
        b.editWithAChange()
        b.waits(b.link())
        assertTrue(assertNotNull(b.editor()).leaveAsked, "the question stands, the link held behind it")
        // A trip away that does not lock (a system sheet over the app) closes every ask, the leave question among them.
        b.m.wentAway()
        assertEquals(AppPhase.UNLOCKED, b.api.snapshot.phase, "the bed: the trip did not lock")
        b.m.returnedToForeground()
        b.seen(3)
        val e = assertNotNull(b.editor(), "the editor stands")
        assertFalse(e.leaveAsked, "the leave question is not raised again")
        assertTrue(b.api.opened.isEmpty(), "the link dropped: ${b.api.opened}")
        // A later Leave by the editor's own way back opens nothing; a later link then opens at once.
        b.m.askLeaveItemEditor(b.bank, e.number)
        b.m.leaveItemEditor(b.bank, e.number)
        b.seen()
        assertNull(b.editor(), "the editor went")
        assertTrue(b.api.opened.isEmpty(), "the dropped link is not opened by an unrelated Leave: ${b.api.opened}")
        val later = b.link()
        b.m.openLink(later)
        assertEquals(listOf(later), b.api.opened, "a later link opens at once")
    }

    @Test
    fun theEditorSavedDropsAHeldLink() {
        val b = Bed()
        val n = b.editWithAChange()
        b.waits(b.link())
        val opening = assertNotNull(b.m.itemOnShow.value).opening
        b.m.saveItemAnswering(b.bank, opening, n, "Bank", emptyMap()) {}
        b.seen()
        assertNull(b.editor(), "the bed: the save closed the editor")
        b.seen(2)
        assertTrue(b.api.opened.isEmpty(), "the link that waited is dropped with the save: ${b.api.opened}")
        val later = b.link()
        b.m.openLink(later)
        assertEquals(listOf(later), b.api.opened, "a later link opens at once")
    }

    @Test
    fun noQuestionOverAnotherAskThatStands() {
        val b = Bed()
        val p = b.keyChanged()
        val n = b.editWithAChange()
        val ask = b.m.signOutAsk().also { it.open() }
        assertTrue(ask.step != SignOutStep.CLOSED, "the bed: another ask, the sign-out's confirmation, stands")
        assertNotNull(b.editor(), "the bed: the editor stands under it")
        val link = b.link()
        b.m.openLink(link)
        b.seen(2)
        b.compare(p)
        b.seen()
        assertTrue(ask.step != SignOutStep.CLOSED, "the other ask still stands")
        assertFalse(assertNotNull(b.editor()).leaveAsked, "no leave question over it")
        assertTrue(b.api.opened.isEmpty(), "the link waits: ${b.api.opened}")
        assertTrue(b.api.compared.isEmpty(), "the press does not run: ${b.api.compared}")
        // The person's own way back raises the question: the link, still kept, is held behind it, and Leave opens it.
        b.m.askLeaveItemEditor(b.bank, n)
        b.seen()
        b.m.leaveItemEditor(b.bank, n)
        assertNull(b.editor(), "the editor went")
        assertEquals(listOf(link), b.api.opened, "the link opens after Leave")
        assertTrue(b.api.compared.isEmpty(), "the press refused under the other ask was never held: ${b.api.compared}")
    }

    @Test
    fun noQuestionWhileAGeneratedPasswordWaitsForItsField() {
        val b = Bed()
        b.m.openAddingItem("login")
        val held = assertNotNull(b.m.addingItem, "the bed: the new item's editor stands")
        val n = held.number
        assertTrue(b.m.generateInAddingItem(held.opening, n, ""), "the bed: a password made")
        val link = b.link()
        b.m.openLink(link)
        b.seen(2)
        assertFalse(assertNotNull(b.m.addingItem).leaveAsked, "no question while the made password waits")
        assertTrue(b.api.opened.isEmpty(), "the link waits: ${b.api.opened}")
        assertNotNull(b.m.addingPasswordStart(held.opening, n), "the made password is still handed to its field")
        b.seen()
        assertTrue(assertNotNull(b.m.addingItem).leaveAsked, "once handed, the question is raised for the link")
        b.m.leaveAddingItem(n)
        assertEquals(listOf(link), b.api.opened, "Leave opens the link")
    }
}
