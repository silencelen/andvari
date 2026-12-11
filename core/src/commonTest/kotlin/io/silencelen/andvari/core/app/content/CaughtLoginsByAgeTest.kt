package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AttachmentRules
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.InMemoryBlobs
import io.silencelen.andvari.core.app.InMemoryFillSnapshots
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.SaveKeyPublication
import io.silencelen.andvari.core.app.SaveQueue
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
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The logins caught while the vault is locked wait in one queue for every account on the device, each sealed to its
 * account. An end of one account takes only that account's entries, so an entry of an
 * account nobody signs in to again must go by age: its outside carries the time it was caught, and a read of the queue
 * by any account removes the other accounts' entries 30 days after that time, unopened. An entry written before
 * entries carried a time is given the time of the first read that finds it. The account's own entries are judged by
 * the time inside their seal, as before. The limit of 50 counts each account's own entries only.
 */
class CaughtLoginsByAgeTest {
    private val queue = InMemorySaveQueue()
    private val day = 24L * 60 * 60 * 1000
    private val a = "https://vault.example.com"
    private val b = "https://other.example"
    private val otherUser = "eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee"
    private val json = Json { encodeDefaults = true }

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

    /** The account of the rig, unlocked at [at]: the account in use. The same id at another server is another account. */
    private fun content(r: ItemRig, account: OpenedAccount, at: String): EngineVaultContent {
        r.server.echo = true
        return EngineVaultContent(r.engine, r.crypto, TestHost(r, at), ContentKeeping(account, InMemoryFillSnapshots(), InMemoryFillSnapshots(), InMemoryBlobs(), InMemoryFillSnapshots(), queue))
    }

    private fun rig(): Pair<ItemRig, OpenedAccount> {
        val r = ItemRig()
        val account = unlock(r)
        runBlocking { content(r, account, a).syncQuietly() }
        return r to account
    }

    /** The key the extensions seal to, as the app publishes it for the rig's account at [origin]. */
    private fun publishAt(r: ItemRig, origin: String) {
        val pub = r.crypto.boxKeypairFromSeed(ByteArray(32) { 4 }).publicKey
        val key = SaveKeyPublication(origin = OriginCanon.canonicalOrigin(origin), userId = r.userId, identityPub = Bytes.toB64(pub))
        queue.publish(json.encodeToString(SaveKeyPublication.serializer(), key).encodeToByteArray())
    }

    /** A login caught for the rig's account at [origin] now ([ItemRig.now]): its id in the queue. */
    private fun caught(r: ItemRig, origin: String, site: String, user: String): String {
        publishAt(r, origin)
        val before = queue.map.keys.toSet()
        assertEquals(SaveQueued.QUEUED, SaveQueue.enqueue(queue, r.crypto, site, user, "pw-$user", r.now, "safari"))
        return (queue.map.keys - before).single()
    }

    /** An entry filed for [userId] at [origin] whose seal this account never opens, with [at] outside (none when null). */
    private fun foreign(id: String, origin: String, userId: String, at: Long?) {
        queue.map[id] = QueueEntries.encode(QueueEntry(origin = OriginCanon.canonicalOrigin(origin), userId = userId, sealed = "AAAA", caughtAtMs = at))
    }

    /** Entry [id]'s outside written again with [at] as its time, its seal as it was. */
    private fun outsideTime(id: String, at: Long?) {
        val e = assertNotNull(QueueEntries.decode(assertNotNull(queue.map[id])))
        queue.map[id] = QueueEntries.encode(QueueEntry(origin = e.origin, userId = e.userId, sealed = e.sealed, carriedFrom = e.carriedFrom, caughtAtMs = at))
    }

    /** The entries filed for [userId] at [origin]. */
    private fun of(origin: String, userId: String): List<QueueEntry> =
        queue.map.values.mapNotNull { QueueEntries.decode(it) }.filter { it.origin == OriginCanon.canonicalOrigin(origin) && it.userId == userId }

    private fun hosts(c: EngineVaultContent): List<String> = c.state.appliedSaves.map { it.host } + c.state.pendingSaves.map { it.host }

    private fun read(r: ItemRig, account: OpenedAccount, at: String): EngineVaultContent {
        val c = content(r, account, at)
        assertEquals(ActionResult.Ok, runBlocking { c.readSaveQueue() }, "the read of the account in use never fails")
        return c
    }

