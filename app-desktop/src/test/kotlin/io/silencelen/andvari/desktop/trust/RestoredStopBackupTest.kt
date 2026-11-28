package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.ExportView
import io.silencelen.andvari.core.app.InstanceCardState
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeDesktopAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The backup panel of a copy stopped at a jump of the server's change counter, over the fake: the shared code's line
 * for it, and no attached files offered (a stopped server is asked for none). A forked or offline copy keeps the tick.
 */
class RestoredStopBackupTest {
    private class At(val api: FakeDesktopAppApi, val m: TrustModel) {
        val c: VaultContent get() = assertNotNull(m.content.value)
    }

    private fun unlocked(): At {
        val api = FakeScenes.desktopAt(FakeScene.LOCKED)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L })
        m.onSnapshot(api.snapshot)
        m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
        return At(api, m)
    }

    private fun At.stop() {
        api.script.jumpStopsTheCopy()
        m.onSnapshot(api.snapshot)
    }

    /** The backup's panel, opened. */
    private fun At.backup(): ExportView {
        assertEquals(ActionResult.Ok, runBlocking { c.openExport(ExportKind.BACKUP) })
        return assertNotNull(c.state.exporting)
    }

    private fun At.tickShown(): Boolean = filesTickShown(api.snapshot.account)

    private fun tickWords(v: ExportView): String = UiText.ph(Placeholder.EXPORT_FILES, sizeText(v.attachmentBytes)).shown()

    private fun At.drawn(v: ExportView): List<String> {
        val d = RestoreTestKit.Drawn { ExportPanel(m, c, v) }
        try {
            return d.lines()
        } finally {
            d.close()
        }
    }

    @Test
    fun theBackupPanelOfAStoppedCopySaysItsLineAndOffersNoFiles() {
        val open = unlocked()
        open.backup()
        assertTrue(open.tickShown(), "a copy that is not stopped offers the files")
        val a = unlocked()
        a.stop()
        val v = a.backup()
        assertEquals(CopyKey.RESTORED_EXPORT_NOTE.english, v.offlineNote, "the shared code's line for a stopped copy")
        assertFalse(a.tickShown())
    }

    @Test
    fun theDrawnPanelOfAStoppedCopyHasNoTick() {
        val open = unlocked()
        val shown = open.backup()
        assertTrue(tickWords(shown) in open.drawn(shown), "drawn where the copy is not stopped")
        val a = unlocked()
        a.stop()
        val v = a.backup()
        val drawn = a.drawn(v)
        assertTrue(UiText.Plain(assertNotNull(v.offlineNote)).shown() in drawn, drawn.toString())
        assertFalse(tickWords(v) in drawn, drawn.toString())
        assertFalse(v.includeAttachments, "the export starts with the files left out")
    }

    /**
     * What is so: the files ticked on an open backup panel, then the stop. The panel stays open on the same content, the
     * files stay asked for while the tick is no longer drawn, and the panel keeps the note it was opened with (none).
     */
    @Test
    fun aFilesTickSetBeforeTheStopStaysAskedForWithTheTickHidden() {
        val a = unlocked()
        val c = a.c
        val opened = a.backup()
        assertNull(opened.offlineNote)
        c.setExportAttachments(true)
        val ticked = assertNotNull(c.state.exporting)
        assertTrue(ticked.includeAttachments)
        assertTrue(tickWords(ticked) in a.drawn(ticked), "drawn before the stop")
        a.stop()
        assertSame(c, a.m.content.value, "the same content")
        val v = assertNotNull(c.state.exporting, "the panel stays open")
        assertTrue(v.includeAttachments, "the files stay asked for")
        assertFalse(a.tickShown(), "the tick is no longer drawn")
        assertFalse(tickWords(v) in a.drawn(v))
        assertNull(v.offlineNote, "the note is the one the panel was opened with")
    }

    @Test
    fun aForkedCopyKeepsTheTick() {
        val a = unlocked()
        a.api.script.cardForked()
        a.api.script.changed()
        a.m.onSnapshot(a.api.snapshot)
        assertIs<InstanceCardState.Stopped>(assertNotNull(a.api.snapshot.instance).card)
        a.backup()
        assertTrue(a.tickShown())
    }

    @Test
    fun anOfflineCopyKeepsTheTick() {
        val a = unlocked()
        assertNotNull(a.api.fakeContent).setOffline(true)
        a.m.onSnapshot(a.api.snapshot)
        val v = a.backup()
        assertTrue(a.tickShown())
        assertTrue(tickWords(v) in a.drawn(v))
    }
}
