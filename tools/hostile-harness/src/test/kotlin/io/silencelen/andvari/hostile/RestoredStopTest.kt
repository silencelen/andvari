package io.silencelen.andvari.hostile

import io.silencelen.andvari.cli.AccountSession
import io.silencelen.andvari.cli.Host
import io.silencelen.andvari.cli.SyncOutcome
import io.silencelen.andvari.cli.e2e.Steps
import io.silencelen.andvari.cli.e2e.doc
import io.silencelen.andvari.cli.e2e.synced
import io.silencelen.andvari.core.client.VaultCache
import io.silencelen.andvari.core.client.items.ItemCacheNames
import io.silencelen.andvari.core.client.items.ItemFailure
import io.silencelen.andvari.core.client.items.ItemNotice
import io.silencelen.andvari.core.client.items.ItemResult
import io.silencelen.andvari.core.client.onboard.SignIn
import io.silencelen.andvari.core.client.pin.FirstPin
import io.silencelen.andvari.core.client.pin.TrustGateWording
import io.silencelen.andvari.core.client.sqliteVaultCache
import io.silencelen.andvari.core.model.wire.SyncItem
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.hostile.proxy.Resp
import io.silencelen.andvari.hostile.proxy.Rule
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A device that holds a copy, at its first sync after the server's change counter jumped far ahead (as the operator's
 * restore command makes it) and the sync answer serves the number of that last jump above the device's cursor: it takes
 * nothing of the answer, writes a lasting mark into its copy, and halts as a halted engine does today. Over the real
 * server and a device of the shared code that keeps its copy at rest in SQLite files, as an app does. The proxy adds the
 * jump and its number to that device's `GET /sync` answers, or sets or strips the number alone: that is also the form a
 * dishonest server takes, so nothing here needs the restore command itself.
 */
class RestoredStopTest {
    private val email = "alice@example.org"
    private val jump = 1_000_000_000L

    /** A device that keeps its copy at rest, with the folder its cache files are in. */
    private class Keeping(val host: Host, val dir: File)

    /** A device that keeps its copy at rest in SQLite files and dials the proxy as [tag]; its person through the Trust Gate and signed in. */
    private suspend fun World.keeping(tag: String): Keeping {
        val h = device(tag)
        val dir = Files.createTempDirectory(server.dir.toPath(), "cache-$tag").toFile()
        h.itemCache = { s -> sqliteVaultCache(File(dir, ItemCacheNames.fileName(h.crypto, s.origin, s.userId)).path, s.userId) }
        val gate = assertIs<FirstPin.NeedsTrustGate>(h.trust.beginTrustGate(origin, TrustGateWording.TYPED_ADDRESS))
        assertIs<FirstPin.Pinned>(h.trust.confirmTrustGate(gate.confirm))
        assertIs<SignIn.SignedIn>(h.onboarding(origin).signIn(email, Steps.PASSWORD.toCharArray()))
        return Keeping(h, dir)
    }

    private fun World.session(k: Keeping): AccountSession = account(k.host)

    /** The device's cache files opened again beside the running device, read by [read], and closed. */
    private fun <T> World.atRest(k: Keeping, read: (VaultCache) -> T): T {
        val s = session(k)
        val c = sqliteVaultCache(File(k.dir, ItemCacheNames.fileName(k.host.crypto, origin, s.userId)).path, s.userId)
        return try { read(c) } finally { c.close() }
    }

    /**
     * The proxy adds [by] to `rev` of every successful `GET /sync` answer to [tag], and serves `lastJumpRev` at the new
     * `rev` of the first such answer, unchanged after it: the server's counter jumped, as a restored server's does.
     */
    private fun World.jumpFor(tag: String, by: Long = jump): Rule {
        var to: Long? = null
        return proxy.on(WireRoute.SYNC, tag, name = "jump@$tag") { x ->
            val r = x.forward()
            if (!r.ok) r else r.jumped(by, to ?: (assertNotNull(r.json).getValue("rev").jsonPrimitive.long + by).also { to = it })
        }
    }

