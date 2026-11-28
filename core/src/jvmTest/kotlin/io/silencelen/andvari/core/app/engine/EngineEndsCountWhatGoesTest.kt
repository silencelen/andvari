package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.SendFirstResult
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
import io.silencelen.andvari.core.client.items.ItemCacheNames
import io.silencelen.andvari.core.client.items.MovePlan
import io.silencelen.andvari.core.client.log.StoredVaultLogs
import io.silencelen.andvari.core.client.session.SessionKeeper
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The rule of 17 November 2026 at the ends of a copy: nothing that has not reached the server goes without the person
 * being told how many changes go. The count of each end holds everything that end drops: a move kept to finish, an
 * unfinished "Move everything", and, where "Forget this server" removes what is kept by the account's id, its signed
 * changes to shared vaults waiting to be sent. A sign-out and "Keep me signed in" turned off keep those signed changes,
 * and do not count them. A part that cannot be read makes the count "cannot tell", never a smaller number.
 */
class EngineEndsCountWhatGoesTest {
    private val crypto = createCryptoProvider()

    /**
     * A copy at rest with "Bank" synced, opened by a second process: the account's kept records are then on the platform's
     * storage (the first opening of a process that signed up holds them in memory), where a test can see them go.
     */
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

    private val Env.desktop: EngineDesktopAppApi get() = assertIs<EngineDesktopAppApi>(app)

    /** The names of the account's records, read while it is kept (they outlive the session in these tests). */
    private class Keys(val moves: String, val keptSaves: String, val moveEverything: String, val signed: String)

    private fun Env.keys(): Keys = account().let { (o, u) ->
        val prefix = ItemCacheNames.keptPrefix(crypto, o, u)
        Keys(prefix + ContentStores.MOVES, prefix + ContentStores.KEPT_SAVES, "${EngineSharedVaults.MOVE_PREFIX}$o|$u|AAAAAAAAAAAAAAAAAAAAAA",
            StoredVaultLogs.recordKey(u, "BBBBBBBBBBBBBBBBBBBBBB", "pending"))
    }

    /** A new login whose file's upload gets no answer: kept to finish. */
    private suspend fun Env.saveKept(name: String) {
        val c = assertNotNull(app.content)
        c.openAttachmentDraft(null)
        assertEquals(ActionResult.Ok, c.addAttachment("$name.bin", ByteArray(16) { (it * 3).toByte() }))
        assertIs<ActionResult.Failed>(c.saveLogin(null, login(name), null))
        assertEquals(1, c.keptSavesWaiting(), "kept to finish")
    }

    /**
     * A move into another vault kept to finish, as a lock that cut it short between the copy and the removal leaves it:
     * planned through the content's own kept plans, so it is sealed to the account at rest.
     */
    private fun Env.keepMove() {
        val content = assertNotNull(app.vault).content
        val controller = EngineVaultContent::class.java.getDeclaredField("controller").apply { isAccessible = true }.get(content) as ContentController
        val moves = ContentController::class.java.getDeclaredField("moves").apply { isAccessible = true }.get(controller) as ContentMoves
        val plan = MovePlan("plan-1", "item-1", "vault-1", 1L, "vault-2", "item-2", true, emptyList())
        assertIs<ContentMoves.Prepared.Run>(moves.prepare("item-1", 1L, "vault-2", true, false) { plan })
        assertEquals(1, content.movesWaiting(), "the move is kept to finish")
    }

    /** The copy at rest locked, stopped by its mark, and opened again: stopped. */
    private suspend fun Env.stopAndOpen() {
        app.lock()
        writeMark()
        server.down = false
        unlock()
        assertTrue(assertNotNull(app.vault).items.stoppedAtJump, "stopped")
    }

    private fun Env.pushes(): Int = server.seen.count { it == WireRoute.PUSH }

    /** Every kind but the plain change, over a stopped copy: a kept save, a move kept to finish, a "Move everything". */
    private suspend fun Env.stoppedWithMoves(): Keys {
        saveKept("Doc")
        keepMove()
        stopAndOpen()
        val k = keys()
        state.set(k.moveEverything, """{"plannedId":"AAAAAAAAAAAAAAAAAAAAAA"}""")
        return k
    }

    private fun Env.present(k: Keys): String =
        "moves=${records.record(k.moves).read() != null} kept=${records.record(k.keptSaves).read() != null} " +
            "moveEverything=${state.get(k.moveEverything) != null} signed=${state.get(k.signed) != null}"

    /** The account's address record at another server: something there ties the account's id. */
    private fun Env.tieElsewhere() {
        val (_, u) = account()
        state.set("${SessionKeeper.EMAIL_BINDING_PREFIX}https://other.example|alice@example.com", "$u|key")
    }

    // ---- attack 1: the sign-out over a stopped copy ----

