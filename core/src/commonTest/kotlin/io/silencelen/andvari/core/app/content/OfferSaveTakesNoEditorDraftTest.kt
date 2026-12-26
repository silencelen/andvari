package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.content.EditorDraftBed.Companion.ADDED
import io.silencelen.andvari.core.app.content.EditorDraftBed.Companion.NAME
import io.silencelen.andvari.core.app.content.EditorDraftBed.Companion.OLD_PASSWORD
import io.silencelen.andvari.core.app.content.EditorDraftBed.Companion.STORED
import io.silencelen.andvari.core.app.content.EditorDraftBed.Companion.TYPED_USERNAME
import io.silencelen.andvari.core.app.content.EditorDraftBed.Companion.bounded
import io.silencelen.andvari.core.app.content.EditorDraftBed.Companion.changedElsewhere
import io.silencelen.andvari.core.app.content.EditorDraftBed.Companion.takeNewPasswordOffer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The weak-password offer's save of a login while that login's editor is open with work not saved in its file draft.
 * The offer's save is made exactly as the Android and desktop apps make it ([EditorDraftBed.takeNewPasswordOffer]:
 * their takeNewPasswordOffer, app-android VaultHealthScreens.kt:156-184 and app-desktop VaultHealthScreens.kt:146-169),
 * after vault health was opened over the editor and the login's check begun. It is not the editor's Save, so it must
 * take nothing of the editor's draft: not its added file, not its removal of a stored file, and it must keep no save
 * for the next unlock. The editor's own Save ([EditorSaveSeam.saveLogin]) in the same scene still takes its draft.
 */
class OfferSaveTakesNoEditorDraftTest {
    /**
     * PROVES: an offer's save that fails while the login's editor holds an added file keeps nothing. After a lock, the
     * next unlock and its first sync the login holds neither the password the offer made nor the editor's file, no kept
     * save is finished, and the next unlock says the editor's unsaved work, as it does today.
     *
     * RED TODAY: the offer's saveLogin (ContentController.kt:964) calls write() with no fromEditor (:988), whose default
     * is true (:1072), so write() takes the editor's draft (:1080). Its added file makes keepSave (:1093) keep a save
     * whose document holds the made password and the editor's file (:1180-1188, :1182). The file's upload then fails
     * (:1103-1104) and the save answers failed, but the kept save stays: the first sync after the unlock
     * (resumeKeptSaves, :3189) finishes it (finishKept, :1559; its put :1498-1501) and says it done (:1598-1607). So the
     * vault holds a password the site never got.
     *
     * GREEN: write() takes the draft only for a save marked as the editor's own; the offer's unmarked input takes none,
     * so there is no keepSave, no upload, and the put alone fails and leaves this device's copy (the copy dies with the
     * session here), leaving nothing to finish.
     */
    @Test
    fun anOfferSaveThatFailsWhileTheEditorHoldsAFile_keepsNothing_andTheNextUnlockFinishesNothing() = bounded {
        val b = EditorDraftBed(durable = false)
        val login = b.serveLogin()
        b.openEditor(login)
        b.c.openHealth()
        b.c.checkLogin(login)
        b.r.server.noConnection = true
        val (made, answer) = takeNewPasswordOffer(b.c, login)
        assertNotEquals(ActionResult.Ok, answer, "bed: the offer's save failed")
        assertEquals(listOf(ADDED), b.draftAdded(), "bed: the editor's draft still holds its file")

        b.lock()
        b.unlockAgain()
        val said = b.c.state.lockCut.map { it.kind to it.name }
        b.r.server.noConnection = false
        assertEquals(ActionResult.Ok, b.c.syncQuietly(), "bed: the first sync after the unlock")

        val stored = b.serverDoc(login)
        assertFalse(stored.login?.password == made, "the login holds the password of the offer whose save failed: a kept save of it was finished after the unlock")
        assertEquals(OLD_PASSWORD, stored.login?.password, "the login keeps its password")
        assertFalse(ADDED in b.serverFiles(login), "the editor's file was stored without the editor's Save: ${b.serverFiles(login)}")
        assertNotEquals(ContentCopy.KEPT_SAVE_DONE, b.c.state.notice, "a kept save was finished at the first sync")
        assertEquals(0, b.c.keptSavesWaiting(), "no kept save waits")
        assertEquals(listOf(LockCutKind.EDIT to NAME), said, "the next unlock says the editor's unsaved work")
    }

