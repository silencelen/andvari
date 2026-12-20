package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cacheName
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cursor
import io.silencelen.andvari.core.app.engine.RestoredStopRig.unlock
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.VaultCache
import io.silencelen.andvari.core.client.items.ItemCodec
import io.silencelen.andvari.core.client.items.copyOut
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.client.session.KeptPolicies
import io.silencelen.andvari.core.client.session.PolicyWipeMarks
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.ClientPolicy
import io.silencelen.andvari.core.model.wire.Mutation
import io.silencelen.andvari.core.model.wire.MutationOp
import io.silencelen.andvari.core.model.wire.PushRequest
import io.silencelen.andvari.core.model.wire.SignupMode
import io.silencelen.andvari.core.model.wire.SignupPolicy
import io.silencelen.andvari.core.model.wire.SyncItem
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The policy's one attempt to send a pressed save before its wipe, for a plain save whose item another device changed
 * after the press: the attempt never puts the item as the device holds it now in place of the save. The save goes up
 * with its own edit from the version it was made over, so the server meets the other device's change as a conflict.
 *
 * The first process ends just as its sync took the other device's version and the save was about to be queued; the next
 * process starts over the stores as they lie at rest then, its first sync pull held at the server and never answered,
 * and the policy's wipe makes its one attempt.
 */
class AttemptOlderPlainSaveGoesAsAConflictTest {
    private val crypto = createCryptoProvider()

    /** Bank as [copyAtRest] saved it, with its password changed. */
    private val changed = LoginInput("Bank", "me", "pw-new", listOf("https://Bank.test"), "", "", false)

    /** A sync whose pull the server holds: [fired] once the pull reached it, answered only after [release]. */
    private class Hold {
        val fired = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
    }

    /** A sync of [e]'s open content started on [side], held by the server at its pull. */
    private fun hold(e: RestoredStopRig.Env, side: CoroutineScope): Hold {
        val h = Hold()
        e.server.during[WireRoute.SYNC] = {
            h.fired.complete(Unit)
            h.release.await()
        }
        side.launch { runCatching { assertNotNull(e.app.content).syncQuietly() } }
        return h
    }

    /** The cache files of [inner], whose copies call [onEnqueue] once at the next change put in their queue, before it is put. */
    private class HookedFiles(val inner: RestoredStopRig.Files) : VaultCacheFiles by inner {
        var onEnqueue: (() -> Unit)? = null

        override fun open(fileName: String, userId: String): VaultCache {
            val c = inner.open(fileName, userId)
            return object : VaultCache by c {
                override fun enqueue(mutation: io.silencelen.andvari.core.model.Mutation) {
                    onEnqueue?.let {
                        onEnqueue = null
                        it()
                    }
                    c.enqueue(mutation)
                }
            }
        }
    }

    /** A first process as [RestoredStopRig.env] makes one, its cache files through [files]. */
    private fun hookedEnv(files: HookedFiles): RestoredStopRig.Env {
        val instance = FakeInstance(crypto)
        val server = RestoredStopRig.Server(instance)
        val state = MemoryDeviceState()
        val secure = MemoryDeviceState()
        val records = RestoredStopRig.Records()
        val queue = InMemorySaveQueue()
        val consent = RestoredStopRig.Consent()
        val stop = RestoredStopRig.Stop()
        val engine = AppEngine(AppPlatform.ANDROID, "Device", BearerTransport(mapOf(instance.origin to server)),
            RestoredStopRig.Stoppable(state, stop), RestoredStopRig.Stoppable(secure, stop), crypto,
            { instance.now }, baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
            cacheFiles = files, keepsAtRest = { consent.on }, contentStores = ContentStores(crypto, records, queue), keyWrap = null, clocks = null)
        val app = EngineAppApi(engine).also { it.start() }
        return RestoredStopRig.Env(instance, server, files.inner, state, secure, records, queue, consent, app, stop)
    }

    /** Rules that forbid a copy at rest. */
    private fun forbidding(e: RestoredStopRig.Env) = ClientPolicy(
        emptyMap(), KdfParams.DEFAULT, 300, 30, false, 3600, 30, 1, 1, e.instance.now, SignupPolicy(SignupMode.OPEN, false, true, 0), false,
        lastJumpRev = null,
    )

    private suspend fun RestoredStopRig.Env.settled() = withTimeout(10_000) { app.policyWipe.running?.join(); app.policyWipe.counting?.join() }

    /** The kept-saves records at rest that hold bytes. */
    private fun keptAtRest(r: RestoredStopRig.Records): Int =
        r.records.count { (n, s) -> n.endsWith(ContentStores.KEPT_SAVES) && s.read()?.isNotEmpty() == true } +
            r.rest.keys.count { it.endsWith(ContentStores.KEPT_SAVES) } + r.unread.keys.count { it.endsWith(ContentStores.KEPT_SAVES) }

    /** A hold on the next sync pull [e]'s server gets: the server holds that one pull and never answers it. */
    private class PullHold(e: RestoredStopRig.Env) {
        private val spent = CompletableDeferred<Unit>()
        private val never = CompletableDeferred<Unit>()

        /** Whether a pull reached the hold and is held there. */
        var held = false
            private set

        init {
            e.server.during[WireRoute.SYNC] = {
                if (spent.complete(Unit)) {
                    held = true
                    never.await()
                } else {
                    Unit
                }
            }
        }

        /** Lets every pull from now on through; a pull already held stays held. */
        fun spend() {
            spent.complete(Unit)
        }
    }

    /** A put of Bank the server met: its change id, the password it holds opened from its blob, its base, the version the server held. */
    private class Put(val id: String, val password: String?, val base: Long?, val held: Long?)

