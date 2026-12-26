package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AttachmentRules
import io.silencelen.andvari.core.app.InMemoryBlobs
import io.silencelen.andvari.core.app.InMemoryFillSnapshots
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.SaveQueueStore
import io.silencelen.andvari.core.client.items.DurableCache
import io.silencelen.andvari.core.client.items.ItemFailure
import io.silencelen.andvari.core.client.items.ItemRig
import io.silencelen.andvari.core.client.onboard.OpenedAccount
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.trust.GenesisFieldsRig
import io.silencelen.andvari.core.trust.VerifiedGenesis
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A line that tells of something lost for good (a kept save let go, entries removed, a write refused after its screen
 * left) whose notice the app has not reported shown ([VaultContent.noticeShown]) is never lost to a later saying: the
 * later notice carries its text before its own, under the later saying's kind and a token of its own. When one sync says
 * two lines, each is told in a published state, alone or carried, under exactly one token, and once that token is
 * reported shown no later notice carries them again. A line reported shown, and a status line not yet shown (queued,
 * done, a kept save that waits), is replaced at once by the next saying, with nothing carried. Over the real item engine,
 * on a copy kept at rest, with every published state collected.
 */
class NoticeNotReplacedUntilShownTest {
    /** The extensions' queue, whose entries cannot be listed while [failing] (a disk error). */
    private class FlakyQueue(val inner: InMemorySaveQueue = InMemorySaveQueue()) : SaveQueueStore by inner {
        var failing = false
        override fun entries(): Map<String, ByteArray> = if (failing) throw IllegalStateException("I/O error") else inner.entries()
    }

    private class Stores {
        val moves = InMemoryFillSnapshots()
        val keptSaves = InMemoryFillSnapshots()
        val files = InMemoryBlobs()
        val applied = InMemoryFillSnapshots()
        val queue = FlakyQueue()
    }

    private fun unlock(r: ItemRig): OpenedAccount {
        val seed = ByteArray(32) { 4 }
        val identity = r.crypto.boxKeypairFromSeed(seed)
        val genesis = VerifiedGenesis(GenesisFieldsRig.of(r.userId, Bytes.toB64(identity.publicKey), "instance", r.personal, 0), "00".repeat(32))
        return OpenedAccount(r.userId, ByteArray(32) { 1 }, identity, r.crypto.signKeypairFromSeed(seed), genesis, r.personal, ByteArray(32) { 7 })
    }

    private class TestHost(val r: ItemRig) : ContentHost {
        override fun wallMs(): Long = r.now
        override fun attachmentLimits() = AttachmentRules.limits(null, null)
        override fun origin(): String = "https://vault.example.com"
        override fun userId(): String = r.userId
        override fun accountId(): String = "0123456789abcdef0123456789abcdef"
        override fun backupKdfParams(): KdfParams? = null
        override fun offlineCacheAllowed(): Boolean = true
    }

    private fun login(name: String, password: String = "pw") = LoginInput(name, "me", password, listOf("https://example.com"), "", "", false)

    /** [unsaved]: the account's holder of what a lock overtook; one of its own unless an opening of the same account shares it. */
    private fun content(r: ItemRig, s: Stores, unsaved: UnsavedAtLock = UnsavedAtLock()): EngineVaultContent =
        EngineVaultContent(r.engine, r.crypto, TestHost(r), ContentKeeping(unlock(r), s.moves, s.keptSaves, s.files, s.applied, s.queue, unsaved = unsaved))

    /** The app's part: the notice that stands is reported shown, and so is any that stands new after a report, until none is new. */
    private fun showAll(c: VaultContent) {
        repeat(16) {
            val token = c.state.noticeToken ?: return
            c.noticeShown(token)
            if (c.state.noticeToken == token) return
        }
    }

    private class Walk(val r: ItemRig, val s: Stores, val c: EngineVaultContent, val givenUp: List<String>)

