package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.BlobStore
import io.silencelen.andvari.core.app.FillSnapshotStore
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.content.ContentCopy
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.content.KeptStorage
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cacheName
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cursor
import io.silencelen.andvari.core.app.engine.RestoredStopRig.login
import io.silencelen.andvari.core.app.engine.RestoredStopRig.unlock
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.items.copyOut
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.client.session.KeptPolicies
import io.silencelen.andvari.core.client.session.PolicyWipeMarks
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.ClientPolicy
import io.silencelen.andvari.core.model.wire.SignupMode
import io.silencelen.andvari.core.model.wire.SignupPolicy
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
 * A pressed save keeps one sealed record at rest from the press on: before any wait, and before its files when it has
 * some. What every store must keep true of that record: a sign-out counts it and leaves nothing of it at rest; the
 * policy's wipe of the account's copy leaves nothing of it at rest; a kept store that cannot write it with the account
 * open fails a plain save before anything is sent, with nothing half written; a file put refused after it leaves no kept save and
 * nothing said. Each case first shows where the save stood and that its record was at rest there (or asked for), and
 * only then what is left.
 *
 * On each road the next process is read too, right before the road acts: the record (and the file) still at rest
 * there. The policy's wipe after its one attempt also carries the save to the server exactly once.
 */
class EarlyRecordAtRestRoadsTest {
    private val crypto = createCryptoProvider()

    /** Bank as [copyAtRest] saved it, with the password [pw]. */
    private fun bank(pw: String) = LoginInput("Bank", "me", pw, listOf("https://Bank.test"), "", "", false)

    private val nothingLeft = "kept records 0, files 0"

    /** The kept-saves records at rest that hold bytes. */
    private fun keptAtRest(r: RestoredStopRig.Records): Int =
        r.records.count { (n, s) -> n.endsWith(ContentStores.KEPT_SAVES) && s.read()?.isNotEmpty() == true } +
            r.rest.keys.count { it.endsWith(ContentStores.KEPT_SAVES) } + r.unread.keys.count { it.endsWith(ContentStores.KEPT_SAVES) }

    /** The files set aside at rest. */
    private fun filesAtRest(r: RestoredStopRig.Records): Int =
        r.blobs.entries.filter { it.key.endsWith(ContentStores.FILES) }.sumOf { it.value.ids().size } +
            r.restBlobs.entries.filter { it.key.endsWith(ContentStores.FILES) }.sumOf { it.value.size } +
            r.unreadBlobs.entries.filter { it.key.endsWith(ContentStores.FILES) }.sumOf { it.value.size }

    /** The bytes of each kept-saves record at rest that holds some, by name. */
    private fun keptBytes(r: RestoredStopRig.Records): Map<String, String> =
        r.records.entries.filter { it.key.endsWith(ContentStores.KEPT_SAVES) }
            .mapNotNull { (n, s) -> s.read()?.let { n to it.contentToString() } }.toMap()

    /** What [e]'s stores hold at rest of kept saves and their files. */
    private fun leftAtRest(e: RestoredStopRig.Env) = "kept records ${keptAtRest(e.records)}, files ${filesAtRest(e.records)}"

    /** A sync of [e]'s open content started on [side], whose pull the server holds and never answers: answers that it fired. */
    private fun heldSync(e: RestoredStopRig.Env, side: CoroutineScope): CompletableDeferred<Unit> {
        val fired = CompletableDeferred<Unit>()
        val never = CompletableDeferred<Unit>()
        e.server.during[WireRoute.SYNC] = {
            fired.complete(Unit)
            never.await()
        }
        side.launch { runCatching { assertNotNull(e.app.content).syncQuietly() } }
        return fired
    }

    /** The device's kept records and files, at rest in [inner]: a call at the next file put, and kept-saves writes that can be refused. */
    private class HookedKept(val inner: RestoredStopRig.Records) : KeptStorage by inner {
        /** Called once at the next file put, after the file is put. */
        var afterPut: ((String) -> Unit)? = null

