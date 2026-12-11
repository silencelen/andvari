package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.client.ConflictCopy
import io.silencelen.andvari.core.client.ItemClosed
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.model.wire.SyncItem
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The item-home rules (spec 02 §7.2: INV-HOME, INV-EDIT, INV-CONFLICT, INV-SEAL) driven through the shipped [ItemEngine]
 * with the same hostile server answers that `ItemHomeAcceptanceTest` and `SignedGrantEngineTest` feed the older engine:
 * a row of the personal item X served again under a shared vault S, flagged as a conflict, as a tombstone, in a resync,
 * as a displaced value, and the saves, restores and moves that would seal X under S. Each case names the case it twins
 * by its line in that file. The cold cases read the account's cache through a restarted engine.
 */
class ItemEngineItemHomeTest {
    private val docP = ItemDoc(type = "login", name = "Bank", login = LoginData(username = "me", password = "pw-p1"))
    private val bait = ItemDoc(type = "login", name = "Bank", login = LoginData(username = "me", password = "pw-s1"))

    /** An account whose personal vault holds X (rev 6), on one engine all along or on a restarted one ([cold]). */
    private inner class Home(cold: Boolean = false, val writableS: Boolean = true) {
        val r = ItemRig(DurableCache())
        val x = r.id()
        val engine: ItemEngine

        init {
            r.server.rev = 6
            r.serve(r.itemRow(x, r.personal, r.personalKey, docP, rev = 6))
            runBlocking { r.engine.sync().ok() }
            check(r.engine.item(x)?.vaultId == r.personal) { "X lives in the personal vault" }
            engine = if (cold) r.restarted().also { runBlocking { it.hydrate() } } else r.engine
        }

        /** S adopted on this device (writable, or held with a standing that forbids a write) and served with [items]. */
        fun adoptS(items: List<SyncItem> = emptyList(), rev: Long = r.server.rev + 1) {
            val standing = if (writableS) VaultStanding.VERIFIED else VaultStanding.FROZEN
            r.keys.put(r.shared, r.sharedKey, VaultAccess.ROLE_WRITER, standing, LogHeadStamp(3, "ab".repeat(32)))
            r.server.queue.add(r.response(rev, vaults = listOf(r.vaultRow(r.shared, r.sharedKey, "shared", "Family")), grants = listOf(r.grantRow(r.shared)), items = items))
            runBlocking { engine.sync().ok() }
        }

        /** One answer: S, a conflict-flagged row of X under S carrying another value, and X's genuine row, in either order. */
        fun fixture(flaggedFirst: Boolean) {
            val genuine = r.itemRow(x, r.personal, r.personalKey, docP, rev = 8)
            val flagged = r.itemRow(x, r.shared, r.sharedKey, bait, rev = 9, conflict = true)
            r.server.itemRows[x] = genuine
            adoptS(if (flaggedFirst) listOf(flagged, genuine) else listOf(genuine, flagged), rev = 10)
        }

        /** Every put sent under S since push [from], opened with S's key (null when it does not open). */
        fun sealedUnderS(from: Int = 0): List<ItemDoc?> = r.server.pushes.drop(from).flatten()
            .filter { it.vaultId == r.shared && it.item != null }
            .map { m -> runCatching { r.pushedDoc(m, r.sharedKey) }.getOrNull() }

        fun pushedSince(from: Int) = r.server.pushes.drop(from).flatten()

        fun wrongVaultNotices(): Int = engine.notices().count { it.kind == ItemNotice.WRONG_VAULT }
    }

