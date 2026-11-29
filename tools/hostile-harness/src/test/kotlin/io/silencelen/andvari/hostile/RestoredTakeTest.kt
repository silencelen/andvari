package io.silencelen.andvari.hostile

import io.silencelen.andvari.cli.AccountSession
import io.silencelen.andvari.cli.Host
import io.silencelen.andvari.cli.SyncOutcome
import io.silencelen.andvari.cli.e2e.Steps
import io.silencelen.andvari.cli.e2e.doc
import io.silencelen.andvari.cli.e2e.ok
import io.silencelen.andvari.cli.e2e.synced
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.client.VaultCache
import io.silencelen.andvari.core.client.items.AfterRestore
import io.silencelen.andvari.core.client.items.ItemCacheNames
import io.silencelen.andvari.core.client.items.ItemEngine
import io.silencelen.andvari.core.client.items.ItemNotice
import io.silencelen.andvari.core.client.items.ItemResult
import io.silencelen.andvari.core.client.items.ItemStore
import io.silencelen.andvari.core.client.items.WireItemTransport
import io.silencelen.andvari.core.client.log.LogAction
import io.silencelen.andvari.core.client.log.VaultLogStatus
import io.silencelen.andvari.core.client.onboard.SignIn
import io.silencelen.andvari.core.client.pin.FirstPin
import io.silencelen.andvari.core.client.pin.TrustGateWording
import io.silencelen.andvari.core.client.sqliteVaultCache
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.hostile.proxy.Frames
import io.silencelen.andvari.hostile.proxy.Resp
import io.silencelen.andvari.hostile.proxy.Rule
import io.silencelen.andvari.hostile.proxy.arr
import io.silencelen.andvari.hostile.proxy.cutLogAt
import io.silencelen.andvari.hostile.proxy.editEach
import io.silencelen.andvari.hostile.proxy.fullSyncPage
import io.silencelen.andvari.hostile.proxy.logEntries
import io.silencelen.andvari.hostile.proxy.set
import io.silencelen.andvari.hostile.proxy.str
import io.silencelen.andvari.hostile.proxy.withRowsFrom
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import java.io.File
import java.nio.file.Files
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * What a server can do with the host's setting for a restore ([AfterRestore]), over the real server and devices of the
 * shared code that keep their copies at rest in SQLite files. A device built with the default stops whatever the server
 * serves; a device built to take what the server holds takes, from a server that only pretends to have been restored,
 * nothing more than a `410` with a higher number would give it, and its trust records judge what follows as on any
 * device. The proxy plays the restore, as in [RestoredStopTest].
 */
class RestoredTakeTest {
    private val email = "alice@example.org"
    private val jump = 1_000_000_000L
    private val take = AfterRestore.TAKE_WHAT_THE_SERVER_HOLDS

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

    /** Whether the copy of [k] at rest holds the stop's mark. */
    private fun World.markedAtRest(k: Keeping): Boolean = atRest(k) { it.clientState(ItemStore.RESTORED_STOP) != null }

    /**
     * A device of the iPhone's kind: the item engine over [k]'s session (its trust engine, its gate, its client) and its
     * copy at rest, built to take what the server holds after a restore. The session's own item engine is not used.
     */
    private class Phone(val k: Keeping, val s: AccountSession, val items: ItemEngine) {
        suspend fun sync(): ItemResult<*> {
            s.readAccountStateOnce()
            return items.sync()
        }

        suspend fun synced() = assertIs<ItemResult.Ok<*>>(sync(), "sync")

        suspend fun put(vaultId: String, name: String): ItemResult<*> =
            items.save(null, ItemDoc(type = "login", name = name, login = LoginData(username = "me", password = "pw")), vaultId)

        fun names(vaultId: String): Set<String> = items.items().filter { it.vaultId == vaultId }.mapTo(HashSet()) { it.doc.name }
        fun ids(): Set<String> = items.items().mapTo(HashSet()) { it.itemId }
    }

    private fun World.iphoneOf(k: Keeping): Phone {
        val s = session(k)
        val cache = k.host.itemCache(assertNotNull(k.host.session(origin)))
        return Phone(k, s, ItemEngine(WireItemTransport(s.client), s.vaultKeys, s.gate, cache, s.userId, k.host.crypto, k.host.clock, afterRestore = take))
    }