        /** Called once at the next file put, which it refuses: nothing is put and the put answers not set aside. */
        var refusePut: ((String) -> Unit)? = null

        /** While on, a write of a kept-saves record writes nothing and answers not written, as on a full disk. */
        var refuseKept = false

        /** The writes of a kept-saves record asked of this store. */
        var keptWrites = 0

        override fun record(name: String): FillSnapshotStore {
            val base = inner.record(name)
            if (!name.endsWith(ContentStores.KEPT_SAVES)) return base
            return object : FillSnapshotStore by base {
                override fun write(bytes: ByteArray): Boolean {
                    keptWrites++
                    return !refuseKept && base.write(bytes)
                }
            }
        }

        override fun blobs(name: String): BlobStore {
            val base = inner.blobs(name)
            return object : BlobStore by base {
                override fun put(id: String, bytes: ByteArray): Boolean {
                    refusePut?.let {
                        refusePut = null
                        it(name)
                        return false
                    }
                    val put = base.put(id, bytes)
                    afterPut?.let {
                        afterPut = null
                        it(name)
                    }
                    return put
                }
            }
        }
    }

    /** A first process as [RestoredStopRig.env] makes one, its kept records and files through [kept]. */
    private fun hookedEnv(kept: HookedKept): RestoredStopRig.Env {
        val instance = FakeInstance(crypto)
        val server = RestoredStopRig.Server(instance)
        val files = RestoredStopRig.Files()
        val state = MemoryDeviceState()
        val secure = MemoryDeviceState()
        val queue = InMemorySaveQueue()
        val consent = RestoredStopRig.Consent()
        val stop = RestoredStopRig.Stop()
        val engine = AppEngine(AppPlatform.ANDROID, "Device", BearerTransport(mapOf(instance.origin to server)),
            RestoredStopRig.Stoppable(state, stop), RestoredStopRig.Stoppable(secure, stop), crypto,
            { instance.now }, baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
            cacheFiles = files, keepsAtRest = { consent.on }, contentStores = ContentStores(crypto, kept, queue), keyWrap = null, clocks = null)
        val app = EngineAppApi(engine).also { it.start() }
        return RestoredStopRig.Env(instance, server, files, state, secure, kept.inner, queue, consent, app, stop)
    }

    /** The roads that take the account off this device, each in the next process over the stores at rest. */
    private enum class Road(val what: String) {
        SIGN_OUT("the sign-out of this device"),
        WIPE_AFTER_ITS_ONE_ATTEMPT("the policy's wipe after its one attempt"),
        COUNTED_WIPE_AT_A_LATER_START("the policy's counted wipe at a later start"),
    }

    /** Rules that forbid a copy at rest. */
    private fun forbidding(e: RestoredStopRig.Env, lastJump: Long?) = ClientPolicy(
        emptyMap(), KdfParams.DEFAULT, 300, 30, false, 3600, 30, 1, 1, e.instance.now, SignupPolicy(SignupMode.OPEN, false, true, 0), false,
        lastJumpRev = lastJump,
    )

    private suspend fun RestoredStopRig.Env.settled() = withTimeout(10_000) { app.policyWipe.running?.join(); app.policyWipe.counting?.join() }

    /**
     * What the next process holds at rest right before its road acts (read there, asserted after the road), whether a
     * sync pull of it is held at the server by then, and how many changes the server has taken by the road's end.
     */
    private class AtTheRoad {
        var record = -1
        var file = -1
        var held = false
        var taken = -1
    }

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

    /** Reads into [at] the kept records and files [r] holds at rest, and whether [hold] holds a pull of it; then spends [hold]. */
    private fun readAtTheRoad(at: AtTheRoad, r: RestoredStopRig.Env, hold: PullHold?) {
        at.record = keptAtRest(r.records)
        at.file = filesAtRest(r.records)
        at.held = hold?.held == true
        hold?.spend()
    }

