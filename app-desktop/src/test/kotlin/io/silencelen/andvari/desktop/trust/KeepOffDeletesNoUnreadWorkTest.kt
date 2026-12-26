package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.DesktopAppApi
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.KeepOffCheck
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.engine.AppEngine
import io.silencelen.andvari.core.app.engine.EngineDesktopAppApi
import io.silencelen.andvari.core.app.engine.SqliteVaultCacheFiles
import io.silencelen.andvari.core.app.engine.VaultCacheFiles
import io.silencelen.andvari.core.app.fromOffer
import io.silencelen.andvari.core.client.JsonDeviceState
import io.silencelen.andvari.core.client.VaultCache
import io.silencelen.andvari.core.client.items.MovePlan
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.net.passOn
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.ClientPolicy
import io.silencelen.andvari.core.model.wire.MutationOp
import io.silencelen.andvari.core.model.wire.MutationResult
import io.silencelen.andvari.core.model.wire.MutationStatus
import io.silencelen.andvari.core.model.wire.PushRequest
import io.silencelen.andvari.core.model.wire.PushResponse
import io.silencelen.andvari.core.model.wire.SignupMode
import io.silencelen.andvari.core.model.wire.SignupPolicy
import io.silencelen.andvari.core.model.wire.SyncItem
import io.silencelen.andvari.core.model.wire.SyncResponse
import io.silencelen.andvari.core.model.wire.SyncVault
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Turning "Keep me signed in" off asks before it deletes unsent work it has not read: kept saves, kept moves, a save's
 * set-aside files, backup restores, the offer's sends and the lines not yet shown. Over the real engine and this
 * computer's real files:
 * - the vault open, a record of that work there and unreadable (a folder in place of its file): the question is shown
 *   first, with the open line; readable records are carried into memory as before, with no question;
 * - a restart into the lock screen, never unlocked, a readable record of that work at rest: the question is shown first,
 *   with the locked line;
 * - a copy stopped at a jump of the server's counter too: the stopped copy's line first, unchanged, then the open line.
 * It is the existing question. Cancel deletes nothing: every file under the app's folder stays as it was, by path and
 * sha256, and the switch stays on. Yes deletes what the switch-off deletes today and nothing more: what remains is what
 * the same switch-off leaves in a world without that work. The record of what a lock cut short (kinds and numbers only)
 * is no such work: it is kept through the switch-off, as at a sign-out, so the next unlock still tells it. The two lines
 * are the approved texts, copied in as literals.
 */
class KeepOffDeletesNoUnreadWorkTest {
    private companion object {
        const val EMAIL = "alice@example.com"
        const val RESTORED_STOP = "restore.stopped"

        /** The approved line while the vault is open and a record of unfinished work cannot be read. */
        const val OPEN_LINE = "andvari can't read some saves, changes or messages this computer kept for later, so it can't tell what's waiting. Turning this off deletes them for good, and a backup file doesn't have them. Cancel to keep them here."

        /** The approved line while the vault is locked and a record of unfinished work lies on this computer. */
        const val LOCKED_LINE = "While the vault is locked, andvari can't tell what saves, changes or messages this computer kept for later. Turning this off now deletes them for good. To keep them, cancel and unlock first."

        /** A line of loss the person has not seen yet. */
        const val LOSS_LINE = "A change to Doc wasn't saved."
    }

    private val crypto = createCryptoProvider()
    private val strong = "correct horse Battery 9 staple"

    /** The model's item server, with room for a save's file; an upload of one gets no answer (the bytes call's default). */
    private class ItemServer(private val instance: FakeInstance) : WireClient {
        override val origin: String get() = instance.origin
        var rev = 1L
        val items = ArrayList<SyncItem>()

        /** Once set, a push gets no answer: the request went and nothing came back (a timeout), and the server keeps none of it. */
        var answersLost = false

        private fun policy(): String = WireJson.json.encodeToString(
            ClientPolicy.serializer(),
            ClientPolicy(emptyMap(), KdfParams.DEFAULT, 300, 30, true, 3600, 30, 1_000_000, 1_000_000, instance.now, SignupPolicy(SignupMode.OPEN, false, true, 0), false),
        )

        override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, null, authenticated, decode)

