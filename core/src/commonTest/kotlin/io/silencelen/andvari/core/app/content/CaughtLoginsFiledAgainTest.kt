package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AttachmentRules
import io.silencelen.andvari.core.app.InMemoryBlobs
import io.silencelen.andvari.core.app.InMemoryFillSnapshots
import io.silencelen.andvari.core.app.SaveKeyPublication
import io.silencelen.andvari.core.app.SaveQueue
import io.silencelen.andvari.core.app.SaveQueueStore
import io.silencelen.andvari.core.app.SaveQueued
import io.silencelen.andvari.core.client.OriginCanon
import io.silencelen.andvari.core.client.items.CopyDeletion
import io.silencelen.andvari.core.client.items.ItemRig
import io.silencelen.andvari.core.client.onboard.OpenedAccount
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.trust.GenesisFieldsRig
import io.silencelen.andvari.core.trust.VerifiedGenesis
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A caught login of another account that has no time outside its seal is filed again by a read: added under a new
 * id with the read's time, then the old one removed. Where that removal fails, two entries hold the same seal. They
 * are one login: an entry without a time is not filed again where an entry of the same account with the same seal
 * already has a time (it is only removed), so copies cannot grow; and the account's own read offers it once and
 * removes both. The age is compared in a form that cannot overflow, and an outside time below zero counts as long
 * past. Every case is bounded.
 */
class CaughtLoginsFiledAgainTest {
    /** The in-memory queue, with a remove that can fail (a cut after the add) and an add that can be refused. */
    private class FaultyQueue : SaveQueueStore {
        var key: ByteArray? = null
        val map = LinkedHashMap<String, ByteArray>()
        var failRemoveOf: String? = null
        var removeFailsLeft = 0
        var refuseAdds = false
        var adds = 0
        override fun publication(): ByteArray? = key
        override fun publish(bytes: ByteArray?) { key = bytes }
        override fun entries(): Map<String, ByteArray> = LinkedHashMap(map)
        override fun add(id: String, bytes: ByteArray): Boolean {
            adds++
            if (refuseAdds || id in map) return false
            map[id] = bytes
            return true
        }
        override fun remove(id: String) {
            if (id == failRemoveOf && removeFailsLeft > 0) {
                removeFailsLeft--
                return
            }
            map.remove(id)
        }
        override fun clear() { key = null; map.clear() }
    }

    private var queue = FaultyQueue()
    private val day = 24L * 60 * 60 * 1000
    private val a = "https://vault.example.com"
    private val b = "https://other.example"
    private val otherUser = "eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee"
    private val json = Json { encodeDefaults = true }

    private fun bounded(body: suspend () -> Unit) = runBlocking { withTimeout(60_000) { body() } }

    private fun unlock(r: ItemRig): OpenedAccount {
        val seed = ByteArray(32) { 4 }
        val identity = r.crypto.boxKeypairFromSeed(seed)
        val genesis = VerifiedGenesis(GenesisFieldsRig.of(r.userId, Bytes.toB64(identity.publicKey), "instance", r.personal, 0), "00".repeat(32))
        return OpenedAccount(r.userId, ByteArray(32) { 1 }, identity, r.crypto.signKeypairFromSeed(seed), genesis, r.personal, ByteArray(32) { 7 })
    }

    private class TestHost(val r: ItemRig, val at: String) : ContentHost {
        override fun wallMs(): Long = r.now
        override fun attachmentLimits() = AttachmentRules.limits(null, null)
        override fun origin(): String = at
        override fun userId(): String = r.userId
        override fun accountId(): String = "0123456789abcdef0123456789abcdef"
        override fun backupKdfParams(): KdfParams? = null
        override fun offlineCacheAllowed(): Boolean = true
    }

    private fun content(r: ItemRig, account: OpenedAccount, at: String): EngineVaultContent {
        r.server.echo = true
        return EngineVaultContent(r.engine, r.crypto, TestHost(r, at), ContentKeeping(account, InMemoryFillSnapshots(), InMemoryFillSnapshots(), InMemoryBlobs(), InMemoryFillSnapshots(), queue))
    }