    /**
     * The first process [e] is left as it is (never resumed, locked or closed); the next process over the stores as they
     * lie at rest now takes the account off this device by [road]. Answers that next process. The sign-out is made
     * locked, so nothing of the save is opened or finished before it. In the wipes the server holds the next process's
     * first sync pull from its unlock on and never answers it, so no sync of it finishes the save before the road.
     * Right before the road acts, [at] reads what that process holds at rest; at the road's end, what the server took.
     */
    private suspend fun takeOff(e: RestoredStopRig.Env, road: Road, at: AtTheRoad): RestoredStopRig.Env = when (road) {
        Road.SIGN_OUT -> {
            val r = RestoredStopRig.env(crypto, from = e)
            val check = assertNotNull(r.app.signOutCheck(), "bed: the sign-out is offered")
            readAtTheRoad(at, r, null)
            assertEquals(PlainResult.DONE, r.app.signOutConfirmed(check), "bed: the sign-out is made")
            r
        }
        Road.WIPE_AFTER_ITS_ONE_ATTEMPT -> {
            val r = RestoredStopRig.env(crypto, from = e)
            val hold = PullHold(r)
            r.unlock()
            val (o, u) = r.account()
            val name = r.cacheName()
            KeptPolicies(r.state).record(o, forbidding(r, null), r.instance.now)
            PolicyWipeMarks(r.state).owe(o, u)
            r.server.offlineCache = false
            readAtTheRoad(at, r, hold)
            // The attempt's file goes up first: the server answers uploads for the attempt only, never for the first process.
            r.server.filesAnswer = true
            r.app.policyWipe.startIfOwed()
            r.settled()
            r.server.filesAnswer = false
            at.taken = r.server.takenIds.size
            assertTrue(name in r.files.deleted, "bed: the wipe removed the copy")
            r
        }
        Road.COUNTED_WIPE_AT_A_LATER_START -> {
            val (o, u) = e.account()
            val name = e.cacheName()
            KeptPolicies(e.state).record(o, forbidding(e, e.cursor()), e.instance.now)
            PolicyWipeMarks(e.state).counted(o, u, PolicyWipeMarks.Count(1, 0, false))
            e.server.offlineCache = false
            val gate = CompletableDeferred<Unit>()
            e.server.during[WireRoute.CLIENT_POLICY] = { gate.await() }
            val r = RestoredStopRig.env(crypto, from = e)
            val hold = PullHold(r)
            r.unlock()
            readAtTheRoad(at, r, hold)
            gate.complete(Unit)
            r.settled()
            assertTrue(name in r.files.deleted, "bed: the wipe removed the counted copy")
            r
        }
    }

