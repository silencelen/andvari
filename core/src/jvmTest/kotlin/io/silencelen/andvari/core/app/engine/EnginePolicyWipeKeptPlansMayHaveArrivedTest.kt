package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.BlobStore
import io.silencelen.andvari.core.app.FillSnapshotStore
import io.silencelen.andvari.core.app.InMemoryBlobs
import io.silencelen.andvari.core.app.PolicyWipeNotice
import io.silencelen.andvari.core.app.content.ContentController
import io.silencelen.andvari.core.app.content.ContentMoves
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.content.EngineVaultContent
import io.silencelen.andvari.core.app.content.KeptStorage
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cacheName
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.login
import io.silencelen.andvari.core.app.engine.RestoredStopRig.unlock
import io.silencelen.andvari.core.client.DeviceState
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.items.ItemCacheNames
import io.silencelen.andvari.core.client.items.MovePlan
import io.silencelen.andvari.core.client.session.PolicyWipeMarks
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A plan of a move or a copy of an item into another vault, kept to finish, is kept when its request got no answer or a
 * lock cut it: the server may hold that copy, or the whole move. The rule's wipe deletes the plan, and the notice says
 * it as one change that may or may not have arrived, never as one not sent; what the one try could not send stays in
 * "not sent", and the unfinished "Move everything" runs keep their own line.
 */
class EnginePolicyWipeKeptPlansMayHaveArrivedTest {
    private val crypto = createCryptoProvider()
    private val bound = 120_000L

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

    private fun Env.movesOf(): ContentMoves {
        val content = assertNotNull(app.vault).content
        val controller = EngineVaultContent::class.java.getDeclaredField("controller").apply { isAccessible = true }.get(content) as ContentController
        return ContentController::class.java.getDeclaredField("moves").apply { isAccessible = true }.get(controller) as ContentMoves
    }