    /**
     * The proxy adds [by] to `rev` of every successful `GET /sync` answer to [tag] and sets its `lastJumpRev` alone to
     * [value] of the request's `since`; a null value strips the key, as an older server's answer has none.
     */
    private fun World.lastJumpFor(tag: String, by: Long = 0, value: (since: Long) -> JsonElement?): Rule =
        proxy.on(WireRoute.SYNC, tag, name = "lastJump@$tag") { x ->
            x.forward().revPlus(by).lastJump(value(assertNotNull(x.req.queryParam("since")).toLong()))
        }

    /** The answer with `lastJumpRev` set to [value], or without the key where [value] is null; a refusal stays as it is. */
    private fun Resp.lastJump(value: JsonElement?): Resp =
        if (!ok) this else withJson { o -> JsonObject(if (value == null) o - "lastJumpRev" else o + ("lastJumpRev" to value)) }

    /** The answer with [by] added to its `rev` and `lastJumpRev` at [at], the new `rev` where null; a refusal stays as it is. */
    private fun Resp.jumped(by: Long, at: Long? = null): Resp {
        if (!ok) return this
        val rev = assertNotNull(json).getValue("rev").jsonPrimitive.long + by
        return revSet(rev).lastJump(JsonPrimitive(at ?: rev))
    }

    /** A device with a copy: one save, a sync, three saves after it and a sync. Answers the personal vault and the cursor. */
    private suspend fun World.withACopy(k: Keeping): Pair<String, Long> {
        val s = session(k)
        val v = assertNotNull(s.personalVaultId)
        assertNull(s.putItem(v, doc("before")).second)
        s.synced()
        for (i in 1..3) assertNull(s.putItem(v, doc("after $i")).second)
        val cursor = s.synced().rev
        return v to cursor
    }

    @Test fun aDeviceWithACopyStopsAtAJumpTakesNothingOfTheAnswerAndKeepsTheStopThroughARestart() = world {
        operator()
        member("alice")
        val k = keeping("phone")
        val s = session(k)
        val (v, cursor) = withACopy(k)
        val held = s.items(v)
        assertEquals(setOf("before", "after 1", "after 2", "after 3"), itemNames(held))
        val rowsBefore = atRest(k) { it.vaults().map { r -> r.vaultId to r.rev } to it.grants().map { g -> g.vaultId to g.rev } }

        jumpFor("phone")
        val mark = proxy.mark()
        assertEquals(SyncOutcome.Refused("halted"), s.sync(), "the jump halts the sync")
        assertTrue(s.items.halted, "the engine is halted")
        assertEquals(held, s.items(v), "nothing of the answer was applied and nothing was removed")
        assertEquals(cursor, atRest(k) { it.cursor() }, "the cursor at rest did not move")
        assertEquals(rowsBefore, atRest(k) { it.vaults().map { r -> r.vaultId to r.rev } to it.grants().map { g -> g.vaultId to g.rev } }, "vault and grant rows as before")
        val sent = proxy.requests(tag = "phone", since = mark)
        val pull = sent.indexOfFirst { it.route == WireRoute.SYNC }
        assertTrue(pull >= 0, "the jumped answer was a pull: $sent")
        assertEquals(emptyList<String>(), sent.drop(pull + 1).map { it.toString() }, "nothing more was asked after the pull (no full list, no log read)")

        val second = proxy.mark()
        assertEquals(SyncOutcome.Refused("halted"), s.sync())
        assertEquals(emptyList<String>(), proxy.requests(tag = "phone", since = second).map { it.toString() }, "a second sync sends nothing")

        // A restart: a new session of the shared code over the same cache files is halted before it does anything.
        val again = AccountSession(k.host, assertNotNull(k.host.session(origin)))
        assertTrue(again.items.halted, "halted at once, from the mark at rest")
        val restart = proxy.mark()
        again.items.hydrate()
        assertEquals(ItemFailure.Halted, assertIs<ItemResult.Failed>(again.items.sync()).why)
        assertEquals(emptyList<String>(), proxy.requests(tag = "phone", since = restart).map { it.toString() }, "the item engine of the restarted device sends nothing")
        assertEquals(held.map { it.itemId to it.rev }, again.items(v).map { it.itemId to it.rev }, "the copy reads as before")
        assertTrue(again.items.stoppedAtJump, "the stop's mark, read from the copy")
    }

