package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.VaultActionResult
import io.silencelen.andvari.core.app.content.ContentCopy
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.client.items.ItemFailure
import io.silencelen.andvari.core.client.items.ItemRefusal
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.crypto.createCryptoProvider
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
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A plain save of an item in a shared vault, pressed while a sync runs, outlives the process that ends in its wait as one
 * sealed record at rest; the vault then leaves this device by a verified departure (its owner's signed deletion, the
 * server serving nothing of it any more, its copy held on the device):
 *
 * - when the vault has left before the next opening's first sync gets through, the save is given up: nothing of it is
 *   sent, no record of it stays at rest, and it is said once, in words true for a save with no files;
 * - when the next opening lands it first, online, or offline and then online, removing the departed vault from this
 *   device leaves nothing of that save at rest.
 *
 * The first process is left where it ended (never resumed, locked or closed); the next starts over the stores as they lie
 * at rest. Each scene notes what it meets as it goes and checks it at its end, what lay at rest when the process ended
 * first before anything that must be gone.
 */
class PlainEarlyRecordWhenItsVaultLeavesTest {
    private val crypto = createCryptoProvider()
    private val k = HeldWipeSteps(crypto)

    /** Bank as saved, with its password changed. */
    private val changed = LoginInput("Bank", "me", "pw-new", listOf("https://Bank.test"), "", "", false)

    /** The pressed save as it lies at rest when the process ends in its wait. */
    private val earlyAtRest = "kept saves at rest 1, sealed record at rest true"

    /** Nothing of a kept save at rest. */
    private val nothingAtRest = "kept saves 0, files set aside 0"

    /** One device: its stores and cache files, its kept records and files, and a call per route the server meets next. */
    private class OneDevice(val d: HeldWipeDevice) {
        val records = RestoredStopRig.Records()
        val queue = InMemorySaveQueue()

        /** Run once, at the route's next request, before the server answers it. */
        val during = HashMap<WireRoute, suspend () -> Unit>()
    }

    /** The device, with a shared vault "Family" made here and Bank saved into it and synced. */
    private class Bed(val v: OneDevice, val vaultId: String, val itemId: String)

    /** A process over [v]'s stores as they lie at rest now: the first, or the next after the one before ended where it was. */
    private fun process(v: OneDevice) {
        val d = v.d
        val caller = { runCatching { d.app.keeper.session?.userId }.getOrNull() }
        val inner = d.home.client(caller)
        val wire = object : WireClient by inner {
            override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> {
                v.during.remove(route)?.invoke()
                return inner.call(route, pathParams, query, bodyJson, authenticated, decode)
            }
        }
        val engine = AppEngine(AppPlatform.ANDROID, "Pixel", BearerTransport(mapOf(d.home.instance.origin to wire)), d.state, d.secure, crypto,
            { d.home.instance.now }, baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
            cacheFiles = d.files, keepsAtRest = { true }, contentStores = ContentStores(crypto, v.records, v.queue), keyWrap = null, clocks = null)
        EngineAppApi(engine).also {
            d.app = it
            it.linksFlow.answersPollMs = Long.MAX_VALUE
            it.start()
        }
    }

    private suspend fun bed(): Bed {
        val v = OneDevice(HeldWipeDevice(listOf(k.server())))
        process(v)
        val d = v.d
        k.signedUpAtRest(d)
        assertEquals(VaultActionResult.DONE, d.app.vaults.createVault("Family"), "bed: a shared vault is made")
        val vaultId = d.home.logs.keys.last()
        val c = assertNotNull(d.app.content)
        assertEquals(ActionResult.Ok, c.saveLogin(null, k.login("Bank"), vaultId), "bed: Bank is saved into it")
        assertEquals(ActionResult.Ok, c.syncQuietly(), "bed: synced")
        val itemId = d.home.items.values.single { it.vaultId == vaultId }.itemId
        assertEquals(0, c.itemDetail(itemId)?.previousPasswords, "bed: no earlier password yet")
        return Bed(v, vaultId, itemId)
    }

