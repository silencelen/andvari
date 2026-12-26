package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * An editor the iPhone lets go of from outside it is told: where the content on show is replaced under an editor (a
 * policy's removal of the copy, a followed move), the engine hears once that the editor was let go
 * ([AppApi.editorLetGoAfterClose]); where the item an editor shows is gone from the content, that content hears it
 * ([VaultContent.editorItemGone]) while the editor still stands, before its draft closes. With no editor, neither.
 */
class IphoneEditorLetGoToldTest {
    /** The content with what the model asks of it heard in order, and its item gone from it at [gone]. */
    private class Heard(private val inner: VaultContent, private val heard: MutableList<String>) : VaultContent by inner {
        var gone = false

        override fun itemDetail(itemId: String) = if (gone) null else inner.itemDetail(itemId)

        override fun editorItemGone() {
            heard += "gone"
            inner.editorItemGone()
        }

        override fun closeAttachmentDraft() {
            heard += "close"
            inner.closeAttachmentDraft()
        }
    }

    /** The fake, its content [Heard] (one per content it opens), counting the reports that an editor was let go. */
    private class Counting(val fake: FakeAppApi) : AppApi by fake {
        val heard = ArrayList<String>()
        var letGo = 0

        /** A content handed in place of the fake's, as a new composition of the vault hands one; null: the fake's. */
        var replaced: VaultContent? = null
        private var from: VaultContent? = null
        private var made: Heard? = null

        val counted: Heard? get() = made

        override val content: VaultContent?
            get() = replaced ?: fake.content?.let { now ->
                if (now !== from) {
                    from = now
                    made = Heard(now, heard)
                }
                made
            }

        override fun editorLetGoAfterClose() {
            letGo++
        }
    }

    private class Bed {
        val crashes = Crashes()
        val api = Counting(fake(FakeScene.VAULTS))
        val m: IphoneTrustModel = model(api, crashes)
        val bank: String

        init {
            api.fake.askOff()
            assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: the vault is open")
            val f = assertNotNull(api.fake.fakeContent, "the bed: the vault's content")
            bank = f.seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Bank", "rowan-k", "k7-held-word", "")
            m.onSnapshot(api.snapshot)
        }

        /** Bank's page and its editor, opened, with typing in it: the editor's number. */
        fun edit(): Long {
            m.openItem(bank)
            assertEquals(bank, m.itemOnShow.value?.itemId, "the bed: Bank's page")
            m.openItemEditor(bank)
            val n = assertNotNull(m.itemOnShow.value?.editor, "the bed: Bank's editor stands").number
            m.editorChanged(n)
            return n
        }

        /** The vault composed again with the same account, and the model told: the content it hands is a new one. */
        fun replaceContent() {
            api.replaced = assertNotNull(fake(FakeScene.VAULTS).content, "the bed: another open content")
            m.onSnapshot(api.snapshot)
        }
    }

    // ---- the content replaced under an editor ----

    /** Attack: an item's editor dropped by a new content, and the engine never told (or told at every snapshot). */
    @Test
    fun anItemsEditorDroppedByANewContentIsToldOnce() {
        val b = Bed()
        b.edit()
        b.replaceContent()
        assertNull(b.m.itemOnShow.value, "the page and its editor went with their content")
        // Before this change: the model never calls editorLetGoAfterClose (0).
        assertEquals(1, b.api.letGo, "told once that the editor was let go")
        b.m.onSnapshot(b.api.snapshot)
        assertEquals(1, b.api.letGo, "not again for the same content")
        b.crashes.none()
    }

    /** Attack: a new item's editor dropped by a new content, and the engine never told. */
    @Test
    fun aNewItemsEditorDroppedByANewContentIsToldOnce() {
        val b = Bed()
        b.m.openAddingItem("login")
        val n = assertNotNull(b.m.addingItem, "the bed: the new item's editor stands").number
        b.m.editorChanged(n)
        b.replaceContent()
        assertNull(b.m.addingItem, "the new item's editor went with its content")
        // Before this change: the model never calls editorLetGoAfterClose (0).
        assertEquals(1, b.api.letGo, "told once that the editor was let go")
        b.crashes.none()
    }

    /** Attack: the engine told of an editor where none stood. */
    @Test
    fun aNewContentWithNoEditorTellsNothing() {
        val b = Bed()
        b.m.openItem(b.bank)
        assertNull(b.m.itemOnShow.value?.editor, "the bed: a page with no editor")
        b.replaceContent()
        assertEquals(0, b.api.letGo, "no editor, nothing told")
        b.crashes.none()
    }

    // ---- the item gone under its editor ----

    /** Attack: the editor's draft let go first, or the content never told, when the item goes under its editor. */
    @Test
    fun anItemGoneUnderItsEditorIsToldToTheContentBeforeTheDraftCloses() {
        val b = Bed()
        b.edit()
        val c = assertNotNull(b.api.counted, "the bed: the content on show is the counted one")
        b.api.heard.clear()
        c.gone = true
        assertNull(b.m.itemOnShowDetail(), "no detail: the item is gone here")
        assertNull(b.m.itemOnShow.value, "the page and its editor went")
        // Before this change: only "close" is heard; the content never hears editorItemGone.
        assertEquals(listOf("gone", "close"), b.api.heard, "told the item went, then the draft closed")
        assertEquals(0, b.api.letGo, "the content stays: the engine hears no let-go of a replaced content")
        b.crashes.none()
    }

    /** Attack: the content told of an editor where only the item's page stood. */
    @Test
    fun anItemGoneUnderItsPageAloneTellsTheContentNothing() {
        val b = Bed()
        b.m.openItem(b.bank)
        val c = assertNotNull(b.api.counted, "the bed: the content on show is the counted one")
        b.api.heard.clear()
        c.gone = true
        assertNull(b.m.itemOnShowDetail(), "no detail: the item is gone here")
        assertTrue("gone" !in b.api.heard, "no editor, nothing told: ${b.api.heard}")
        b.crashes.none()
    }
}
