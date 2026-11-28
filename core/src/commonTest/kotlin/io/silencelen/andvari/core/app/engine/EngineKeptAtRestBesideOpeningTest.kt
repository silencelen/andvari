package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.STRONG
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cacheName
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.login
import io.silencelen.andvari.core.app.engine.RestoredStopRig.signUp
import io.silencelen.andvari.core.app.engine.RestoredStopRig.unlock
import io.silencelen.andvari.core.app.engine.RestoredStopRig.writeMark
import io.silencelen.andvari.core.client.items.ItemCacheNames
import io.silencelen.andvari.core.client.session.PolicyWipeMarks
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A save kept at rest by an earlier process, when the server's rules then forbid copies and one opening is made in memory
 * beside the copy (its file could not be opened and its stop could not be read): at the next opening that opens the copy,
 * the policy's one attempt tries that save, counts it where it is not sent, and the removal takes it. What the opening
 * beside the copy kept in memory is not part of that count or that removal: it waits, and is finished afterwards.
 */
class EngineKeptAtRestBesideOpeningTest {
    private val crypto = createCryptoProvider()

    private suspend fun Env.settled() = withTimeout(10_000) { app.policyWipe.running?.join(); app.policyWipe.counting?.join() }

    private suspend fun Env.opens() {
        app.unlock(assertNotNull(app.snapshot.locked), STRONG)
        settled()
        assertEquals(AppPhase.UNLOCKED, app.snapshot.phase, "opened")
    }

    /** A login with a file, saved while the file cannot go up: kept to finish. */
    private suspend fun Env.keep(name: String) {
        val c = assertNotNull(app.content)
        val before = c.keptSavesWaiting() ?: 0
        c.openAttachmentDraft(null)
        assertEquals(ActionResult.Ok, c.addAttachment("a.bin", ByteArray(1) { 7 }))
        assertTrue(c.saveLogin(null, login(name), null) is ActionResult.Failed, "$name: the file could not go up")
        assertEquals(before + 1, c.keptSavesWaiting(), "$name: kept to finish")
    }

    private fun Env.prefix(): String = account().let { (o, u) -> ItemCacheNames.keptPrefix(crypto, o, u) }

    /** The account's kept records at rest that hold something: records by name, and files. */
    private fun Env.atRest(): List<String> {
        val p = prefix()
        return records.records.filter { (k, v) -> k.startsWith(p) && v.bytes != null }.keys.sorted() +
            records.blobs.filter { (k, v) -> k.startsWith(p) && v.ids().isNotEmpty() }.keys.sorted()
    }

    private fun Env.keptAtRest(): Boolean = atRest().any { it.endsWith(ContentStores.KEPT_SAVES) }

    private fun Env.uploads(): Int = server.seen.count { it == WireRoute.ATTACHMENT_UPLOAD }

    /** The rule forbids copies now (read while locked): the removal is owed. */
    private suspend fun Env.forbids() {
        val (o, u) = account()
        server.offlineCache = false
        app.policies.fetch(app.clientFor(o), instance.now)
        assertNull(assertNotNull(PolicyWipeMarks(state).mark(o, u), "a mark").count, "the removal is owed")
    }

    /** A second process opens the copy at rest; [doc]: "Doc" is kept there at rest. Then the rule; locked. */
    private suspend fun keptByAnEarlierProcess(doc: Boolean = true, also: String? = null, edit: String? = null): Env {
        val first = RestoredStopRig.env(crypto)
        first.copyAtRest()
        first.app.lock()
        first.app.close()
        val e = RestoredStopRig.env(crypto, from = first)
        e.settled()
        e.opens()
        assertTrue(assertNotNull(e.app.vault).keptAtRest, "the copy is opened at rest")
        val (o, u) = e.account()
        assertFalse(e.app.stores.inMemory(o, u), "its records are the ones at rest")
        if (doc) e.keep("Doc")
        if (edit != null) e.keepEdit(edit)
        if (also != null) {
            e.app.lock()
            e.opens()
            e.keep(also)
        }
        e.app.lock()
        assertEquals(doc || edit != null, e.keptAtRest(), "Doc kept at rest")
        e.forbids()
        return e
    }