    /** Attack 1: another account's entry of 31 days goes at a read of the account in use, unopened; one of 29 days stays and its own account opens it later. */
    @Test
    fun anotherAccountsEntryOf31DaysGoesUnopened_oneOf29DaysStaysAndItsAccountOpensItLater() {
        val (r, account) = rig()
        val t0 = r.now
        val old = caught(r, b, "https://shop.test/login", "ana")
        foreign("other-old", a, otherUser, t0)
        r.now = t0 + 2 * day
        val young = caught(r, b, "https://bank.test/login", "bo")
        foreign("other-young", a, otherUser, t0 + 2 * day)

        r.now = t0 + 31 * day
        val here = read(r, account, a)
        assertFalse(old in queue.map, "the same id at another server: its entry of 31 days goes")
        assertFalse("other-old" in queue.map, "another id: its entry of 31 days goes")
        assertTrue(young in queue.map, "29 days: it stays")
        assertTrue("other-young" in queue.map, "29 days: it stays")
        assertNotEquals(ContentNoticeKind.RECORDS, here.state.noticeKind, "another account's entries are not counted here")
        assertEquals(emptyList(), hosts(here), "nothing of another account is opened")

        r.now = t0 + 31 * day + 1
        val there = read(r, account, b)
        assertEquals(listOf("bank.test"), hosts(there), "its own account opens the one that stayed")
    }

    /** Attack 2: an entry of the old form stays at the first read, has that read's time afterwards, its seal byte for byte, and goes 30 days after that read. */
    @Test
    fun anEntryWithoutATimeIsGivenTheFirstReadsTime_andGoes30DaysAfterThatRead() {
        val (r, account) = rig()
        val t0 = r.now
        val id = caught(r, b, "https://shop.test/login", "ana")
        val sealed = assertNotNull(QueueEntries.decode(assertNotNull(queue.map[id]))).sealed
        val origin = OriginCanon.canonicalOrigin(b)
        // Written raw in the queue's current form, `v` 2, without a time.
        queue.map[id] = """{"v":2,"origin":"$origin","userId":"${r.userId}","sealed":"$sealed"}""".encodeToByteArray()

        val first = t0 + 20 * day
        r.now = first
        read(r, account, a)
        val stamped = of(b, r.userId).single()
        assertEquals(first, stamped.caughtAtMs, "it has the time of the first read that found it")
        assertEquals(sealed, stamped.sealed, "its seal is byte for byte what it was")
        assertEquals(1, queue.map.size, "it is filed again, not doubled")

        r.now = first + 30 * day - 1
        read(r, account, a)
        assertEquals(first, of(b, r.userId).single().caughtAtMs, "a later read keeps the first read's time")
        r.now = first + 30 * day
        read(r, account, a)
        assertEquals(emptyList(), of(b, r.userId), "30 days after the first read that found it, it goes")
    }

    /** Attack 3, first half: the account's own old entry goes by its sealed time, though its outside is made young. */
    @Test
    fun theAccountsOwnOldEntryGoesByItsSealedTime_thoughItsOutsideIsMadeYoung() {
        val (r, account) = rig()
        val t0 = r.now
        val id = caught(r, a, "https://shop.test/login", "ana")
        r.now = t0 + 31 * day
        outsideTime(id, r.now)
        val c = read(r, account, a)
        assertFalse(id in queue.map, "removed by the time inside its seal, as before")
        assertEquals(ContentNoticeKind.RECORDS, c.state.noticeKind, "and said, as before")
        assertEquals(emptyList(), hosts(c))
    }

    /** The shared code's key of that name. */
    private fun key(name: String) = CopyKey.entries.single { it.name == name }

    /** The account's own entry of 31 days goes, and the notice says that it waited 30 days unsaved, not that it could not be read. */
    @Test
    fun theAccountsOwnEntryOf31DaysIsSaidToBeTooOld_notUnreadable() {
        val (r, account) = rig()
        val t0 = r.now
        val id = caught(r, a, "https://shop.test/login", "ana")
        r.now = t0 + 31 * day
        val c = read(r, account, a)
        assertFalse(id in queue.map, "it goes")
        assertEquals(ContentNoticeKind.RECORDS, c.state.noticeKind)
        assertNotEquals(ContentSaves.savesUnreadable(1), c.state.notice, "not the line of a login that could not be read")
        assertEquals(key("CAPTURES_TOO_OLD_REMOVED_ONE").english, c.state.notice)
    }