    /**
     * The walk of [KeptRefusalAcrossLockTest], for each of [names]: a save with a file that the server answers "for now"
     * (its change waits and the save stays kept), then a save of another item ("Other") that drains the queue, where the
     * server refuses each kept save's change for good. The next sync lets each of them go and says so. Every line said on
     * the way is reported shown, as the app does.
     */
    private suspend fun refusedKeptSaves(vararg names: String, unsaved: UnsavedAtLock = UnsavedAtLock()): Walk {
        val cache = DurableCache()
        val r = ItemRig(cache)
        r.server.echo = true
        r.server.journal = true
        val s = Stores()
        val c = content(r, s, unsaved)
        val ids = names.map { name ->
            assertEquals(ActionResult.Ok, c.saveLogin(null, login(name), null))
            showAll(c)
            c.state.items.single { it.name == name }.itemId
        }
        for ((i, id) in ids.withIndex()) {
            c.openAttachmentDraft(id)
            assertEquals(ActionResult.Ok, c.addAttachment("file$i.pdf", "page $i".encodeToByteArray()))
            r.server.refuseWith = 503 to "unavailable"
            assertEquals(ActionResult.Ok, c.saveLogin(id, login(names[i]), null))
            r.server.refuseWith = null
            showAll(c)
        }
        assertNotNull(s.keptSaves.bytes, "the saves with files are kept")

        ids.forEach { r.server.rejectItems[it] = "item_too_large" }
        assertEquals(ActionResult.Ok, c.saveLogin(null, login("Other"), null))
        assertTrue(cache.pending().none { it.itemId in ids }, "the refused changes left the queue")
        ids.forEach { r.server.rejectItems.remove(it) }
        showAll(c)

        val lost = ContentCopy.forFailure(ItemFailure.Refused("item_too_large", 400), ContentCopy.During.SAVE)
        return Walk(r, s, c, names.map { ContentCopy.keptSaveGivenUp(it, newItem = false, files = 1, why = lost) })
    }

    /**
     * In [states] (every state published from just before one sync), each of [lines] is told, alone or carried by a later
     * line: never absent, under exactly one token, and never twice in one text. The standing notice carries them all.
     * Once its token is reported shown, a later saying (the next sync's "Synced.") carries none of them again.
     */
    private suspend fun assertEachToldOnce(c: VaultContent, states: MutableList<ContentState>, lines: List<String>) {
        for (line in lines) {
            val told = states.filter { it.notice?.contains(line) == true }
            assertTrue(told.isNotEmpty(), "told, alone or carried: $line, in ${states.map { it.notice }}")
            assertEquals(1, told.mapNotNull { it.noticeToken }.toSet().size, "told under exactly one token: $line, in ${told.map { it.notice to it.noticeToken }}")
            for (st in told) {
                val text = assertNotNull(st.notice)
                assertEquals(text.indexOf(line), text.lastIndexOf(line), "never twice in one text: $text")
            }
        }
        val token = assertNotNull(c.state.noticeToken)
        for (line in lines) assertTrue(c.state.notice?.contains(line) == true, "the standing notice carries $line: ${c.state.notice}")

        c.noticeShown(token)
        val before = states.size
        assertEquals(ActionResult.Ok, c.refresh())
        val later = states.drop(before).filter { it.noticeToken != token }
        assertTrue(later.isNotEmpty(), "a later saying: ${states.drop(before).map { it.notice }}")
        for (line in lines) {
            assertTrue(later.none { it.notice?.contains(line) == true }, "once reported shown, no later notice carries it again: $line, in ${later.map { it.notice }}")
        }
    }

    /** S1: one sync lets a kept save go and says so, then cannot list the extensions' queue and says that. */
    @Test
    fun aKeptSaveGivenUpThenTheRecordsLine_inOneSync_eachToldOnce() = runBlocking<Unit> {
        val w = refusedKeptSaves("Passport")
        w.s.queue.failing = true
        val states = ArrayList<ContentState>()
        w.c.observe { states += it }
        assertEquals(ActionResult.Ok, w.c.syncQuietly())
        // The queue lists again, so the later sync says nothing of it.
        w.s.queue.failing = false
        assertEachToldOnce(w.c, states, listOf(w.givenUp.single(), ContentCopy.SAVES_LIST_UNREADABLE))
        w.c.close()
    }

    /** S2: one sync lets two kept saves go, and says each. */
    @Test
    fun twoKeptSavesGivenUp_inOneSync_eachToldOnce() = runBlocking<Unit> {
        val w = refusedKeptSaves("Passport", "Bank")
        val states = ArrayList<ContentState>()
        w.c.observe { states += it }
        assertEquals(ActionResult.Ok, w.c.syncQuietly())
        assertEachToldOnce(w.c, states, w.givenUp)
        w.c.close()
    }

