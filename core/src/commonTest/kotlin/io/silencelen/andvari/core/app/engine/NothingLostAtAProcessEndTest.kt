package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.BlobStore
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.content.ContentCopy
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.content.KeptStorage
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.login
import io.silencelen.andvari.core.app.engine.RestoredStopRig.unlock
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.items.ItemCodec
import io.silencelen.andvari.core.client.items.copyOut
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.iphone.Crashes
import io.silencelen.andvari.core.iphone.IphoneTrustModel
import io.silencelen.andvari.core.iphone.model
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
 * A save the person pressed is not lost when the process ends before the save is queued. Each scene first shows that
 * the save stood in that window; then the process ends there: the first process is left as it is (never resumed, locked
 * or closed), and the next process starts over the stores as they lie at rest at that moment. The next opening must land
 * the edit once, or name the save.
 */
class NothingLostAtAProcessEndTest {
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

    /**
     * What the next opening shows: the changes the server took in it, the item's earlier passwords and files, the line said;
     * and the server's item opened from its blob: the password it holds, and whether it names the file a.txt while the
     * server holds that file's bytes.
     */
    private class Look(val env: RestoredStopRig.Env, val taken: Int, val earlier: Int?, val files: Int?, val notice: String?, val onServer: String?, val fileOnServer: Boolean)

    /** The next process over [e]'s stores as they lie at rest now: unlocked and synced, then read for the item [id]. */
    private suspend fun nextOpening(e: RestoredStopRig.Env, id: String): Look {
        val r = RestoredStopRig.env(crypto, from = e)
        val taken = r.server.takenIds.size
        r.unlock()
        val c = assertNotNull(r.app.content, "bed: the next opening is unlocked")
        assertEquals(ActionResult.Ok, c.syncQuietly(), "bed: the next opening syncs")
        val vk = assertNotNull(r.app.keeper.established?.account?.personalVk, "bed: the next opening holds the vault's key").copyOut()
        val item = r.server.items.firstOrNull { it.itemId == id }
        val doc = item?.takeIf { !it.deleted && it.blob != null }?.let { runCatching { ItemCodec(crypto).open(vk, it) }.getOrNull() }
        val file = doc?.attachments?.singleOrNull { it.name == "a.txt" }
        // The file's own bytes: the server's blob of it, opened under the file's own key, holds what was added. A blob that
        // does not open reads null and fails the check.
        val bytes = file?.let { f ->
            r.server.files[f.id]?.let { body ->
                runCatching {
                    io.silencelen.andvari.core.crypto.Attachments.decrypt(
                        crypto, io.silencelen.andvari.core.crypto.Bytes.fromB64(f.fileKey),
                        body.copyOfRange(0, io.silencelen.andvari.core.crypto.Attachments.HEADER_BYTES),
                        body.copyOfRange(io.silencelen.andvari.core.crypto.Attachments.HEADER_BYTES, body.size),
                    )
                }.getOrNull()
            }
        }
        val fileOnServer = file != null && item?.attachmentIds?.contains(file.id) == true && bytes?.contentEquals("bytes of a".encodeToByteArray()) == true
        return Look(r, r.server.takenIds.size - taken, c.itemDetail(id)?.previousPasswords,
            item?.attachmentIds?.size, c.state.notice, doc?.login?.password, fileOnServer)
    }