    /** The answer with [by] added to its `rev`; a refusal stays as it is. */
    private fun Resp.revPlus(by: Long): Resp =
        if (!ok) this else withJson { o -> JsonObject(o + ("rev" to JsonPrimitive(o.getValue("rev").jsonPrimitive.long + by))) }

    /** The answer with its `rev` set to [rev]. */
    private fun Resp.revSet(rev: Long): Resp = if (!ok) this else withJson { o -> JsonObject(o + ("rev" to JsonPrimitive(rev))) }

    /** Whether the copy of [k] at rest holds the stop's mark: a new session over the same cache files reads it. */
    private fun World.markedAtRest(k: Keeping): Boolean = AccountSession(k.host, assertNotNull(k.host.session(origin))).items.stoppedAtJump

    @Test fun onThe410RoadAFullListWithAJumpStopsTheDeviceAndNothingOfItIsTaken() = world {
        operator()
        member("alice")
        val k = keeping("phone")
        val s = session(k)
        val (v, cursor) = withACopy(k)
        val held = s.items(v)
        proxy.on(WireRoute.SYNC, "phone", name = "410 then a jumped full list") { x ->
            if (x.req.queryParam("since") != "0") Resp.error(410, "resync_required") else x.forward().jumped(jump)
        }
        val mark = proxy.mark()
        assertEquals(SyncOutcome.Refused("halted"), s.sync())
        assertTrue(s.items.stoppedAtJump)
        assertEquals(held, s.items(v), "nothing of the full list was applied, nothing was removed")
        assertEquals(cursor, atRest(k) { it.cursor() })
        val pulls = proxy.requests(tag = "phone", since = mark).dropWhile { it.route != WireRoute.SYNC }
        assertEquals(listOf("$cursor", "0"), pulls.map { it.queryParam("since") }, "the 410, then the full list, and nothing after: $pulls")
        assertTrue(markedAtRest(k))
    }

    @Test fun aFreshDeviceTakesAHugeNumberAsItsStartAndNeverStops() = world {
        operator()
        member("alice")
        val k = keeping("phone")
        val (v, _) = withACopy(k)
        val fresh = keeping("fresh")
        jumpFor("fresh")
        val f = session(fresh)
        val first = assertIs<SyncOutcome.Synced>(f.sync(), "cursor 0: a fresh start")
        assertTrue(first.rev >= jump)
        assertEquals(itemNames(session(k).items(v)), itemNames(f.items(v)), "it holds what the server holds")
        assertIs<SyncOutcome.Synced>(f.sync(), "and goes on syncing")
        assertTrue(!f.items.halted && !f.items.stoppedAtJump)
        assertTrue(!markedAtRest(fresh))
    }

    @Test fun aCounterThatWentBackGivesTodaysNoticeAndNoMark() = world {
        operator()
        member("alice")
        val k = keeping("phone")
        val s = session(k)
        val (v, cursor) = withACopy(k)
        val held = s.items(v)
        val back = proxy.on(WireRoute.SYNC, "phone", name = "back") { x -> x.forward().revSet(cursor - 1) }
        assertEquals(SyncOutcome.Refused("rev_regression"), s.sync())
        assertTrue(s.items.notices().any { it.kind == ItemNotice.ROLLBACK }, "the older copy is said as today")
        assertTrue(!s.items.halted && !s.items.stoppedAtJump, "no stop")
        assertEquals(held, s.items(v))
        assertTrue(!markedAtRest(k), "no mark at rest")
        back.remove()
        s.synced()
    }