    /** The check counts the kept save, the move and the "Move everything" (1 + 1 + 1); the confirmed end takes all of them, sending nothing. */
    @Test fun theSignOutOverAStoppedCopyCountsTheMovesItDrops() = runBlocking<Unit> {
        val e = env()
        val k = e.stoppedWithMoves()
        val check = assertNotNull(e.app.signOutCheck())
        val before = "count=${check.unsentChanges} restored=${check.restoredStop} ${e.present(k)}"
        val pushed = e.pushes()
        val r = e.app.signOutConfirmed(check)
        assertEquals(
            "count=3 restored=true moves=true kept=true moveEverything=true signed=false | r=DONE moves=false kept=false moveEverything=false signed=false pushed=0",
            "$before | r=$r ${e.present(k)} pushed=${e.pushes() - pushed}",
        )
    }

    // ---- attack 2: keep-off over the same state ----

    /** The question counts what the sign-out's check counts, and its end takes the same, sending nothing then or after. */
    @Test fun theKeepOffQuestionCountsWhatTheSignOutCounts() = runBlocking<Unit> {
        val e = env()
        val k = e.stoppedWithMoves()
        val ask = assertNotNull(e.desktop.keepOffCheck())
        val signOut = assertNotNull(e.app.signOutCheck())
        val before = "keepOff=${ask.unsentChanges} signOut=${signOut.unsentChanges}"
        e.server.filesAnswer = true
        val pushed = e.pushes()
        val r = e.desktop.keepOffConfirmed(ask)
        e.consent.on = false
        e.app.atRestConsentChanged()
        assertNotNull(e.app.content).syncQuietly()
        assertEquals(
            "keepOff=3 signOut=3 | r=DONE moves=false kept=false moveEverything=false signed=false pushed=0 moving=0",
            "$before | r=$r ${e.present(k)} pushed=${e.pushes() - pushed} moving=${e.app.content?.movesWaiting()}",
        )
    }

    // ---- attack 3: a copy that did not stop, one move kept to finish ----

    /**
     * The check counts the move, so the sign-out asks. "Try sending them first" syncs; the sync does not finish a move kept
     * to finish (only the person's Try again does), so the count stays 1 and the answer is NOT_ALL_SENT; the check is the
     * same object then, and its confirmation ends at once: no question in a loop.
     */
    @Test fun aMoveKeptToFinishMakesTheSignOutAskOnce() = runBlocking<Unit> {
        val e = env()
        e.keepMove()
        val k = e.keys()
        val check = assertNotNull(e.app.signOutCheck())
        val first = "count=${check.unsentChanges} send=${check.canSendFirst} restored=${check.restoredStop} signOut=${e.app.signOut()}"
        val sent = e.app.sendBeforeSignOut(check)
        val after = assertNotNull(e.app.signOutCheck())
        assertSame(check, after, "the same check: what it says still holds")
        val r = e.app.signOutConfirmed(after)
        assertEquals(
            "count=1 send=true restored=false signOut=UNSENT_NOT_CONFIRMED | sent=NOT_ALL_SENT count=1 | r=DONE moves=false",
            "$first | sent=$sent count=${after.unsentChanges} | r=$r moves=${e.records.record(k.moves).read() != null}",
        )
        assertEquals(SendFirstResult.NOT_ALL_SENT, sent)
    }

    // ---- attack 4: Forget this server over a stopped copy with a signed change waiting ----

    /** Not tied: counted, and gone after the confirmation. */
    @Test fun forgettingTheServerCountsTheSignedChangeItDrops() = runBlocking<Unit> {
        val e = env()
        e.stopAndOpen()
        val k = e.keys()
        e.state.set(k.signed, "a signed change")
        val fc = assertNotNull(e.app.instance.forgetServerCheck(assertNotNull(e.app.snapshot.instance)))
        val before = "count=${fc.unsentChanges} restored=${fc.restoredStop}"
        val r = e.app.instance.forgetServerConfirmed(fc)
        assertEquals("count=1 restored=true | r=DONE signed=false", "$before | r=$r signed=${e.state.get(k.signed) != null}")
    }

    /** Tied to another server: not counted, and kept. */
    @Test fun forgettingTheServerKeepsATiedAccountsSignedChangeUncounted() = runBlocking<Unit> {
        val e = env()
        e.stopAndOpen()
        val k = e.keys()
        e.state.set(k.signed, "a signed change")
        e.tieElsewhere()
        val fc = assertNotNull(e.app.instance.forgetServerCheck(assertNotNull(e.app.snapshot.instance)))
        val before = "count=${fc.unsentChanges} restored=${fc.restoredStop}"
        val r = e.app.instance.forgetServerConfirmed(fc)
        assertEquals("count=0 restored=true | r=DONE signed=true", "$before | r=$r signed=${e.state.get(k.signed) != null}")
    }

    // ---- attack 5: the sign-out and keep-off keep a signed change waiting ----

