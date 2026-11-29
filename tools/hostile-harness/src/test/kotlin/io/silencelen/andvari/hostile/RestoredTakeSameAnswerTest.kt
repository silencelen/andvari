package io.silencelen.andvari.hostile

import io.silencelen.andvari.cli.AccountSession
import io.silencelen.andvari.cli.Host
import io.silencelen.andvari.cli.e2e.Steps
import io.silencelen.andvari.cli.e2e.accept
import io.silencelen.andvari.cli.e2e.connect
import io.silencelen.andvari.cli.e2e.doc
import io.silencelen.andvari.cli.e2e.ok
import io.silencelen.andvari.cli.e2e.synced
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.client.items.AfterRestore
import io.silencelen.andvari.core.client.items.ItemCacheNames
import io.silencelen.andvari.core.client.items.ItemEngine
import io.silencelen.andvari.core.client.items.ItemResult
import io.silencelen.andvari.core.client.items.ItemStore
import io.silencelen.andvari.core.client.items.WireItemTransport
import io.silencelen.andvari.core.client.log.AppendOutcome
import io.silencelen.andvari.core.client.log.LogAction
import io.silencelen.andvari.core.client.log.VaultLogStatus
import io.silencelen.andvari.core.client.onboard.SignIn
import io.silencelen.andvari.core.client.pin.FirstPin
import io.silencelen.andvari.core.client.pin.TrustGateWording
import io.silencelen.andvari.core.client.sqliteVaultCache
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.hostile.proxy.Frames
import io.silencelen.andvari.hostile.proxy.Resp
import io.silencelen.andvari.hostile.proxy.cutLogAt
import io.silencelen.andvari.hostile.proxy.editEach
import io.silencelen.andvari.hostile.proxy.fullSyncPage
import io.silencelen.andvari.hostile.proxy.logEntries
import io.silencelen.andvari.hostile.proxy.serveLog
import io.silencelen.andvari.hostile.proxy.set
import io.silencelen.andvari.hostile.proxy.str
import io.silencelen.andvari.hostile.proxy.withRowsFrom
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * A device built to take what the server holds after a restore ([AfterRestore.TAKE_WHAT_THE_SERVER_HOLDS]), served a
 * pretended restore whose full list ALSO carries a shorter history, or a fork, of a shared vault in the same answer:
 * its trust records judge that answer as on any pull. A shorter history is withheld and a fork freezes the vault, and a
 * device built with the default freezes on the same fork served in an ordinary answer. The proxy plays the restore and
 * the history, as in [RestoredTakeTest].
 */
class RestoredTakeSameAnswerTest {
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

    /** Whether the copy of [k] at rest carries the stop's mark. */
    private fun World.markedAtRest(k: Keeping): Boolean {
        val s = account(k.host)
        val c = sqliteVaultCache(File(k.dir, ItemCacheNames.fileName(k.host.crypto, origin, s.userId)).path, s.userId)
        return try {
            c.clientState(ItemStore.RESTORED_STOP) != null
        } finally {
            c.close()
        }
    }

    /** A device's item engine over its session, which reads the account's state before each sync, as an app does. */
    private class Phone(val host: Host, val s: AccountSession, val items: ItemEngine) {
        suspend fun sync(): ItemResult<*> {
            s.readAccountStateOnce()
            return items.sync()
        }

        suspend fun synced() = assertIs<ItemResult.Ok<*>>(sync(), "sync")

        suspend fun put(vaultId: String, name: String): ItemResult<*> =
            items.save(null, ItemDoc(type = "login", name = name, login = LoginData(username = "me", password = "pw")), vaultId)

        fun names(vaultId: String): Set<String> = items.items().filter { it.vaultId == vaultId }.mapTo(HashSet()) { it.doc.name }
    }

    /** [host]'s device, its engine built with [afterRestore] (the default when null). */
    private fun World.phoneOf(host: Host, afterRestore: AfterRestore?): Phone {
        val s = account(host)
        val cache = host.itemCache(assertNotNull(host.session(origin)))
        val transport = WireItemTransport(s.client)
        val engine = if (afterRestore == null) {
            ItemEngine(transport, s.vaultKeys, s.gate, cache, s.userId, host.crypto, host.clock)
        } else {
            ItemEngine(transport, s.vaultKeys, s.gate, cache, s.userId, host.crypto, host.clock, afterRestore = afterRestore)
        }
        return Phone(host, s, engine)
    }

