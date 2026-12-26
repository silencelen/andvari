package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.STRONG
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cacheName
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.client.session.PolicyWipeMarks
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Under a server's rule that forbids copies on devices, the run closes the open vault and, with it, an open editor that
 * held typing not saved or files added; then the copy's deletion is refused (here: the cache file's delete fails), so the
 * copy stays at rest, counted, and nothing is said yet. A later run removes it: at the next start, or at an opening in the
 * same process. Its notice must still say only that every change saved had synced, never that nothing was lost. Before
 * the change, that later notice was made from the count alone, which did not keep the editor's note, and said that
 * nothing was lost. With no editor work, it still says that nothing was lost.
 *
 * The bed: a copy at rest with "Bank" synced, the vault open, Bank's editor open; the rule heard with the delete failing.
 */
class EditorWorkAcrossARefusedDeletionTest {
    private val crypto = createCryptoProvider()

    /** What the open editor holds when the run closes it. */
    private enum class Work {
        /** Typing not saved. */
        TYPING,

        /** A file added, nothing typed. */
        FILE_ADDED,

        /** No editor open at all. */
        NONE,
    }

    /** The later run that removes the copy once its delete works again. */
    private enum class Later {
        /** The next start of the process, over the same stores. */
        RESTART,

        /** A lock, then an opening with the master password, in the same process. */
        OPENING,
    }

    private suspend fun Env.ends() {
        app.policyWipe.running?.join()
        app.policyWipe.counting?.join()
    }

    /**
     * The bed: the copy at rest, Bank's editor open with [work], then the rule that forbids copies heard while the vault is
     * open, with every delete of a cache file failing. The run closes the vault and the editor with it, counts the copy,
     * and its deletion is refused: nothing is said, and the copy stays at rest, counted. The delete works again after.
     */
    private suspend fun refusedWith(work: Work): Env {
        val e = RestoredStopRig.env(crypto)
        // The rules' file limits take the editor's added file.
        e.server.fileMaxBytes = 1_000_000
        e.copyAtRest()
        val c = assertNotNull(e.app.content, "the bed: the vault is open")
        val bank = assertNotNull(c.state.items.firstOrNull { it.name == "Bank" }, "the bed: Bank is listed").itemId
        if (work != Work.NONE) {
            c.openAttachmentDraft(bank)
            assertNotNull(c.state.attachmentDraft, "the bed: Bank's editor is open")
        }
        when (work) {
            Work.TYPING -> c.editorUnsaved(true)
            Work.FILE_ADDED -> assertEquals(ActionResult.Ok, c.addAttachment("new.txt", "third".encodeToByteArray()), "the bed: new.txt is added")
            Work.NONE -> {}
        }
        val name = e.cacheName()
        val (o, u) = e.account()
        e.files.failDelete = true
        e.server.offlineCache = false
        e.app.policies.fetch(e.app.clientFor(o), e.instance.now)
        e.ends()
        assertTrue(e.app.content !== c, "the bed ($work): the run closed the vault, and the editor with it")
        assertEquals(AppPhase.UNLOCKED, e.app.snapshot.phase, "the bed ($work): the account stays open")
        assertFalse(name in e.files.deleted, "the bed ($work): the deletion was refused")
        assertNotNull(e.files.caches[name], "the bed ($work): the copy is still at rest")
        val mark = assertNotNull(PolicyWipeMarks(e.state).mark(o, u), "the bed ($work): the removal stays owed")
        assertNotNull(mark.count, "the bed ($work): counted by the run")
        assertEquals(emptyList(), PolicyWipeMarks(e.state).notices().map { it.userId }, "the bed ($work): no notice is kept yet")
        assertNull(e.app.snapshot.policyWipe, "the bed ($work): no notice is shown yet")
        e.files.failDelete = false
        return e
    }