    /** Every record of [this] device's state: the pins, the identity records, the vault logs' verified heads and the rest. */
    private fun Host.records(): Map<String, String?> = assertNotNull(state.keys()).sorted().associateWith { state.get(it) }

    private fun assertSameRecords(before: Map<String, String?>, after: Map<String, String?>, what: String) {
        val changed = (before.keys + after.keys).filter { before[it] != after[it] }.sorted()
        assertEquals(emptyList(), changed, "$what: the device's records that changed")
    }

    // ---- the proxy's answers ----

    /** The answer with `lastJumpRev` set to [value], or without the key where [value] is null; a refusal stays as it is. */
    private fun Resp.lastJump(value: JsonElement?): Resp =
        if (!ok) this else withJson { o -> JsonObject(if (value == null) o - "lastJumpRev" else o + ("lastJumpRev" to value)) }

    /** The answer with [by] added to its `rev` and `lastJumpRev` at [at], the new `rev` where null; a refusal stays as it is. */
    private fun Resp.jumped(by: Long, at: Long? = null): Resp {
        if (!ok) return this
        val rev = assertNotNull(json).getValue("rev").jsonPrimitive.long + by
        return revSet(rev).lastJump(JsonPrimitive(at ?: rev))
    }

    private fun Resp.revPlus(by: Long): Resp =
        if (!ok) this else withJson { o -> JsonObject(o + ("rev" to JsonPrimitive(o.getValue("rev").jsonPrimitive.long + by))) }

    private fun Resp.revSet(rev: Long): Resp = if (!ok) this else withJson { o -> JsonObject(o + ("rev" to JsonPrimitive(rev))) }

    /** The proxy jumps every `/sync` answer to [tag] by [by], serving the first jumped `rev` as the number of the last jump. */
    private fun World.jumpFor(tag: String, by: Long = jump): Rule {
        var to: Long? = null
        return proxy.on(WireRoute.SYNC, tag, name = "jump@$tag") { x ->
            val r = x.forward()
            if (!r.ok) r else r.jumped(by, to ?: (assertNotNull(r.json).getValue("rev").jsonPrimitive.long + by).also { to = it })
        }
    }

    /**
     * What one rule tells [tag] at `GET /sync`: [by] added to every `rev`; the number of the last jump from [lastJump] (the
     * answer's new `rev` in; null strips it); with [goneOnce], the next pull from a cursor answered `410`; [onFull] applied
     * to every full list (`since=0`); and with [cut], the vault's row with its log head at that position, as a server
     * that shows an older history.
     */
    private class Lie(val by: Long) {
        var lastJump: (rev: Long) -> JsonElement? = { null }
        var goneOnce = false
        var onFull: ((JsonObject) -> JsonObject)? = null
        var cut: Long? = null
    }

    private fun World.lying(tag: String, vaultId: String?, lie: Lie): Rule = proxy.on(WireRoute.SYNC, tag, name = "lie@$tag") { x ->
        val since = assertNotNull(x.req.queryParam("since"))
        if (lie.goneOnce && since != "0") {
            lie.goneOnce = false
            return@on Resp.error(410, "resync_required")
        }
        val real = x.forward()
        if (!real.ok) return@on real
        var r = real.revPlus(lie.by)
        r = r.lastJump(lie.lastJump(assertNotNull(r.json).getValue("rev").jsonPrimitive.long))
        if (since == "0") lie.onFull?.let { f -> r = r.withJson(f) }
        val cut = lie.cut
        if (cut != null && vaultId != null) {
            val full = x.fullSyncPage()
            val log = x.ask(WireRoute.LOG_FETCH, mapOf("vaultId" to vaultId))
            val frames = log.json?.takeIf { log.ok }?.let(::logEntries).orEmpty().filter { Frames.seq(it) <= cut }
            if (full != null && frames.isNotEmpty()) {
                val head = Frames.head(frames.last())
                r = r.withJson { body ->
                    body.withRowsFrom(full, "vaults", { it.str("vaultId") }, { it.str("vaultId") == vaultId })
                        .editEach("vaults") { row ->
                            if (row.str("vaultId") == vaultId) row.set("logHead", buildJsonObject { put("seq", head.getValue("seq")); put("hash", head.getValue("hash")) }) else row
                        }
                }
            }
        }
        r
    }

