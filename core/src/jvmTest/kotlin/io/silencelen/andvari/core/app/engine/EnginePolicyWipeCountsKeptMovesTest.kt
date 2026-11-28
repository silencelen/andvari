package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.PolicyWipeNotice
import io.silencelen.andvari.core.app.content.ContentController
import io.silencelen.andvari.core.app.content.ContentMoves
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.content.EngineVaultContent
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cacheName
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.login
import io.silencelen.andvari.core.app.engine.RestoredStopRig.unlock
import io.silencelen.andvari.core.app.engine.RestoredStopRig.writeMark
import io.silencelen.andvari.core.client.DeviceState
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.items.ItemCacheNames
import io.silencelen.andvari.core.client.items.MovePlan
import io.silencelen.andvari.core.client.session.PolicyWipeMarks
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The notice after a rule's wipe counts what the wipe takes: a change the one try could not send and a save kept to
 * finish, each as one change not sent; a move kept to finish (the try does not finish it, the wipe deletes it with the
 * kept records, and the server may hold its copy or the whole move) as one change that may or may not have arrived;
 * and the unfinished "Move everything" runs on their own line. A "Move everything" record that cannot be read makes
 * the notice "cannot tell", as it makes the ends' count.
 */
class EnginePolicyWipeCountsKeptMovesTest {
    private val crypto = createCryptoProvider()

    /** A copy at rest with "Bank" synced, opened by a second process (the kept records are then on the platform's storage). */
    private fun env(): Env = runBlocking {
        val first = RestoredStopRig.env(crypto, desktop = true).also { it.server.fileMaxBytes = 1_000_000 }
        first.copyAtRest()
        first.app.lock()
        first.app.close()
        val e = RestoredStopRig.env(crypto, from = first, desktop = true)
        e.unlock()
        assertTrue(assertNotNull(e.app.vault).keptAtRest, "the copy is kept at rest")
        e
    }

    private class Keys(val moves: String, val keptSaves: String, val moveEverything: String)

    private fun Env.keys(): Keys = account().let { (o, u) ->
        val prefix = ItemCacheNames.keptPrefix(crypto, o, u)
        Keys(prefix + ContentStores.MOVES, prefix + ContentStores.KEPT_SAVES, "${EngineSharedVaults.MOVE_PREFIX}$o|$u|AAAAAAAAAAAAAAAAAAAAAA")
    }

    /** A new login whose file's upload gets no answer: kept to finish. */
    private suspend fun Env.saveKept(name: String) {
        val c = assertNotNull(app.content)
        c.openAttachmentDraft(null)
        assertEquals(ActionResult.Ok, c.addAttachment("$name.bin", ByteArray(16) { (it * 3).toByte() }))
        assertIs<ActionResult.Failed>(c.saveLogin(null, login(name), null))
        assertEquals(1, c.keptSavesWaiting(), "kept to finish")
    }

    /** A login saved while the server does not answer: it waits in the copy's queue (the server answers again at the rules' read). */
    private suspend fun Env.saveWaiting(name: String) {
        server.down = true
        assertEquals(ActionResult.Ok, assertNotNull(app.content).saveLogin(null, login(name), null))
    }

    /** A move into another vault kept to finish, as a lock that cut it short between the copy and the removal leaves it. */
    private fun Env.keepMove() {
        val content = assertNotNull(app.vault).content
        val controller = EngineVaultContent::class.java.getDeclaredField("controller").apply { isAccessible = true }.get(content) as ContentController
        val moves = ContentController::class.java.getDeclaredField("moves").apply { isAccessible = true }.get(controller) as ContentMoves
        val plan = MovePlan("plan-1", "item-1", "vault-1", 1L, "vault-2", "item-2", true, emptyList())
        assertIs<ContentMoves.Prepared.Run>(moves.prepare("item-1", 1L, "vault-2", true, false) { plan })
        assertEquals(1, content.movesWaiting(), "the move is kept to finish")
    }