    /** The opening beside the copy, with "Mine" kept there where [mine]; locked; then the copy's file reads again. */
    private suspend fun Env.besideOpening(mine: Boolean, edit: String? = null) {
        val name = cacheName()
        files.unreadable += name
        opens()
        assertFalse(assertNotNull(app.vault).keptAtRest, "the opening is in memory beside the copy")
        if (mine) keep("Mine")
        if (edit != null) keepEdit(edit)
        app.lock()
        assertNotNull(files.caches[name], "the copy is not touched")
        assertFalse(name in files.deleted, "nothing removed beside it")
        files.unreadable -= name
        server.seen.clear()
    }

    private fun Env.notice(): PolicyWipeMarks.Count = PolicyWipeMarks(state).notices().single().count

    private fun Env.assertRemoved(name: String, notSent: Int, what: String) {
        assertTrue(name in files.deleted, "$what: the copy is removed")
        assertEquals(emptyList(), atRest(), "$what: none of its records at rest stays")
        val n = notice()
        assertEquals(notSent, n.notSent, "$what: not sent")
        assertEquals(0, n.unsure, what)
        assertFalse(n.cannotTell, what)
    }

    /** Files go up again: what waits in memory is finished, and the server ends with [items] items and [fileCount] files. */
    private suspend fun Env.finishes(items: Int, fileCount: Int, what: String) {
        server.filesAnswer = true
        app.lock()
        opens()
        assertEquals(ActionResult.Ok, assertNotNull(app.content).syncQuietly(), what)
        assertEquals(0, assertNotNull(app.content).keptSavesWaiting(), "$what: the kept save is finished")
        assertEquals(items, server.items.size, "$what: the server holds the item")
        assertEquals(fileCount, server.files.size, "$what: and its file")
    }

    /** Attack 1: the save kept at rest is tried once; its file cannot go up, so it is counted as not sent. */
    @Test fun theSaveKeptAtRestIsTriedAndCountedAfterAnOpeningBeside() = runBlocking<Unit> {
        withTimeout(60_000) {
            val e = keptByAnEarlierProcess()
            val name = e.cacheName()
            e.besideOpening(mine = false)
            e.opens()
            assertEquals(1, e.uploads(), "Doc's file was tried once")
            e.assertRemoved(name, 1, "not sent")
            assertEquals(1, e.server.items.size, "only Bank on the server")
        }
    }

    /** Attack 1, sent: the file goes up in the one attempt, and the server has the entry and its file. */
    @Test fun theSaveKeptAtRestIsSentInTheOneAttemptAfterAnOpeningBeside() = runBlocking<Unit> {
        withTimeout(60_000) {
            val e = keptByAnEarlierProcess()
            val name = e.cacheName()
            e.besideOpening(mine = false)
            e.server.filesAnswer = true
            e.opens()
            e.assertRemoved(name, 0, "sent")
            assertEquals(2, e.server.items.size, "Bank and Doc on the server")
            assertEquals(1, e.server.files.size, "and Doc's file")
        }
    }

    /** Attack 2: the save at rest is tried, counted and removed; the one kept beside waits in memory and is finished. */
    @Test fun bothTheSaveAtRestAndTheOneKeptBeside() = runBlocking<Unit> {
        withTimeout(60_000) {
            val e = keptByAnEarlierProcess()
            val name = e.cacheName()
            e.besideOpening(mine = true)
            e.opens()
            assertEquals(2, e.uploads(), "Doc's file once in the attempt, Mine's once in the opening composed after it")
            e.assertRemoved(name, 1, "both")
            assertFalse(assertNotNull(e.app.vault).keptAtRest, "composed again in memory")
            assertEquals(1, assertNotNull(e.app.content).keptSavesWaiting(), "Mine still waits")
            e.finishes(items = 2, fileCount = 1, what = "both")
        }
    }

