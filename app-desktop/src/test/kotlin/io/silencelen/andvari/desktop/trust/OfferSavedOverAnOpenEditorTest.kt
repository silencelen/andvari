package io.silencelen.andvari.desktop.trust

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsOwner
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AskAgainApi
import io.silencelen.andvari.core.app.DesktopAppApi
import io.silencelen.andvari.core.app.content.ContentCopy
import io.silencelen.andvari.core.app.content.ContentNoticeKind
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.LockCutKind
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeDesktopAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.desktop.trust.EditorGenerateRig.showing
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Vault health's offer of a new password whose save ends Ok while the login's own editor, opened before the offer, is
 * on show, on the computer's drawn vault page. The login's page cannot stand under that editor, so the app sets no page
 * step for the save: its end is said once, in core's approved words for a saved offer, at the top of whichever vault
 * view is on show, with its Close. It stands there until its Close, and is said again neither after it, nor on a view
 * drawn again, nor at the next unlock.
 */
class OfferSavedOverAnOpenEditorTest {
    private val newPassword = UiText.ph(Placeholder.HEALTH_NEW_PASSWORD).shown()
    private val edit = UiText.ph(Placeholder.ITEM_EDIT_BUTTON).shown()
    private val save = UiText.ph(Placeholder.ITEM_SAVE).shown()
    private val cancel = UiText.ph(Placeholder.EDITOR_CANCEL).shown()
    private val discard = UiText.ph(Placeholder.EDITOR_DISCARD).shown()
    private val back = UiText.ph(Placeholder.BACK).shown()

    /** The Close of a notice bar, as the computer draws it. */
    private val close = UiText.ph(Placeholder.DISMISS).shown()

    /** The page step a save with no editor on show draws over the login's detail. */
    private val savedStep = UiText.ph(Placeholder.HEALTH_NEW_PASSWORD_SAVED).shown()

    /** The approved words for this end, from core, as the page must draw them. */
    private val said = ContentCopy.offerEnd(LockCutKind.OFFER_SAVED, X)

    /**
     * The fake desktop interface with [own] as its open vault's content while [first] is the content open; the content a
     * later unlock opens is a new one, as the app's is, and is handed on as it is.
     */
    private class Follows(private val inner: FakeDesktopAppApi, private val first: FakeVaultContent, private val own: VaultContent) : DesktopAppApi by inner, AskAgainApi by inner {
        override val content: VaultContent? get() = inner.content?.let { if (inner.fakeContent === first) own else it }
    }

    /**
     * The open vault of the fake app with one login, X, drawn as the computer draws it. Every login save made under the
     * first unlock is watched ([EditorGenerateRig.Watched]).
     */
    private class Open {
        val api: FakeDesktopAppApi = FakeScenes.desktopAt(FakeScene.VAULTS)
        val fake: FakeVaultContent = assertNotNull(api.fakeContent, "bed: the vault is open")
        val x: String = fake.seed(FakeVaultContent.PERSONAL_VAULT_ID, ItemDoc(type = "login", name = X, login = LoginData(username = "ana", password = X_PW, uris = listOf("https://bank.example"))))
        val watched = EditorGenerateRig.Watched(fake, ArrayList())
        val m = TrustModel(Follows(api, fake, watched), CoroutineScope(Dispatchers.Unconfined), { 0L }).also { it.onSnapshot(api.snapshot) }
        val d = RestoreTestKit.Drawn { VaultItemsSection(m) }

        /** Presses the Close drawn nearest under the line [line], as a click on it does; false when there is none. */
        fun pressCloseUnder(line: String, close: String): Boolean {
            d.lines()
            @Suppress("UNCHECKED_CAST")
            val owners = RestoreTestKit.Drawn::class.java.getDeclaredField("owners").apply { isAccessible = true }.get(d) as Set<SemanticsOwner>
            fun textOf(n: SemanticsNode): String? =
                (n.config.getOrNull(SemanticsProperties.Text).orEmpty() + listOfNotNull(n.config.getOrNull(SemanticsProperties.EditableText)))
                    .joinToString(" ") { it.text }.takeIf { it.isNotBlank() }
            val all = owners.toList().flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }
                .filter { it.boundsInRoot.let { b -> b.width > 0f && b.height > 0f } }
                .sortedBy { it.boundsInRoot.top }
            val at = all.indexOfFirst { textOf(it) == line }
            if (at < 0) return false
            var n: SemanticsNode? = all.drop(at + 1).firstOrNull { textOf(it) == close } ?: return false
            while (n != null) {
                val click = n.config.getOrNull(SemanticsActions.OnClick)
                if (click != null) return (click.action?.invoke() ?: false).also { d.lines() }
                n = n.parent
            }
            return false
        }

        /** Vault health open, its verdict that the site refused X's password recorded: the offer of a new password for X stands. */
        fun offerForX() {
            fake.openHealth()
            fake.checkLogin(x)
            assertFalse(runBlocking { fake.recordCheck(x, "bad") } is ActionResult.Failed, "bed: the verdict is recorded")
            assertEquals(x, fake.state.health?.offerBad?.itemId, "bed: the offer stands for X")
        }

