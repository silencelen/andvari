package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.content.EditorDraftBed.Companion.ADDED
import io.silencelen.andvari.core.app.content.EditorDraftBed.Companion.STORED
import io.silencelen.andvari.core.app.content.EditorDraftBed.Companion.TYPED_USERNAME
import io.silencelen.andvari.core.app.content.EditorDraftBed.Companion.bounded
import io.silencelen.andvari.core.client.PasskeyRecord
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A passkey's removal from a login ([VaultContent.removePasskey]) while that login's editor is open with work not saved
 * in its file draft. The removal is not the editor's Save, so it must take nothing of the editor's draft. The editor's
 * own Save ([EditorSaveSeam.saveLogin]) in the same scene still takes its draft and keeps the passkey.
 */
class PasskeyRemovalTakesNoEditorDraftTest {
    private val record = PasskeyRecord(
        credentialId = "Y3JlZC1vbmUtc2l4dGVlbg", rpId = "bank.example.com", rpName = "Bank", userHandle = "dXNlci1oYW5kbGU",
        userName = "ana@bank.example.com", userDisplayName = "Ana", alg = -7, privateKey = "S0VZLUJZVEVTLU5PVC1QUklOVEVE", createdAt = 1_000L,
    )

    /**
     * PROVES: a passkey's removal while the login's editor holds an added file and has taken a stored file off removes
     * the passkey and nothing else: the login does not hold the added file, still holds the removed one, and the
     * editor's draft is as it was.
     *
     * RED TODAY: removePasskey (ContentController.kt:2267-2276) calls write() with no fromEditor (:2275), whose default
     * is true (:1072), so write() takes the editor's draft (:1080): it uploads the added file (:1103), puts the login
     * with the draft's files (:1110, the put :1119) and, answered Ok, lets the draft go (:1141-1146).
     *
     * GREEN: removePasskey passes the non-editor mark (as savePasskey does already, :2311 and :2313), so its put is the
     * stored login without its passkey and the draft stays open for the editor.
     */
    @Test
    fun aPasskeyRemovalWhileTheEditorHasChangedFiles_storesNoneOfThem_andLeavesTheDraftAsItWas() = bounded {
        val b = EditorDraftBed(durable = true)
        val login = b.serveLogin(passkey = record, storedFile = true)
        assertNotNull(b.c.itemDetail(login)?.passkey, "bed: the login shows its passkey")
        b.openEditor(login, removeStored = true)
        assertEquals(ActionResult.Ok, b.c.removePasskey(login), "bed: the removal was made")

        assertFalse(ADDED in b.serverFiles(login), "the removal stored the file added in the open editor: ${b.serverFiles(login)}")
        assertTrue(STORED in b.serverFiles(login), "the removal took off the stored file the open editor removed: ${b.serverFiles(login)}")
        assertNull(b.serverDoc(login).login?.passkey, "the passkey is gone")
        assertEquals(listOf(ADDED), b.draftAdded(), "the editor's draft still holds its added file")
        assertTrue(b.draftKept().none { it == STORED }, "the editor's draft still has the stored file taken off: ${b.draftKept()}")
    }

    /**
     * CONTROL of the case above, green today and with the change: in the same scene the editor's own Save takes its
     * draft (the added file stored, the removed one taken off, the draft let go: ContentController.kt:1080, :1110,
     * :1141-1146) and keeps the login's passkey as stored.
     */
    @Test
    fun theEditorsOwnSaveOfALoginWithAPasskey_takesItsDraft_andKeepsThePasskey() = bounded {
        val b = EditorDraftBed(durable = true)
        val login = b.serveLogin(passkey = record, storedFile = true)
        val form = b.openEditor(login, removeStored = true)
        assertEquals(ActionResult.Ok, EditorSaveSeam.saveLogin(b.c, login, b.typed(form, TYPED_USERNAME), b.r.personal), "bed: the editor's save was made")

        assertEquals(listOf(ADDED), b.serverFiles(login), "the editor's own Save stores its added file and takes off the one it removed")
        assertEquals(record.credentialId, b.serverDoc(login).login?.passkey?.credentialId, "the passkey stays")
        assertEquals(TYPED_USERNAME, b.serverDoc(login).login?.username, "with what the editor typed")
        assertNull(b.c.state.attachmentDraft, "the draft is let go with the Save")
    }
}