    private fun rig(): Pair<ItemRig, OpenedAccount> {
        queue = FaultyQueue()
        val r = ItemRig()
        val account = unlock(r)
        runBlocking { content(r, account, a).syncQuietly() }
        return r to account
    }

    private fun publishAt(r: ItemRig, origin: String) {
        val pub = r.crypto.boxKeypairFromSeed(ByteArray(32) { 4 }).publicKey
        val key = SaveKeyPublication(origin = OriginCanon.canonicalOrigin(origin), userId = r.userId, identityPub = Bytes.toB64(pub))
        queue.publish(json.encodeToString(SaveKeyPublication.serializer(), key).encodeToByteArray())
    }

    private fun caught(r: ItemRig, origin: String, site: String, user: String): String {
        publishAt(r, origin)
        val before = queue.map.keys.toSet()
        assertEquals(SaveQueued.QUEUED, SaveQueue.enqueue(queue, r.crypto, site, user, "pw-$user", r.now, "safari"))
        return (queue.map.keys - before).single()
    }

    private fun foreign(id: String, origin: String, userId: String, at: Long?) {
        queue.map[id] = QueueEntries.encode(QueueEntry(origin = OriginCanon.canonicalOrigin(origin), userId = userId, sealed = "AAAA", caughtAtMs = at))
    }

    /**
     * Entry [id]'s outside written raw with [lit] as the JSON literal of its time (no key at all when null). Raw
     * outsides here are of the queue's current form, `v` 2; an entry of another `v` is kept unread, never removed.
     */
    private fun rawTime(id: String, lit: String?) {
        val e = assertNotNull(QueueEntries.decode(assertNotNull(queue.map[id])))
        val t = if (lit == null) "" else ""","caughtAtMs":$lit"""
        queue.map[id] = """{"v":2,"origin":"${e.origin}","userId":"${e.userId}","sealed":"${e.sealed}"$t}""".encodeToByteArray()
    }

    private fun of(origin: String, userId: String): List<QueueEntry> =
        queue.map.values.mapNotNull { QueueEntries.decode(it) }.filter { it.origin == OriginCanon.canonicalOrigin(origin) && it.userId == userId }

    private fun hosts(c: EngineVaultContent): List<String> = c.state.appliedSaves.map { it.host } + c.state.pendingSaves.map { it.host }

    private suspend fun read(r: ItemRig, account: OpenedAccount, at: String): EngineVaultContent {
        val c = content(r, account, at)
        assertEquals(ActionResult.Ok, c.readSaveQueue(), "the read never fails")
        return c
    }

    /** An entry of the current form written before entries had a time. */
    private val legacy get() = """{"v":2,"origin":"$a","userId":"$otherUser","sealed":"AAAA"}""".encodeToByteArray()

    // --- Filed again: copies cannot grow ---

    @Test
    fun aRemoveThatFailsAtEveryReadMakesNoMoreCopies() = bounded {
        val (r, account) = rig()
        queue.map["legacy"] = legacy
        queue.failRemoveOf = "legacy"
        queue.removeFailsLeft = Int.MAX_VALUE
        val counts = ArrayList<Int>()
        repeat(3) {
            r.now += 1
            read(r, account, a)
            counts += of(a, otherUser).size
        }
        queue.removeFailsLeft = 0
        r.now += 1
        read(r, account, a)
        val left = of(a, otherUser)
        assertEquals("counts=[2, 2, 2] after=1 timed=true", "counts=$counts after=${left.size} timed=${left.singleOrNull()?.caughtAtMs != null}")
    }

    @Test
    fun aCutOnceAfterTheAddLeavesOneCopyAtTheNextRead() = bounded {
        val (r, account) = rig()
        val n = r.now
        val id = caught(r, b, "https://shop.test/login", "ana")
        rawTime(id, null)
        queue.failRemoveOf = id
        queue.removeFailsLeft = 1
        val counts = ArrayList<Int>()
        repeat(3) {
            r.now = n + 1 + it
            read(r, account, a)
            counts += of(b, r.userId).size
        }
        val there = read(r, account, b)
        assertEquals("counts=[2, 1, 1] hosts=[shop.test] items=1 left=0", "counts=$counts hosts=${hosts(there)} items=${there.state.items.size} left=${of(b, r.userId).size}")
    }