    @Test fun aSaveTheServerTookJustBeforeAJumpIsInTheCopy() = world {
        operator()
        val ah = member("alice")
        val k = keeping("phone")
        val s = session(k)
        val (v, _) = withACopy(k)
        jumpFor("phone")
        val savedAt = k.host.clock() // the device's clock: the test clock, held still
        s.putItem(v, doc("taken just before"))
        val push = assertNotNull(proxy.last(WireRoute.PUSH, "phone"), "the save was sent")
        assertEquals(200, push.served?.status, "and taken")
        assertEquals(SyncOutcome.Refused("halted"), s.sync(), "the pull after it met the jump")
        assertTrue(s.items.stoppedAtJump)
        // What the server holds, read by a device that was not jumped.
        val honest = AccountSession(ah, assertNotNull(ah.session(origin)))
        honest.synced()
        val onServer = honest.items(v).single { it.doc["name"]!!.jsonPrimitive.content == "taken just before" }
        val inCopy = s.items(v).single { it.doc["name"]!!.jsonPrimitive.content == "taken just before" }
        assertEquals(onServer.rev, inCopy.rev, "the taken version is in the copy, at the server's number")
        assertEquals(onServer.rev, atRest(k) { c -> c.envelopes().single { it.itemId == inCopy.itemId }.rev }, "and at rest")
        // Every field of the copy's row against the row the honest device read from the server. The server's answer to a
        // push gives only the number, so the two times are the device's own; every other field is the server's.
        val mine = s.items.envelopes().single { it.itemId == inCopy.itemId }
        val theirs = honest.items.envelopes().single { it.itemId == inCopy.itemId }
        assertEquals(savedAt, mine.createdAt, "the taken row's createdAt is the device's clock at the save")
        assertEquals(savedAt, mine.updatedAt, "the taken row's updatedAt is the device's clock at the save")
        assertFalse(mine.conflict, "the device writes the version it took unflagged")
        val known = mapOf(
            "createdAt" to "the device writes its own clock; the server keeps the item's first creation time, by its own clock",
            "updatedAt" to "the device writes its own clock; the server stamps the change with its own clock",
        )
        val fields = listOf<Pair<String, (SyncItem) -> Any?>>(
            "itemId" to { it.itemId }, "vaultId" to { it.vaultId }, "rev" to { it.rev }, "createdAt" to { it.createdAt },
            "updatedAt" to { it.updatedAt }, "deleted" to { it.deleted }, "conflict" to { it.conflict },
            "formatVersion" to { it.formatVersion }, "attachmentIds" to { it.attachmentIds }, "blob" to { it.blob },
        )
        val differ = fields.filter { (_, f) -> f(mine) != f(theirs) }
        for ((name, f) in differ) {
            println("the taken row's $name differs from the server's (${f(mine)} on the device, ${f(theirs)} on the server): ${known[name] ?: "no known reason"}")
        }
        assertEquals(emptyList<String>(), differ.map { it.first }.filter { it !in known }, "fields of the taken row that differ from the server's for no known reason")
    }

    /**
     * The command-line tool keeps no copy between runs (its cache is in memory): each run starts at cursor 0, so a jump
     * is a fresh start for it, as before. A run served the jumped number syncs, holds exactly the server's items, sends
     * the same requests as a run that was not jumped, and does not halt.
     */
    @Test fun theCommandLineToolWithItsCopyInMemoryTakesAJumpAsAFreshStart() = world {
        operator()
        val ah = member("alice")
        val first = AccountSession(ah, assertNotNull(ah.session(origin)))
        val v = assertNotNull(first.personalVaultId)
        for (n in listOf("one", "two")) assertNull(first.putItem(v, doc(n)).second)
        first.synced()

        suspend fun run(): Triple<SyncOutcome, Set<String>, List<String>> {
            val r = AccountSession(ah, assertNotNull(ah.session(origin)))
            val mark = proxy.mark()
            val out = r.sync()
            assertTrue(!r.items.halted && !r.items.stoppedAtJump && r.items.notices().isEmpty(), "no halt, no notice")
            return Triple(out, itemNames(r.items(v)), proxy.requests(tag = "alice", since = mark).map { "${it.method} ${it.path}" })
        }
        val (plain, plainNames, plainSent) = run()
        val plainRev = assertIs<SyncOutcome.Synced>(plain).rev
        jumpFor("alice")
        val (jumped, names, sent) = run()
        assertEquals(plainRev + jump, assertIs<SyncOutcome.Synced>(jumped, "synced").rev)
        assertEquals(setOf("one", "two"), plainNames)
        assertEquals(plainNames, names, "exactly the server's items")
        assertEquals(plainSent, sent, "no request more than a run that was not jumped")
    }

    // ---- what a dishonest server can try ----

    private val far = 1_000_000_000_000L