    /** The later run removes the copy ([later]); the process it ran in, with the copy gone and its notice standing. */
    private suspend fun Env.removedLater(later: Later, what: String): Env {
        val name = cacheName()
        val (o, u) = account()
        val e = when (later) {
            Later.RESTART -> {
                runCatching { app.lock() }
                app.close()
                RestoredStopRig.env(crypto, from = this).also { it.ends() }
            }
            Later.OPENING -> {
                app.lock()
                assertEquals(VaultUnlockResult.DONE, app.unlock(assertNotNull(app.snapshot.locked, "the bed ($what): locked"), STRONG), "the bed ($what): the opening is made")
                ends()
                this
            }
        }
        assertTrue(name in e.files.deleted, "the bed ($what): the later run removed the copy")
        assertNull(e.files.caches[name], "the bed ($what): nothing of it is at rest")
        assertNull(PolicyWipeMarks(e.state).mark(o, u), "the bed ($what): nothing is owed any more")
        val notice = assertNotNull(e.app.snapshot.policyWipe, "the bed ($what): the removal's notice is shown")
        assertEquals(0, notice.notSent, "the bed ($what): nothing was left unsent")
        assertEquals(0, notice.unsure, "the bed ($what): nothing is unsure")
        assertFalse(notice.cannotTell, "the bed ($what): the device can tell")
        assertEquals(0, notice.held, "the bed ($what): no held copy")
        assertEquals(0, notice.parked, "the bed ($what): nothing parked")
        return e
    }

    /** The notice's first line says only that every change saved had synced; never that nothing was lost. */
    private fun Env.savedSynced(what: String) {
        val notice = assertNotNull(app.snapshot.policyWipe, "$what: the notice stands")
        val first = notice.lines.first()
        assertEquals(
            CopyKey.POLICY_COPY_REMOVED_SAVED_SYNCED, first.key,
            "$what: the first line says only that every change saved had synced, never that nothing was lost",
        )
        assertEquals(CopyKey.POLICY_COPY_REMOVED_SAVED_SYNCED.english.replace("{1}", notice.serverName), first.english, "$what: its words")
        assertEquals(listOf(CopyKey.POLICY_COPY_REMOVED_SAVED_SYNCED), notice.lines.map { it.key }, "$what: no other line")
    }

    @Test fun typingNotSaved_theDeletionRefused_theNoticeAfterTheNextStartNeverSaysNothingWasLost() = runBlocking<Unit> {
        withTimeout(120_000) {
            val e = refusedWith(Work.TYPING).removedLater(Later.RESTART, "typing, the next start")
            e.savedSynced("typing, the next start")
        }
    }

    @Test fun typingNotSaved_theDeletionRefused_theNoticeAtAnOpeningInTheSameProcessNeverSaysNothingWasLost() = runBlocking<Unit> {
        withTimeout(120_000) {
            val bed = refusedWith(Work.TYPING)
            val drawn = ArrayList<CopyKey>()
            bed.app.observe { s -> s.policyWipe?.let { n -> drawn += n.lines.first().key } }
            val e = bed.removedLater(Later.OPENING, "typing, an opening")
            e.savedSynced("typing, an opening")
            assertTrue(drawn.isNotEmpty(), "the bed: the notice was drawn")
            assertFalse(CopyKey.POLICY_COPY_REMOVED_NOTHING_LOST in drawn, "never 'Nothing was lost', not for one draw: $drawn")
        }
    }

    @Test fun filesAdded_theDeletionRefused_theLaterNoticeNeverSaysNothingWasLost() = runBlocking<Unit> {
        withTimeout(120_000) {
            for (later in Later.entries) {
                val what = "a file added, $later"
                refusedWith(Work.FILE_ADDED).removedLater(later, what).savedSynced(what)
            }
        }
    }

    /** The control: the same road with no editor work says that nothing was lost, as before. */
    @Test fun noEditorWork_theDeletionRefused_theLaterNoticeStillSaysNothingWasLost() = runBlocking<Unit> {
        withTimeout(120_000) {
            for (later in Later.entries) {
                val what = "no editor work, $later"
                val e = refusedWith(Work.NONE).removedLater(later, what)
                val notice = assertNotNull(e.app.snapshot.policyWipe, "$what: the notice stands")
                assertEquals(listOf(CopyKey.POLICY_COPY_REMOVED_NOTHING_LOST), notice.lines.map { it.key }, "$what: nothing was lost")
            }
        }
    }
}