    @Test
    fun twoEntriesWithoutATimeOfOneSealAreFiledOnce() = bounded {
        val (r, account) = rig()
        queue.map["legacy-1"] = legacy
        queue.map["legacy-2"] = legacy
        read(r, account, a)
        val left = of(a, otherUser)
        assertEquals("1/true", "${left.size}/${left.all { it.caughtAtMs == r.now }}")
    }

    @Test
    fun anEntryWithoutATimeBesideATimedOneOfAnotherAccountIsFiledAgain() = bounded {
        val (r, account) = rig()
        queue.map["legacy"] = legacy
        // The same seal under another account's outside is not this account's copy: the entry is filed as before.
        queue.map["elsewhere"] = QueueEntries.encode(QueueEntry(origin = OriginCanon.canonicalOrigin(b), userId = otherUser, sealed = "AAAA", caughtAtMs = r.now))
        read(r, account, a)
        val here = of(a, otherUser)
        assertEquals("gone=true filed=1/true elsewhere=true", "gone=${"legacy" !in queue.map} filed=${here.size}/${here.all { it.caughtAtMs == r.now }} elsewhere=${"elsewhere" in queue.map}")
    }

    // --- The cut, then the entry's own account reads ---

    @Test
    fun aCutOnceThenTheOwnAccountReadsOffersTheLoginOnce() = bounded {
        val (r, account) = rig()
        val n = r.now
        val id = caught(r, b, "https://shop.test/login", "ana")
        rawTime(id, null)
        queue.failRemoveOf = id
        queue.removeFailsLeft = 1
        r.now = n + 1
        read(r, account, a)
        val copies = of(b, r.userId).size
        r.now = n + 2
        val there = read(r, account, b)
        assertEquals("copies=2 hosts=[shop.test] items=1 left=0", "copies=$copies hosts=${hosts(there)} items=${there.state.items.size} left=${queue.map.size}")
    }

    @Test
    fun twoOwnEntriesOfOneSealNeitherWithATimeAreOneLogin() = bounded {
        val (r, account) = rig()
        val id = caught(r, a, "https://shop.test/login", "ana")
        rawTime(id, null)
        queue.map["s-" + "0".repeat(32)] = queue.map.getValue(id)
        r.now += 1
        val c = read(r, account, a)
        assertEquals("hosts=[shop.test] items=1 left=0", "hosts=${hosts(c)} items=${c.state.items.size} left=${queue.map.size}")
    }

    @Test
    fun twoOwnEntriesOfOneSealBothWithTimesAreOneLogin() = bounded {
        val (r, account) = rig()
        val id = caught(r, a, "https://shop.test/login", "ana")
        queue.map["s-" + "0".repeat(32)] = queue.map.getValue(id)
        r.now += 1
        val c = read(r, account, a)
        assertEquals("hosts=[shop.test] items=1 left=0", "hosts=${hosts(c)} items=${c.state.items.size} left=${queue.map.size}")
    }

    @Test
    fun twoCatchesOfOneLoginStayTwo() = bounded {
        val (r, account) = rig()
        caught(r, a, "https://shop.test/login", "ana")
        caught(r, a, "https://shop.test/login", "ana")
        val seals = of(a, r.userId).map { it.sealed }
        assertEquals(2, seals.size)
        assertNotEquals(seals[0], seals[1], "two catches hold two seals")
        r.now += 1
        val c = read(r, account, a)
        assertEquals(listOf("shop.test", "shop.test"), hosts(c), "each catch is offered")
    }

    // --- The age at the ends of the numbers ---