    private fun Resp.lastJump(value: JsonElement?): Resp =
        if (!ok) this else withJson { o -> JsonObject(if (value == null) o - "lastJumpRev" else o + ("lastJumpRev" to value)) }

    private fun Resp.revPlus(by: Long): Resp =
        if (!ok) this else withJson { o -> JsonObject(o + ("rev" to JsonPrimitive(o.getValue("rev").jsonPrimitive.long + by))) }

    /** [r] with [vaultId]'s row (taken from the full list where the answer lacks it) naming [head] as its log's head. */
    private fun withHead(r: Resp, full: JsonObject?, vaultId: String, head: JsonObject): Resp {
        if (full == null) return r
        return r.withJson { body ->
            body.withRowsFrom(full, "vaults", { it.str("vaultId") }, { it.str("vaultId") == vaultId })
                .editEach("vaults") { row ->
                    if (row.str("vaultId") == vaultId) row.set("logHead", buildJsonObject { put("seq", head.getValue("seq")); put("hash", head.getValue("hash")) }) else row
                }
        }
    }

    /**
     * Every `/sync` answer to [tag] serves a counter [jump] higher and the number of a jump (the same number every time:
     * the first one served), so the device meets a restore; with [cut] set, the same answer names [vaultId]'s log head as
     * its entry at [cut] (a shorter history).
     */
    private fun World.pretendedRestore(tag: String, vaultId: String, cut: Long?) {
        var to: Long? = null
        proxy.on(WireRoute.SYNC, tag, name = "restore@$tag") { x ->
            val real = x.forward()
            if (!real.ok) return@on real
            var r = real.revPlus(jump)
            val rev = assertNotNull(r.json).getValue("rev").jsonPrimitive.long
            r = r.lastJump(JsonPrimitive(to ?: rev.also { to = it }))
            if (cut != null) {
                val log = x.ask(WireRoute.LOG_FETCH, mapOf("vaultId" to vaultId))
                val frames = log.json?.takeIf { log.ok }?.let(::logEntries).orEmpty().filter { Frames.seq(it) <= cut }
                if (frames.isNotEmpty()) r = withHead(r, x.fullSyncPage(), vaultId, Frames.head(frames.last()))
            }
            r
        }
    }

    /**
     * A pretended restore whose full list also cuts a shared vault's history to its entry at seq 1, in the same answer:
     * the device takes the full list, writes no mark, and withholds the vault with the state it had verified kept; a
     * write into it is refused. Its twin, served the same restore without the cut, stays verified (so the cut is what
     * withholds).
     */
    @Test fun aRestoreThatAlsoServesAShorterHistoryWithholdsTheVaultInTheSameSync() = world {
        operator()
        val ah = member("alice")
        val bh = member("bob")
        val v = sharedVault(ah, bh)
        val a = account(ah)
        val b = account(bh)
        a.ok(v, LogAction.Role(b.userId, "reader")) // seq 2
        a.ok(v, LogAction.Role(b.userId, "writer")) // seq 3
        for (n in listOf("shared one", "shared two")) assertNull(a.putItem(v, doc(n)).second)
        a.synced()

        val phoneK = keeping("phone")
        val twinK = keeping("twin")
        val phone = phoneOf(phoneK.host, take)
        val twin = phoneOf(twinK.host, take)
        for (p in listOf(phone, twin)) {
            p.synced()
            assertEquals(setOf("shared one", "shared two"), p.names(v))
        }
        val verified = listOf(phone, twin).associateWith { assertIs<VaultLogStatus.Verified>(it.s.logs.status(v)).state }
        assertEquals(3L, verified.getValue(phone).headSeq)

        proxy.cutLogAt("phone", v, maxSeq = 1)[1].remove()
        pretendedRestore("phone", v, cut = 1)
        pretendedRestore("twin", v, cut = null)

        val mark = proxy.mark()
        phone.sync()
        val pulls = proxy.requests(WireRoute.SYNC, "phone", mark).map { it.queryParam("since") }
        assertEquals("0", pulls.last(), "the full list was asked for")
        assertFalse(phone.items.halted || markedAtRest(phoneK), "no stop")
        val withheld = assertIs<VaultLogStatus.Withheld>(phone.s.logs.status(v), "the shorter history is withheld: ${phone.s.logs.status(v)}")
        assertEquals(1L, withheld.servedSeq)
        assertEquals(verified.getValue(phone), withheld.state, "the verified state kept")
        val refused = assertIs<ItemResult.Failed>(phone.put(v, "while withheld"), "no write")
        assertEquals(READ_ONLY, AccountSession.code(refused.why))

        twin.synced()
        assertEquals(verified.getValue(twin), assertIs<VaultLogStatus.Verified>(twin.s.logs.status(v)).state, "the twin without the cut stays verified")
        assertFalse(twin.items.halted || markedAtRest(twinK))
    }