    /** Attack 3: nothing kept at rest, a save kept beside: nothing counted, the save waits and is finished. */
    @Test fun onlyTheSaveKeptBeside() = runBlocking<Unit> {
        withTimeout(60_000) {
            val e = keptByAnEarlierProcess(doc = false)
            val name = e.cacheName()
            e.besideOpening(mine = true)
            e.opens()
            assertEquals(1, e.uploads(), "Mine's file once, in the opening composed after the removal")
            e.assertRemoved(name, 0, "only beside")
            assertEquals(1, assertNotNull(e.app.content).keptSavesWaiting(), "Mine still waits")
            e.finishes(items = 2, fileCount = 1, what = "only beside")
        }
    }

    /**
     * Attack 4: records an opening over the copy at rest took up from memory, changed since (a kept save finished between
     * two openings of the process): the state in memory is taken; the finished save is not tried again, the other is.
     */
    @Test fun aHolderTakenUpByTheCopyIsTakenAsItIsNow() = runBlocking<Unit> {
        withTimeout(60_000) {
            val e = RestoredStopRig.env(crypto)
            e.signUp()
            e.app.lock()
            e.unlock()
            val (o, u) = e.account()
            assertTrue(assertNotNull(e.app.vault).keptAtRest, "the copy is kept at rest")
            assertFalse(e.app.stores.inMemory(o, u), "the allowed opening carried the first opening's holder to rest")
            e.keep("Old")
            e.server.filesAnswer = true
            e.app.lock()
            e.opens()
            assertEquals(ActionResult.Ok, assertNotNull(e.app.content).syncQuietly())
            assertEquals(0, assertNotNull(e.app.content).keptSavesWaiting(), "Old is finished")
            assertEquals(1, e.server.files.size, "Old's file is on the server")
            e.server.filesAnswer = false
            e.keep("Doc")
            e.app.lock()
            e.forbids()
            val name = e.cacheName()
            val items = e.server.items.size
            e.server.seen.clear()
            e.opens()
            assertEquals(1, e.uploads(), "Doc tried once, Old not again")
            e.assertRemoved(name, 1, "taken up")
            assertEquals(items, e.server.items.size, "nothing new on the server")
            assertEquals(0, assertNotNull(e.app.content).keptSavesWaiting(), "Doc went with the copy")
        }
    }

    /**
     * The rule allows copies again: an opening, where [mine] is kept (in the holder beside the records at rest); locked.
     * [finishBeside]: files go up in this opening, and the save kept in the opening beside is finished.
     */
    private suspend fun Env.allowedOpening(mine: String? = null, finishBeside: Boolean = false) {
        val (o, u) = account()
        server.offlineCache = true
        app.policies.fetch(app.clientFor(o), instance.now)
        server.filesAnswer = finishBeside
        opens()
        assertFalse(app.stores.inMemory(o, u), "the allowed opening keeps its records at rest")
        if (finishBeside) {
            assertEquals(ActionResult.Ok, assertNotNull(app.content).syncQuietly())
            assertEquals(0, assertNotNull(app.content).keptSavesWaiting(), "the saves at rest and beside are finished in the allowed opening")
            assertEquals(2, uploads(), "each file went up once")
            assertEquals(2, server.files.size, "both files are on the server")
            server.filesAnswer = false
        }
        if (mine != null) keep(mine)
        app.lock()
        server.seen.clear()
    }

    /** The course where an allowed opening came between: the save at rest is tried once and counted as not sent. */
    @Test fun anAllowedOpeningBetweenLeavesTheSaveAtRestToTheRun() = runBlocking<Unit> {
        withTimeout(60_000) {
            val e = keptByAnEarlierProcess()
            val name = e.cacheName()
            e.besideOpening(mine = false)
            e.allowedOpening()
            e.forbids()
            e.opens()
            assertEquals(1, e.uploads(), "Doc's file was tried once")
            e.assertRemoved(name, 1, "allowed between, not sent")
            assertEquals(1, e.server.items.size, "only Bank on the server")
        }
    }