    /** Removed for age and removed unread in one read: each is counted apart, and both lines are said. */
    @Test
    fun entriesTooOldAndOneUnreadable_areCountedApart_andBothLinesAreSaid() {
        val (r, account) = rig()
        val t0 = r.now
        val first = caught(r, a, "https://shop.test/login", "ana")
        val second = caught(r, a, "https://bank.test/login", "bo")
        queue.map["s-unreadable"] = QueueEntries.encode(
            QueueEntry(origin = OriginCanon.canonicalOrigin(a), userId = r.userId, sealed = Bytes.toB64(ByteArray(64) { it.toByte() }), caughtAtMs = t0),
        )
        r.now = t0 + 31 * day
        val c = read(r, account, a)
        assertEquals(emptyMap(), queue.map.filterKeys { it == first || it == second || it == "s-unreadable" }, "all three go")
        val notice = assertNotNull(c.state.notice)
        assertTrue(ContentSaves.savesUnreadable(1) in notice, "one could not be read: $notice")
        assertTrue(key("CAPTURES_TOO_OLD_REMOVED_MANY").english.replace("{0}", "2") in notice, "two waited too long: $notice")
        assertFalse(ContentSaves.savesUnreadable(3) in notice, "the old ones are not counted as unreadable: $notice")
    }

    /**
     * Attack 3, second half: the account's own young entry is opened and offered, though its outside is made old. The
     * outside is not sealed, so it never removes an entry its own account can open: anything that can write the queue
     * could otherwise take a login away before the person saw it.
     */
    @Test
    fun theAccountsOwnYoungEntryIsOpened_thoughItsOutsideIsMadeOld() {
        val (r, account) = rig()
        val t0 = r.now
        val id = caught(r, a, "https://shop.test/login", "ana")
        outsideTime(id, t0 - 40 * day)
        r.now = t0 + 1
        val c = read(r, account, a)
        assertEquals(listOf("shop.test"), hosts(c), "opened by its sealed time")
        assertNotEquals(ContentNoticeKind.RECORDS, c.state.noticeKind)
    }

    /** Attack 4: a clock set back removes nothing early; set 31 days ahead, the others' entries go, as the account's own do; an outside time in the future counts as now. */
    @Test
    fun theClock_setBackRemovesNothing_setAheadRemovesTheOthersAsTheOwn_aFutureTimeCountsAsNow() {
        val (r, account) = rig()
        val t0 = r.now
        foreign("other", a, otherUser, t0)
        foreign("elsewhere", b, r.userId, t0)
        foreign("future", a, otherUser, t0 + 100 * day)
        val own = caught(r, a, "https://shop.test/login", "ana")

        // Read by the same id at a third server: every entry here is another account's to it.
        val third = "https://third.example"
        r.now = t0 - 10 * day
        read(r, account, third)
        assertEquals(setOf("other", "elsewhere", "future", own), queue.map.keys, "a clock set back removes nothing")
        r.now = t0 + 29 * day
        read(r, account, third)
        assertEquals(setOf("other", "elsewhere", "future", own), queue.map.keys, "29 days: nothing goes")

        r.now = t0 + 31 * day
        val c = read(r, account, a)
        assertFalse("other" in queue.map, "31 days ahead: another id's entry goes")
        assertFalse("elsewhere" in queue.map, "31 days ahead: this id's entry at another server goes")
        assertFalse(own in queue.map, "as the account's own does, by its seal")
        assertEquals(ContentNoticeKind.RECORDS, c.state.noticeKind)
        assertTrue("future" in queue.map, "a time in the future counts as now")

        r.now = t0 + 129 * day
        read(r, account, a)
        assertTrue("future" in queue.map, "29 days after its time it stays")
        r.now = t0 + 130 * day
        read(r, account, a)
        assertFalse("future" in queue.map, "30 days after it, it goes")
    }

    /** Attack 5: fifty entries of other accounts refuse nothing caught for the account in use; its own fifty-first is refused, as before. */
    @Test
    fun fiftyEntriesOfOtherAccountsRefuseNothing_theAccountsOwnFiftyFirstIsRefused() {
        val (r, _) = rig()
        repeat(SaveQueue.MAX_ENTRIES) { foreign("other-$it", a, otherUser, r.now) }
        repeat(SaveQueue.MAX_ENTRIES) { foreign("elsewhere-$it", b, r.userId, r.now) }
        publishAt(r, a)
        repeat(SaveQueue.MAX_ENTRIES) {
            assertEquals(SaveQueued.QUEUED, SaveQueue.enqueue(queue, r.crypto, "https://shop$it.test", "me", "pw", r.now, "safari"), "own entry ${it + 1}")
        }
        assertEquals(SaveQueued.REFUSED, SaveQueue.enqueue(queue, r.crypto, "https://late.test", "me", "pw", r.now, "safari"), "the account's own fifty-first")
        assertEquals(3 * SaveQueue.MAX_ENTRIES, queue.map.size)
    }