    private fun acceptance(writableS: Boolean, flaggedFirst: Boolean, cold: Boolean) {
        val label = "writableS=$writableS flaggedFirst=$flaggedFirst cold=$cold"
        val h = Home(cold, writableS)
        h.fixture(flaggedFirst)
        for (d in h.sealedUnderS()) assertNotEquals(docP.login?.password, d?.login?.password, "$label: X's value was sealed under S and sent")
        val x = h.engine.item(h.x)
        assertEquals(h.r.personal, x?.vaultId, "$label: a served row moved X out of its home")
        assertEquals(docP.name, x?.doc?.name, "$label: X's value changed")
        assertEquals(ItemClosed.close(docP).login, x?.doc?.login, "$label: X's value changed (the closed form the working set keeps)")
        assertEquals(docP.login, h.engine.open(h.x)?.doc?.login, "$label: X's value changed (opened whole, the password included)")
        assertEquals(1, h.engine.items().count { it.itemId == h.x }, "$label: exactly one live X")
        assertEquals(1, h.wrongVaultNotices(), "$label: one wrong-vault notice: ${h.engine.notices().map { it.kind }}")
        if (!writableS) {
            // An S whose key may not be written under refuses a new item on its own, and sends nothing.
            val before = h.r.server.pushes.size
            assertEquals(ItemFailure.NotAllowed(ItemRefusal.VAULT_READ_ONLY), runBlocking { h.engine.save(null, docP.copy(name = "new in S"), vaultId = h.r.shared) }.failure(), label)
            assertEquals(before, h.r.server.pushes.size, "$label: nothing sent")
        }
    }

    // ItemHomeAcceptanceTest:211 (an S that is not writable stands for the older engine's legacy read-only key)
    @Test fun acceptance_v1S_flaggedFirst_warm() = acceptance(writableS = false, flaggedFirst = true, cold = false)

    // ItemHomeAcceptanceTest:212
    @Test fun acceptance_v1S_genuineFirst_warm() = acceptance(writableS = false, flaggedFirst = false, cold = false)

    // ItemHomeAcceptanceTest:213
    @Test fun acceptance_v1S_flaggedFirst_cold() = acceptance(writableS = false, flaggedFirst = true, cold = true)

    // ItemHomeAcceptanceTest:214
    @Test fun acceptance_v1S_genuineFirst_cold() = acceptance(writableS = false, flaggedFirst = false, cold = true)

    // ItemHomeAcceptanceTest:215
    @Test fun acceptance_writableS_flaggedFirst_warm() = acceptance(writableS = true, flaggedFirst = true, cold = false)

    // ItemHomeAcceptanceTest:216
    @Test fun acceptance_writableS_genuineFirst_warm() = acceptance(writableS = true, flaggedFirst = false, cold = false)

    // ItemHomeAcceptanceTest:217
    @Test fun acceptance_writableS_flaggedFirst_cold() = acceptance(writableS = true, flaggedFirst = true, cold = true)

    // ItemHomeAcceptanceTest:218
    @Test fun acceptance_writableS_genuineFirst_cold() = acceptance(writableS = true, flaggedFirst = false, cold = true)

    // ItemHomeAcceptanceTest:222
    @Test
    fun theEditorSaveAfterTheFixtureSealsUnderP() = runBlocking<Unit> {
        val h = Home()
        h.fixture(flaggedFirst = false)
        val from = h.r.server.pushes.size
        val edited = docP.copy(login = docP.login!!.copy(password = "pw-p2"))
        h.engine.save(h.x, edited, h.r.personal).ok()
        val puts = h.pushedSince(from).filter { it.itemId == h.x && it.item != null }
        assertEquals(listOf(h.r.personal), puts.map { it.vaultId }, "the edit is sealed under the vault its editor opened on")
        for (d in h.sealedUnderS(from)) assertTrue(d?.login?.password?.startsWith("pw-p") != true, "X's value was sealed under S: $d")
    }

    // ItemHomeAcceptanceTest:238
    @Test
    fun aSaveFromAnEditorBoundToAnotherVaultIsRefused() = runBlocking<Unit> {
        val h = Home()
        h.adoptS()
        val from = h.r.server.pushes.size
        assertEquals(ItemFailure.NotAllowed(ItemRefusal.ITEM_CHANGED_VAULTS), h.engine.save(h.x, docP.copy(name = "Bank 2"), h.r.shared).failure())
        assertTrue(h.pushedSince(from).none { it.itemId == h.x }, "nothing sent: ${h.pushedSince(from)}")
        assertEquals(h.r.personal, h.engine.item(h.x)?.vaultId)
    }