    @Test
    fun anOutsideTimeOfTheSmallestNumberGoes() = bounded {
        val (r, account) = rig()
        foreign("min", a, otherUser, Long.MIN_VALUE)
        read(r, account, a)
        r.now += 365 * day
        read(r, account, a)
        assertEquals(emptySet(), queue.map.keys, "an entry of the smallest time goes")
    }

    @Test
    fun anOutsideTimeOfTheSmallestNumberMinusOneOrZeroGoesAtTheRead() = bounded {
        val (r, account) = rig()
        foreign("min", a, otherUser, Long.MIN_VALUE)
        foreign("minusOne", a, otherUser, -1)
        foreign("zero", a, otherUser, 0)
        foreign("young", a, otherUser, r.now - day)
        read(r, account, a)
        assertEquals(setOf("young"), queue.map.keys)
    }

    @Test
    fun anOutsideTimeBelowZeroGoesWhateverTheClock() = bounded {
        val (r, _) = rig()
        for (now in listOf(Long.MIN_VALUE, -1L, 0L, 1L, r.now, Long.MAX_VALUE)) {
            for (at in listOf(Long.MIN_VALUE, Long.MIN_VALUE + 1, -1L)) {
                queue.map.clear()
                foreign("x", a, otherUser, at)
                SaveQueue.ageOthers(queue, r.crypto, queue.entries(), a, r.userId, now)
                assertTrue("x" !in queue.map, "now=$now at=$at")
            }
        }
    }

    @Test
    fun theAgeAtTheEndsOfTheClock() = bounded {
        val (r, _) = rig()
        val n = r.now
        val table = listOf(
            Triple(0L, n, false), Triple(-1000L, n, false), Triple(Long.MIN_VALUE, Long.MAX_VALUE, false),
            Triple(Long.MIN_VALUE, Long.MIN_VALUE, true), Triple(n, n + day, false), Triple(-5L, Long.MIN_VALUE, true),
            Triple(Long.MAX_VALUE, Long.MIN_VALUE, true), Triple(n, Long.MIN_VALUE, true), Triple(Long.MAX_VALUE, 0L, true),
            Triple(Long.MAX_VALUE, Long.MAX_VALUE, false), Triple(Long.MAX_VALUE, Long.MAX_VALUE - SaveQueue.MAX_AGE_MS, true),
            Triple(Long.MAX_VALUE, Long.MAX_VALUE - SaveQueue.MAX_AGE_MS + 1, false), Triple(SaveQueue.MAX_AGE_MS, 0L, true),
            Triple(SaveQueue.MAX_AGE_MS - 1, 0L, false), Triple(-1L, 0L, false), Triple(Long.MIN_VALUE, n, false),
            Triple(Long.MIN_VALUE, 0L, false),
        )
        val got = table.map { (now, at, _) ->
            queue.map.clear()
            foreign("x", a, otherUser, at)
            SaveQueue.ageOthers(queue, r.crypto, queue.entries(), a, r.userId, now)
            "x" !in queue.map
        }
        assertEquals(table.map { it.third }, got, "removed per row (now, at)")
    }

    @Test
    fun anotherAccountsEntryAroundThirtyDays() = bounded {
        val (r, account) = rig()
        val n = r.now
        foreign("d29", a, otherUser, n - 29 * day)
        foreign("d30less1", a, otherUser, n - 30 * day + 1)
        foreign("d30", a, otherUser, n - 30 * day)
        foreign("zero", a, otherUser, 0)
        foreign("neg", a, otherUser, -1)
        foreign("max", a, otherUser, Long.MAX_VALUE)
        foreign("future", a, otherUser, n + 1)
        read(r, account, a)
        assertEquals(setOf("d29", "d30less1", "max", "future"), queue.map.keys)
    }

    @Test
    fun aClockSetBackAYearAndForwardAgain() = bounded {
        val (r, account) = rig()
        val n = r.now
        val id = caught(r, b, "https://shop.test/login", "ana")
        queue.map["legacy"] = legacy
        r.now = n - 365 * day
        read(r, account, a)
        val back = "${id in queue.map}/${of(a, otherUser).size}"
        r.now = n + 29 * day
        read(r, account, a)
        val forward29 = "${id in queue.map}/${of(a, otherUser).size}"
        r.now = n + 30 * day
        read(r, account, a)
        val forward30 = "${id in queue.map}"
        assertEquals("back=true/1 fwd29=true/0 fwd30=false", "back=$back fwd29=$forward29 fwd30=$forward30")
    }