    /** Locked: the server's rules now forbid the copy; read while locked, so the next opening runs the one try. */
    private suspend fun Env.forbidWhileLocked() {
        assertEquals(AppPhase.LOCKED, app.snapshot.phase)
        server.down = false
        server.offlineCache = false
        val (o, u) = account()
        assertNotNull(app.policies.fetch(app.clientFor(o), instance.now), "the rules were read")
        app.policyWipe.running?.join()
        assertNotNull(PolicyWipeMarks(state).mark(o, u), "the wipe is owed")
    }

    /** The forbidding rules read while locked, then the opening that runs the try and the wipe. */
    private suspend fun Env.wipeAtTheNextOpening(): PolicyWipeNotice {
        val name = cacheName()
        app.lock()
        forbidWhileLocked()
        unlock()
        app.policyWipe.running?.join()
        assertNull(files.caches[name], "the copy is removed (seen: ${server.seen})")
        return assertNotNull(app.snapshot.policyWipe, "the notice is set")
    }

    private fun PolicyWipeNotice.said() = "notSent=$notSent unsure=$unsure cannotTell=$cannotTell moves=$unfinishedMoves"

    private fun Env.present(k: Keys): String =
        "moves=${records.record(k.moves).read() != null} kept=${records.record(k.keptSaves).read() != null} moveEverything=${state.get(k.moveEverything) != null}"

    // ---- attack 1 ----

    /**
     * One waiting change the try cannot send (the server denies it), one kept save (its file gets no answer), one move kept
     * to finish and one unfinished "Move everything": 1 + 1 not sent, the move as one that may or may not have arrived,
     * and the run on its own line; all of them gone.
     */
    @Test fun aMoveKeptToFinishIsCountedAsMayOrMayNotHaveArrivedAndGoesWithTheRest() = runBlocking<Unit> {
        val e = env()
        val k = e.keys()
        e.saveWaiting("Shop")
        e.saveKept("Doc")
        e.keepMove()
        e.state.set(k.moveEverything, """{"plannedId":"AAAAAAAAAAAAAAAAAAAAAA"}""")
        e.server.denyPushes = true
        val notice = e.wipeAtTheNextOpening()
        assertEquals("notSent=2 unsure=1 cannotTell=false moves=1 | moves=false kept=false moveEverything=false", "${notice.said()} | ${e.present(k)}")
    }

    /** Without the open content the kept moves cannot be read: where their record is there, the notice is "cannot tell". */
    @Test fun aMoveKeptToFinishThatCannotBeReadMakesTheNoticeCannotTell() = runBlocking<Unit> {
        val e = env()
        val k = e.keys()
        e.keepMove()
        e.app.lock()
        val name = e.cacheName()
        // The server ends the session: the run starts at once, while locked, with no content open.
        e.app.keeper.endedByServer(e.instance.origin)
        e.forbidWhileLockedNoMark()
        assertNull(e.app.content, "the run read the copy with no content open")
        assertNull(e.files.caches[name], "the copy is removed")
        val notice = assertNotNull(e.app.snapshot.policyWipe)
        assertEquals("notSent=0 unsure=0 cannotTell=true moves=0 | moves=false", "${notice.said()} | moves=${e.records.record(k.moves).read() != null}")
    }

    private suspend fun Env.forbidWhileLockedNoMark() {
        server.offlineCache = false
        assertNotNull(app.policies.fetch(app.clientFor(account().first), instance.now), "the rules were read")
        app.policyWipe.running?.join()
    }

    // ---- attack 2: the twin ----

    /** The same without the move kept to finish: the number is what it was (1 + 1), the run on its own line. */
    @Test fun withoutTheMoveTheNumberIsAsBefore() = runBlocking<Unit> {
        val e = env()
        val k = e.keys()
        e.saveWaiting("Shop")
        e.saveKept("Doc")
        e.state.set(k.moveEverything, """{"plannedId":"AAAAAAAAAAAAAAAAAAAAAA"}""")
        e.server.denyPushes = true
        val notice = e.wipeAtTheNextOpening()
        assertEquals("notSent=2 unsure=0 cannotTell=false moves=1 | moves=false kept=false moveEverything=false", "${notice.said()} | ${e.present(k)}")
    }