    /**
     * A device away while the server numbered 10^12 changes, and nothing was restored: `rev` far above its cursor with
     * `lastJumpRev` at the cursor is an ordinary delta, and the device takes what was saved meanwhile. Its twin, with a
     * copy too and served the same with only `lastJumpRev` one above its cursor, stops.
     */
    @Test fun aLongAbsenceFarAboveTheCursorWithTheLastJumpAtTheCursorIsAnOrdinaryDelta() = world {
        operator()
        member("alice")
        val k = keeping("phone")
        val s = session(k)
        val (v, cursor) = withACopy(k)
        val twin = keeping("twin")
        withACopy(twin)
        lastJumpFor("twin", far) { since -> JsonPrimitive(since + 1) }
        assertEquals(SyncOutcome.Refused("halted"), session(twin).sync(), "the twin, served the number one above its cursor, stops")

        lastJumpFor("phone", far) { since -> JsonPrimitive(since) }
        val rev = assertIs<SyncOutcome.Synced>(s.sync(), "an ordinary delta").rev
        assertTrue(rev >= cursor + far, "served far above the cursor: $rev")
        assertTrue(!s.items.halted && !s.items.stoppedAtJump && !markedAtRest(k), "no stop")
        assertEquals(rev, atRest(k) { it.cursor() }, "the cursor moved to the served number")
        assertEquals(8, s.items(v).size, "the twin's four saves are taken")
    }

    /**
     * The number of the last jump above the cursor stops the device although `rev` moved by one, and although that number
     * lies above the answer's own `rev`: nothing of the answer is taken, not the row it carries either.
     */
    @Test fun theLastJumpAboveTheCursorStopsThoughTheCounterMovedByOne() = world {
        operator()
        member("alice")
        val k = keeping("phone")
        val s = session(k)
        val (v, cursor) = withACopy(k)
        val held = s.items(v)
        val laptop = session(keeping("laptop"))
        laptop.synced()
        assertNull(laptop.putItem(v, doc("from the laptop")).second)
        proxy.on(WireRoute.SYNC, "phone", name = "one step, the last jump above") { x ->
            val since = assertNotNull(x.req.queryParam("since")).toLong()
            x.forward().revSet(since + 1).lastJump(JsonPrimitive(since + 2))
        }
        assertEquals(SyncOutcome.Refused("halted"), s.sync())
        val served = assertNotNull(assertNotNull(proxy.last(WireRoute.SYNC, "phone")).served?.json)
        assertEquals(cursor + 1, served.getValue("rev").jsonPrimitive.long, "the counter moved by one")
        assertTrue(served.getValue("items").toString().contains("itemId"), "and the answer carried a row: $served")
        assertTrue(s.items.stoppedAtJump)
        assertEquals(held, s.items(v), "nothing of the answer was applied")
        assertEquals(cursor, atRest(k) { it.cursor() })
        assertTrue(markedAtRest(k))
    }

    /**
     * The number withheld (the key stripped) while `rev` lies far above the cursor: an ordinary delta, as a server that
     * walked its counter in small steps could have it taken before. A twin served the same with the number above its
     * cursor stops.
     */
    @Test fun aWithheldLastJumpWithTheCounterFarAboveIsAnOrdinaryDelta() = world {
        operator()
        member("alice")
        val k = keeping("phone")
        val s = session(k)
        val (_, cursor) = withACopy(k)
        val twin = keeping("twin")
        withACopy(twin)
        lastJumpFor("twin", far) { since -> JsonPrimitive(since + 1) }
        assertEquals(SyncOutcome.Refused("halted"), session(twin).sync(), "the twin stops")

        lastJumpFor("phone", far) { null }
        assertTrue(assertIs<SyncOutcome.Synced>(s.sync(), "an ordinary delta").rev >= cursor + far)
        assertTrue(!s.items.halted && !s.items.stoppedAtJump && !markedAtRest(k), "no stop")
        assertEquals(null, proxy.last(WireRoute.SYNC, "phone")?.served?.json?.get("lastJumpRev"), "the answer carried no number")
    }