    /** A plan kept to finish: a move ([move]) or a copy of [itemId] into "vault-2" as [newItemId]. */
    private fun Env.keepPlan(planId: String, itemId: String, newItemId: String, move: Boolean = true) {
        val plan = MovePlan(planId, itemId, "vault-1", 1L, "vault-2", newItemId, move, emptyList())
        assertIs<ContentMoves.Prepared.Run>(movesOf().prepare(itemId, 1L, "vault-2", move, false) { plan })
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

    private fun PolicyWipeMarks.Count.said() = "notSent=$notSent unsure=$unsure cannotTell=$cannotTell moves=$moves"

    private fun Env.present(k: Keys): String =
        "moves=${records.record(k.moves).read() != null} kept=${records.record(k.keptSaves).read() != null} moveEverything=${state.get(k.moveEverything) != null}"

    /** One waiting change the try cannot send (the server denies it) and one move kept to finish: one of each, and all gone. */
    @Test fun aChangeNotSentAndAKeptMoveAreSaidApart() = runBlocking<Unit> {
        withTimeout(bound) {
            val e = env()
            val k = e.keys()
            e.saveWaiting("Shop")
            e.keepPlan("plan-1", "item-1", "item-2")
            e.server.denyPushes = true
            val notice = e.wipeAtTheNextOpening()
            assertEquals("notSent=1 unsure=1 cannotTell=false moves=0 | moves=false kept=false moveEverything=false", "${notice.said()} | ${e.present(k)}")
        }
    }

    /** A copy into another vault kept as a plan, and nothing else: a notice is there, the plan as one that may have arrived. */
    @Test fun aCopyPlanKeptIsCountedAsMayOrMayNotHaveArrived() = runBlocking<Unit> {
        withTimeout(bound) {
            val e = env()
            e.keepPlan("plan-c", "item-1", "item-2", move = false)
            val notice = e.wipeAtTheNextOpening()
            assertEquals("notSent=0 unsure=1 cannotTell=false moves=0", notice.said())
        }
    }

    /** One denied waiting change, one kept save, TWO moves kept to finish, one "Move everything": 1 + 1 not sent, 2 unsure, all gone. */
    @Test fun twoMovesKeptAreEachCountedOnce() = runBlocking<Unit> {
        withTimeout(bound) {
            val e = env()
            val k = e.keys()
            e.saveWaiting("Shop")
            e.saveKept("Doc")
            e.keepPlan("plan-1", "item-1", "item-2")
            e.keepPlan("plan-3", "item-3", "item-4")
            assertEquals(2, assertNotNull(e.app.vault).content.movesWaiting())
            e.state.set(k.moveEverything, """{"plannedId":"AAAAAAAAAAAAAAAAAAAAAA"}""")
            e.server.denyPushes = true
            val notice = e.wipeAtTheNextOpening()
            assertEquals("notSent=2 unsure=2 cannotTell=false moves=1 | moves=false kept=false moveEverything=false", "${notice.said()} | ${e.present(k)}")
        }
    }

    /** A move kept for the very item whose new save the try sends (taken): the save is sent, the move counted once, in unsure. */
    @Test fun aMoveOfAnItemTheTrySentIsCountedOnce() = runBlocking<Unit> {
        withTimeout(bound) {
            val e = env()
            val k = e.keys()
            e.saveWaiting("Shop")
            val shopId = assertNotNull(e.app.vault).queued().pending.single().itemId
            e.keepPlan("plan-s", shopId, "item-s2")
            val notice = e.wipeAtTheNextOpening()
            assertEquals("notSent=0 unsure=1 cannotTell=false moves=0 | moves=false kept=false moveEverything=false | shopOnServer=true",
                "${notice.said()} | ${e.present(k)} | shopOnServer=${e.server.items.any { it.itemId == shopId }}")
        }
    }

    /**
     * The count is kept before anything is removed: with the copy's file held (its deletion fails), the mark holds the
     * kept plan in unsure; the next start, with the file free, makes the wipe and says the same count.
     */
    @Test fun theMarkBeforeTheWipeHoldsTheKeptPlanAndTheNextStartSaysIt() = runBlocking<Unit> {
        withTimeout(bound) {
            val e = env()
            val (o, u) = e.account()
            val name = e.cacheName()
            e.keepPlan("plan-1", "item-1", "item-2")
            e.app.lock()
            e.files.failDelete = true
            e.forbidWhileLocked()
            e.unlock()
            e.app.policyWipe.running?.join()
            assertNotNull(e.files.caches[name], "the file is held")
            assertNull(e.app.snapshot.policyWipe, "a wipe not made is not said as made")
            val kept = assertNotNull(assertNotNull(PolicyWipeMarks(e.state).mark(o, u), "the mark stays").count, "counted before the wipe")
            assertEquals("notSent=0 unsure=1 cannotTell=false moves=0", kept.said())
            e.app.lock()
            e.app.close()
            e.files.failDelete = false
            val second = RestoredStopRig.env(crypto, from = e, desktop = true)
            second.app.policyWipe.running?.join()
            assertNull(second.files.caches[name], "the next start makes the wipe")
            assertEquals("notSent=0 unsure=1 cannotTell=false moves=0", assertNotNull(second.app.snapshot.policyWipe, "the notice is set").said())
        }
    }

    /** A move the person finished before the rule came: nothing counted for it (the try sends Shop, taken). */
    @Test fun aMoveFinishedBeforeTheRuleIsNotCounted() = runBlocking<Unit> {
        withTimeout(bound) {
            val e = env()
            e.saveWaiting("Shop")
            e.keepPlan("plan-1", "item-1", "item-2")
            e.movesOf().finished("item-1", "vault-2", true)
            assertEquals(0, assertNotNull(e.app.vault).content.movesWaiting())
            val notice = e.wipeAtTheNextOpening()
            assertEquals("notSent=0 unsure=0 cannotTell=false moves=0", notice.said())
        }
    }

    /** Keys that cannot be listed: the count of the "Move everything" runs cannot be made (null), the function both roads use. */
    @Test fun keysThatCannotBeListedCannotBeCounted() {
        val inner = MemoryDeviceState()
        inner.set("${EngineSharedVaults.MOVE_PREFIX}https://h.example|u1|v1", """{"plannedId":"AAAAAAAAAAAAAAAAAAAAAA"}""")
        val noKeys = object : DeviceState {
            override fun get(key: String): String? = inner.get(key)
            override fun set(key: String, value: String?) = inner.set(key, value)
            override fun keys(): Set<String> = throw IllegalStateException("cannot be listed now")
        }
        assertEquals(null, EngineSharedVaults.unfinishedMovesCounted(noKeys, "https://h.example", "u1"))
    }

    /** A disk whose read of the kept moves' record throws: "may hold" answers true (cannot tell), never false. */
    @Test fun aDiskThatThrowsMayHoldKeptMoves() {
        val throwing = object : KeptStorage {
            override fun record(name: String): FillSnapshotStore = object : FillSnapshotStore {
                override fun write(bytes: ByteArray) = false
                override fun read(): ByteArray? = throw IllegalStateException("cannot be read now")
                override fun delete() {}
            }
            override fun blobs(name: String): BlobStore = InMemoryBlobs()
        }
        assertTrue(ContentStores(crypto, throwing).mayHoldKeptMoves("https://h.example", "u1"))
        assertEquals(false, ContentStores(crypto, null).mayHoldKeptMoves("https://h.example", "u1"))
    }
}