    // --- Own entries are judged by the time inside their seal ---

    @Test
    fun anOwnEntryIsOpenedWhateverItsOutsideTime() = bounded {
        val failures = ArrayList<String>()
        val lits = listOf("OLD31", null, "FUTURE", "\"soon\"", "-1", "${Long.MAX_VALUE}", "${Long.MIN_VALUE}", "1e3", "1E3", "1.0", "1.5", "9223372036854775808", "-0", "true", "null", "[]", "{}", "0.0", "1e30", "-1e3")
        for (lit in lits) {
            val (r, account) = rig()
            val t0 = r.now
            val id = caught(r, a, "https://shop.test/login", "ana")
            val l = when (lit) { "OLD31" -> "${t0 - 31 * day}"; "FUTURE" -> "${t0 + 100 * day}"; else -> lit }
            rawTime(id, l)
            if (QueueEntries.decode(queue.map[id]!!) == null) failures += "decode null for $lit"
            r.now = t0 + 1
            val c = read(r, account, a)
            if (hosts(c) != listOf("shop.test") || c.state.noticeKind == ContentNoticeKind.RECORDS) failures += "lit=$lit hosts=${hosts(c)} notice=${c.state.noticeKind}"
        }
        assertEquals(emptyList(), failures)
    }

    @Test
    fun theSameIdAtAnotherServerIsAnotherAccount() = bounded {
        val (r, account) = rig()
        val t0 = r.now
        val id = caught(r, b, "https://shop.test/login", "ana")
        rawTime(id, "${t0 - 31 * day}")
        r.now = t0 + 1
        read(r, account, a)
        val gone = id !in queue.map
        val there = read(r, account, b)
        assertEquals("gone=true hostsAtB=[]", "gone=$gone hostsAtB=${hosts(there)}")
    }

    // --- Filing again, as before ---

    @Test
    fun aStoreThatRefusesTheAddKeepsTheEntryAsItWas() = bounded {
        val (r, account) = rig()
        val raw = legacy
        queue.map["legacy"] = raw
        queue.refuseAdds = true
        queue.adds = 0
        read(r, account, a)
        read(r, account, a)
        val same = queue.map["legacy"]?.contentEquals(raw) == true
        val adds = queue.adds
        queue.refuseAdds = false
        read(r, account, a)
        val after = of(a, otherUser).map { it.caughtAtMs }
        assertEquals("same=true adds=6 after=[${r.now}]", "same=$same adds=$adds after=$after")
    }

    @Test
    fun anEntryWithoutATimeNearTheByteBoundStaysAsItIs() = bounded {
        val (r, account) = rig()
        val head = """{"v":2,"origin":"$a","userId":"$otherUser","sealed":""""
        val k = SaveQueue.MAX_ENTRY_BYTES - 5 - head.length - 2
        val raw = (head + "A".repeat(k) + "\"}").encodeToByteArray()
        assertEquals(SaveQueue.MAX_ENTRY_BYTES - 5, raw.size)
        queue.map["big"] = raw
        val n = r.now
        val seen = ArrayList<String>()
        for (d in listOf(0L, 31L, 365L)) {
            r.now = n + d * day
            read(r, account, a)
            seen += "${queue.map["big"]?.contentEquals(raw) == true}/${queue.map.size}"
        }
        assertEquals(listOf("true/1", "true/1", "true/1"), seen, "unchanged at 0, 31 and 365 days")
    }