    /** The same, server up: Doc and its file go up in the one attempt. */
    @Test fun anAllowedOpeningBetweenLeavesTheSaveAtRestToTheRunSent() = runBlocking<Unit> {
        withTimeout(60_000) {
            val e = keptByAnEarlierProcess()
            val name = e.cacheName()
            e.besideOpening(mine = false)
            e.allowedOpening()
            e.forbids()
            e.server.filesAnswer = true
            e.opens()
            assertEquals(1, e.uploads(), "Doc's file once")
            e.assertRemoved(name, 0, "allowed between, sent")
            assertEquals(2, e.server.items.size, "Bank and Doc on the server")
            assertEquals(1, e.server.files.size, "and Doc's file")
        }
    }

    /** A save of the allowed opening is kept at rest beside Doc: the run tries and counts both, and nothing waits after it. */
    @Test fun anAllowedOpeningsSaveIsCountedWithTheSaveAtRest() = runBlocking<Unit> {
        withTimeout(60_000) {
            val e = keptByAnEarlierProcess()
            val name = e.cacheName()
            e.besideOpening(mine = false)
            e.allowedOpening(mine = "Mine")
            e.forbids()
            e.opens()
            assertEquals(1, e.uploads(), "the first file tried once; the pass ends there")
            e.assertRemoved(name, 2, "Mine between")
            assertEquals(0, assertNotNull(e.app.content).keptSavesWaiting(), "nothing waits")
            assertEquals(1, e.server.items.size, "only Bank on the server")
        }
    }

    /** The same, server up: Doc goes up in the attempt and Mine after it, each once. */
    @Test fun anAllowedOpeningsSaveAndTheSaveAtRestEachGoUpOnce() = runBlocking<Unit> {
        withTimeout(60_000) {
            val e = keptByAnEarlierProcess()
            val name = e.cacheName()
            e.besideOpening(mine = false)
            e.allowedOpening(mine = "Mine")
            e.forbids()
            e.server.filesAnswer = true
            e.opens()
            assertEquals(ActionResult.Ok, assertNotNull(e.app.content).syncQuietly())
            assertEquals(0, assertNotNull(e.app.content).keptSavesWaiting(), "Mine is finished")
            assertEquals(2, e.uploads(), "Doc's file once, Mine's once")
            e.assertRemoved(name, 0, "both up")
            assertEquals(3, e.server.items.size, "Bank, Doc and Mine on the server")
            assertEquals(2, e.server.files.size, "and their two files")
        }
    }

    /**
     * "Mine", kept in the opening beside the copy, and Doc at rest are finished in the allowed opening between that owed
     * opening and the next: at the next neither is tried again nor counted.
     */
    @Test fun aSaveFinishedBetweenIsNotTriedAgain() = runBlocking<Unit> {
        withTimeout(60_000) {
            val e = keptByAnEarlierProcess()
            val name = e.cacheName()
            e.besideOpening(mine = true)
            e.allowedOpening(finishBeside = true)
            e.forbids()
            e.opens()
            assertEquals(0, e.uploads(), "neither file again")
            e.assertRemoved(name, 0, "nothing left to count")
            assertEquals(0, assertNotNull(e.app.content).keptSavesWaiting(), "nothing waits")
            assertEquals(3, e.server.items.size, "Bank, Doc and Mine on the server")
            assertEquals(2, e.server.files.size, "their files")
        }
    }

    /** Two saves kept at rest, an allowed opening between: both tried, both counted; server up, both sent. */
    @Test fun twoSavesAtRestAreBothTriedAfterAnAllowedOpeningBetween() = runBlocking<Unit> {
        withTimeout(60_000) {
            for (up in listOf(false, true)) {
                val e = keptByAnEarlierProcess(also = "Doc2")
                val name = e.cacheName()
                e.besideOpening(mine = false)
                e.allowedOpening()
                e.forbids()
                e.server.filesAnswer = up
                e.opens()
                // With no answer to the first file the pass ends there: the second save is counted without a request.
                assertEquals(if (up) 2 else 1, e.uploads(), "up=$up: each file at most once")
                e.assertRemoved(name, if (up) 0 else 2, "up=$up")
                assertEquals(if (up) 3 else 1, e.server.items.size, "up=$up: items on the server")
                assertEquals(if (up) 2 else 0, e.server.files.size, "up=$up: files on the server")
            }
        }
    }