    /** The fork: the server hid the owner's entry at [Race.forkSeq] from Bob, who signed a leave at the same position. */
    private class Race(val vault: String, val leave: String, val forkSeq: Long)

    /**
     * The race of EquivocationTest: the owner adds each of [others] as a writer, then the server hides the owner's next
     * entry from Bob, who signs a leave at the same position; the owner's entry is written.
     */
    private suspend fun World.forkRace(ah: Host, bh: Host, others: List<Host>): Race {
        val v = sharedVault(ah, bh)
        val a = account(ah)
        val b = account(bh)
        for (o in others) {
            connect(ah, o, origin)
            a.ok(v, LogAction.Add(account(o).userId, "writer"))
            accept(account(o), v)
        }
        b.synced()
        val shown = 1L + others.size // genesis at 0, Bob at 1, then one add each
        var stolen: String? = null
        proxy.serveLog("bob", v) { genuine -> genuine.filter { Frames.seq(it) <= shown } + listOfNotNull(stolen) }
        proxy.on(WireRoute.LOG_APPEND, "bob", where = { it.param("vaultId") == v }) { x ->
            val frame = x.req.json!!.str("entry")!!
            stolen = frame
            Resp.json(200, buildJsonObject { put("rev", JsonPrimitive(1)); put("head", Frames.head(frame)) })
        }
        a.ok(v, LogAction.Role(account(others.first()).userId, "reader")) // the owner's entry at shown + 1
        assertIs<AppendOutcome.Appended>(b.logs.append(v, LogAction.Leave))
        val leave = assertNotNull(stolen)
        assertEquals(shown + 1, Frames.seq(leave))
        return Race(v, leave, shown + 1)
    }

    /** [tag]'s log fetch shows the other branch (Bob's leave at the fork's position) instead of the owner's. */
    private fun World.showOtherBranch(tag: String, race: Race) {
        proxy.serveLog(tag, race.vault) { genuine -> genuine.filter { Frames.seq(it) < race.forkSeq } + race.leave }[1].remove()
    }

    /**
     * A fork served with a pretended restore, in one answer, to a device built to take what the server holds: Carol's
     * device has verified the owner's branch; then one jumped answer shows her Bob's head. The full list is taken, there
     * is no stop, and the vault freezes: a write is refused.
     */
    @Test fun aRestoreThatAlsoServesAForkFreezesTheVault() = world {
        operator()
        val ah = member("alice")
        val bh = member("bob")
        val ch = member("carol")
        val race = forkRace(ah, bh, listOf(ch))
        val v = race.vault
        val a = account(ah)
        val phone = phoneOf(ch, take)
        phone.synced()
        assertNull(a.putItem(v, doc("before the fork")).second)
        phone.synced()
        assertEquals(race.forkSeq, assertIs<VaultLogStatus.Verified>(phone.s.logs.status(v)).state.headSeq, "the owner's branch verified")

        showOtherBranch("carol", race)
        var to: Long? = null
        proxy.on(WireRoute.SYNC, "carol", name = "restore+fork@carol") { x ->
            val real = x.forward()
            if (!real.ok) return@on real
            var r = real.revPlus(jump)
            val rev = assertNotNull(r.json).getValue("rev").jsonPrimitive.long
            r = r.lastJump(JsonPrimitive(to ?: rev.also { to = it }))
            withHead(r, x.fullSyncPage(), v, Frames.head(race.leave))
        }
        val mark = proxy.mark()
        phone.sync()
        val pulls = proxy.requests(WireRoute.SYNC, "carol", mark).map { it.queryParam("since") }
        assertEquals("0", pulls.last(), "the full list was asked for")
        assertFalse(phone.items.halted, "no stop")
        assertIs<VaultLogStatus.Frozen>(phone.s.logs.status(v), "the fork freezes the vault: ${phone.s.logs.status(v)}")
        val refused = assertIs<ItemResult.Failed>(phone.put(v, "into a frozen vault"), "no write")
        assertEquals(READ_ONLY, AccountSession.code(refused.why))
    }