    /** The password [m] carries, opened from its blob with [vk]; null for a delete or a put that does not open. */
    private fun passwordOf(m: Mutation, vk: ByteArray): String? {
        val up = m.item ?: return null
        return runCatching {
            ItemCodec(crypto).open(vk, SyncItem(m.itemId, m.vaultId, 0, 0, 0, false, false, up.formatVersion, up.attachmentIds, up.blob)).login?.password
        }.getOrNull()
    }

    /**
     * From now on [server] notes into [into] every put of [itemId] it meets that it did not take before, opened with [vk],
     * with the version it held then: a base other than that version is met as a conflict, kept as a conflict copy.
     */
    private fun watchPuts(server: RestoredStopRig.Server, itemId: String, vk: ByteArray, into: MutableList<Put>) {
        server.during[WireRoute.PUSH] = {
            watchPuts(server, itemId, vk, into)
            val body = server.sent.lastOrNull { it.route == WireRoute.PUSH }?.body
            val held = server.items.firstOrNull { it.itemId == itemId }?.rev
            if (body != null) {
                for (m in WireJson.json.decodeFromString(PushRequest.serializer(), body).mutations) {
                    if (m.itemId == itemId && m.op == MutationOp.PUT && m.mutationId !in server.journal) {
                        into += Put(m.mutationId, passwordOf(m, vk), m.baseItemRev, held)
                    }
                }
            }
        }
    }

    @Test fun thePolicyAttemptSendsAnOlderPlainSaveWithItsOwnEditFromTheVersionItWasMadeOverSoTheServerMeetsAConflict() = runBlocking<Unit> {
        val side = CoroutineScope(Dispatchers.Unconfined)
        try {
            withTimeout(120_000) {
                val files = HookedFiles(RestoredStopRig.Files())
                val e = hookedEnv(files)
                e.copyAtRest()
                val c = assertNotNull(e.app.content)
                val id = c.state.items.single { it.name == "Bank" }.itemId
                val vk = assertNotNull(e.app.keeper.established?.account?.personalVk, "bed: the vault's key is held").copyOut()
                val takenAtPress = e.server.takenIds.size
                val h = hold(e, side)
                assertTrue(h.fired.isCompleted, "presence: a sync runs and the server holds its pull")
                var answer: Result<ActionResult>? = null
                side.launch { answer = runCatching { c.saveLogin(id, changed, null) } }
                assertNull(answer, "presence: the save was pressed and waits behind the running sync")
                assertEquals(takenAtPress, e.server.takenIds.size, "presence: nothing of the save reached the server")
                // Meanwhile another device puts a newer version of Bank, with another password.
                val i = e.server.items.indexOfFirst { it.itemId == id }
                val before = e.server.items[i]
                val theirs = ItemCodec(crypto).open(vk, before).let { d -> d.copy(login = d.login?.copy(password = "pw-alt")) }
                val up = ItemCodec(crypto).seal(vk, before.vaultId, id, theirs)
                e.server.rev++
                val theirRev = e.server.rev
                e.server.items[i] = SyncItem(id, before.vaultId, theirRev, e.instance.now, e.instance.now, false, false, up.formatVersion, up.attachmentIds, up.blob)
                // The held sync then takes that version, and the process ends as the save is about to be queued.
                var reached = false
                var cursorAtRoad = -1L
                var recordAtRoad = -1
                var heldAtRoad = false
                var gained: List<String> = emptyList()
                val puts = ArrayList<Put>()
                var fault: Throwable? = null
                files.onEnqueue = {
                    reached = true
                    try {
                        runBlocking {
                            withTimeout(60_000) {
                                val r = RestoredStopRig.env(crypto, from = e)
                                val pull = PullHold(r)
                                r.unlock()
                                val (o, u) = r.account()
                                val name = r.cacheName()
                                cursorAtRoad = r.cursor()
                                KeptPolicies(r.state).record(o, forbidding(r), r.instance.now)
                                PolicyWipeMarks(r.state).owe(o, u)
                                r.server.offlineCache = false
                                recordAtRoad = keptAtRest(r.records)
                                heldAtRoad = pull.held
                                pull.spend()
                                watchPuts(r.server, id, vk, puts)
                                r.app.policyWipe.startIfOwed()
                                r.settled()
                                gained = r.server.takenIds.drop(takenAtPress)
                                r.server.during.remove(WireRoute.PUSH)
                                assertTrue(name in r.files.deleted, "bed: the wipe removed the copy")
                            }
                        }
                    } catch (t: Throwable) {
                        fault = t
                    } finally {
                        // Nothing of the first process reaches the server after it ended here.
                        e.server.down = true
                    }
                }
                h.release.complete(Unit)
                files.onEnqueue = null
                assertTrue(reached, "presence: after its sync took the other version, the save came to be queued, where the process ended")
                fault?.let { throw it }
                assertTrue(cursorAtRoad >= theirRev,
                    "presence: the copy at rest holds the other device's version as the next process starts (cursor $cursorAtRoad, that version $theirRev)")
                assertTrue(heldAtRoad, "presence: in the next process a sync runs and the server holds its pull before the attempt")
                assertTrue(recordAtRoad > 0, "presence: the record of the save is at rest in the next process right before the attempt")
                assertEquals(1, gained.size, "presence: the server takes exactly one change from the press through the attempt: $gained")
                val put = assertNotNull(puts.lastOrNull { it.id == gained.single() }, "presence: that change is a put of Bank the server met")
                assertEquals("pw-new", put.password,
                    "the attempt's put, opened from its blob, holds the save's own edit, not Bank as the device held it then")
                assertEquals(1, puts.count { it.base != it.held },
                    "its base is the older version: the server meets the other device's change as one conflict (base ${put.base}, held ${put.held})")
            }
        } finally {
            side.cancel()
        }
    }
}