    /**
     * A plain save of Bank waits behind a running sync the server holds; its record is read at rest there (and the
     * sign-out's count where [countedToo]). The process ends in the wait, and the next one takes the account off by [road],
     * its record read at rest again right before the road acts.
     */
    private fun plainSaveWaitingThen(road: Road, countedToo: Boolean) = runBlocking<Unit> {
        val side = CoroutineScope(Dispatchers.Unconfined)
        try {
            withTimeout(120_000) {
                val e = RestoredStopRig.env(crypto)
                e.copyAtRest()
                val c = assertNotNull(e.app.content)
                val id = c.state.items.single { it.name == "Bank" }.itemId
                val takenBefore = e.server.takenIds.size
                val fired = heldSync(e, side)
                assertTrue(fired.isCompleted, "presence: a sync runs and the server holds its pull")
                var answer: Result<ActionResult>? = null
                side.launch { answer = runCatching { c.saveLogin(id, bank("pw-new"), null) } }
                assertNull(answer, "presence: the save was pressed and waits behind the running sync")
                assertEquals(takenBefore, e.server.takenIds.size, "presence: nothing of the save reached the server")
                val record = keptAtRest(e.records)
                val counted = if (countedToo) e.app.signOutCheck()?.unsentChanges else null
                // The process ends here, in the wait.
                val at = AtTheRoad()
                val left = leftAtRest(takeOff(e, road, at))
                if (road != Road.SIGN_OUT) {
                    assertTrue(at.held, "presence: in the next process a sync runs and the server holds its pull before ${road.what}")
                }
                assertTrue(record > 0, "the record of the save is at rest while it waits (then after ${road.what}: $left)")
                if (countedToo) assertEquals(1, counted, "the sign-out's check counts the save waiting")
                assertTrue(at.record > 0, "the record of the save is at rest in the next process right before ${road.what} (then: $left)")
                if (road == Road.WIPE_AFTER_ITS_ONE_ATTEMPT) {
                    assertEquals(1, at.taken - takenBefore,
                        "the server takes the save exactly once from its press through ${road.what} (then: $left)")
                    assertEquals("pw-new", itemOnServer(e, vaultKey(e), id)?.login?.password,
                        "the attempt carries the save's own edit: the server's item, opened from its blob, holds it (then: $left)")
                }
                assertEquals(nothingLeft, left, "${road.what} leaves no record of the save and no file at rest")
            }
        } finally {
            side.cancel()
        }
    }

    /** The personal vault's key [e] holds while open. */
    private fun vaultKey(e: RestoredStopRig.Env): ByteArray =
        assertNotNull(e.app.keeper.established?.account?.personalVk, "bed: the vault's key is held").copyOut()

    /** The server's item [id] of [e], opened from its blob with [vk]; null for none, a delete or one that does not open. */
    private fun itemOnServer(e: RestoredStopRig.Env, vk: ByteArray, id: String) =
        e.server.items.firstOrNull { it.itemId == id && !it.deleted && it.blob != null }
            ?.let { runCatching { io.silencelen.andvari.core.client.items.ItemCodec(crypto).open(vk, it) }.getOrNull() }

    /**
     * Whether the server's item [id] of [e], opened with [vk], names the file [name] and lists its id, and the server's
     * blob of that file, opened under the file's own key, holds [content]. A blob that does not open reads null and fails.
     */
    private fun fileOnServer(e: RestoredStopRig.Env, vk: ByteArray, id: String, name: String, content: ByteArray): Boolean {
        val ids = e.server.items.firstOrNull { it.itemId == id }?.attachmentIds ?: return false
        val file = itemOnServer(e, vk, id)?.attachments?.singleOrNull { it.name == name } ?: return false
        val body = e.server.files[file.id] ?: return false
        val bytes = runCatching {
            io.silencelen.andvari.core.crypto.Attachments.decrypt(
                crypto, io.silencelen.andvari.core.crypto.Bytes.fromB64(file.fileKey),
                body.copyOfRange(0, io.silencelen.andvari.core.crypto.Attachments.HEADER_BYTES),
                body.copyOfRange(io.silencelen.andvari.core.crypto.Attachments.HEADER_BYTES, body.size),
            )
        }.getOrNull()
        return file.id in ids && bytes?.contentEquals(content) == true
    }