    /**
     * A delta answered `410`, then a full list whose `rev` did not move but whose number of the last jump lies above the
     * cursor: the test reads the answer it would apply, and stops, applying nothing.
     */
    @Test fun onThe410RoadAFullListWithTheLastJumpAboveTheCursorStopsAndNothingOfItIsTaken() = world {
        operator()
        member("alice")
        val k = keeping("phone")
        val s = session(k)
        val (v, cursor) = withACopy(k)
        val held = s.items(v)
        proxy.on(WireRoute.SYNC, "phone", name = "410 then a full list with the last jump above the cursor") { x ->
            if (x.req.queryParam("since") != "0") Resp.error(410, "resync_required") else x.forward().lastJump(JsonPrimitive(cursor + 1))
        }
        val mark = proxy.mark()
        assertEquals(SyncOutcome.Refused("halted"), s.sync())
        assertTrue(s.items.stoppedAtJump)
        assertEquals(held, s.items(v), "nothing of the full list was applied")
        assertEquals(cursor, atRest(k) { it.cursor() })
        val pulls = proxy.requests(tag = "phone", since = mark).dropWhile { it.route != WireRoute.SYNC }
        assertEquals(listOf("$cursor", "0"), pulls.map { it.queryParam("since") }, "the 410, then the full list, and nothing after: $pulls")
        assertTrue(markedAtRest(k))
    }

    /** The number of the last jump above the cursor with a `rev` below it: a stop, not the warning of an older copy. */
    @Test fun aLastJumpAboveTheCursorWithACounterBelowItIsAStopNotAnOlderCopy() = world {
        operator()
        member("alice")
        val k = keeping("phone")
        val s = session(k)
        val (v, cursor) = withACopy(k)
        val held = s.items(v)
        proxy.on(WireRoute.SYNC, "phone", name = "back, the last jump above") { x -> x.forward().revSet(cursor - 1).lastJump(JsonPrimitive(cursor + 1)) }
        assertEquals(SyncOutcome.Refused("halted"), s.sync())
        assertTrue(s.items.stoppedAtJump && markedAtRest(k))
        assertTrue(s.items.notices().none { it.kind == ItemNotice.ROLLBACK }, "not said as an older copy")
        assertEquals(held, s.items(v))
    }

    /**
     * A `rev` above 2^53 with the number of the last jump at the cursor is an ordinary step: a server can carry a cursor
     * so high, which is only as easy as withholding the number. A twin served the same with the number above its cursor
     * stops.
     */
    @Test fun aCounterAbove2To53WithTheLastJumpAtTheCursorIsAnOrdinaryStep() = world {
        operator()
        member("alice")
        val k = keeping("phone")
        val s = session(k)
        withACopy(k)
        val twin = keeping("twin")
        withACopy(twin)
        val high = 1L shl 60
        proxy.on(WireRoute.SYNC, "twin", name = "high, the last jump above") { x ->
            x.forward().revSet(high).lastJump(JsonPrimitive(assertNotNull(x.req.queryParam("since")).toLong() + 1))
        }
        assertEquals(SyncOutcome.Refused("halted"), session(twin).sync(), "the twin stops")

        proxy.on(WireRoute.SYNC, "phone", name = "high, the last jump at the cursor") { x ->
            x.forward().revSet(high).lastJump(JsonPrimitive(assertNotNull(x.req.queryParam("since")).toLong()))
        }
        assertEquals(high, assertIs<SyncOutcome.Synced>(s.sync(), "an ordinary step").rev)
        assertTrue(!s.items.halted && !s.items.stoppedAtJump && !markedAtRest(k), "no stop")
    }

    @Test fun aJumpServedToOneDeviceStopsThatDeviceOnly() = world {
        operator()
        member("alice")
        val phone = keeping("phone")
        val laptop = keeping("laptop")
        val (v, _) = withACopy(phone)
        session(laptop).synced()
        jumpFor("phone")
        assertEquals(SyncOutcome.Refused("halted"), session(phone).sync())
        assertIs<SyncOutcome.Synced>(session(laptop).sync(), "the other device goes on")
        assertNull(session(laptop).putItem(v, doc("from the laptop")).second, "and saves")
        assertTrue(!session(laptop).items.halted)
        // The other device jumped a sync later stops then.
        jumpFor("laptop")
        assertEquals(SyncOutcome.Refused("halted"), session(laptop).sync())
        assertTrue(markedAtRest(laptop))
    }