    /** Kept to finish: an edit of Bank named [name], with a file that cannot go up. */
    private suspend fun Env.keepEdit(name: String) {
        val c = assertNotNull(app.content)
        val before = c.keptSavesWaiting() ?: 0
        val bank = c.state.items.first { it.name.startsWith("Bank") }.itemId
        c.openAttachmentDraft(bank)
        assertEquals(ActionResult.Ok, c.addAttachment("$name.bin", ByteArray(1) { 9 }))
        assertTrue(c.saveLogin(bank, login(name), null) is ActionResult.Failed, "$name: the file could not go up")
        assertEquals(before + 1, c.keptSavesWaiting(), "$name: kept to finish")
    }

    /** The rule allows copies again (read while locked), files down: an opening. */
    private suspend fun Env.allowsAgain() {
        val (o, u) = account()
        server.offlineCache = true
        app.policies.fetch(app.clientFor(o), instance.now)
        server.filesAnswer = false
        server.seen.clear()
        opens()
        assertFalse(app.stores.inMemory(o, u), "the allowed opening keeps its records at rest")
    }

    /** The app ends; a new process over the same files at rest opens the copy. */
    private suspend fun Env.restarted(): Env {
        app.lock()
        app.close()
        server.seen.clear()
        return RestoredStopRig.env(crypto, from = this).also {
            it.settled()
            it.opens()
        }
    }

    /** Files go up: the next opening finishes what waits; then a lock and an opening send nothing more. */
    private suspend fun Env.sendsAll(uploads: Int, items: Int, what: String) {
        server.filesAnswer = true
        app.lock()
        server.seen.clear()
        opens()
        assertEquals(ActionResult.Ok, assertNotNull(app.content).syncQuietly(), what)
        assertEquals(0, assertNotNull(app.content).keptSavesWaiting(), "$what: nothing waits")
        assertEquals(uploads, uploads(), "$what: each file once")
        assertEquals(items, server.items.size, "$what: items on the server")
        app.lock()
        opens()
        assertEquals(ActionResult.Ok, assertNotNull(app.content).syncQuietly(), what)
        assertEquals(uploads, uploads(), "$what: nothing sent again")
        assertEquals(emptyList(), atRest().filter { it.endsWith(ContentStores.KEPT_SAVES) || it.endsWith(ContentStores.FILES) }, "$what: no save or file left at rest")
    }

    /** The gap's course: Mine, kept beside the copy, is at rest after the allowed opening and outlives the app's end. */
    @Test fun aSaveKeptBesideIsAtRestOnceAllowedAndOutlivesTheApp() = runBlocking<Unit> {
        withTimeout(60_000) {
            val e = keptByAnEarlierProcess(doc = false)
            e.besideOpening(mine = true)
            e.allowsAgain()
            assertEquals(1, assertNotNull(e.app.content).keptSavesWaiting(), "Mine waits in the allowed opening")
            assertTrue(e.keptAtRest(), "Mine is at rest")
            val next = e.restarted()
            assertEquals(1, assertNotNull(next.app.content).keptSavesWaiting(), "the started app finds Mine")
            next.sendsAll(uploads = 1, items = 2, what = "Mine after the app's end")
        }
    }

    /** Doc at rest behind the holder, Mine in it: both at rest after the allowed opening; tried once per opening; each sent once. */
    @Test fun aSaveAtRestAndTheHoldersAreBothAtRestOnceAllowed() = runBlocking<Unit> {
        withTimeout(60_000) {
            val e = keptByAnEarlierProcess()
            e.besideOpening(mine = true)
            e.allowsAgain()
            assertEquals(2, assertNotNull(e.app.content).keptSavesWaiting(), "Doc and Mine wait at rest")
            val tried = e.uploads()
            assertEquals(2, tried, "Doc's file and Mine's, each tried once in the opening")
            e.app.lock()
            e.server.seen.clear()
            e.opens()
            assertEquals(tried, e.uploads(), "tried once again in the next opening, as in the first")
            e.sendsAll(uploads = 2, items = 3, what = "Doc and Mine")
            assertEquals(2, e.server.files.size, "Doc's file and Mine's")
        }
    }