    /** Attack 6: an entry filed again with a time is still found by its account's end; a followed move keeps the time. */
    @Test
    fun theDropByAccountFindsTheEntriesFiledAgain_andAMoveKeepsTheTime() {
        val (r, account) = rig()
        val t0 = r.now
        // Written raw in the queue's current form, `v` 2, without a time.
        queue.map["other"] = """{"v":2,"origin":"$a","userId":"$otherUser","sealed":"AAAA"}""".encodeToByteArray()
        queue.map["elsewhere"] = """{"v":2,"origin":"$b","userId":"${r.userId}","sealed":"AAAA"}""".encodeToByteArray()
        read(r, account, a)
        assertEquals(t0, of(a, otherUser).single().caughtAtMs)
        assertEquals(t0, of(b, r.userId).single().caughtAtMs)
        ContentStores(r.crypto, null, queue).drop(a, otherUser, CopyDeletion.ACCOUNT_DELETED, CaughtLoginsGo.THE_ACCOUNTS)
        assertEquals(emptyList(), of(a, otherUser), "the deleted account's entry, filed again, goes at its end")
        assertEquals(1, of(b, r.userId).size, "another account's stays")

        val id = caught(r, a, "https://shop.test/login", "ana")
        assertEquals(t0, assertNotNull(QueueEntries.decode(assertNotNull(queue.map[id]))).caughtAtMs, "a capture carries its time outside")
        val moved = "https://new.example.com"
        assertTrue(ContentStores(r.crypto, null, queue).carry(a, moved, r.userId))
        assertEquals(t0, of(moved, r.userId).single().caughtAtMs, "a move files it again with its time")
    }

    /**
     * Attack 8: a damaged outside. One that names no account can be opened by none: the read removes it and says so,
     * as before, and does not fail. A time that is no number is no time: another account's entry stays, is filed again
     * with the read's time and its seal, and goes 30 days later; the account's own is opened by its sealed time.
     */
    @Test
    fun aDamagedOutside_namesNoAccountOrATimeThatIsNoNumber() {
        val (r, account) = rig()
        val t0 = r.now
        // Damaged outsides of the queue's current form, `v` 2.
        queue.map["nobody"] = """{"v":2,"origin":"$a","sealed":"AAAA","caughtAtMs":$t0}""".encodeToByteArray()
        queue.map["soon"] = """{"v":2,"origin":"$a","userId":"$otherUser","sealed":"AAAA","caughtAtMs":"soon"}""".encodeToByteArray()
        val own = caught(r, a, "https://shop.test/login", "ana")
        val ownSealed = assertNotNull(QueueEntries.decode(assertNotNull(queue.map[own]))).sealed
        queue.map[own] = """{"v":2,"origin":"$a","userId":"${r.userId}","sealed":"$ownSealed","caughtAtMs":{"x":1}}""".encodeToByteArray()

        val c = read(r, account, a)
        assertFalse("nobody" in queue.map, "an entry that names no account is removed")
        assertEquals(ContentNoticeKind.RECORDS, c.state.noticeKind, "and said")
        assertEquals(listOf("shop.test"), hosts(c), "the account's own entry with a damaged time is opened by its seal")
        val soon = of(a, otherUser).single()
        assertEquals(t0, soon.caughtAtMs, "another account's entry with a time that is no number is given the read's time")
        assertEquals("AAAA", soon.sealed)

        r.now = t0 + 30 * day - 1
        read(r, account, a)
        assertEquals(1, of(a, otherUser).size, "nothing of another account goes before its 30 days")
        r.now = t0 + 30 * day
        read(r, account, a)
        assertEquals(emptyList(), of(a, otherUser))
    }

    /** The seal of an entry filed again is the very string it had. */
    @Test
    fun anEntryFiledAgainKeepsItsSealByteForByte() {
        val (r, _) = rig()
        // Written raw in the queue's current form, `v` 2, without a time.
        val raw = """{"v":2,"origin":"$b","userId":"$otherUser","sealed":"c2VhbGVkLWJ5dGVz"}""".encodeToByteArray()
        queue.map["old"] = raw
        SaveQueue.ageOthers(queue, r.crypto, queue.entries(), a, r.userId, r.now)
        val again = queue.map.values.single()
        assertFalse(again.contentEquals(raw), "the outside is written again")
        assertContentEquals("c2VhbGVkLWJ5dGVz".encodeToByteArray(), assertNotNull(QueueEntries.decode(again)).sealed.encodeToByteArray())
    }
}
