package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.GeneratorSettings
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.content.ContentCopy
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.LockCutKind
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeDesktopAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.client.items.ItemFailure
import io.silencelen.andvari.desktop.trust.EditorGenerateRig.showing
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Vault health's offer of a new password taken on the computer's drawn vault page while the login's own editor is open
 * with its files changed: the login's stored file taken off with the editor's Remove, and a file added. The offer's save
 * (takeNewPasswordOffer, VaultHealthScreens.kt:146-169, its save at :160) is not the editor's Save, so it takes nothing
 * of the editor's draft and keeps no save of its own. The editor's own Save (saveTyped, VaultItemsScreens.kt:1604 and
 * :1656-1662) in the same scene still takes the draft.
 */
class OfferSaveTakesNoEditorDraftOnTheComputerTest {
    private val newPassword = UiText.ph(Placeholder.HEALTH_NEW_PASSWORD).shown()
    private val edit = UiText.ph(Placeholder.ITEM_EDIT_BUTTON).shown()
    private val save = UiText.ph(Placeholder.ITEM_SAVE).shown()
    private val removeFile = UiText.ph(Placeholder.ATTACHMENT_REMOVE).shown()

    /**
     * [inner] as the screen sees it: each password it makes is kept in [made], each report of unsaved work in [reports],
     * each login save's answer in [answers].
     */
    private class Watch(private val inner: VaultContent) : VaultContent by inner {
        val made = ArrayList<String>()
        val reports = ArrayList<Boolean>()
        val answers = ArrayList<ActionResult>()

        override fun generatePassword(settings: GeneratorSettings): String = inner.generatePassword(settings).also { made += it }

        override fun editorUnsaved(unsaved: Boolean) {
            reports += unsaved
            inner.editorUnsaved(unsaved)
        }

        override suspend fun saveLogin(itemId: String?, input: LoginInput, vaultId: String?): ActionResult =
            inner.saveLogin(itemId, input, vaultId).also { answers += it }
    }

    /** The open vault of the fake app with one login, X, which holds one stored file, drawn. */
    private class Open {
        val api: FakeDesktopAppApi = FakeScenes.desktopAt(FakeScene.VAULTS)
        val fake: FakeVaultContent = assertNotNull(api.fakeContent, "bed: the vault is open")
        val x: String = fake.seed(FakeVaultContent.PERSONAL_VAULT_ID, ItemDoc(type = "login", name = X, login = LoginData(username = "ana", password = X_PW, uris = listOf("https://bank.example"))))

        init {
            fake.seedAttachment(x, X_FILE, byteArrayOf(1, 2, 3))
        }

        val watch = Watch(fake)
        val m = TrustModel(EditorGenerateRig.WithContent(api, watch), CoroutineScope(Dispatchers.Unconfined), { 0L }).also { it.onSnapshot(api.snapshot) }
        val d = RestoreTestKit.Drawn { VaultItemsSection(m) }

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

    /**
     * X's row pressed, then its Edit: X's editor open. X's stored file taken off with the editor's Remove, then a file
     * added as the editor's Add hands a picked file to the content; the editor reports work not saved.
     */
    private fun Open.xsEditorWithItsFilesChanged() {
        assertTrue(d.press(X), "bed: X's row opens it: ${d.lines()}")
        assertTrue(edit in showing(d, edit), "bed: Edit is drawn: ${d.lines()}")
        assertTrue(d.press(edit), "bed: Edit takes the press")
        assertTrue(save in showing(d, save), "bed: X's editor is open: ${d.lines()}")
        assertTrue(d.lines().any { X_FILE in it }, "bed: the editor lists X's file: ${d.lines()}")
        assertTrue(d.press(removeFile), "bed: Remove takes the press: ${d.lines()}")
        assertFalse(d.lines().any { X_FILE in it }, "bed: X's file is no longer listed: ${d.lines()}")
        assertEquals(ActionResult.Ok, runBlocking { watch.addAttachment(ADDED_FILE, byteArrayOf(7, 8, 9)) }, "bed: the file is added")
        assertTrue(d.lines().any { ADDED_FILE in it }, "bed: the editor lists the added file: ${d.lines()}")
        assertEquals(true, watch.reports.lastOrNull(), "bed: X's editor reports work not saved: ${watch.reports}")
        assertEquals(listOf(ADDED_FILE), fake.state.attachmentDraft?.added?.map { it.name }, "bed: X's draft holds the added file")
    }