    /**
     * CONTROL of the case above, green today and with the change: in the same scene the editor's own Save, failing the
     * same way, is kept with the editor's file and its typed change, and the first sync after the next unlock finishes
     * it (ContentController.kt:1093, :1103-1104, then :3189, :1559).
     */
    @Test
    fun theEditorsOwnSaveThatFailsTheSameWay_isKeptWithItsFile_andTheNextUnlockFinishesIt() = bounded {
        val b = EditorDraftBed(durable = false)
        val login = b.serveLogin()
        val form = b.openEditor(login)
        b.r.server.offline = true
        val answer = EditorSaveSeam.saveLogin(b.c, login, b.typed(form, TYPED_USERNAME), b.r.personal)
        assertNotEquals(ActionResult.Ok, answer, "bed: the editor's save failed")

        b.lock()
        b.unlockAgain()
        b.r.server.offline = false
        assertEquals(ActionResult.Ok, b.c.syncQuietly(), "bed: the first sync after the unlock")

        val stored = b.serverDoc(login)
        assertTrue(ADDED in b.serverFiles(login), "the editor's own save, kept, is finished with the editor's file: ${b.serverFiles(login)}")
        assertEquals(TYPED_USERNAME, stored.login?.username, "and with what the editor typed")
        assertEquals(OLD_PASSWORD, stored.login?.password, "and the password the login had")
        assertEquals(0, b.c.keptSavesWaiting(), "no kept save waits")
    }

    /**
     * PROVES: an offer's save that lands while the login's editor holds an added file and has taken a stored file off
     * stores the made password and nothing of the editor's: the login does not hold the added file and still holds the
     * removed one, the editor's draft is as it was, and the editor's own Save is then refused as changed elsewhere, as it
     * is today.
     *
     * RED TODAY: write() takes the editor's draft for the offer's save (ContentController.kt:988, default :1072, :1080),
     * uploads its added file (:1103) and puts the login with the draft's files (:1110: the document's files less the
     * draft's removals, plus its additions; the put :1119). Answered Ok, it lets the draft go (:1141-1146).
     *
     * GREEN: write() takes the draft only for a save marked as the editor's own; the offer's put carries the login's
     * files as stored and the draft stays open for the editor.
     */
    @Test
    fun anOfferSaveThatLandsWhileTheEditorHasChangedFiles_storesNoneOfThem_andLeavesTheDraftAsItWas() = bounded {
        val b = EditorDraftBed(durable = true)
        val login = b.serveLogin(storedFile = true)
        val form = b.openEditor(login, removeStored = true)
        b.c.openHealth()
        b.c.checkLogin(login)
        val (made, answer) = takeNewPasswordOffer(b.c, login)
        assertEquals(ActionResult.Ok, answer, "bed: the offer's save was made")
        assertTrue(b.serverDoc(login).login?.password == made, "bed: the login holds the password the offer made")

        assertFalse(ADDED in b.serverFiles(login), "the offer's save stored the file added in the open editor: ${b.serverFiles(login)}")
        assertTrue(STORED in b.serverFiles(login), "the offer's save took off the stored file the open editor removed: ${b.serverFiles(login)}")
        assertEquals(listOf(ADDED), b.draftAdded(), "the editor's draft still holds its added file")
        assertTrue(b.draftKept().none { it == STORED }, "the editor's draft still has the stored file taken off: ${b.draftKept()}")
        assertEquals(changedElsewhere, EditorSaveSeam.saveLogin(b.c, login, b.typed(form), b.r.personal), "the editor's own Save is refused as changed elsewhere")
        assertTrue(b.serverDoc(login).login?.password == made, "the made password stays")
        assertEquals(listOf(ADDED), b.draftAdded(), "the refused Save leaves the draft as it was")
    }

    /**
     * CONTROL of the case above, green today and with the change: in the same scene the editor's own Save takes its
     * draft: the added file is stored, the removed one is taken off, the typed change is saved and the draft is let go
     * (ContentController.kt:1080, :1110, :1141-1146).
     */
    @Test
    fun theEditorsOwnSave_storesTheFileItAdded_andTakesOffTheFileItRemoved() = bounded {
        val b = EditorDraftBed(durable = true)
        val login = b.serveLogin(storedFile = true)
        val form = b.openEditor(login, removeStored = true)
        assertEquals(ActionResult.Ok, EditorSaveSeam.saveLogin(b.c, login, b.typed(form, TYPED_USERNAME), b.r.personal), "bed: the editor's save was made")

        assertEquals(listOf(ADDED), b.serverFiles(login), "the editor's own Save stores its added file and takes off the one it removed")
        assertEquals(TYPED_USERNAME, b.serverDoc(login).login?.username, "with what the editor typed")
        assertEquals(OLD_PASSWORD, b.serverDoc(login).login?.password, "and the password the login had")
        assertNull(b.c.state.attachmentDraft, "the draft is let go with the Save")
    }
}