    @Test
    fun anOwnEntryOfAnotherFormIsKeptUnreadAtEveryRead() = bounded {
        val (r, account) = rig()
        val here = OriginCanon.canonicalOrigin(a)
        val older = """{"v":1,"origin":"$here","userId":"${r.userId}","sealed":"AAAA"}""".encodeToByteArray()
        val newer = """{"v":3,"origin":"$here","userId":"${r.userId}","sealed":"AAAA"}""".encodeToByteArray()
        queue.map["older"] = older
        queue.map["newer"] = newer
        val n = r.now
        val seen = ArrayList<String>()
        for (d in listOf(0L, 31L, 365L)) {
            r.now = n + d * day
            val c = read(r, account, a)
            seen += "${queue.map["older"]?.contentEquals(older) == true}/${queue.map["newer"]?.contentEquals(newer) == true}/${queue.map.size}/${hosts(c)}"
        }
        assertEquals(listOf("true/true/2/[]", "true/true/2/[]", "true/true/2/[]"), seen, "kept byte for byte, never offered, at 0, 31 and 365 days")
    }

    @Test
    fun theLimitAndDamagedOutsides() = bounded {
        val (r, account) = rig()
        // Damaged outsides: no JSON, the current form `v` 2 naming no account, and a `v` that is no whole number (an
        // entry whose `v` is another whole number is another form's, kept unread: see the case above).
        repeat(100) { queue.map["bad-$it"] = (if (it % 2 == 0) "garbage" else """{"v":2,"origin":"$a","sealed":"AAAA"}""").encodeToByteArray() }
        repeat(20) { queue.map["v2-$it"] = """{"v":2.5,"origin":"${OriginCanon.canonicalOrigin(a)}","userId":"${r.userId}","sealed":"AAAA"}""".encodeToByteArray() }
        repeat(SaveQueue.MAX_ENTRIES) { foreign("other-$it", a, otherUser, r.now) }
        repeat(SaveQueue.MAX_ENTRIES) { foreign("elsewhere-$it", b, r.userId, r.now) }
        publishAt(r, a)
        val q = (1..SaveQueue.MAX_ENTRIES + 1).map { SaveQueue.enqueue(queue, r.crypto, "https://shop$it.test", "me", "pw", r.now, "safari") }
        val refused = q.count { it == SaveQueued.REFUSED }
        val lastRefused = q.last() == SaveQueued.REFUSED
        val c = read(r, account, a)
        val damagedLeft = queue.map.keys.count { it.startsWith("bad-") || it.startsWith("v2-") }
        assertEquals("refused=1 last=true damagedLeft=0 notice=RECORDS others=100", "refused=$refused last=$lastRefused damagedLeft=$damagedLeft notice=${c.state.noticeKind} others=${of(a, otherUser).size + of(b, r.userId).size}")
    }

    @Test
    fun anOwnEntryFiledAgainAtAMoveIsCarriedWithItsTime() = bounded {
        val (r, account) = rig()
        val n = r.now
        val id = caught(r, a, "https://shop.test/login", "ana")
        rawTime(id, null)
        val moved = "https://new.example.com"
        r.now = n + 1
        read(r, account, moved)
        val filed = id !in queue.map && of(a, r.userId).single().caughtAtMs == n + 1
        val carried = ContentStores(r.crypto, null, queue).carry(a, moved, r.userId)
        val time = of(moved, r.userId).singleOrNull()?.caughtAtMs
        r.now = n + 2
        val c = read(r, account, moved)
        assertEquals("filed=true carried=true time=${n + 1} hosts=[shop.test]", "filed=$filed carried=$carried time=$time hosts=${hosts(c)}")
    }

    @Test
    fun theAccountsEndFindsBothCopiesOfACut() = bounded {
        val (r, account) = rig()
        queue.map["legacy"] = legacy
        queue.failRemoveOf = "legacy"
        queue.removeFailsLeft = 1
        read(r, account, a)
        val before = of(a, otherUser).size
        ContentStores(r.crypto, null, queue).drop(a, otherUser, CopyDeletion.ACCOUNT_DELETED, CaughtLoginsGo.THE_ACCOUNTS)
        assertEquals("before=2 after=0", "before=$before after=${of(a, otherUser).size}")
    }
}