    /** S3 (control): a line reported shown is replaced at once by the next saying, with nothing carried. */
    @Test
    fun aLineReportedShown_isReplacedAtOnceByTheNextSaying() = runBlocking<Unit> {
        val w = refusedKeptSaves("Passport")
        val states = ArrayList<ContentState>()
        w.c.observe { states += it }
        // One sync lets the kept save go and says so; the app reports that line shown.
        assertEquals(ActionResult.Ok, w.c.syncQuietly())
        val first = w.givenUp.single()
        assertEquals(first, w.c.state.notice)
        val token = assertNotNull(w.c.state.noticeToken)
        w.c.noticeShown(token)
        assertEquals(first, w.c.state.notice, "a line reported shown stands until something replaces it")
        assertEquals(token, w.c.state.noticeToken)

        // The next sync says the records line: it replaces the shown line at once, under a token of its own.
        w.s.queue.failing = true
        val before = states.size
        assertEquals(ActionResult.Ok, w.c.syncQuietly())
        assertEquals(ContentCopy.SAVES_LIST_UNREADABLE, w.c.state.notice, "a line reported shown is replaced at once")
        assertNotEquals(token, assertNotNull(w.c.state.noticeToken))
        assertTrue(
            states.drop(before).all { it.notice == first || it.notice == ContentCopy.SAVES_LIST_UNREADABLE },
            "nothing else is said: ${states.drop(before).map { it.notice }}",
        )
        w.c.close()
    }

    /** S4 (control): a queued line not yet shown is replaced by the next saying, the sync's "Synced.", with nothing carried. */
    @Test
    fun aQueuedLineNotYetShown_isReplacedByTheNextSaying_nothingCarried() = runBlocking<Unit> {
        val r = ItemRig(DurableCache())
        r.server.echo = true
        r.server.journal = true
        val c = content(r, Stores())
        assertEquals(ActionResult.Ok, c.saveLogin(null, login("Passport"), null))
        showAll(c)
        val id = c.state.items.single { it.name == "Passport" }.itemId
        // A save while the server has a problem waits in the queue and says so; that line is not reported shown.
        r.server.refuseWith = 503 to "unavailable"
        assertEquals(ActionResult.Ok, c.saveLogin(id, login("Passport", "pw2"), null))
        r.server.refuseWith = null
        assertEquals(ContentNoticeKind.QUEUED, c.state.noticeKind, "the save waits: ${c.state.notice}")
        val queued = assertNotNull(c.state.notice)
        val token = assertNotNull(c.state.noticeToken)

        val states = ArrayList<ContentState>()
        c.observe { states += it }
        assertEquals(ActionResult.Ok, c.refresh())
        assertEquals(ContentCopy.SYNCED, c.state.notice, "the queued line is replaced, nothing carried")
        assertEquals(ContentNoticeKind.DONE, c.state.noticeKind)
        assertNotEquals(token, assertNotNull(c.state.noticeToken))
        assertTrue(
            states.none { it.noticeToken != token && it.notice?.contains(queued) == true },
            "no later notice carries the queued line: ${states.map { it.notice }}",
        )
        c.close()
    }

    /**
     * S5: a kept save's end not yet shown, then a queued saying. The new notice has the queued kind and a token of its own,
     * so a screen still reads its own step's outcome, and its text carries the line before its own.
     */
    @Test
    fun aLineNotYetShown_isCarriedByAQueuedSaying_underItsKindAndANewToken() = runBlocking<Unit> {
        val w = refusedKeptSaves("Passport")
        assertEquals(ActionResult.Ok, w.c.syncQuietly())
        val first = w.givenUp.single()
        assertEquals(first, w.c.state.notice, "the kept save is let go and said")
        val token = assertNotNull(w.c.state.noticeToken)

        // Not reported shown: a save while the server has a problem waits in the queue and says so.
        val other = w.c.state.items.single { it.name == "Other" }.itemId
        w.r.server.refuseWith = 503 to "unavailable"
        assertEquals(ActionResult.Ok, w.c.saveLogin(other, login("Other", "pw2"), null))
        w.r.server.refuseWith = null
        val st = w.c.state
        assertEquals(ContentNoticeKind.QUEUED, st.noticeKind, "the new notice has the queued saying's kind: ${st.notice}")
        assertNotEquals(token, assertNotNull(st.noticeToken), "under a token of its own")
        val text = assertNotNull(st.notice)
        assertTrue(text.startsWith("$first ") && text.length > first.length + 1, "its text carries the line before its own: $text")
        w.c.close()
    }