    /**
     * The edit of Bank pressed while a sync runs, whose pull the server never answers, and the process ended in the save's
     * wait. Answers what lay at rest of the save then: the kept saves read from the device's kept records, and whether a
     * sealed kept-saves record is there.
     */
    private suspend fun pressedAndEnded(b: Bed, side: CoroutineScope): String {
        val d = b.v.d
        val c = assertNotNull(d.app.content)
        val takenBefore = d.home.taken.size
        val fired = CompletableDeferred<Unit>()
        b.v.during[WireRoute.SYNC] = {
            fired.complete(Unit)
            CompletableDeferred<Unit>().await()
        }
        side.launch { runCatching { c.syncQuietly() } }
        assertTrue(fired.isCompleted, "presence: a sync runs and the server holds its pull")
        var answer: Result<ActionResult>? = null
        side.launch { answer = runCatching { c.saveLogin(b.itemId, changed, b.vaultId) } }
        assertNull(answer, "presence: the save was pressed and waits behind the running sync")
        assertEquals(takenBefore, d.home.taken.size, "presence: nothing of the save reached the server")
        // The process ends here, in the wait: nothing of it runs again.
        val sealed = b.v.records.records.any { (name, r) -> name.endsWith(ContentStores.KEPT_SAVES) && r.read() != null }
        return "kept saves at rest ${c.keptSavesWaiting()}, sealed record at rest $sealed"
    }

    /** The next process over the stores at rest, opened. */
    private suspend fun nextOpening(v: OneDevice) {
        process(v)
        k.unlock(v.d)
        k.runEnds(v.d)
    }

    /** The vault's owner, this account, deletes it here: the server holds the signed deletion. */
    private suspend fun ownerDeletes(b: Bed) {
        val a = b.v.d.app
        val vault = assertNotNull(a.snapshot.account).vaults.single { it.vaultId == b.vaultId }
        assertEquals(VaultActionResult.DONE, a.vaults.deleteVault(vault), "bed: the owner deletes the vault")
        assertTrue(b.v.d.home.deleted(b.vaultId), "bed: the server holds the signed deletion")
    }

    /** Whether the open content holds the vault's copy, readable, as a vault that left. */
    private fun held(b: Bed): Boolean = assertNotNull(b.v.d.app.content).state.held.any { it.vaultId == b.vaultId && it.readable }

    /** The vault leaves by a verified departure: its owner deletes it, signed; the server serves nothing of it; its copy is held. */
    private suspend fun departs(b: Bed) {
        val d = b.v.d
        ownerDeletes(b)
        assertEquals(ActionResult.Ok, assertNotNull(d.app.content).syncQuietly(), "bed: synced after the deletion")
        d.home.gone[b.vaultId] = "deleted"
        assertEquals(ActionResult.Ok, assertNotNull(d.app.content).syncQuietly(), "bed: synced once the server serves nothing of it")
        assertTrue(held(b), "bed: the departed vault's copy is held on this device")
    }

    /** The departed vault is removed from this device: its held copy goes. */
    private fun removed(b: Bed) {
        val c = assertNotNull(b.v.d.app.content)
        assertEquals(ActionResult.Ok, c.removeFromDevice(b.vaultId), "bed: the departed vault is removed from this device")
        assertTrue(c.state.held.none { it.vaultId == b.vaultId }, "bed: its held copy is gone")
    }

    /** What lies at rest of kept saves now: the kept saves the open content reads, and every file set aside for one. */
    private fun atRest(v: OneDevice): String {
        val files = v.records.blobs.filterKeys { it.endsWith(ContentStores.FILES) }.values.sumOf { it.ids().count() }
        return "kept saves ${assertNotNull(v.d.app.content).keptSavesWaiting()}, files set aside $files"
    }

    @Test fun aPlainSaveWhoseSharedVaultLeftBeforeTheNextOpeningIsGivenUpUnsentAndSaidOnceInWordsForASaveWithNoFiles() = runBlocking<Unit> {
        val side = CoroutineScope(Dispatchers.Unconfined)
        try {
            withTimeout(120_000) {
                val b = bed()
                val early = pressedAndEnded(b, side)
                val d = b.v.d
                val taken = d.home.taken.size
                // The next process opens while no sync gets through, and the vault leaves before its first sync does.
                d.home.down = true
                nextOpening(b.v)
                ownerDeletes(b)
                d.home.gone[b.vaultId] = "deleted"
                d.home.down = false
                val c = assertNotNull(d.app.content)
                assertEquals(ActionResult.Ok, c.syncQuietly(), "bed: the next opening's first sync")
                assertTrue(held(b), "bed: the departed vault's copy is held on this device")
                val sent = d.home.taken.size - taken
                val kept = c.keptSavesWaiting()
                val said = c.state.notice
                // The screen shows the line: a notice of a loss is kept until a screen has shown it.
                c.noticeShown(assertNotNull(c.state.noticeToken, "presence: the line stood on the screen"))
                // A second opening.
                d.app.lock()
                k.unlock(d)
                k.runEnds(d)
                val c2 = assertNotNull(d.app.content)
                assertEquals(ActionResult.Ok, c2.syncQuietly(), "bed: a second opening syncs")
                val saidAgain = c2.state.notice
                val sentAgain = d.home.taken.size - taken

                val why = ContentCopy.forFailure(ItemFailure.NotAllowed(ItemRefusal.ITEM_GONE), ContentCopy.During.SAVE)
                val line = ContentCopy.keptSaveGivenUp("Bank", false, 0, why)
                assertEquals(earlyAtRest, early, "the pressed save lay at rest as one sealed record when the process ended")
                assertEquals(0, sent, "nothing of the save is sent to the vault that left")
                assertEquals(0, kept, "the save given up leaves no kept record at rest")
                assertEquals(line, said, "the next opening says the save was given up, its item no longer here once its vault was deleted")
                assertFalse(said.orEmpty().contains("file", ignoreCase = true), "the line names no files for a save with none: $said")
                assertFalse(saidAgain.orEmpty().contains(line), "said once: a second opening says nothing of it: $saidAgain")
                assertEquals(0, sentAgain, "nothing of it is sent at a second opening either")
            }
        } finally {
            side.cancel()
        }
    }