    // ---- attack 3: what the one try does with a move kept to finish ----

    /**
     * The server takes every change sent, and the try sends the waiting one; it does not finish the move kept to finish
     * (only the person's own try again does): nothing more of the move reaches the server, it is counted as one that may
     * or may not have arrived (its earlier request may have), and it goes.
     */
    @Test fun theTryDoesNotFinishAMoveKeptToFinishSoItIsCounted() = runBlocking<Unit> {
        val e = env()
        val k = e.keys()
        e.saveWaiting("Shop")
        e.keepMove()
        val notice = e.wipeAtTheNextOpening()
        // Bank and Shop only: the move's copy into the other vault was not made by the try.
        val items = e.server.items.map { it.itemId }.filter { it == "item-2" }
        assertEquals("notSent=0 unsure=1 cannotTell=false moves=0 | moves=false kept=false moveEverything=false | items=2 moved=[]",
            "${notice.said()} | ${e.present(k)} | items=${e.server.items.size} moved=$items")
    }

    // ---- attack 4: a "Move everything" record that cannot be read ----

    /** A record that does not decode: the ends' count cannot be made, and the notice says "cannot tell" beside what is known. */
    @Test fun aRecordThatDoesNotDecodeIsCannotTellInTheNoticeAsInTheEnds() = runBlocking<Unit> {
        val e = env()
        val k = e.keys()
        e.saveWaiting("Shop")
        e.state.set(k.moveEverything, "not a record")
        val ends = assertNotNull(e.app.signOutCheck()).unsentChanges
        e.server.denyPushes = true
        val notice = e.wipeAtTheNextOpening()
        assertEquals("ends=null | notSent=1 unsure=0 cannotTell=true moves=0 | moveEverything=false",
            "ends=$ends | ${notice.said()} | moveEverything=${e.state.get(k.moveEverything) != null}")
    }

    /** A record whose read throws, and one that does not decode: the count cannot be made (null), never a smaller number. */
    @Test fun aRecordWhoseReadThrowsCannotBeCounted() {
        val origin = "https://h.example"
        val prefix = "${EngineSharedVaults.MOVE_PREFIX}$origin|u1|"
        val inner = MemoryDeviceState()
        inner.set(prefix + "v1", """{"plannedId":"AAAAAAAAAAAAAAAAAAAAAA"}""")
        assertEquals(1, EngineSharedVaults.unfinishedMovesCounted(inner, origin, "u1"), "a record that reads is one")
        inner.set(prefix + "v2", "broken")
        val throwing = object : DeviceState {
            override fun get(key: String): String? = if (key == prefix + "v2") throw IllegalStateException("cannot be read now") else inner.get(key)
            override fun set(key: String, value: String?) = inner.set(key, value)
            override fun keys(): Set<String> = inner.keys()
        }
        assertEquals("decode=null throws=null",
            "decode=${EngineSharedVaults.unfinishedMovesCounted(inner, origin, "u1")} throws=${EngineSharedVaults.unfinishedMovesCounted(throwing, origin, "u1")}")
    }

    // ---- attack 5: a copy that stopped ----

    /** A stopped copy with a move kept to finish: nothing is wiped and no notice is made; the move stays kept. */
    @Test fun aStoppedCopyIsNotWipedAndHasNoNotice() = runBlocking<Unit> {
        val e = env()
        val k = e.keys()
        e.keepMove()
        val name = e.cacheName()
        e.app.lock()
        e.writeMark()
        e.forbidWhileLocked()
        e.unlock()
        e.app.policyWipe.running?.join()
        assertTrue(assertNotNull(e.app.vault).items.stoppedAtJump, "stopped")
        assertNotNull(e.files.caches[name], "the copy stays")
        assertNull(e.app.snapshot.policyWipe, "no notice")
        assertTrue(e.records.record(k.moves).read() != null, "the move stays kept")
    }
}