    /**
     * A save of Bank with one file, whose first process is frozen just after its first file put: the record and the file
     * are read at rest there, and the next process takes the account off by [road], reading them at rest again right
     * before the road acts.
     */
    private fun fileSaveFrozenThen(road: Road) = runBlocking<Unit> {
        withTimeout(120_000) {
            val kept = HookedKept(RestoredStopRig.Records())
            val e = hookedEnv(kept).also { it.server.fileMaxBytes = 1_000_000 }
            e.copyAtRest()
            val c = assertNotNull(e.app.content)
            val id = c.state.items.single { it.name == "Bank" }.itemId
            c.openAttachmentDraft(id)
            assertEquals(ActionResult.Ok, c.addAttachment("a.txt", "bytes of a".encodeToByteArray()), "bed: a file is added in the editor")
            var reached: String? = null
            var file = 0
            var record = 0
            var left: String? = null
            var fault: Throwable? = null
            var fileHeld = false
            val at = AtTheRoad()
            kept.afterPut = { name ->
                reached = name
                file = filesAtRest(kept.inner)
                record = keptAtRest(kept.inner)
                // The first process is frozen here, just after its first file put.
                try {
                    left = runBlocking { withTimeout(60_000) { leftAtRest(takeOff(e, road, at)) } }
                    if (road == Road.WIPE_AFTER_ITS_ONE_ATTEMPT) fileHeld = fileOnServer(e, vaultKey(e), id, "a.txt", "bytes of a".encodeToByteArray())
                } catch (t: Throwable) {
                    fault = t
                }
            }
            val takenBefore = e.server.takenIds.size
            runCatching { c.saveLogin(id, login("Bank"), null) }
            kept.afterPut = null
            assertNotNull(reached, "presence: the save reached the first of its files being set aside")
            assertTrue(reached!!.endsWith(ContentStores.FILES), "presence: that put is a file set aside: $reached")
            assertTrue(file > 0, "presence: the file is at rest just after its put")
            fault?.let { throw it }
            if (road != Road.SIGN_OUT) {
                assertTrue(at.held, "presence: in the next process a sync runs and the server holds its pull before ${road.what}")
            }
            assertTrue(record > 0, "the record of the save is at rest by its first file (then after ${road.what}: $left)")
            assertTrue(at.record > 0, "the record of the save is at rest in the next process right before ${road.what} (then: $left)")
            assertTrue(at.file > 0, "the file of the save is at rest in the next process right before ${road.what} (then: $left)")
            if (road == Road.WIPE_AFTER_ITS_ONE_ATTEMPT) {
                assertEquals(1, at.taken - takenBefore,
                    "the server takes the save exactly once from its press through ${road.what} (then: $left)")
                assertTrue(fileHeld,
                    "the attempt carries the save's file: the server's item, opened from its blob, names a.txt and the server holds its bytes (then: $left)")
            }
            assertEquals(nothingLeft, left, "${road.what} leaves neither the record nor the file of the save at rest")
        }
    }

    @Test fun signOutCountsTheRecordOfAPlainSaveWaitingBehindASyncAndLeavesNoneOfItAtRest() =
        plainSaveWaitingThen(Road.SIGN_OUT, countedToo = true)

    @Test fun signOutLeavesNeitherTheRecordNorTheFileOfASaveEndedJustAfterItsFirstFilePut() =
        fileSaveFrozenThen(Road.SIGN_OUT)

    @Test fun policyWipeAfterItsOneAttemptLeavesNothingAtRestOfAPlainSaveWaitingBehindASyncAndItsAttemptCarriesTheSaveOnce() =
        plainSaveWaitingThen(Road.WIPE_AFTER_ITS_ONE_ATTEMPT, countedToo = false)

    @Test fun countedPolicyWipeAtALaterStartLeavesNothingAtRestOfAPlainSaveWaitingBehindASync() =
        plainSaveWaitingThen(Road.COUNTED_WIPE_AT_A_LATER_START, countedToo = false)

    @Test fun policyWipeAfterItsOneAttemptLeavesNothingAtRestOfASaveEndedJustAfterItsFirstFilePutAndItsAttemptCarriesTheSaveOnce() =
        fileSaveFrozenThen(Road.WIPE_AFTER_ITS_ONE_ATTEMPT)

    @Test fun countedPolicyWipeAtALaterStartLeavesNothingAtRestOfASaveEndedJustAfterItsFirstFilePut() =
        fileSaveFrozenThen(Road.COUNTED_WIPE_AT_A_LATER_START)