    /** The password the server's item of [b] holds, opened from its blob with the vault's key this device holds while it is open; null for none. */
    private fun passwordOnServer(b: Bed): String? {
        val item = b.v.d.home.items[b.itemId]?.takeIf { !it.deleted && it.blob != null } ?: return null
        return assertNotNull(b.v.d.app.vault, "bed: the vault is open").logs.withKey(b.vaultId) { vk ->
            runCatching { io.silencelen.andvari.core.client.items.ItemCodec(crypto).open(vk, item).login?.password }.getOrNull()
        }
    }

    @Test fun aPlainSaveLandedOnlineAtTheNextOpeningLeavesNothingAtRestOnceItsDepartedVaultIsRemovedFromTheDevice() = runBlocking<Unit> {
        val side = CoroutineScope(Dispatchers.Unconfined)
        try {
            withTimeout(120_000) {
                val b = bed()
                val early = pressedAndEnded(b, side)
                val d = b.v.d
                val taken = d.home.taken.size
                // The next process opens online, the vault still open to this device.
                nextOpening(b.v)
                val c = assertNotNull(d.app.content)
                assertEquals(ActionResult.Ok, c.syncQuietly(), "bed: the next opening syncs")
                val landed = "taken ${d.home.taken.size - taken}, the server's item holds ${passwordOnServer(b)}"
                val keptAfter = c.keptSavesWaiting()
                departs(b)
                removed(b)
                val left = atRest(b.v)

                assertEquals(earlyAtRest, early, "the pressed save lay at rest as one sealed record when the process ended")
                assertEquals("taken 1, the server's item holds pw-new", landed, "the next opening, online, lands the save once")
                assertEquals(0, keptAfter, "the landed save leaves no kept record at rest")
                assertEquals(nothingAtRest, left, "removing the departed vault from this device leaves nothing of the save at rest")
            }
        } finally {
            side.cancel()
        }
    }

    @Test fun aPlainSaveAtAnOfflineNextOpeningStaysKeptAtRestThenLandsOnceOnlineAndLeavesNothingAtRestOnceRemoved() = runBlocking<Unit> {
        val side = CoroutineScope(Dispatchers.Unconfined)
        try {
            withTimeout(120_000) {
                val b = bed()
                val early = pressedAndEnded(b, side)
                val d = b.v.d
                val taken = d.home.taken.size
                // The next process opens offline: nothing answers it.
                d.home.offline = true
                nextOpening(b.v)
                val c = assertNotNull(d.app.content)
                assertTrue(c.syncQuietly() != ActionResult.Ok, "bed: the next opening's sync gets no answer offline")
                val waiting = assertNotNull(d.app.vault).queued().pending.filter { it.itemId == b.itemId }.map { it.mutationId }
                val whileOffline = "kept saves ${c.keptSavesWaiting()}, queued changes of the item ${waiting.size}"
                // Online again.
                d.home.offline = false
                assertEquals(ActionResult.Ok, c.syncQuietly(), "bed: the opening syncs once online")
                val newIds = d.home.taken.drop(taken)
                val landed = "taken ${newIds.size}, the server's item holds ${passwordOnServer(b)}"
                departs(b)
                removed(b)
                val left = atRest(b.v)

                assertEquals(earlyAtRest, early, "the pressed save lay at rest as one sealed record when the process ended")
                assertEquals("kept saves 1, queued changes of the item 0", whileOffline,
                    "offline, the next opening keeps the save's record at rest, counted, until a sync gets through")
                assertEquals("taken 1, the server's item holds pw-new", landed, "online, the first sync that gets through lands the save once")
                assertEquals(nothingAtRest, left, "removing the departed vault from this device leaves nothing of the save at rest")
            }
        } finally {
            side.cancel()
        }
    }
}