        override suspend fun <T> callProved(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            callAsSent(route, pathParams, query, bodyJson, proof, authenticated, decode)

        private suspend fun <T> callAsSent(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> =
            when (route) {
                WireRoute.CLIENT_POLICY -> WireResult.Ok(decode(policy()), 200)
                WireRoute.SYNC -> {
                    val since = query?.substringAfter("since=")?.toLongOrNull() ?: 0L
                    val pv = instance.accounts.values.lastOrNull()?.personalWrap?.vaultId
                    val vaults = pv?.let { listOf(SyncVault(it, "personal", 1, "", instance.now)) }.orEmpty()
                    val r = SyncResponse(rev, since == 0L, vaults, emptyList(), items.filter { it.rev > since }, emptyList(), emptyList(), 0, 0, lastJumpRev = null)
                    WireResult.Ok(decode(WireJson.json.encodeToString(SyncResponse.serializer(), r)), 200)
                }
                WireRoute.PUSH -> if (answersLost) WireResult.NoAnswer(NoAnswerKind.TIMEOUT) else {
                    val b = WireJson.json.decodeFromString(PushRequest.serializer(), bodyJson!!)
                    val results = b.mutations.map { m ->
                        rev++
                        items.removeAll { it.itemId == m.itemId }
                        val up = m.item
                        items += SyncItem(m.itemId, m.vaultId, rev, instance.now, instance.now, m.op == MutationOp.DELETE, false,
                            up?.formatVersion ?: 1, up?.attachmentIds.orEmpty(), up?.blob)
                        MutationResult(m.mutationId, MutationStatus.APPLIED, rev)
                    }
                    WireResult.Ok(decode(WireJson.json.encodeToString(PushResponse.serializer(), PushResponse(rev, results))), 200)
                }
                else -> instance.passOn(route, pathParams, query, bodyJson, proof, authenticated, decode)
            }
    }

    private class Recording(private val inner: VaultCacheFiles) : VaultCacheFiles by inner {
        var last: Pair<String, String>? = null
        override fun open(fileName: String, userId: String): VaultCache {
            last = fileName to userId
            return inner.open(fileName, userId)
        }
    }

    /** One computer: the app's folder and the server it talks to, kept across a restart. */
    private class World(val dir: File, val instance: FakeInstance, val server: ItemServer)

    private class Run(val dir: File, val home: DesktopHome, val api: EngineDesktopAppApi, val m: TrustModel, val files: Recording, val server: ItemServer)

    /** What a switch-off left in a world without the unread work: the phase after it, and every path under the app's folder. */
    private class Left(val phase: AppPhase, val paths: Set<String>)

    private fun world(name: String): World {
        val instance = FakeInstance(crypto)
        return World(java.nio.file.Files.createTempDirectory("andvari-keepoff-nounread-$name").toFile(), instance, ItemServer(instance))
    }

    /** One start of the app over the world's folder, as the model and the real-stores restart tests build it. */
    private fun start(w: World): Run {
        val home = DesktopHome(w.dir, NoKeyStore, log = {}, keyStorePause = {})
        val files = Recording(home.cacheFiles)
        val api = EngineDesktopAppApi(
            AppEngine(
                platform = TrustSeam.desktopPlatform(), deviceName = "test", transport = BearerTransport(mapOf(w.instance.origin to w.server)),
                state = JsonDeviceState(home.stateFile()), secure = JsonDeviceState(home.secureFile), requestStore = JsonDeviceState(home.requestFile),
                crypto = crypto, clock = { w.instance.now }, baked = null, storeBuild = false, stores = null,
                main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
                cacheFiles = files, contentStores = home.content.stores, keepsAtRest = home::keepsAtRest,
            ),
        )
        home.consentWithdrawn = api::atRestConsentChanged
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }, HomeSignInKeeping(home), faultLog = {})
        m.start()
        m.onSnapshot(api.snapshot)
        return Run(w.dir, home, api, m, files, w.server)
    }

    private inline fun <reified T : EntryScreen> DesktopAppApi.at(): T = assertIs<T>(snapshot.entry, "on ${snapshot.entry}")

    private suspend fun signUp(a: DesktopAppApi) {
        a.entry.openOwnServer(a.at())
        assertEquals(ServerResult.DONE, a.entry.submitServerAddress(a.at(), "h.example"))
        assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(a.at()))
        assertEquals(ServerResult.DONE, a.entry.createAccountHere(a.at()))
        assertEquals(SignUpStartResult.DONE, a.entry.startSignUp(a.at(), EMAIL, true))
        assertEquals(CodeResult.DONE, a.entry.verifySignUpCode(a.at(), "482915"))
        assertEquals(CreateAccountResult.DONE, a.entry.createAccount(a.at(), NewAccountInput("", "Alice", strong, true)))
        val kit = a.at<EntryScreen.Kit>()
        val doc = assertNotNull(a.kit.kitDocument(kit.kit))
        a.kit.proceedToConfirm(kit.kit)
        val confirm = a.at<EntryScreen.Kit>().kit
        assertEquals(KitConfirmResult.DONE, a.kit.confirmKit(confirm, confirm.groupsToType.map { doc.groups[it - 1] }))
        assertEquals(AppPhase.UNLOCKED, a.snapshot.phase)
    }

    private fun login(name: String) = LoginInput(name, "me", "pw-$name", listOf("https://$name.test"), "", "", false)

    private suspend fun Run.unlock() {
        assertEquals(VaultUnlockResult.DONE, api.unlock(assertNotNull(api.snapshot.locked, "the lock screen is up"), strong))
        m.onSnapshot(api.snapshot)
    }

    private fun Run.lock() {
        api.lock()
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.LOCKED, api.snapshot.phase)
    }

    /** The copy's stop mark, written into the copy at rest as a jump of the server's counter leaves it. */
    private fun Run.writeMark() {
        val (name, user) = assertNotNull(files.last)
        val cache = SqliteVaultCacheFiles(home.cacheDir.absolutePath) { true }.open(name, user)
        try {
            val cursor = cache.cursor()
            cache.setClientState(RESTORED_STOP, "$cursor ${cursor + 1_000_000_000L}")
        } finally {
            cache.close()
        }
    }

    /** Signed up, the switch on for this account (a file only it can read: no key store here), a copy at rest, stopped or not. */
    private suspend fun Run.copyAtRest(stopped: Boolean = false) {
        signUp(api)
        m.onSnapshot(api.snapshot)
        m.setKeepSignIn(true)
        m.answerNoKeyStore(true)
        assertTrue(m.keepSignIn.value)
        lock()
        unlock()
        assertTrue(home.vaultFileOnDisk(), "the copy is at rest")
        val c = assertNotNull(api.content)
        assertEquals(ActionResult.Ok, c.saveLogin(null, login("Bank"), null))
        assertEquals(ActionResult.Ok, c.syncQuietly())
        lock()
        if (stopped) writeMark()
        unlock()
        assertEquals(if (stopped) 3 else 0, assertNotNull(api.snapshot.account).restoredStop.size, "the copy is stopped: $stopped")
    }

    /** The copy's key in its records' names (`kept-<key>-...` beside `vault-<key>.db`). */
    private fun Run.key(): String = assertNotNull(files.last).first.removePrefix("vault-").removeSuffix(".db")

    private fun sha256(b: ByteArray): String = java.security.MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    /** Every file and folder under the app's folder, by path (a folder ends in a slash), each file with its bytes' sha256. */
    private fun files(dir: File): Map<String, String> =
        dir.walkTopDown().filter { it != dir }.associate { f ->
            (f.relativeTo(dir).invariantSeparatorsPath + if (f.isDirectory) "/" else "") to (if (f.isFile) sha256(f.readBytes()) else "")
        }.toSortedMap()

    private fun paths(dir: File): Set<String> = files(dir).keys

    /** The lines the question draws, in order, as their English text. */
    private fun said(ask: KeepOffCheck): List<String> =
        keepOffParts(ask, contentOpen = true).filterIsInstance<KeepOffPart.Said>().map { it.line.english }

    private suspend fun Run.switchOff() {
        m.setKeepSignIn(false)?.join()
        m.onSnapshot(api.snapshot)
    }

    /** The switch turned off where there is no unread work: nothing is asked, and what it leaves is what it leaves today. */
    private suspend fun Run.switchedOffUnasked(what: String): Left {
        switchOff()
        assertNull(m.keepOffAsked.value, "$what: nothing is asked")
        assertFalse(m.keepSignIn.value, "$what: the switch goes off")
        return Left(api.snapshot.phase, paths(dir))
    }

    /** The vault open, its copy at rest and not stopped, no unfinished work: the switch-off as it is today. */
    private suspend fun openWithoutWork(): Left {
        val r = start(world("open-without"))
        r.copyAtRest()
        return r.switchedOffUnasked("open, no unfinished work")
    }

    /** A restart into the lock screen, the copy at rest and not stopped, no unfinished work: the switch-off as it is today. */
    private suspend fun lockedWithoutWork(): Left {
        val w = world("locked-without")
        val first = start(w)
        first.copyAtRest()
        first.lock()
        first.api.close()
        val s = start(w)
        assertEquals(AppPhase.LOCKED, s.api.snapshot.phase, "the restart opens on the lock screen")
        return s.switchedOffUnasked("locked after a restart, no unfinished work")
    }

    /** The vault open, its copy stopped, no unfinished work: the stopped copy's question as it is today, answered yes. */
    private suspend fun stoppedWithoutWork(): Left {
        val r = start(world("stopped-without"))
        r.copyAtRest(stopped = true)
        r.switchOff()
        assertNotNull(r.m.keepOffAsked.value, "the stopped copy is asked, as today")
        r.m.keepOffConfirmed()?.join()
        r.m.onSnapshot(r.api.snapshot)
        assertFalse(r.m.keepSignIn.value, "the stopped copy, yes: the switch goes off")
        return Left(r.api.snapshot.phase, paths(r.dir))
    }

    /**
     * The switch turned off: the question is shown first with [lines], the switch on and every file as it was while it is
     * up; Cancel puts it away, leaves the switch on and every file under the app's folder as it was, by path and sha256.
     */
    private suspend fun Run.askedThenCancel(lines: List<String>, what: String) {
        val before = files(dir)
        switchOff()
        val ask = assertNotNull(m.keepOffAsked.value, "$what: the switch-off asks first (switch on: ${m.keepSignIn.value}, phase: ${api.snapshot.phase}); before: ${before.keys}; remaining: ${paths(dir)}")
        assertEquals(lines, said(ask), "$what: the question's lines")
        assertTrue(m.keepSignIn.value, "$what: the switch stays on while it asks")
        assertEquals(before, files(dir), "$what: nothing is deleted while it asks")
        m.keepOffStay()
        m.onSnapshot(api.snapshot)
        assertNull(m.keepOffAsked.value, "$what: Cancel puts the question away")
        assertTrue(m.keepSignIn.value, "$what: Cancel leaves the switch on")
        assertEquals(before, files(dir), "$what: Cancel deletes nothing, every file as it was by path and sha256")
    }

    /** Asked again and answered yes: the switch goes off, and what remains is what the switch-off leaves without the work. */
    private suspend fun Run.yesDeletesWhatTheSwitchOffDeletes(without: Left, what: String) {
        switchOff()
        assertNotNull(m.keepOffAsked.value, "$what: asked again")
        m.keepOffConfirmed()?.join()
        m.onSnapshot(api.snapshot)
        assertNull(m.keepOffAsked.value, "$what: yes puts the question away")
        assertFalse(m.keepSignIn.value, "$what: yes turns the switch off")
        assertEquals(without.phase, api.snapshot.phase, "$what: yes leaves the app where the switch-off leaves it")
        assertEquals(without.paths, paths(dir), "$what: yes deletes what the switch-off deletes without that work, and nothing more")
    }

    /**
     * The open account's record [suffix], written through this computer's store, then made a thing that is there and
     * cannot be read: a folder in place of its file (for a save's file set, in place of one of its files).
     */
    private fun Run.unreadable(suffix: String): File {
        val name = "kept-${key()}$suffix"
        val f = if (suffix == ContentStores.FILES) {
            val id = java.util.UUID.randomUUID().toString()
            assertTrue(home.content.storage.blobs(name).put(id, byteArrayOf(1, 2, 3)), "bed: a file of the set is written")
            assertNotNull(dir.walkTopDown().firstOrNull { it.name == id && it.isFile && it.parentFile.name == name }, "bed: the set's file is on disk")
        } else {
            home.content.storage.record(name).write(byteArrayOf(1, 2, 3))
            assertNotNull(dir.walkTopDown().firstOrNull { it.name == name && it.isFile }, "bed: the record's file is on disk")
        }
        assertTrue(f.delete())
        assertTrue(f.mkdir())
        return f
    }

    private fun openOverUnreadable(suffix: String) = runBlocking<Unit> {
        val without = openWithoutWork()
        val r = start(world("open$suffix"))
        r.copyAtRest()
        val thing = r.unreadable(suffix)
        val what = "open, an unreadable $suffix record"
        r.askedThenCancel(listOf(OPEN_LINE), what)
        assertTrue(thing.exists(), "$what: the record stays after Cancel")
        assertEquals(AppPhase.UNLOCKED, r.api.snapshot.phase, "$what: the vault stays open after Cancel")
        r.yesDeletesWhatTheSwitchOffDeletes(without, what)
        assertFalse(thing.exists(), "$what: yes deletes the record, as the switch-off does today")
    }

    @Test
    fun openTheSwitchOffOverAnUnreadableFileSetAsksWithTheOpenLineCancelKeepsEveryFileYesDeletesAsToday() = openOverUnreadable(ContentStores.FILES)

    @Test
    fun openTheSwitchOffOverUnreadableRestoresAsksWithTheOpenLineCancelKeepsEveryFileYesDeletesAsToday() = openOverUnreadable(ContentStores.RESTORES)

    @Test
    fun openTheSwitchOffOverUnreadableKeptMovesAsksWithTheOpenLineCancelKeepsEveryFileYesDeletesAsToday() = openOverUnreadable(ContentStores.MOVES)

    @Test
    fun openTheSwitchOffOverUnreadableKeptSavesAsksWithTheOpenLineCancelKeepsEveryFileYesDeletesAsToday() = openOverUnreadable(ContentStores.KEPT_SAVES)

    @Test
    fun openTheSwitchOffOverUnreadableOfferSendsAsksWithTheOpenLineCancelKeepsEveryFileYesDeletesAsToday() = openOverUnreadable(ContentStores.OFFER_SENDS)

    @Test
    fun openTheSwitchOffOverUnreadableUnshownLinesAsksWithTheOpenLineCancelKeepsEveryFileYesDeletesAsToday() = openOverUnreadable(ContentStores.UNSHOWN_LINES)

    /** A new login with a file whose upload gets no answer: the save is kept to finish, in the account's kept-saves record. */
    private suspend fun Run.keepASave() {
        val c = assertNotNull(api.content)
        c.openAttachmentDraft(null)
        assertEquals(ActionResult.Ok, c.addAttachment("doc.bin", ByteArray(16) { (it * 3).toByte() }))
        assertIs<ActionResult.Failed>(c.saveLogin(null, login("Doc"), null))
        assertEquals(1, c.keptSavesWaiting(), "the save is kept to finish")
    }

    /**
     * A move into another vault kept to finish, as a lock that cut it short between the copy and the removal leaves it.
     * The bed only: the content's move store is reached by its field names through reflection, since no API makes a move
     * stop half way.
     */
    private fun Run.keepAMove() {
        val content = assertNotNull(api.content)
        val controller = content.javaClass.getDeclaredField("controller").apply { isAccessible = true }.get(content)
        val moves = controller.javaClass.getDeclaredField("moves").apply { isAccessible = true }.get(controller)
        val plan = MovePlan("plan-1", "item-1", "vault-1", 1L, "vault-2", "item-2", true, emptyList())
        val mint: () -> MovePlan? = { plan }
        val prepared = moves.javaClass.methods.first { it.name == "prepare" }.invoke(moves, "item-1", 1L, "vault-2", true, false, mint)
        assertEquals("Run", prepared?.javaClass?.simpleName, "the move is prepared")
        assertEquals(1, content.movesWaiting(), "the move is kept to finish")
    }

    /** The open content's controller, reached by its field name through reflection, for the beds below. */
    private fun Run.controller(): Any {
        val content = assertNotNull(api.content)
        return content.javaClass.getDeclaredField("controller").apply { isAccessible = true }.get(content)
    }

    /**
     * A first send of the weak-password offer's save that went and whose answer was lost, as its record holds it until the
     * settle sends it again. Made on the product's own road: the offer's form of the login Bank ([fromOffer]) is saved,
     * the content makes the send and writes its record before the put goes and marks it as the put goes, and this world's
     * server gives no answer to a push from then on. The bed's checks read the content's own record of the offer's sends,
     * reached by its field name through reflection, through its own calls, each picked by its name.
     */
    private suspend fun Run.keepAnOfferSend() {
        val c = assertNotNull(api.content)
        val bank = server.items.single().itemId
        server.answersLost = true
        assertIs<ActionResult.NotDone>(c.saveLogin(bank, login("Bank").fromOffer(), null), "bed: the put went and its answer was lost, so its end is not known")
        val controller = controller()
        val sends = assertNotNull(controller.javaClass.getDeclaredField("offerSends").apply { isAccessible = true }.get(controller), "bed: the content's offer sends")
        val held = sends.javaClass.methods.single { it.name == "held" }.invoke(sends) as Set<*>
        assertEquals(1, held.size, "bed: the send's record is written before it goes")
        assertEquals(held.single(), sends.javaClass.methods.single { it.name == "keptChangeId" }.invoke(sends, bank), "bed: the record holds the send as it went")
    }

    /**
     * A line of loss said and not yet seen, in the account's record of unshown lines. The bed only: the content's own
     * writer of that record is reached by its field name through reflection and writes it, sealed to the account as the
     * product seals it, since no road in this world gives a kept save up.
     */
    private fun Run.writeUnshownLines() {
        val controller = controller()
        val unshown = assertNotNull(controller.javaClass.getDeclaredField("unshown").apply { isAccessible = true }.get(controller), "bed: the content keeps unshown lines at rest")
        val write = unshown.javaClass.methods.single { it.name == "write" }
        val kind = assertNotNull(write.parameterTypes[1].enumConstants, "bed: the lines' kinds").first { (it as Enum<*>).name == "RECORDS" }
        assertEquals(true, write.invoke(unshown, listOf(LOSS_LINE), kind, emptyList<Any>()), "bed: the line is written, sealed")
    }

    /**
     * What the account's record of unshown lines says, opened the way the content opens it: the content's own reader of
     * that record, reached by its field name through reflection and its call picked by its name, reads it and opens it,
     * sealed to the account. Its lines, its kind (by name) and its notices where it opens as this account's lines; otherwise
     * the name of what the reading came to (None where there is no record, NotOurs or Locked where it does not open as
     * lines), which equals no such reading.
     */
    private fun Run.unshownLines(): Any? {
        val controller = controller()
        val unshown = assertNotNull(controller.javaClass.getDeclaredField("unshown").apply { isAccessible = true }.get(controller), "the content keeps unshown lines")
        val read = assertNotNull(unshown.javaClass.methods.single { it.name == "read" }.invoke(unshown), "the record's reading")
        if (read.javaClass.simpleName != "Lines") return read.javaClass.simpleName
        val kind = read.javaClass.getMethod("getKind").invoke(read) as Enum<*>?
        return Triple(read.javaClass.getMethod("getLines").invoke(read), kind?.name, read.javaClass.getMethod("getNotices").invoke(read))
    }

    /**
     * A first run keeps unsent work in its record [suffix] ([keep]), locks and ends (or, [killed], its process ends with
     * the vault open); a second run over the same folder starts on the lock screen and is never unlocked, and the switch,
     * the account's own, is turned off.
     */
    private fun lockedRestartOverReadableWork(name: String, suffix: String, killed: Boolean = false, keep: suspend Run.() -> Unit) = runBlocking<Unit> {
        val without = lockedWithoutWork()
        val w = world(name)
        val first = start(w)
        first.copyAtRest()
        first.keep()
        val recordName = "kept-${first.key()}$suffix"
        if (!killed) {
            first.lock()
            first.api.close()
        }
        val record = assertNotNull(w.dir.walkTopDown().firstOrNull { it.name == recordName && it.isFile }, "bed: the first run left its $suffix record at rest; remaining: ${paths(w.dir)}")

        val s = start(w)
        assertEquals(AppPhase.LOCKED, s.api.snapshot.phase, "the restart opens on the lock screen")
        assertTrue(s.m.keepSignIn.value, "the switch reads on, the account's own")
        val what = "locked after a restart, a readable $suffix record at rest"
        s.askedThenCancel(listOf(LOCKED_LINE), what)
        assertTrue(record.isFile, "$what: the record stays after Cancel")
        assertEquals(AppPhase.LOCKED, s.api.snapshot.phase, "$what: still locked after Cancel")
        s.yesDeletesWhatTheSwitchOffDeletes(without, what)
        assertFalse(record.exists(), "$what: yes deletes the record, as the switch-off does today")
    }

    @Test
    fun lockedAfterARestartTheSwitchOffOverReadableKeptSavesAsksWithTheLockedLineCancelKeepsEveryFileYesDeletesAsToday() =
        lockedRestartOverReadableWork("locked-saves", ContentStores.KEPT_SAVES) { keepASave() }

    @Test
    fun lockedAfterARestartTheSwitchOffOverReadableKeptMovesAsksWithTheLockedLineCancelKeepsEveryFileYesDeletesAsToday() =
        lockedRestartOverReadableWork("locked-moves", ContentStores.MOVES) { keepAMove() }

    @Test
    fun lockedAfterARestartTheSwitchOffOverAReadableOfferSendAsksWithTheLockedLineCancelKeepsEveryFileYesDeletesAsToday() =
        lockedRestartOverReadableWork("locked-offer", ContentStores.OFFER_SENDS) { keepAnOfferSend() }

    @Test
    fun lockedAfterARestartTheSwitchOffOverReadableUnshownLinesAsksWithTheLockedLineCancelKeepsEveryFileYesDeletesAsToday() =
        lockedRestartOverReadableWork("locked-unshown", ContentStores.UNSHOWN_LINES, killed = true) { writeUnshownLines() }

    /**
     * A copy stopped at a jump and an unreadable record of kept saves, the vault open: the stopped copy's line comes first,
     * as it reads today, then the open line as its own paragraph. What follows them (the way to the backup, the count) is
     * not pinned here. Cancel and yes as in every case.
     */
    @Test
    fun aStoppedCopyAndAnUnreadableRecordShowTheStoppedLineFirstThenTheOpenLine() = runBlocking<Unit> {
        val without = stoppedWithoutWork()
        val r = start(world("stopped"))
        r.copyAtRest(stopped = true)
        val before = files(r.dir)
        r.switchOff()
        val today = assertNotNull(r.m.keepOffAsked.value, "bed: the stopped copy is asked")
        assertEquals(CopyKey.RESTORED_KEEP_OFF_OPEN, today.line.key, "bed: the stopped copy's line")
        val stoppedLine = said(today).first()
        r.m.keepOffStay()
        r.m.onSnapshot(r.api.snapshot)
        assertTrue(r.m.keepSignIn.value, "bed: Cancel of the stopped copy's question leaves the switch on")
        assertEquals(before, files(r.dir), "bed: Cancel of the stopped copy's question changes no file")

        val thing = r.unreadable(ContentStores.KEPT_SAVES)
        val what = "a stopped copy and an unreadable kept-saves record, open"
        val beforeBoth = files(r.dir)
        r.switchOff()
        val both = assertNotNull(r.m.keepOffAsked.value, "$what: asked first")
        assertEquals(CopyKey.RESTORED_KEEP_OFF_OPEN, both.line.key, "$what: the stopped copy's line first")
        assertEquals(listOf(stoppedLine, OPEN_LINE), said(both).take(2), "$what: the stopped copy's line first, unchanged, then the open line as its own paragraph")
        assertTrue(r.m.keepSignIn.value, "$what: the switch stays on while it asks")
        assertEquals(beforeBoth, files(r.dir), "$what: nothing is deleted while it asks")
        r.m.keepOffStay()
        r.m.onSnapshot(r.api.snapshot)
        assertNull(r.m.keepOffAsked.value, "$what: Cancel puts the question away")
        assertTrue(r.m.keepSignIn.value, "$what: Cancel leaves the switch on")
        assertEquals(beforeBoth, files(r.dir), "$what: Cancel deletes nothing, every file as it was by path and sha256")
        assertTrue(thing.exists())
        r.yesDeletesWhatTheSwitchOffDeletes(without, what)
        assertFalse(thing.exists(), "$what: yes deletes the record, as the switch-off does today")
    }

    /**
     * The vault open, readable kept saves and moves: the switch-off asks nothing and carries them into memory, so the open
     * vault still has them waiting after it; nothing of them stays at rest. Unlocking first is the road the locked line
     * points to, and this pins it.
     */
    @Test
    fun openReadableKeptSavesAndMovesAreCarriedWithNoQuestion() = runBlocking<Unit> {
        val without = openWithoutWork()
        val r = start(world("open-readable"))
        r.copyAtRest()
        r.keepASave()
        r.keepAMove()
        r.switchOff()
        assertNull(r.m.keepOffAsked.value, "readable work is carried: nothing is asked")
        assertFalse(r.m.keepSignIn.value, "the switch goes off")
        assertEquals(AppPhase.UNLOCKED, r.api.snapshot.phase, "the vault goes on in memory")
        val c = assertNotNull(r.api.content)
        assertEquals(1, c.keptSavesWaiting(), "the kept save is carried and still waits")
        assertEquals(1, c.movesWaiting(), "the kept move is carried and still waits")
        assertEquals(without.paths, paths(r.dir), "nothing of them stays at rest: the switch-off leaves what it leaves without them")
    }

    /** A first run's process ends with the vault open and no unfinished work; a second run unlocks: the switch-off as it is today. */
    private suspend fun reopenedWithoutWork(): Left {
        val w = world("reopened-without")
        start(w).copyAtRest()
        val s = start(w)
        assertEquals(AppPhase.LOCKED, s.api.snapshot.phase, "the restart opens on the lock screen")
        s.unlock()
        return s.switchedOffUnasked("open after a restart, no unfinished work")
    }

    /**
     * A first run leaves a line of loss unshown at rest and its process ends with the vault open; a second run unlocks,
     * which tells the line and holds the record until it is seen. The switch-off then asks nothing and carries the record
     * into memory, not deleted, with its lines as they were; nothing of it stays at rest but the lock's note, which keeps
     * the unseen lines' count (kinds and numbers, never their words), as a sign-out keeps it.
     */
    private suspend fun unshownLinesHeldAfterTheUnlockAreCarried() {
        val without = reopenedWithoutWork()
        val w = world("open-unshown")
        val first = start(w)
        first.copyAtRest()
        first.writeUnshownLines()
        val name = "kept-${first.key()}${ContentStores.UNSHOWN_LINES}"
        assertNotNull(w.dir.walkTopDown().firstOrNull { it.name == name && it.isFile }, "bed: the line lies at rest, sealed; remaining: ${paths(w.dir)}")
        val s = start(w)
        assertEquals(AppPhase.LOCKED, s.api.snapshot.phase, "the restart opens on the lock screen")
        s.unlock()
        assertNotNull(w.dir.walkTopDown().firstOrNull { it.name == name && it.isFile }, "this run holds the record of unshown lines after the unlock; remaining: ${paths(w.dir)}")
        assertNotNull(s.home.content.storage.record(name).read(), "the record reads after the unlock")
        val held = s.unshownLines()
        assertEquals(Triple(listOf(LOSS_LINE), "RECORDS", emptyList<Any>()), held, "the record says its line, its kind and no notice after the unlock, opened as the content opens it")
        s.switchOff()
        assertNull(s.m.keepOffAsked.value, "a readable record of unshown lines is carried: nothing is asked")
        assertFalse(s.m.keepSignIn.value, "the switch goes off")
        assertEquals(AppPhase.UNLOCKED, s.api.snapshot.phase, "the vault goes on in memory")
        assertNotNull(s.home.content.storage.record(name).read(), "the record of unshown lines is carried into memory, not deleted")
        assertEquals(held, s.unshownLines(), "the record is carried with its lines, kind and notices as they were, opened as the content opens it")
        val note = assertNotNull(s.dir.walkTopDown().firstOrNull { it.name == "kept-${first.key()}${ContentStores.UNSAVED}" && it.isFile }, "the lock's note keeps the unseen lines' count at rest; remaining: ${paths(s.dir)}")
        val noteText = String(note.readBytes(), Charsets.UTF_8)
        assertFalse(noteText.contains(LOSS_LINE) || noteText.contains("Doc"), "the note holds no word of the line")
        assertEquals(s.withRecord(without.paths, note), paths(s.dir), "nothing of it stays at rest but the lock's note: the switch-off leaves what it leaves without it, and that note")
    }

    @Test
    fun openReadableUnshownLinesHeldAfterTheUnlockAreCarriedWithNoQuestion() = runBlocking<Unit> { unshownLinesHeldAfterTheUnlockAreCarried() }

    /** A second run on the lock screen over what a first run left, and the record of what its lock cut short. */
    private class Cut(val run: Run, val record: File)

    /**
     * A first run (with a move kept to finish, where [work]) whose open editor of a new item holds work not saved when it
     * locks, then ends; a second run starts on the lock screen. The kept work is a move, which no editor holds: opening
     * the editor gives up an unfinished save of an earlier editor, so a kept save could not lie beside the cut.
     */
    private suspend fun editorCutThenRestart(name: String, work: Boolean): Cut {
        val w = world(name)
        val first = start(w)
        first.copyAtRest()
        if (work) first.keepAMove()
        val c = assertNotNull(first.api.content)
        c.openAttachmentDraft(null)
        c.editorUnsaved(true)
        first.lock()
        first.api.close()
        val recordName = "kept-${first.key()}${ContentStores.UNSAVED}"
        val record = assertNotNull(w.dir.walkTopDown().firstOrNull { it.name == recordName && it.isFile }, "bed: the lock left its record of what it cut short at rest; remaining: ${paths(w.dir)}")
        val s = start(w)
        assertEquals(AppPhase.LOCKED, s.api.snapshot.phase, "the restart opens on the lock screen")
        return Cut(s, record)
    }

    private fun Run.lockCut(): List<String> = api.content?.state?.lockCut.orEmpty().map { it.kind.name }

    /** [paths] with the record [f] and every folder it lies in under the app's folder. */
    private fun Run.withRecord(paths: Set<String>, f: File): Set<String> =
        paths + generateSequence(f.parentFile) { it.parentFile }.takeWhile { it != dir }.map { it.relativeTo(dir).invariantSeparatorsPath + "/" } +
            f.relativeTo(dir).invariantSeparatorsPath

    /**
     * Locked after a restart, a kept move and what a lock cut short at rest: the switch-off asks with the locked line, and
     * Cancel keeps everything; the unlock then tells what the lock cut short.
     */
    private suspend fun cutToldAfterCancel() {
        val cut = editorCutThenRestart("unsaved-cancel", work = true)
        val s = cut.run
        val what = "locked, a kept move and what a lock cut short, Cancel"
        s.askedThenCancel(listOf(LOCKED_LINE), what)
        assertTrue(cut.record.isFile, "$what: the record of what the lock cut short stays")
        s.unlock()
        assertTrue("ADDING" in s.lockCut(), "$what: the unlock tells what the lock cut short; told: ${s.lockCut()}")
    }

    @Test
    fun lockedTheSwitchOffCancelledKeepsWhatALockCutShortAndTheUnlockTellsIt() = runBlocking<Unit> { cutToldAfterCancel() }

    /**
     * Locked after a restart, a kept move and what a lock cut short at rest: the switch-off asks with the locked line and
     * is answered yes. The record of what the lock cut short (kinds and numbers only) survives it, as at a sign-out; what
     * else remains is what the switch-off leaves without any work; the unlock then tells what the lock cut short.
     */
    private suspend fun cutToldAfterYes() {
        val bed = editorCutThenRestart("unsaved-bed", work = true).run
        bed.unlock()
        assertTrue("ADDING" in bed.lockCut(), "bed: with no switch-off, the unlock after the restart tells the editor's work a lock cut short; told: ${bed.lockCut()}")

        val without = lockedWithoutWork()
        val cut = editorCutThenRestart("unsaved-yes", work = true)
        val s = cut.run
        val what = "locked, a kept move and what a lock cut short, yes"
        s.switchOff()
        val asked = s.m.keepOffAsked.value
        if (asked != null) {
            s.m.keepOffConfirmed()?.join()
            s.m.onSnapshot(s.api.snapshot)
        }
        assertFalse(s.m.keepSignIn.value, "$what: the switch is off")
        val left = paths(s.dir)
        assertTrue(cut.record.isFile, "$what: the record of what the lock cut short survives the switch-off; remaining: $left")
        assertEquals(s.withRecord(without.paths, cut.record), left, "$what: what remains is what the switch-off leaves without any work, and that record")
        s.unlock()
        assertTrue("ADDING" in s.lockCut(), "$what: the unlock still tells what the lock cut short; told: ${s.lockCut()}")
        assertEquals(listOf(LOCKED_LINE), said(assertNotNull(asked, "$what: the kept move was asked about first")), "$what: the question's lines")
    }

    @Test
    fun lockedTheSwitchOffAnsweredYesKeepsWhatALockCutShortAndTheUnlockTellsIt() = runBlocking<Unit> { cutToldAfterYes() }
}