        /** A lock, as the app is told of it, then the next unlock. */
        fun lockAndUnlock(save: String) {
            api.lock()
            m.onSnapshot(api.snapshot)
            val locked = d.lines()
            assertFalse(save in locked || X in locked, "control: the lock took the vault's views away: $locked")
            runBlocking { api.unlock(assertNotNull(api.snapshot.locked, "control: locked"), FakeScenes.PASSWORD) }
            m.onSnapshot(api.snapshot)
            d.lines()
        }

        fun close() = d.close()
    }

    private fun <T> open(block: (Open) -> T): T {
        val o = Open()
        try {
            return block(o)
        } finally {
            o.close()
        }
    }

    /** X's row pressed, then its Edit: X's editor open, before any offer. */
    private fun Open.editorOfX() {
        assertTrue(d.press(X), "control: X's row opens it: ${d.lines()}")
        assertTrue(edit in showing(d, edit), "control: Edit is drawn: ${d.lines()}")
        assertTrue(d.press(edit), "control: Edit takes the press")
        assertTrue(save in showing(d, save), "control: X's editor is open: ${d.lines()}")
    }

    /** The offer for X taken while X's editor stands under vault health; its save made, Ok, and not waiting on this computer. */
    private fun Open.offerTakenOverXsEditor() {
        editorOfX()
        offerForX()
        assertTrue(newPassword in showing(d, newPassword), "control: the offer is on show: ${d.lines()}")
        assertTrue(d.press(newPassword), "control: the offer takes the press")
        val s = assertNotNull(watched.saves.singleOrNull(), "control: the offer made one save: ${watched.saves.size}")
        assertEquals(ActionResult.Ok, s.result, "control: the offer's save ended Ok")
        assertNotEquals(ContentNoticeKind.QUEUED, s.noticeKind, "control: the save reached the server, it does not wait")
        assertTrue(save in showing(d, save), "control: X's editor is on show again: ${d.lines()}")
    }

    /** The open editor closed by its Cancel (and its Discard, where it asks). */
    private fun Open.leaveTheEditor() {
        assertTrue(d.press(cancel), "control: Cancel takes the press: ${d.lines()}")
        if (discard in d.lines()) assertTrue(d.pressLast(discard), "control: Discard takes the press: ${d.lines()}")
        assertFalse(save in d.lines(), "control: the editor is closed: ${d.lines()}")
    }

    @Test
    fun anOfferSavedUnderTheLoginsOpenEditorIsSaidOnceAboveTheViewOnShowUntilItsClose() = open { o ->
        o.offerTakenOverXsEditor()
        val over = o.d.lines()
        assertEquals(1, over.count { it == said }, "the offer's end is said once, above X's open editor: $over")
        val field = over.indexOfFirst { X in it && it != said }
        assertTrue(field >= 0 && over.indexOf(said) < field, "it stands above the editor, before its field holding X's name: $over")
        o.leaveTheEditor()
        val detail = o.d.lines()
        assertEquals(1, detail.count { it == said }, "it still stands over X's detail once the editor is left: $detail")
        assertFalse(savedStep in detail, "no page step is set for that save: $detail")
        assertTrue(o.d.press(back), "control: Back goes to the list: ${o.d.lines()}")
        val list = o.d.lines()
        assertTrue(edit !in list && X in list, "control: the list is on show: $list")
        assertEquals(1, list.count { it == said }, "it still stands over the list, the next view on show: $list")
        assertTrue(o.pressCloseUnder(said, close), "its Close takes the press: $list")
        assertFalse(said in o.d.lines(), "its Close takes it away: ${o.d.lines()}")
        assertTrue(o.d.press(X), "control: X's row opens it again: ${o.d.lines()}")
        val again = o.d.lines()
        assertFalse(said in again || savedStep in again, "nothing of it is said again on the next view drawn: $again")
        o.lockAndUnlock(save)
        val unlocked = o.d.lines()
        assertTrue(X in unlocked && save !in unlocked, "control: the vault is open again on its list: $unlocked")
        assertFalse(said in unlocked, "nor at the next unlock: $unlocked")
    }

    @Test
    fun anOfferSavedUnderTheLoginsOpenEditorIsSaidBeforeALockAndNotAgainAtTheNextUnlock() = open { o ->
        o.offerTakenOverXsEditor()
        val over = o.d.lines()
        assertEquals(1, over.count { it == said }, "the offer's end is said once, above X's open editor, before any lock: $over")
        o.lockAndUnlock(save)
        val unlocked = o.d.lines()
        assertTrue(X in unlocked && save !in unlocked, "control: the vault is open again on its list: $unlocked")
        assertFalse(said in unlocked || savedStep in unlocked, "the lock that came first takes it, and the next unlock says nothing of it: $unlocked")
    }
}

/** The offered login's name: what the approved words name. */
private const val X = "Bank X1"

/** The offered login's password before the offer: a seeded secret of seven characters. */
private const val X_PW = "xpw4417"