    /**
     * A full list without the item [dropped], and with an item nobody sealed under that id: the envelope of another item
     * of [vaultId], served as [forgedId] (its sealed id no longer matches, so it does not open).
     */
    private fun forged(vaultId: String, dropped: String, forgedId: String): (JsonObject) -> JsonObject = { o ->
        val rows = assertNotNull(o.arr("items")).map { it.jsonObject }.filter { it.str("itemId") != dropped }
        val copied = rows.first { it.str("vaultId") == vaultId && it.str("blob") != null }
        o.set("items", JsonArray(rows + copied.set("itemId", forgedId)))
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

    // ---- (a) the default: no served value turns a device to the server's list ----

    /**
     * Devices built with the default, each served one shape of a restore: a jumped delta, a `410` and a jumped full list,
     * a jumped full list nobody asked for, a counter above 2^53 with the number of the last jump above the cursor, that
     * number alone, and a jumped delta that carries words naming the other road (with the same words in the device's
     * state and in its copy). Each stops: it takes nothing, its cursor stays and its copy carries the mark. A device of
     * the iPhone's kind served the jumped delta takes the server's full list, so the copies could have changed.
     */
    @Test fun aDeviceBuiltWithTheDefaultStopsUnderEveryServedShapeOfARestore() = world {
        operator()
        member("alice")
        val shapes = linkedMapOf<String, (Keeping) -> Unit>(
            "delta" to { _ -> jumpFor("delta") },
            "gone" to { _ ->
                proxy.on(WireRoute.SYNC, "gone", name = "410 then a jumped full list") { x ->
                    if (x.req.queryParam("since") != "0") Resp.error(410, "resync_required") else x.forward().jumped(jump)
                }
            },
            "full" to { _ ->
                proxy.on(WireRoute.SYNC, "full", name = "unsolicited jumped full") { x ->
                    x.forward().jumped(jump).let { r -> if (!r.ok) r else r.withJson { o -> o.set("full", JsonPrimitive(true)) } }
                }
            },
            "high" to { _ ->
                proxy.on(WireRoute.SYNC, "high", name = "above 2^53, the last jump above") { x ->
                    x.forward().revSet(1L shl 60).lastJump(JsonPrimitive(assertNotNull(x.req.queryParam("since")).toLong() + 1))
                }
            },
            "number" to { _ ->
                proxy.on(WireRoute.SYNC, "number", name = "the number alone") { x ->
                    x.forward().lastJump(JsonPrimitive(assertNotNull(x.req.queryParam("since")).toLong() + 1))
                }
            },
            "words" to { k ->
                k.host.state.set("afterRestore", take.name)
                atRest(k) { it.setClientState("afterRestore", take.name) }
                proxy.on(WireRoute.SYNC, "words", name = "jumped, with words of the other road") { x ->
                    x.forward().jumped(jump).let { r ->
                        if (!r.ok) r else r.withJson { o ->
                            o.set("afterRestore", take.name).set("takeWhatTheServerHolds", JsonPrimitive(true)).set("resync", JsonPrimitive(true))
                        }
                    }
                }
            },
        )
        for ((tag, serve) in shapes) {
            val k = keeping(tag)
            val s = session(k)
            val (v, cursor) = withACopy(k)
            val held = s.items(v)
            serve(k)
            assertEquals(SyncOutcome.Refused("halted"), s.sync(), "$tag: the restore halts the sync")
            assertTrue(s.items.halted && s.items.stoppedAtJump, "$tag: stopped")
            assertEquals(held, s.items(v), "$tag: nothing taken, nothing removed")
            assertEquals(cursor, atRest(k) { it.cursor() }, "$tag: the cursor at rest did not move")
            assertTrue(markedAtRest(k), "$tag: the mark at rest")
            assertTrue(s.items.notices().none { it.kind == ItemNotice.ROLLBACK }, "$tag: not said as an older copy")
        }

        // The same shape to a device of the iPhone's kind, with one item left out of the full list: it takes that list.
        val k = keeping("taking")
        val p = iphoneOf(k)
        val v = assertNotNull(p.s.personalVaultId)
        p.synced()
        assertEquals(setOf("before", "after 1", "after 2", "after 3"), p.names(v), "it holds what the server holds")
        // Every device above is of the same account, so each name is held once per device: all of "after 3" are left out.
        val dropped = p.items.items().filter { it.doc.name == "after 3" }.mapTo(HashSet()) { it.itemId }
        assertEquals(shapes.size, dropped.size)
        val lie = Lie(jump)
        var to: Long? = null
        lie.lastJump = { rev -> JsonPrimitive(to ?: rev.also { to = it }) }
        lie.onFull = { o -> o.set("items", JsonArray(assertNotNull(o.arr("items")).filter { it.jsonObject.str("itemId") !in dropped })) }
        lying("taking", null, lie)
        p.synced()
        assertEquals(setOf("before", "after 1", "after 2"), p.names(v), "its copy changed to the server's list")
        assertFalse(p.items.halted || markedAtRest(k))
    }

    // ---- (b) a pretended restore gains nothing over a 410 ----

    /**
     * A server that pretends to a device of the iPhone's kind that it was restored, and serves a full list that leaves an
     * item out and adds one nobody sealed, against a twin of the same account served the same list after a `410` with the
     * counter as far ahead and no number of a jump. Both end with the same items: the left-out item gone on both, the
     * unsealed one opened on neither. Neither device's records change (the verified vault log among them). Afterwards a
     * shorter history of the shared vault is withheld on both, the verified state kept, and writes into it refused.
     */
    @Test fun aServerThatPretendsARestoreGainsNothingA410WithAHigherNumberDoesNotGive() = world {
        operator()
        val ah = member("alice")
        val bh = member("bob")
        val v = sharedVault(ah, bh)
        val a = account(ah)
        val b = account(bh)
        a.ok(v, LogAction.Role(b.userId, "reader")) // seq 2
        a.ok(v, LogAction.Role(b.userId, "writer")) // seq 3
        for (n in listOf("shared one", "shared two", "shared three")) assertNull(a.putItem(v, doc(n)).second)
        a.synced()

        val phone = iphoneOf(keeping("phone"))
        val twin = iphoneOf(keeping("twin"))
        for (p in listOf(phone, twin)) {
            p.synced()
            assertEquals(setOf("shared one", "shared two", "shared three"), p.names(v), "${tag(p.k.host)}: the shared vault")
            assertIs<ItemResult.Ok<*>>(p.put(assertNotNull(p.s.personalVaultId), "mine on ${tag(p.k.host)}"))
            p.synced()
        }
        val verified = listOf(phone, twin).associateWith { assertIs<VaultLogStatus.Verified>(it.s.logs.status(v)).state }
        assertEquals(3L, verified.getValue(phone).headSeq)
        val records = listOf(phone, twin).associateWith { it.k.host.records() }
        val dropped = phone.items.items().single { it.doc.name == "shared two" }.itemId
        val forgedId = UUID.randomUUID().toString()

        // The pretended restore, to the phone: every answer jumped, the number of the jump served.
        val toPhone = Lie(jump)
        var to: Long? = null
        toPhone.lastJump = { rev -> JsonPrimitive(to ?: rev.also { to = it }) }
        toPhone.onFull = forged(v, dropped, forgedId)
        lying("phone", v, toPhone)
        // A 410 with the counter as far ahead and no number of a jump, to the twin.
        val toTwin = Lie(jump)
        toTwin.goneOnce = true
        toTwin.onFull = forged(v, dropped, forgedId)
        lying("twin", v, toTwin)

        val mark = proxy.mark()
        for (p in listOf(phone, twin)) {
            val what = tag(p.k.host)
            val cursor = atRest(p.k) { it.cursor() }
            p.synced()
            val pulls = proxy.requests(WireRoute.SYNC, what, mark).map { it.queryParam("since") }
            assertEquals(listOf("$cursor", "0"), pulls, "$what: the pull, then the full list")
            assertFalse(p.items.halted || markedAtRest(p.k), "$what: no stop")
            assertEquals(setOf("shared one", "shared three"), p.names(v), "$what: the left-out item is gone")
            assertFalse(forgedId in p.ids(), "$what: the item nobody sealed is not taken")
            assertEquals(verified.getValue(p), assertIs<VaultLogStatus.Verified>(p.s.logs.status(v), "$what: ${p.s.logs.status(v)}").state, "$what: the verified log")
            assertSameRecords(records.getValue(p), p.k.host.records(), what)
        }
        assertEquals(phone.names(v), twin.names(v), "the same items on both")
        assertEquals(phone.names(assertNotNull(phone.s.personalVaultId)), twin.names(assertNotNull(twin.s.personalVaultId)), "and in the personal vault")

        // Afterwards the server shows each an older history of the shared vault: withheld, the verified state kept.
        for ((p, lie) in listOf(phone to toPhone, twin to toTwin)) {
            val what = tag(p.k.host)
            proxy.cutLogAt(what, v, maxSeq = 1)[1].remove() // its log fetch; the sync row comes from the rule above
            lie.cut = 1
            p.synced()
            val withheld = assertIs<VaultLogStatus.Withheld>(p.s.logs.status(v), "$what: a shorter history is withheld: ${p.s.logs.status(v)}")
            assertEquals(1L, withheld.servedSeq)
            assertEquals(verified.getValue(p), withheld.state, "$what: the verified state kept")
            val refused = assertIs<ItemResult.Failed>(p.put(v, "while withheld"), "$what: no write")
            assertEquals(READ_ONLY, AccountSession.code(refused.why))
        }
    }

    // ---- (c) two devices of one account, one of each setting ----

    /**
     * Two devices of one account, a laptop built with the default and a device of the iPhone's kind, meet one restore
     * that lost an item: the laptop stops and keeps what it held, the phone takes the server's list. The phone's saves
     * afterwards do not reach the stopped laptop, which sends nothing; the laptop's mark is not in the phone's copy, and
     * the phone goes on syncing.
     */
    @Test fun aRestoreStopsTheDefaultDeviceAndResyncsTheOtherAndNeitherChangesTheOthersCopy() = world {
        operator()
        member("alice")
        val laptopK = keeping("laptop")
        val laptop = session(laptopK)
        val (v, cursor) = withACopy(laptopK)
        val phone = iphoneOf(keeping("phone"))
        phone.synced()
        val held = laptop.items(v)
        assertEquals(setOf("before", "after 1", "after 2", "after 3"), phone.names(v))
        val lost = phone.items.items().single { it.doc.name == "after 3" }.itemId

        jumpFor("laptop")
        val toPhone = Lie(jump)
        var to: Long? = null
        toPhone.lastJump = { rev -> JsonPrimitive(to ?: rev.also { to = it }) }
        toPhone.onFull = { o -> o.set("items", JsonArray(assertNotNull(o.arr("items")).filter { it.jsonObject.str("itemId") != lost })) }
        lying("phone", null, toPhone)

        assertEquals(SyncOutcome.Refused("halted"), laptop.sync(), "the laptop stops")
        phone.synced()
        assertEquals(setOf("before", "after 1", "after 2"), phone.names(v), "the phone took the server's list")
        assertFalse(phone.items.halted || markedAtRest(phone.k), "the phone is not stopped, its copy has no mark")
        assertTrue(laptop.items.stoppedAtJump && markedAtRest(laptopK), "the laptop's copy has the mark")

        val mark = proxy.mark()
        assertIs<ItemResult.Ok<*>>(phone.put(v, "after the restore"))
        phone.synced()
        assertEquals(SyncOutcome.Refused("halted"), laptop.sync())
        assertTrue(proxy.requests(tag = "phone", since = mark).any { it.route == WireRoute.PUSH }, "the phone sent its save")
        assertEquals(emptyList<String>(), proxy.requests(tag = "laptop", since = mark).map { it.toString() }, "the laptop sends nothing")
        assertEquals(held, laptop.items(v), "the laptop's copy reads as before")
        assertEquals(cursor, atRest(laptopK) { it.cursor() })
        assertEquals(setOf("before", "after 1", "after 2", "after the restore"), phone.names(v))
        assertFalse(markedAtRest(phone.k))
        phone.synced()
    }
}