    /** Vault health open over X's editor, its verdict that the site refused X's password recorded: the offer for X stands. */
    private fun Open.offerForX() {
        fake.openHealth()
        fake.checkLogin(x)
        assertFalse(runBlocking { fake.recordCheck(x, "bad") } is ActionResult.Failed, "bed: the verdict is recorded")
        assertEquals(x, fake.state.health?.offerBad?.itemId, "bed: the offer stands for X")
        assertTrue(newPassword in showing(d, newPassword), "bed: the offer is on show: ${d.lines()}")
    }

    /** The names of X's files as the content holds them now. */
    private fun Open.xFiles(): List<String> = fake.itemDetail(x)?.attachments.orEmpty().map { it.name }

    /**
     * PROVES: on the computer, the offer's save that fails while X's editor holds an added file keeps no save of its own,
     * so nothing is left that a later unlock could finish with the made password and the editor's file; and the next
     * unlock says X's unsaved edit, as it does today.
     *
     * RED TODAY: the offer's saveLogin (VaultHealthScreens.kt:160) reaches core's write() with no fromEditor
     * (ContentController.kt:988), whose default is true (:1072), so write() takes X's draft (:1080) and, the draft
     * holding an added file, keeps the save (:1093, :1180-1188) before its upload fails (:1103-1104): one kept save waits
     * (keptSavesWaiting, :3012-3018). The fake app keeps nothing across its own lock (it reopens its content with no host
     * storage: FakeAppApi.kt:493-498, FakeVaultContent.kt:93-96, ContentController.kt:123-124), so the finish after the
     * next unlock cannot be seen here: core's OfferSaveTakesNoEditorDraftTest shows it.
     *
     * GREEN: write() takes the draft only for a save marked as the editor's own; the offer's save keeps nothing.
     */
    @Test
    fun anOfferSaveThatFailsWhileXsEditorHoldsAFile_keepsNoSave_andTheNextUnlockSaysTheEdit() = open { o ->
        o.xsEditorWithItsFilesChanged()
        o.offerForX()
        o.fake.failNextWith(ItemFailure.Refused("forbidden", 403))
        assertTrue(o.d.press(newPassword), "bed: the offer takes the press")
        o.d.lines()
        assertTrue(o.watch.answers.singleOrNull()?.let { it !is ActionResult.Ok } == true, "bed: the offer's save failed: ${o.watch.answers}")
        assertEquals(listOf(ADDED_FILE), o.fake.state.attachmentDraft?.added?.map { it.name }, "bed: X's draft still holds its file")

        assertEquals(0, o.fake.keptSavesWaiting(), "the failed offer kept a save, holding the made password and the editor's file, for a later unlock to finish")
        o.api.lock()
        runBlocking { o.api.unlock(assertNotNull(o.api.snapshot.locked, "bed: locked"), FakeScenes.PASSWORD) }
        val next = assertNotNull(o.api.fakeContent, "bed: unlocked again")
        assertEquals(listOf(LockCutKind.EDIT to X), next.state.lockCut.map { it.kind to it.name }, "the next unlock says X's edit was cut")
        runBlocking { next.syncQuietly() }
        assertEquals(X_PW, next.revealSecret(o.x, SecretField.PASSWORD), "X keeps its password")
        assertEquals(listOf(X_FILE), next.itemDetail(o.x)?.attachments.orEmpty().map { it.name }, "X holds its own file and none of the editor's")
    }

    /**
     * CONTROL of the case above, green today and with the change: in the same scene X's own Save, failing the same way,
     * keeps its save with the editor's file (saveTyped, VaultItemsScreens.kt:1604, :1658; core ContentController.kt:1080,
     * :1093).
     */
    @Test
    fun xsOwnSaveThatFailsTheSameWay_keepsItsSaveWithTheEditorsFile() = open { o ->
        o.xsEditorWithItsFilesChanged()
        o.fake.failNextWith(ItemFailure.Refused("forbidden", 403))
        assertTrue(o.d.press(save), "bed: X's Save takes the press")
        o.d.lines()
        assertTrue(o.watch.answers.singleOrNull()?.let { it !is ActionResult.Ok } == true, "bed: X's save failed: ${o.watch.answers}")
        assertEquals(1, o.fake.keptSavesWaiting(), "X's own Save keeps its save with the editor's file")
        assertEquals(listOf(X_FILE), o.xFiles(), "nothing of it is stored yet")
    }