    /** Bank edited at rest and again beside: the holder's edit stands, and no file of the older one stays at rest. */
    @Test fun theSameEntryInBothSetsTheHoldersStands() = runBlocking<Unit> {
        withTimeout(60_000) {
            val e = keptByAnEarlierProcess(doc = false, edit = "Bank1")
            e.besideOpening(mine = false, edit = "Bank2")
            e.allowsAgain()
            assertEquals(2, assertNotNull(e.app.content).keptSavesWaiting(), "both edits at rest")
            e.server.filesAnswer = true
            e.app.lock()
            e.opens()
            val c = assertNotNull(e.app.content)
            assertEquals(ActionResult.Ok, c.syncQuietly())
            assertEquals(0, c.keptSavesWaiting(), "both finished")
            assertEquals(listOf("Bank2"), c.state.items.map { it.name }, "the holder's edit stands")
            assertEquals(emptyList(), e.atRest().filter { it.endsWith(ContentStores.KEPT_SAVES) || it.endsWith(ContentStores.FILES) }, "no file left at rest")
        }
    }

    /** Forbidden again after the allowed opening: the run takes both at rest, each tried and counted once; nothing waits beside. */
    @Test fun forbiddenAgainTheRunTakesWhatTheAllowedOpeningCarried() = runBlocking<Unit> {
        withTimeout(60_000) {
            val e = keptByAnEarlierProcess()
            val name = e.cacheName()
            e.besideOpening(mine = true)
            e.allowsAgain()
            e.app.lock()
            e.forbids()
            e.server.seen.clear()
            e.opens()
            assertEquals(1, e.uploads(), "the first file tried once; the pass ends there")
            e.assertRemoved(name, 2, "Doc and Mine")
            assertEquals(0, assertNotNull(e.app.content).keptSavesWaiting(), "nothing left in memory")
            assertEquals(1, e.server.items.size, "only Bank")
        }
    }

    /** A copy that stopped: an allowed opening leaves the holder beside and writes nothing at rest. */
    @Test fun aStoppedCopysAllowedOpeningCarriesNothing() = runBlocking<Unit> {
        withTimeout(60_000) {
            val e = keptByAnEarlierProcess()
            e.besideOpening(mine = true)
            e.writeMark()
            val before = e.records.records.filterKeys { it.startsWith(e.prefix()) }.mapValues { it.value.writes }
            val (o, u) = e.account()
            e.server.offlineCache = true
            e.app.policies.fetch(e.app.clientFor(o), e.instance.now)
            e.opens()
            assertTrue(assertNotNull(e.app.vault).items.stoppedAtJump, "the copy opens stopped")
            assertTrue(e.app.stores.inMemory(o, u), "Mine stays in memory")
            assertEquals(before, e.records.records.filterKeys { it.startsWith(e.prefix()) }.mapValues { it.value.writes }, "nothing written at rest")
        }
    }

    /** Attack 5: the copy stopped while its file could not be read: nothing is sent and nothing is removed. */
    @Test fun aCopyThatStoppedIsLeftWithBothSaves() = runBlocking<Unit> {
        withTimeout(60_000) {
            val e = keptByAnEarlierProcess()
            val name = e.cacheName()
            e.besideOpening(mine = true)
            e.writeMark()
            e.opens()
            assertTrue(assertNotNull(e.app.vault).items.stoppedAtJump, "the copy opens stopped")
            assertFalse(WireRoute.PUSH in e.server.seen, "nothing pushed ${e.server.seen}")
            assertEquals(0, e.uploads(), "no file sent")
            assertFalse(name in e.files.deleted, "nothing removed")
            assertNotNull(e.files.caches[name], "the copy stays")
            assertTrue(e.keptAtRest(), "Doc stays at rest")
            assertEquals(emptyList(), PolicyWipeMarks(e.state).notices().map { it.userId }, "no notice")
            val (o, u) = e.account()
            assertTrue(e.app.stores.inMemory(o, u), "Mine stays in memory")
            assertEquals(1, e.server.items.size, "only Bank on the server")
        }
    }
}