    @Test fun aJumpTakenBackLeavesTheStopAsItIs() = world {
        operator()
        member("alice")
        val k = keeping("phone")
        val s = session(k)
        withACopy(k)
        val rule = jumpFor("phone")
        assertEquals(SyncOutcome.Refused("halted"), s.sync())
        rule.remove()
        val mark = proxy.mark()
        assertEquals(SyncOutcome.Refused("halted"), s.sync(), "once stopped, nothing more is asked, so nothing is taken back")
        assertEquals(emptyList<String>(), proxy.requests(tag = "phone", since = mark).map { it.toString() })
    }

    /** A push answer's number is not a cursor: a jump in it alone is no stop. */
    @Test fun aJumpInThePushAnswerAloneIsNoStop() = world {
        operator()
        member("alice")
        val k = keeping("phone")
        val s = session(k)
        val (v, _) = withACopy(k)
        proxy.on(WireRoute.PUSH, "phone", name = "jumped push answer") { x -> x.forward().revPlus(jump) }
        assertNull(s.putItem(v, doc("pushed")).second)
        s.synced()
        assertTrue(!s.items.halted && !s.items.stoppedAtJump)
        assertTrue("pushed" in itemNames(s.items(v)))
    }

    /**
     * The number of the last jump in the push answer is read nowhere: far above the cursor there, it stops nothing. A
     * twin served such a number in its sync answer stops.
     */
    @Test fun theLastJumpInThePushAnswerIsReadNowhere() = world {
        operator()
        member("alice")
        val k = keeping("phone")
        val s = session(k)
        val (v, _) = withACopy(k)
        val twin = keeping("twin")
        withACopy(twin)
        lastJumpFor("twin") { since -> JsonPrimitive(since + jump) }
        assertEquals(SyncOutcome.Refused("halted"), session(twin).sync(), "the twin stops")

        proxy.on(WireRoute.PUSH, "phone", name = "the last jump in the push answer") { x -> x.forward().lastJump(JsonPrimitive(far)) }
        assertNull(s.putItem(v, doc("pushed")).second)
        assertEquals(JsonPrimitive(far), proxy.last(WireRoute.PUSH, "phone")?.served?.json?.get("lastJumpRev"), "the push answer carried it")
        s.synced()
        assertTrue(!s.items.halted && !s.items.stoppedAtJump && !markedAtRest(k), "no stop")
        assertTrue("pushed" in itemNames(s.items(v)))
    }

    /** The number served is never sent back: no request of the device after it names the key or carries the number. */
    @Test fun theNumberOfTheLastJumpIsNeverSentBack() = world {
        operator()
        member("alice")
        val k = keeping("phone")
        val s = session(k)
        val (v, _) = withACopy(k)
        val served = far - 63
        // First a long absence (the number at the cursor), then the distinctive number, below the new cursor.
        lastJumpFor("phone", far) { since -> JsonPrimitive(if (since > far) served else since) }
        assertIs<SyncOutcome.Synced>(s.sync())
        assertIs<SyncOutcome.Synced>(s.sync())
        assertEquals(JsonPrimitive(served), proxy.last(WireRoute.SYNC, "phone")?.served?.json?.get("lastJumpRev"), "the number was served")
        val mark = proxy.mark()
        assertNull(s.putItem(v, doc("after the number")).second)
        assertIs<SyncOutcome.Synced>(s.sync())
        val sent = proxy.requests(tag = "phone", since = mark)
        assertTrue(sent.any { it.route == WireRoute.PUSH } && sent.any { it.route == WireRoute.SYNC }, "a save and a pull were sent: $sent")
        for (r in sent) {
            val whole = listOf(r.path, r.query.orEmpty(), r.text) + r.headers.flatMap { (n, vs) -> vs.map { "$n: $it" } }
            assertTrue(whole.none { "lastJumpRev" in it || "$served" in it }, "$r carries the key or the number")
        }
        assertTrue(!s.items.halted && !s.items.stoppedAtJump)
    }

    /** A full list nobody asked for, with a jumped number, is a jump: the test of a jump stands before the rollback guard. */
    @Test fun anUnsolicitedFullListWithAJumpIsAStopNotARollback() = world {
        operator()
        member("alice")
        val k = keeping("phone")
        val s = session(k)
        val (v, _) = withACopy(k)
        val held = s.items(v)
        proxy.on(WireRoute.SYNC, "phone", name = "unsolicited jumped full") { x ->
            x.forward().jumped(jump).let { r -> if (!r.ok) r else r.withJson { o -> JsonObject(o + ("full" to JsonPrimitive(true))) } }
        }
        assertEquals(SyncOutcome.Refused("halted"), s.sync())
        assertTrue(s.items.stoppedAtJump)
        assertTrue(s.items.notices().none { it.kind == ItemNotice.ROLLBACK }, "not said as an older copy")
        assertEquals(held, s.items(v))
    }