    /**
     * PROVES: on the computer, the offer's save that lands while X's editor holds an added file and has taken X's stored
     * file off stores the made password and nothing of the editor's: X does not hold the added file and still holds its
     * stored one, the editor's draft is as it was, and the editor's Save is then refused as changed elsewhere, as today.
     *
     * RED TODAY: the offer's saveLogin (VaultHealthScreens.kt:160) reaches core's write() with the default fromEditor
     * (ContentController.kt:988, :1072), which takes X's draft (:1080), puts X with the draft's files (:1110, :1119) and,
     * answered Ok, lets the draft go (:1141-1146).
     *
     * GREEN: write() takes the draft only for a save marked as the editor's own; the offer's put carries X's files as
     * stored, and the draft stays open for the editor.
     */
    @Test
    fun anOfferSaveThatLandsWhileXsEditorHasChangedFiles_storesNoneOfThem_andTheEditorsSaveIsRefused() = open { o ->
        o.xsEditorWithItsFilesChanged()
        o.offerForX()
        assertTrue(o.d.press(newPassword), "bed: the offer takes the press")
        o.d.lines()
        assertEquals(listOf<ActionResult>(ActionResult.Ok), o.watch.answers, "bed: the offer's save was made")
        assertEquals(o.watch.made.lastOrNull(), o.fake.revealSecret(o.x, SecretField.PASSWORD), "bed: X holds the password the offer made")

        assertFalse(ADDED_FILE in o.xFiles(), "the offer's save stored the file added in X's open editor: ${o.xFiles()}")
        assertTrue(X_FILE in o.xFiles(), "the offer's save took off X's stored file the open editor removed: ${o.xFiles()}")
        assertEquals(listOf(ADDED_FILE), o.fake.state.attachmentDraft?.added?.map { it.name }, "X's draft still holds its added file")
        assertTrue(save in showing(o.d, save), "X's editor, open before the offer, is back: ${o.d.lines()}")
        assertTrue(o.d.press(save), "X's Save takes the press")
        val line = ContentCopy.forRefusal("item_changed", 409, ContentCopy.During.SAVE)
        assertTrue(line in showing(o.d, line), "X's editor says it changed elsewhere: ${o.d.lines()}")
        assertEquals(listOf<ActionResult>(ActionResult.Ok), o.watch.answers, "X's refused Save saves nothing")
        assertEquals(o.watch.made.lastOrNull(), o.fake.revealSecret(o.x, SecretField.PASSWORD), "the made password stays")
    }

    /**
     * CONTROL of the case above, green today and with the change: in the same scene X's own Save takes its draft: the
     * added file is stored and the removed one taken off (saveTyped, VaultItemsScreens.kt:1604, :1658; core
     * ContentController.kt:1080, :1110).
     */
    @Test
    fun xsOwnSave_storesTheFileItAdded_andTakesOffTheFileItRemoved() = open { o ->
        o.xsEditorWithItsFilesChanged()
        assertTrue(o.d.press(save), "bed: X's Save takes the press")
        o.d.lines()
        assertEquals(listOf<ActionResult>(ActionResult.Ok), o.watch.answers, "bed: X's save was made")
        assertEquals(listOf(ADDED_FILE), o.xFiles(), "X's own Save stores its added file and takes off the one it removed")
        assertEquals(X_PW, o.fake.revealSecret(o.x, SecretField.PASSWORD), "X keeps its password")
    }

    private companion object {
        const val X = "Bank X1"

        /** X's made-up stored password. */
        const val X_PW = "old-pw-fake"

        /** X's own stored file, and a file added in X's editor. */
        const val X_FILE = "bank-letter.txt"
        const val ADDED_FILE = "trip-list.txt"
    }
}