    /** The device's kept records and files, with a call at the first file put after [onPut] is set. */
    private class HookedKept(val inner: RestoredStopRig.Records) : KeptStorage by inner {
        var onPut: ((String) -> Unit)? = null
        override fun blobs(name: String): BlobStore {
            val base = inner.blobs(name)
            return object : BlobStore by base {
                override fun put(id: String, bytes: ByteArray): Boolean {
                    onPut?.let {
                        onPut = null
                        it(name)
                    }
                    return base.put(id, bytes)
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

    @Test fun aPlainSaveWaitingBehindARunningSyncLandsOnceAfterTheProcessEndsInTheWait() = runBlocking<Unit> {
        val side = CoroutineScope(Dispatchers.Unconfined)
        try {
            withTimeout(120_000) {
                val e = RestoredStopRig.env(crypto)
                e.copyAtRest()
                val c = assertNotNull(e.app.content)
                val id = c.state.items.single { it.name == "Bank" }.itemId
                assertEquals(0, c.itemDetail(id)?.previousPasswords, "bed: no earlier password yet")
                val takenBefore = e.server.takenIds.size
                val h = hold(e, side)
                assertTrue(h.fired.isCompleted, "presence: a sync runs and the server holds its pull")
                var answer: Result<ActionResult>? = null
                side.launch { answer = runCatching { c.saveLogin(id, changed, null) } }
                assertNull(answer, "presence: the save was pressed and waits behind the running sync")
                assertEquals(takenBefore, e.server.takenIds.size, "presence: nothing of the save reached the server")
                // The process ends here, in the wait.
                val look = nextOpening(e, id)
                assertEquals("taken 1, the server's item holds pw-new", "taken ${look.taken}, the server's item holds ${look.onServer}",
                    "nothing lost: the edit pressed before the process ended lands once at the next opening")
            }
        } finally {
            side.cancel()
        }
    }

    @Test fun aSaveWithAFileEndedAtItsFirstFileSetAsideIsLandedOrNamedAtTheNextOpening() = runBlocking<Unit> {
        withTimeout(120_000) {
            val kept = HookedKept(RestoredStopRig.Records())
            val e = hookedEnv(kept).also { it.server.fileMaxBytes = 1_000_000 }
            e.copyAtRest()
            val c = assertNotNull(e.app.content)
            val id = c.state.items.single { it.name == "Bank" }.itemId
            c.openAttachmentDraft(id)
            assertEquals(ActionResult.Ok, c.addAttachment("a.txt", "bytes of a".encodeToByteArray()), "bed: a file is added in the editor")
            assertEquals(0, e.server.items.first { it.itemId == id }.attachmentIds.size, "bed: the item has no file on the server yet")
            var reached: String? = null
            var look: Look? = null
            var fault: Throwable? = null
            kept.onPut = { name ->
                reached = name
                // The process ends here, as the first file is being set aside: the next process starts over the stores now.
                try {
                    look = runBlocking { withTimeout(60_000) { nextOpening(e, id) } }
                } catch (t: Throwable) {
                    fault = t
                }
            }
            runCatching { c.saveLogin(id, login("Bank"), null) }
            kept.onPut = null
            assertNotNull(reached, "presence: the save reached the first of its files being set aside")
            assertTrue(reached!!.endsWith(ContentStores.FILES), "presence: that put is a file set aside: $reached")
            fault?.let { throw it }
            val l = assertNotNull(look, "bed: the next opening was read")
            val named = ContentCopy.keptSaveGivenUp("Bank", false, 1, ContentCopy.KEPT_FILE_NOT_ON_DEVICE)
            val landed = l.taken == 1 && l.files == 1 && l.fileOnServer
            val said = l.notice?.contains(named) == true
            assertTrue(landed || said,
                "nothing lost: the save with a file is landed once or named at the next opening (taken ${l.taken}, files ${l.files}, the file named and held on the server ${l.fileOnServer}, said: ${l.notice})")
        }
    }

    @Test fun aPlainSaveThroughTheIphoneBridgeWaitingBehindARunningSyncLandsOnceAfterTheProcessEndsInTheWait() = runBlocking<Unit> {
        val side = CoroutineScope(Dispatchers.Unconfined)
        val crashes = Crashes()
        try {
            withTimeout(120_000) {
                val e = RestoredStopRig.env(crypto)
                e.copyAtRest()
                val c = assertNotNull(e.app.content)
                val id = c.state.items.single { it.name == "Bank" }.itemId
                assertEquals(0, c.itemDetail(id)?.previousPasswords, "bed: no earlier password yet")
                val m = model(e.app, crashes)
                m.openItem(id)
                m.openItemEditor(id)
                val shown = assertNotNull(m.itemOnShow.value, "bed: the item is on show")
                val editor = assertNotNull(shown.editor, "bed: its editor is open")
                val takenBefore = e.server.takenIds.size
                val h = hold(e, side)
                assertTrue(h.fired.isCompleted, "presence: a sync runs and the server holds its pull")
                var answer: ActionResult? = null
                val job = m.saveItemAnswering(id, shown.opening, editor.number, "Bank", mapOf(IphoneTrustModel.EditField.PASSWORD to "pw-new")) { answer = it }
                assertNotNull(job, "presence: the bridge took the save")
                assertTrue(job.isActive && answer == null, "presence: the save was pressed and waits behind the running sync")
                assertEquals(takenBefore, e.server.takenIds.size, "presence: nothing of the save reached the server")
                // The process ends here, in the wait.
                val look = nextOpening(e, id)
                assertEquals("taken 1, the server's item holds pw-new", "taken ${look.taken}, the server's item holds ${look.onServer}",
                    "nothing lost: the edit pressed through the bridge before the process ended lands once at the next opening")
            }
        } finally {
            side.cancel()
            crashes.scope.cancel()
        }
    }

    @Test fun aLockWhileAPlainSaveWaitsBehindARunningSyncNotesNothingUnsavedAndTheSaveLandsOnceAndIsSaidOnce() = runBlocking<Unit> {
        val side = CoroutineScope(Dispatchers.Unconfined)
        try {
            withTimeout(120_000) {
                val e = RestoredStopRig.env(crypto)
                e.copyAtRest()
                val c = assertNotNull(e.app.content)
                val id = c.state.items.single { it.name == "Bank" }.itemId
                assertEquals(0, c.itemDetail(id)?.previousPasswords, "bed: no earlier password yet")
                val takenBefore = e.server.takenIds.size
                val h = hold(e, side)
                assertTrue(h.fired.isCompleted, "presence: a sync runs and the server holds its pull")
                var answer: Result<ActionResult>? = null
                side.launch { answer = runCatching { c.saveLogin(id, changed, null) } }
                assertNull(answer, "presence: the save was pressed and waits behind the running sync")
                e.app.lock()
                h.release.complete(Unit)
                val a = assertNotNull(answer, "presence: the lock ended the save's wait")
                assertTrue(a.getOrNull() != ActionResult.Ok, "presence: the lock came before the save was made: $a")
                assertEquals(takenBefore, e.server.takenIds.size, "presence: nothing of the save reached the server")
                val notes = e.records.records.filter { it.key.endsWith(ContentStores.UNSAVED) && it.value.bytes != null }.keys
                assertTrue(notes.isEmpty(), "nothing lost: the lock leaves no note of an unsaved change at rest, the save is kept instead: $notes")
                // The process ends here, locked, before any unlock.
                val look = nextOpening(e, id)
                assertEquals("taken 1, the server's item holds pw-new, said: ${ContentCopy.KEPT_SAVE_DONE}",
                    "taken ${look.taken}, the server's item holds ${look.onServer}, said: ${look.notice}",
                    "nothing lost: the save cut by the lock lands once and is said as done, with no unsaved note")
                val r = look.env
                val takenThen = r.server.takenIds.size
                r.app.lock()
                r.unlock()
                val c2 = assertNotNull(r.app.content)
                assertEquals(ActionResult.Ok, c2.syncQuietly())
                assertTrue(c2.state.notice != ContentCopy.KEPT_SAVE_DONE, "said once: ${c2.state.notice}")
                assertEquals(takenThen, r.server.takenIds.size, "taken once")
            }
        } finally {
            side.cancel()
        }
    }
}