    /**
     * S6 (control): a kept save's status line not yet shown (it waits, and is tried again), then a later line of the same
     * kept save (let go for good). The later line tells where that save stands now: it replaces the status, and nothing
     * is carried. The walk of [KeptRefusalAcrossLockTest], with a new content made right after the refusal.
     */
    @Test
    fun aStatusLineNotYetShown_isReplacedByALaterLineOfTheSameSave_nothingCarried() = runBlocking<Unit> {
        val cache = DurableCache()
        val r = ItemRig(cache)
        r.server.echo = true
        r.server.journal = true
        val s = Stores()
        var c = content(r, s)
        assertEquals(ActionResult.Ok, c.saveLogin(null, login("Passport"), null))
        val id = c.state.items.single { it.name == "Passport" }.itemId

        // A save with a file that the server answers "for now": its change waits and the save stays kept.
        c.openAttachmentDraft(id)
        assertEquals(ActionResult.Ok, c.addAttachment("first.pdf", "one".encodeToByteArray()))
        r.server.refuseWith = 503 to "unavailable"
        assertEquals(ActionResult.Ok, c.saveLogin(id, login("Passport"), null))
        assertNotNull(s.keptSaves.bytes, "the save with a file is kept")

        // A save of another item drains the queue: the server refuses the first save's change for good.
        r.server.refuseWith = null
        r.server.rejectItems[id] = "item_too_large"
        assertEquals(ActionResult.Ok, c.saveLogin(null, login("Bank"), null))
        assertTrue(cache.pending().none { it.itemId == id }, "the refused change left the queue")
        r.server.rejectItems.remove(id)
        c.close()
        c = content(r, s)

        // A second save with a file of the same item, whose change waits. Every line so far is reported shown.
        c.openAttachmentDraft(id)
        assertEquals(ActionResult.Ok, c.addAttachment("second.pdf", "two".encodeToByteArray()))
        r.server.refuseWith = 503 to "unavailable"
        assertEquals(ActionResult.Ok, c.saveLogin(id, login("Passport"), null))
        r.server.refuseWith = null
        assertTrue(cache.pending().any { it.itemId == id }, "the second change waits")
        showAll(c)

        // A sync whose push is answered with no result for that change: it still waits, and the kept save's status is
        // said. That line is not reported shown.
        r.server.emptyResultsVaults += r.personal
        assertEquals(ActionResult.Ok, c.syncQuietly())
        r.server.emptyResultsVaults.clear()
        assertTrue(cache.pending().any { it.itemId == id }, "and still waits after the sync")
        val lost = ContentCopy.forFailure(ItemFailure.Refused("item_too_large", 400), ContentCopy.During.SAVE)
        val givenUp = ContentCopy.keptSaveGivenUp("Passport", newItem = false, files = 1, why = lost)
        val status = assertNotNull(c.state.notice, "the kept save's status is said")
        println("S6 status line: $status")
        assertEquals(ContentNoticeKind.KEPT_SAVE, c.state.noticeKind, "a kept save's line: $status")
        assertTrue(givenUp !in status, "not judged while a change of its item waits: $status")
        val token = assertNotNull(c.state.noticeToken)

        // The second change lands: the first save is judged by the refusal, let go and said.
        val states = ArrayList<ContentState>()
        c.observe { states += it }
        assertEquals(ActionResult.Ok, c.syncQuietly())
        assertEquals(givenUp, c.state.notice, "the later line of the same save replaces its status, nothing carried")
        assertNotEquals(token, assertNotNull(c.state.noticeToken), "under a token of its own")
        assertTrue(
            states.none { it.noticeToken != token && it.notice?.contains(status) == true },
            "no later notice carries the status line: ${states.map { it.notice }}",
        )
        c.close()
    }

    /**
     * S7: one sync lets a kept save go and says so, and the lock's parts come due in the same sync (a save a lock
     * overtook, noted as the line is published). The lock's notice waits: the line stands until it is reported shown,
     * and then the lock's notice goes up at once, carrying nothing.
     */
    @Test
    fun theLocksNoticeWaits_whileALostLineStandsUnshown_inOneSync() = runBlocking<Unit> {
        val held = UnsavedAtLock()
        val w = refusedKeptSaves("Passport", unsaved = held)
        val line = w.givenUp.single()
        var noted = false
        w.c.observe { st ->
            if (!noted && st.notice?.contains(line) == true) {
                noted = true
                held.save("Bank", "bank-item")
            }
        }
        assertEquals(ActionResult.Ok, w.c.syncQuietly())
        assertTrue(noted, "the line was published")
        val st = w.c.state
        assertTrue(st.notice?.contains(line) == true && st.noticeKind != ContentNoticeKind.LOCK, "the line stands until it is reported shown: ${st.noticeKind} ${st.notice}")

        w.c.noticeShown(assertNotNull(st.noticeToken))
        assertEquals(ContentNoticeKind.LOCK, w.c.state.noticeKind, "the lock's notice goes up at once: ${w.c.state.notice}")
        assertTrue(w.c.state.notice?.contains("Bank") == true && w.c.state.lockCut.isNotEmpty(), "the lock's notice tells its part: ${w.c.state.notice}")
        assertTrue(w.c.state.notice?.contains(line) != true, "the lock's notice carries nothing: ${w.c.state.notice}")
        w.c.close()
    }