    @Test fun theSignOutAndKeepOffKeepASignedChangeUncounted() = runBlocking<Unit> {
        val a = env()
        a.stopAndOpen()
        val ka = a.keys()
        a.state.set(ka.signed, "a signed change")
        val ask = assertNotNull(a.desktop.keepOffCheck())
        val keepOff = "count=${ask.unsentChanges} r=${a.desktop.keepOffConfirmed(ask)} signed=${a.state.get(ka.signed) != null}"
        val b = env()
        b.stopAndOpen()
        val kb = b.keys()
        b.state.set(kb.signed, "a signed change")
        val check = assertNotNull(b.app.signOutCheck())
        val signOut = "count=${check.unsentChanges} r=${b.app.signOutConfirmed(check)} signed=${b.state.get(kb.signed) != null}"
        assertEquals("count=0 r=DONE signed=true | count=0 r=DONE signed=true", "$keepOff | $signOut")
    }

    // ---- attack 6: never smaller than what goes ----

    /** Each kind present and gone, by name, as one line. */
    private fun Env.waitingNow(k: Keys, queued: Int?): Map<String, Int> = mapOf(
        "plain" to (queued ?: 0),
        "kept" to (if (records.record(k.keptSaves).read() != null) 1 else 0),
        "move" to (if (records.record(k.moves).read() != null) 1 else 0),
        "moveEverything" to (if (state.get(k.moveEverything) != null) 1 else 0),
        "signed" to (if (state.get(k.signed) != null) 1 else 0),
    )

    /** Every kind over a stopped copy: a kept save, a move, a "Move everything", a signed change (the queue's own count is unchanged). */
    private suspend fun Env.everyKind(tied: Boolean): Keys {
        saveKept("Doc")
        keepMove()
        stopAndOpen()
        val k = keys()
        state.set(k.moveEverything, """{"plannedId":"AAAAAAAAAAAAAAAAAAAAAA"}""")
        state.set(k.signed, "a signed change")
        if (tied) tieElsewhere()
        return k
    }

    private suspend fun walk(end: String): String {
        val e = env()
        val k = e.everyKind(tied = end == "forgetTied")
        val name = e.cacheName()
        val queued = e.files.caches[name]?.pending()?.size
        val before = e.waitingNow(k, queued)
        val count: Int? = when (end) {
            "signOut" -> assertNotNull(e.app.signOutCheck()).let { c -> assertEquals(PlainResult.DONE, e.app.signOutConfirmed(c)); c.unsentChanges }
            "keepOff" -> assertNotNull(e.desktop.keepOffCheck()).let { c -> assertEquals(PlainResult.DONE, e.desktop.keepOffConfirmed(c)); c.unsentChanges }
            else -> assertNotNull(e.app.instance.forgetServerCheck(assertNotNull(e.app.snapshot.instance))).let { c ->
                assertEquals(PlainResult.DONE, e.app.instance.forgetServerConfirmed(c)); c.unsentChanges
            }
        }
        val after = e.waitingNow(k, e.files.caches[name]?.pending()?.size)
        val gone = before.keys.filter { after.getValue(it) < before.getValue(it) }
        val goneCount = gone.sumOf { before.getValue(it) - after.getValue(it) }
        assertTrue(count != null && count >= goneCount, "$end: the count $count is not smaller than the $goneCount that go ($gone)")
        return "$end count=$count gone=$goneCount ${gone.joinToString("+")}"
    }

    @Test fun noEndCountsLessThanItDrops() = runBlocking<Unit> {
        val lines = listOf("signOut", "keepOff", "forgetUntied", "forgetTied").map { walk(it) }
        assertEquals(
            listOf(
                "signOut count=3 gone=3 kept+move+moveEverything",
                "keepOff count=3 gone=3 kept+move+moveEverything",
                "forgetUntied count=4 gone=4 kept+move+moveEverything+signed",
                "forgetTied count=3 gone=3 kept+move+moveEverything",
            ),
            lines,
        )
    }

    // ---- attack 7: a record that cannot be read while counting ----

    /** A "Move everything" record that cannot be read: every end's count is "cannot tell", never a smaller number. */
    @Test fun aRecordThatCannotBeReadMakesEveryCountCannotTell() = runBlocking<Unit> {
        val e = env()
        e.saveKept("Doc")
        e.stopAndOpen()
        e.state.set(e.keys().moveEverything, "not a record")
        val signOut = assertNotNull(e.app.signOutCheck()).unsentChanges
        val keepOff = assertNotNull(e.desktop.keepOffCheck()).unsentChanges
        val forget = assertNotNull(e.app.instance.forgetServerCheck(assertNotNull(e.app.snapshot.instance))).unsentChanges
        assertEquals("signOut=null keepOff=null forget=null", "signOut=$signOut keepOff=$keepOff forget=$forget")
    }
}