    @Test fun aKeptStoreRefusingTheRecordAtThePressFailsAPlainSaveBeforeAnythingIsSentWithNoHalfRecord() = runBlocking<Unit> {
        withTimeout(120_000) {
            val kept = HookedKept(RestoredStopRig.Records())
            val e = hookedEnv(kept)
            e.copyAtRest()
            val c = assertNotNull(e.app.content, "bed: the keys are live")
            val id = c.state.items.single { it.name == "Bank" }.itemId
            assertEquals(ActionResult.Ok, c.saveLogin(id, bank("pw-one"), null), "bed: an ordinary save of Bank is made")
            val ordinary = c.state.notice
            val takenBefore = e.server.takenIds.size
            val bytesBefore = keptBytes(kept.inner)
            kept.keptWrites = 0
            kept.refuseKept = true
            val answer = runCatching { c.saveLogin(id, bank("pw-two"), null) }
            kept.refuseKept = false
            val asked = kept.keptWrites
            val taken = e.server.takenIds.size - takenBefore
            val bytesAfter = keptBytes(kept.inner)
            val files = filesAtRest(kept.inner)
            val said = c.state.notice
            assertTrue(asked > 0,
                "the kept store is asked to write the record of the save at its press (then: $answer, taken $taken, files $files, said: $said)")
            assertEquals(ActionResult.Failed("This device couldn't keep a copy of the save, so nothing was saved. Free some space, then try again."), answer.getOrNull(), "the refused record fails the save before anything moves: $answer")
            assertEquals(0, taken, "nothing is sent")
            assertEquals(bytesBefore, bytesAfter, "no half record of the save is left at rest")
            assertEquals(0, files, "no file of the save is at rest")
            assertEquals(ordinary, said, "nothing else is said: the notice is as the ordinary save left it")
        }
    }

    @Test fun aFilePutRefusedAfterTheRecordFailsTheSaveWithNoKeptSaveLeftAndNothingSaidAtTheNextOpening() = runBlocking<Unit> {
        withTimeout(120_000) {
            val kept = HookedKept(RestoredStopRig.Records())
            val e = hookedEnv(kept).also { it.server.fileMaxBytes = 1_000_000 }
            e.copyAtRest()
            val c = assertNotNull(e.app.content)
            val id = c.state.items.single { it.name == "Bank" }.itemId
            c.openAttachmentDraft(id)
            assertEquals(ActionResult.Ok, c.addAttachment("a.txt", "bytes of a".encodeToByteArray()), "bed: a file is added in the editor")
            var refused: String? = null
            var record = 0
            kept.refusePut = { name ->
                refused = name
                record = keptAtRest(kept.inner)
            }
            val answer = runCatching { c.saveLogin(id, login("Bank"), null) }
            kept.refusePut = null
            // The next opening: a restart over the stores at rest, unlocked and synced.
            val r = RestoredStopRig.env(crypto, from = e)
            r.unlock()
            val c2 = assertNotNull(r.app.content, "bed: the next opening is unlocked")
            val waiting = c2.keptSavesWaiting()
            assertEquals(ActionResult.Ok, c2.syncQuietly(), "bed: the next opening syncs")
            val said = c2.state.notice
            assertNotNull(refused, "presence: the save reached the setting aside of its file")
            assertTrue(refused!!.endsWith(ContentStores.FILES), "presence: that put is a file set aside: $refused")
            assertTrue(record > 0,
                "the record of the save is at rest when its file is put (then: $answer, kept saves waiting at the next opening $waiting, said: $said)")
            assertEquals(ActionResult.Failed(ContentCopy.FILE_NOT_SET_ASIDE), answer.getOrNull(), "the refused file put fails the save: $answer")
            assertEquals(0, waiting, "no kept save of it is left at rest")
            val givenUp = ContentCopy.keptSaveGivenUp("Bank", false, 1, ContentCopy.KEPT_FILE_NOT_ON_DEVICE)
            assertTrue(said?.contains(givenUp) != true, "the next opening says nothing of the save: $said")
        }
    }
}