    /** A login "Locker" with one file, deleted, its file removed on the server when [leaveOut], then restored from the trash. */
    private suspend fun restoredFromTrash(r: ItemRig, c: EngineVaultContent, leaveOut: Boolean) {
        c.openAttachmentDraft(null)
        assertEquals(ActionResult.Ok, c.addAttachment("scan.pdf", "scan".encodeToByteArray()))
        assertEquals(ActionResult.Ok, c.saveLogin(null, login("Locker"), null))
        val id = c.state.items.single { it.name == "Locker" }.itemId
        val file = c.itemDetail(id)!!.attachments.single().id
        assertEquals(ActionResult.Ok, c.deleteItem(id))
        if (leaveOut) r.server.attachments.remove(file)
        assertEquals(ActionResult.Ok, c.openTrash())
        assertEquals(ActionResult.Ok, c.restoreFromTrash(id))
    }

    /** S8: a restore from the trash that left a file out says so; a later saying before that line is shown carries it. */
    @Test
    fun aRestoreLeavingAFileOut_isCarriedByALaterSaying() = runBlocking<Unit> {
        val r = ItemRig()
        r.server.echo = true
        val c = EngineVaultContent(r.engine, r.crypto, TestHost(r))
        restoredFromTrash(r, c, leaveOut = true)
        val left = assertNotNull(c.state.notice)
        assertEquals(1, c.state.restoreFilesLeftOut, "the line names the file left out: $left")
        val token = assertNotNull(c.state.noticeToken)

        // Not reported shown: the next sync says "Synced.".
        assertEquals(ActionResult.Ok, c.refresh())
        val text = assertNotNull(c.state.notice)
        assertTrue(text.startsWith("$left ") && text.length > left.length + 1, "the left-out line is carried by the later saying: $text")
        assertNotEquals(token, assertNotNull(c.state.noticeToken), "under a token of its own")
        c.close()
    }

    /** S9 (control): a restore from the trash that left nothing out; the later saying replaces its line, nothing carried. */
    @Test
    fun aRestoreLeavingNothingOut_isReplacedByALaterSaying_nothingCarried() = runBlocking<Unit> {
        val r = ItemRig()
        r.server.echo = true
        val c = EngineVaultContent(r.engine, r.crypto, TestHost(r))
        restoredFromTrash(r, c, leaveOut = false)
        assertEquals(ContentCopy.TRASH_RESTORED, c.state.notice)
        assertEquals(0, c.state.restoreFilesLeftOut)

        assertEquals(ActionResult.Ok, c.refresh())
        assertEquals(ContentCopy.SYNCED, c.state.notice, "the restore's line is replaced, nothing carried")
        c.close()
    }

    /**
     * S10: a kept save given up and said, never reported shown, then a lock as the app's lock road runs it (what was not
     * shown is given back, then the content closes). The next opening of the same account tells the line once; once that
     * is reported shown, neither a later saying nor a later opening tells it again.
     */
    @Test
    fun aLostLineNeverShown_thenALock_theNextOpeningTellsItOnce() = runBlocking<Unit> {
        val held = UnsavedAtLock()
        val w = refusedKeptSaves("Passport", unsaved = held)
        assertEquals(ActionResult.Ok, w.c.syncQuietly())
        val line = w.givenUp.single()
        assertEquals(line, w.c.state.notice, "the kept save is let go and said")
        // Never reported shown: the lock.
        w.c.giveBackUnseen()
        w.c.close()

        val next = content(w.r, w.s, held)
        val text = assertNotNull(next.state.notice, "the next opening tells the line")
        assertTrue(line in text, "the next opening tells the line: $text")
        assertEquals(text.indexOf(line), text.lastIndexOf(line), "once in its text: $text")
        next.noticeShown(assertNotNull(next.state.noticeToken))
        assertEquals(ActionResult.Ok, next.refresh())
        assertTrue(next.state.notice?.contains(line) != true, "once reported shown, not carried again: ${next.state.notice}")
        next.giveBackUnseen()
        next.close()

        val third = content(w.r, w.s, held)
        assertTrue(third.state.notice?.contains(line) != true, "a later opening does not tell it again: ${third.state.notice}")
        third.close()
    }
}