    /**
     * In the same race, a device built with the default (Dave's) meets the same forked head in an ordinary answer (no
     * jump) and freezes too; its recorded frozen state is compared with that of the device that took the restore
     * (Carol's), field by field.
     */
    @Test fun aDefaultDeviceFreezesOnTheSameForkInAnOrdinaryAnswerAsTheTakingDeviceDoes() = world {
        operator()
        val ah = member("alice")
        val bh = member("bob")
        val ch = member("carol")
        val dh = member("dave")
        val race = forkRace(ah, bh, listOf(ch, dh))
        val v = race.vault
        val a = account(ah)
        val carol = phoneOf(ch, take)
        val dave = phoneOf(dh, null)
        for (p in listOf(carol, dave)) p.synced()
        assertNull(a.putItem(v, doc("before the fork")).second)
        for (p in listOf(carol, dave)) {
            p.synced()
            assertEquals(race.forkSeq, assertIs<VaultLogStatus.Verified>(p.s.logs.status(v)).state.headSeq, "the owner's branch verified")
        }

        showOtherBranch("carol", race)
        showOtherBranch("dave", race)
        var to: Long? = null
        proxy.on(WireRoute.SYNC, "carol", name = "restore+fork@carol") { x ->
            val real = x.forward()
            if (!real.ok) return@on real
            var r = real.revPlus(jump)
            val rev = assertNotNull(r.json).getValue("rev").jsonPrimitive.long
            r = r.lastJump(JsonPrimitive(to ?: rev.also { to = it }))
            withHead(r, x.fullSyncPage(), v, Frames.head(race.leave))
        }
        proxy.on(WireRoute.SYNC, "dave", name = "fork@dave") { x ->
            val real = x.forward()
            if (!real.ok) return@on real
            withHead(real, x.fullSyncPage(), v, Frames.head(race.leave))
        }
        val mark = proxy.mark()
        carol.sync()
        dave.sync()
        assertEquals("0", proxy.requests(WireRoute.SYNC, "carol", mark).map { it.queryParam("since") }.last(), "Carol's device took the restore's road")
        assertFalse(proxy.requests(WireRoute.SYNC, "dave", mark).any { it.queryParam("since") == "0" }, "Dave's answer was an ordinary one")
        assertFalse(carol.items.halted || dave.items.halted, "neither stopped")
        val c = assertIs<VaultLogStatus.Frozen>(carol.s.logs.status(v), "Carol's vault: ${carol.s.logs.status(v)}")
        val d = assertIs<VaultLogStatus.Frozen>(dave.s.logs.status(v), "Dave's vault: ${dave.s.logs.status(v)}")
        for (p in listOf(carol, dave)) assertEquals(READ_ONLY, AccountSession.code(assertIs<ItemResult.Failed>(p.put(v, "into a frozen vault")).why))

        // The two records of the freeze, field by field.
        assertEquals(d.vaultId, c.vaultId, "vaultId")
        assertEquals(d.seq, c.seq, "seq (the fork's position)")
        assertEquals(d.state.vaultId, c.state.vaultId, "state.vaultId")
        assertEquals(d.state.headSeq, c.state.headSeq, "state.headSeq")
        assertEquals(d.state.headHash, c.state.headHash, "state.headHash")
        assertEquals(d.state.headAt, c.state.headAt, "state.headAt")
        assertEquals(d.state.genesisHash, c.state.genesisHash, "state.genesisHash")
        assertEquals(d.state.owner, c.state.owner, "state.owner")
        assertEquals(d.state.ownerKey, c.state.ownerKey, "state.ownerKey")
        assertEquals(d.state.vkCommit, c.state.vkCommit, "state.vkCommit")
        assertEquals(d.state.members, c.state.members, "state.members")
        assertEquals(d.state.pending, c.state.pending, "state.pending")
        assertEquals(d.state.deletedId, c.state.deletedId, "state.deletedId")
        // What both record: the fork's position, and the state verified up to the entry before it (the last entry both
        // branches share), not the owner's entry at the fork that both devices had verified before.
        assertEquals(race.forkSeq, c.seq)
        assertEquals(race.forkSeq - 1, c.state.headSeq)
    }
}