    /** A 410 whose full list did not jump is a resync as today: no stop. */
    @Test fun a410WithAFullListThatDidNotJumpIsAResyncAsToday() = world {
        operator()
        member("alice")
        val k = keeping("phone")
        val s = session(k)
        val (v, cursor) = withACopy(k)
        val names = itemNames(s.items(v))
        proxy.on(WireRoute.SYNC, "phone", name = "one 410", times = 1) { _ -> Resp.error(410, "resync_required") }
        val mark = proxy.mark()
        assertIs<SyncOutcome.Synced>(s.sync())
        assertEquals(listOf("$cursor", "0"), proxy.requests(WireRoute.SYNC, "phone", mark).map { it.queryParam("since") })
        assertTrue(!s.items.halted && !s.items.stoppedAtJump)
        assertEquals(names, itemNames(s.items(v)))
    }

    /**
     * A `rev` below zero is below every cursor: a rollback as today, no mark. The number of the last jump at 2^53 or
     * above is not served: an ordinary step. At 2^53 - 1, the largest it can be, above the cursor: a stop.
     */
    @Test fun aNegativeNumberIsARollbackAndALastJumpOf2To53Minus1StopsAndOf2To53IsNotServed() = world {
        operator()
        member("alice")
        val k = keeping("phone")
        val s = session(k)
        withACopy(k)
        val neg = proxy.on(WireRoute.SYNC, "phone", name = "negative") { x -> x.forward().revSet(-5) }
        assertEquals(SyncOutcome.Refused("rev_regression"), s.sync())
        assertTrue(!s.items.halted && !markedAtRest(k))
        neg.remove()
        for (notServed in listOf(1L shl 53, (1L shl 53) + 1, Long.MAX_VALUE)) {
            val rule = lastJumpFor("phone") { JsonPrimitive(notServed) }
            assertIs<SyncOutcome.Synced>(s.sync(), "$notServed is not served: an ordinary step")
            assertTrue(!s.items.halted && !markedAtRest(k))
            rule.remove()
        }
        lastJumpFor("phone") { JsonPrimitive((1L shl 53) - 1) }
        assertEquals(SyncOutcome.Refused("halted"), s.sync())
        assertTrue(markedAtRest(k))
    }

    /**
     * A server put back without the restore command: today's warning of an older copy, and no stop. Once others' saves
     * take the counter past the device's cursor again, by far less than a jump, the device takes that as an ordinary
     * step and misses the saves numbered at or below its cursor without a word, as it does today. The database goes back
     * as a file copy with a write-ahead header, the shape the start takes without the command.
     */
    @Test fun withoutTheCommandACounterThatPassesTheCursorAgainIsAnOrdinaryStepAndASilentMissAsToday() = world {
        operator()
        member("alice")
        val k = keeping("phone")
        val s = session(k)
        val v = assertNotNull(s.personalVaultId)
        assertNull(s.putItem(v, doc("before")).second)
        s.synced()
        val snapshot = takeSnapshot()
        for (i in 1..3) assertNull(s.putItem(v, doc("after $i")).second)
        s.synced()

        restoreFrom(snapshot) { env -> walPutBack(env) }

        assertEquals(SyncOutcome.Refused("rev_regression"), s.sync(), "the older copy, as today")
        assertTrue(!s.items.halted && !markedAtRest(k))
        val saver = account(passwordDevice("saver", email))
        val saved = (1..6).map { "c $it" }
        for (n in saved) assertNull(saver.putItem(v, doc(n)).second)
        saver.synced()
        assertIs<SyncOutcome.Synced>(s.sync(), "an ordinary step")
        val names = itemNames(s.items(v))
        assertTrue(!s.items.halted)
        assertTrue(saved.any { it !in names }, "some of the saves made after the restore are missed, as today: $names")
    }
}