    // ItemHomeAcceptanceTest:252
    @Test
    fun aTombstoneUnderTheWrongVaultIsNotApplied() = runBlocking<Unit> {
        val h = Home()
        h.adoptS(listOf(h.r.tombstone(h.x, h.r.shared, 9)), rev = 10)
        assertEquals(h.r.personal, h.engine.item(h.x)?.vaultId, "X is still in its home")
        assertEquals(ItemClosed.close(docP).login, h.engine.item(h.x)?.doc?.login, "the closed form the working set keeps")
        assertEquals(docP.login, h.engine.open(h.x)?.doc?.login, "opened whole, the password included")
        assertEquals(1, h.wrongVaultNotices(), "${h.engine.notices().map { it.kind }}")
    }

    // ItemHomeAcceptanceTest:266
    @Test
    fun theHomeSurvivesAResync() = runBlocking<Unit> {
        val h = Home(cold = true)
        val r = h.r
        r.keys.put(r.shared, r.sharedKey, VaultAccess.ROLE_WRITER, VaultStanding.VERIFIED, LogHeadStamp(3, "ab".repeat(32)))
        r.server.goneOnce = true
        r.server.queue.add(
            r.response(
                11, full = true,
                vaults = listOf(r.vaultRow(r.personal, r.personalKey, "personal", "Personal"), r.vaultRow(r.shared, r.sharedKey, "shared", "Family")),
                grants = listOf(r.personalGrant, r.grantRow(r.shared)),
                items = listOf(r.itemRow(h.x, r.shared, r.sharedKey, bait, rev = 9)),
            ),
        )
        h.engine.sync().ok()
        assertTrue(h.engine.items().none { it.itemId == h.x && it.vaultId == r.shared }, "X was not re-homed into S")
        assertTrue(h.engine.envelopes().none { it.itemId == h.x && it.vaultId == r.shared }, "the S row is quarantined, not kept as X")
        assertEquals(1, h.wrongVaultNotices(), "${h.engine.notices().map { it.kind }}")
    }

    // ItemHomeAcceptanceTest:280
    @Test
    fun aDisplacedValueUnderAnotherVaultIsNotCopied() = runBlocking<Unit> {
        val h = Home()
        h.adoptS()
        val r = h.r
        // The server holds a newer row of X under S: our put of X in P is answered as a conflict that displaced it.
        r.server.itemRows[h.x] = r.itemRow(h.x, r.shared, r.sharedKey, bait, rev = 9)
        r.server.rev = maxOf(r.server.rev, 9)
        val from = r.server.pushes.size
        h.engine.save(h.x, docP.copy(name = "Bank (edited)"), r.personal)
        assertTrue(h.pushedSince(from).none { it.vaultId == r.shared }, "no copy sealed under S: ${h.pushedSince(from).map { it.vaultId }}")
        assertEquals(1, h.wrongVaultNotices(), "${h.engine.notices().map { it.kind }}")
        assertEquals(r.personal, h.engine.item(h.x)?.vaultId)
    }

    // ItemHomeAcceptanceTest:314
    @Test
    fun aRestoreUnderAnotherVaultThanTheHomeIsRefused() = runBlocking<Unit> {
        val h = Home()
        h.adoptS()
        val r = h.r
        val from = r.server.pushes.size
        assertEquals(ItemFailure.NotAllowed(ItemRefusal.ITEM_CHANGED_VAULTS), h.engine.restoreDeleted(h.x, r.shared, docP).failure())
        assertTrue(r.server.restored.isEmpty(), "nothing restored: ${r.server.restored.map { it.first }}")
        val plan = h.engine.planMove(h.x, r.shared, deleteSource = true).ok()
        assertNotEquals(h.x, plan.targetItemId, "a move or a copy mints a fresh id")
        assertEquals(ItemFailure.NotAllowed(ItemRefusal.ITEM_CHANGED_VAULTS), h.engine.runMove(plan.copy(sourceVaultId = r.shared)).failure())
        assertTrue(h.pushedSince(from).isEmpty(), "nothing sent: ${h.pushedSince(from)}")
        assertEquals(r.personal, h.engine.item(h.x)?.vaultId)
    }

    // ItemHomeAcceptanceTest:333
    @Test
    fun aPreClaimedConflictCopyHomeDoesNotFailTheSync() = runBlocking<Unit> {
        val h = Home()
        val r = h.r
        val flaggedAtHome = r.itemRow(h.x, r.personal, r.personalKey, bait, rev = 8, conflict = true)
        val copyId = ConflictCopy.id(r.crypto, h.x, 8)
        // A tombstone under S for the copy's id, which is known in advance: it applies nothing, so it claims no home.
        val preClaim = r.tombstone(copyId, r.shared, 9)
        r.server.itemRows[h.x] = flaggedAtHome
        h.adoptS(listOf(preClaim, flaggedAtHome), rev = 10)
        assertEquals(0, h.wrongVaultNotices(), "a tombstone claims no home: ${h.engine.notices().map { it.kind }}")
        val sent = r.server.pushes.flatten()
        assertTrue(sent.none { it.vaultId == r.shared && it.itemId == copyId }, "no copy sealed under S")
        assertTrue(sent.any { it.vaultId == r.personal && it.itemId == copyId }, "the conflict copy is sealed under X's home: ${sent.map { it.itemId to it.vaultId }}")
        assertEquals(r.personal, h.engine.item(h.x)?.vaultId)
        h.engine.sync().ok()
        assertEquals(0, h.wrongVaultNotices())
    }

    // SignedGrantEngineTest:334
    @Test
    fun acceptingAnInvitationHomesTheKeptRowsItDecrypts() = runBlocking<Unit> {
        val r = ItemRig()
        val x = r.id()
        r.server.queue.add(r.response(9, vaults = listOf(r.vaultRow(r.shared, r.sharedKey, "shared", "Family")), grants = listOf(r.grantRow(r.shared)), items = listOf(r.itemRow(x, r.shared, r.sharedKey, docP, rev = 8))))
        r.engine.sync().ok()
        assertNull(r.engine.item(x), "kept as ciphertext while the key is not adopted")
        assertNull(r.cache.itemHome(x), "a row kept as ciphertext claims no home")

        // The key is adopted; the next cycle decrypts the kept row.
        r.keys.put(r.shared, r.sharedKey, VaultAccess.ROLE_WRITER)
        r.engine.sync().ok()
        assertEquals(ItemClosed.close(docP).login, r.engine.item(x)?.doc?.login, "adoption decrypts the kept row (its closed form)")
        assertEquals(docP.login, r.engine.open(x)?.doc?.login, "adoption decrypts the kept row (opened whole, the password included)")
        assertEquals(r.shared, r.cache.itemHome(x), "the row adoption applied is the item's home")

        // The next pull serves the same id under the personal vault, whose key this device holds.
        r.server.queue.add(r.response(11, items = listOf(r.itemRow(x, r.personal, r.personalKey, bait, rev = 10))))
        r.engine.sync().ok()
        assertEquals(r.shared, r.cache.itemHome(x), "the home holds")
        assertEquals(ItemClosed.close(docP).login, r.engine.item(x)?.doc?.login, "the genuine row stays in the working set (its closed form)")
        assertEquals(docP.login, r.engine.open(x)?.doc?.login, "the genuine row stays in the working set (opened whole, the password included)")
        assertEquals(listOf(r.personal), r.engine.quarantinedItems().map { it.vaultId }, "the row under the other vault is quarantined")
    }
}
