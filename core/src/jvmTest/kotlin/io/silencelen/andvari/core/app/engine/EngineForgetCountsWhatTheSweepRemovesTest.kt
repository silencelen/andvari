package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.login
import io.silencelen.andvari.core.app.engine.RestoredStopRig.unlock
import io.silencelen.andvari.core.app.engine.RestoredStopRig.writeMark
import io.silencelen.andvari.core.client.DeviceState
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.items.ItemCacheNames
import io.silencelen.andvari.core.client.log.StoredVaultLogs
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.client.session.SessionKeeper
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * "Forget this server" over a stopped copy, and the forgetting of an earlier account, count an account's signed change to a
 * shared vault waiting to be sent exactly where the end removes it, the sweep of accounts this device no longer knows at its
 * end included ([AccountSweep]), and leave it out exactly where it is still there afterwards. The tie of the count is what
 * the sweep will still know of the account once the end is over ([EngineAppApi.knownAfterItsEnd]): a former address of the
 * server held with no pin goes with the end, and a record at another server under the account's address with no address
 * record there makes no account known to the sweep, so in both the signed change goes and is counted.
 */
class EngineForgetCountsWhatTheSweepRemovesTest {
    private val crypto = createCryptoProvider()

    /** The engine's device state, whose reads of the keys [failGet] names throw. */
    private class Unreadable(val inner: MemoryDeviceState) : DeviceState {
        var failGet: (String) -> Boolean = { false }
        override fun get(key: String): String? = if (failGet(key)) throw IllegalStateException("cannot read $key now") else inner.get(key)
        override fun keys(): Set<String> = inner.keys()
        override fun set(key: String, value: String?) = inner.set(key, value)
    }

    private class World(val e: Env, val reads: Unreadable)

    /**
     * A copy at rest with "Bank" synced, opened by a second process whose device state can refuse reads: the account's kept
     * records are then on the platform's storage, where a test can see them go.
     */
    private fun world(): World = runBlocking {
        val first = RestoredStopRig.env(crypto, desktop = true).also { it.server.fileMaxBytes = 1_000_000 }
        first.copyAtRest()
        first.app.lock()
        first.app.close()
        val reads = Unreadable(first.state)
        val engine = AppEngine(AppPlatform.LINUX, "Device", BearerTransport(mapOf(first.instance.origin to first.server)),
            reads, first.secure, crypto,
            { first.instance.now }, baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
            cacheFiles = first.files, keepsAtRest = { first.consent.on }, contentStores = ContentStores(crypto, first.records, first.queue))
        val app = EngineDesktopAppApi(engine).also { it.start() }
        val e = Env(first.instance, first.server, first.files, first.state, first.secure, first.records, first.queue, first.consent, app)
        e.unlock()
        assertTrue(assertNotNull(e.app.vault).keptAtRest, "the copy is kept at rest")
        World(e, reads)
    }

    private class Keys(val keptSaves: String, val signed: String, val index: String)

    private fun Env.keys(): Keys = account().let { (o, u) ->
        Keys(ItemCacheNames.keptPrefix(crypto, o, u) + ContentStores.KEPT_SAVES, StoredVaultLogs.recordKey(u, "BBBBBBBBBBBBBBBBBBBBBB", "pending"), "ovh.log|$u|pending-index")
    }

    /** A new login whose file's upload gets no answer: kept to finish. */
    private suspend fun Env.saveKept(name: String) {
        val c = assertNotNull(app.content)
        c.openAttachmentDraft(null)
        assertEquals(ActionResult.Ok, c.addAttachment("$name.bin", ByteArray(16) { (it * 3).toByte() }))
        assertIs<ActionResult.Failed>(c.saveLogin(null, login(name), null))
        assertEquals(1, c.keptSavesWaiting(), "kept to finish")
    }

    /** The copy at rest locked, stopped by its mark, and opened again: stopped. */
    private suspend fun Env.stopAndOpen() {
        app.lock()
        writeMark()
        server.down = false
        unlock()
        assertTrue(assertNotNull(app.vault).items.stoppedAtJump, "stopped")
    }

    private fun Env.signedWaiting(k: Keys) {
        state.set(k.signed, "a signed change")
        state.set(k.index, "BBBBBBBBBBBBBBBBBBBBBB")
    }

    /** The account's state beside this server, by [how]. */
    private fun World.besides(how: String) {
        val (_, u) = e.account()
        when (how) {
            // Also held at an address this device keeps no pin for: a former address of this server after a followed move.
            FORMER_ADDRESS -> e.state.set(EngineAppApi.HELD_KEY, (e.state.get(EngineAppApi.HELD_KEY)?.let { "$it\n" } ?: "") + "https://old.example|$u")
            // A record at another server under the account's address, with no address record there.
            REMEMBERED_ELSEWHERE -> e.state.set("${EngineAppApi.REMEMBERED_PREFIX}https://other.example|alice@example.com", "alice@example.com")
            // The account's address record at another server.
            ADDRESS_ELSEWHERE -> e.state.set("${SessionKeeper.EMAIL_BINDING_PREFIX}https://other.example|alice@example.com", "$u|key")
            // An address record at another server that cannot be read now.
            UNREADABLE_ELSEWHERE -> {
                val key = "${SessionKeeper.EMAIL_BINDING_PREFIX}https://other.example|bob@example.com"
                e.state.set(key, "0b6f0c2e-6c1d-4c8e-9a51-3f1d2c7e8a90|key")
                reads.failGet = { it == key }
            }
            else -> error(how)
        }
    }

    private fun Env.forgetCheck() = assertNotNull(app.instance.forgetServerCheck(assertNotNull(app.snapshot.instance)))

    /** Over a stopped copy with a signed change waiting and the account's state [how]: the count, the end, what is left. */
    private suspend fun forgetOver(how: String): String {
        val w = world()
        w.e.stopAndOpen()
        val k = w.e.keys()
        w.e.signedWaiting(k)
        w.besides(how)
        val fc = w.e.forgetCheck()
        val r = w.e.app.instance.forgetServerConfirmed(fc)
        w.reads.failGet = { false }
        return "count=${fc.unsentChanges} restored=${fc.restoredStop} | r=$r signed=${w.e.state.get(k.signed) != null}"
    }

    // ---- attack 1: the two states where the sweep removes what no tie it knows keeps ----

    @Test fun aCopyAlsoHeldAtAFormerAddressCountsTheSignedChangeThatGoes() = runBlocking<Unit> {
        assertEquals("count=1 restored=true | r=DONE signed=false", forgetOver(FORMER_ADDRESS))
    }

    @Test fun aRecordElsewhereUnderTheAddressWithNoAddressRecordThereCountsTheSignedChangeThatGoes() = runBlocking<Unit> {
        assertEquals("count=1 restored=true | r=DONE signed=false", forgetOver(REMEMBERED_ELSEWHERE))
    }

    // ---- attack 2: where the sweep still knows the account, the signed change stays and is not counted ----

    @Test fun anAddressRecordElsewhereNamingTheAccountKeepsTheSignedChangeUncounted() = runBlocking<Unit> {
        assertEquals("count=0 restored=true | r=DONE signed=true", forgetOver(ADDRESS_ELSEWHERE))
    }

    @Test fun anAddressRecordElsewhereThatCannotBeReadKeepsTheSignedChangeUncounted() = runBlocking<Unit> {
        assertEquals("count=null restored=true | r=DONE signed=true", forgetOver(UNREADABLE_ELSEWHERE))
    }

    // ---- attack 3: the count is what goes, in each state, with and without a signed change, beside a kept save ----

    private suspend fun walk(how: String, signed: Boolean): String {
        val w = world()
        w.e.saveKept("Doc")
        w.e.stopAndOpen()
        val k = w.e.keys()
        if (signed) w.e.signedWaiting(k)
        w.besides(how)
        fun waiting(): Map<String, Int> = mapOf(
            "kept" to (if (w.e.records.record(k.keptSaves).read() != null) 1 else 0),
            "signed" to (if (w.e.state.get(k.signed) != null) 1 else 0),
        )
        val before = waiting()
        val fc = w.e.forgetCheck()
        assertEquals(PlainResult.DONE, w.e.app.instance.forgetServerConfirmed(fc))
        w.reads.failGet = { false }
        val after = waiting()
        val gone = before.keys.filter { after.getValue(it) < before.getValue(it) }
        val goneCount = gone.sumOf { before.getValue(it) - after.getValue(it) }
        val line = "$how signed=$signed count=${fc.unsentChanges} gone=$goneCount ${gone.joinToString("+")}"
        assertEquals(goneCount, fc.unsentChanges, line)
        return line
    }

    @Test fun theCountEqualsWhatTheEndRemovesInEveryState() = runBlocking<Unit> {
        val lines = listOf(FORMER_ADDRESS, REMEMBERED_ELSEWHERE, ADDRESS_ELSEWHERE, UNREADABLE_ELSEWHERE).flatMap { how ->
            listOf(true, false).map { signed -> runCatching { walk(how, signed) }.getOrElse { it.message ?: "$it" } }
        }
        assertEquals(
            listOf(
                "$FORMER_ADDRESS signed=true count=2 gone=2 kept+signed",
                "$FORMER_ADDRESS signed=false count=1 gone=1 kept",
                "$REMEMBERED_ELSEWHERE signed=true count=2 gone=2 kept+signed",
                "$REMEMBERED_ELSEWHERE signed=false count=1 gone=1 kept",
                "$ADDRESS_ELSEWHERE signed=true count=1 gone=1 kept",
                "$ADDRESS_ELSEWHERE signed=false count=1 gone=1 kept",
                "$UNREADABLE_ELSEWHERE signed=true count=null gone=1 kept",
                "$UNREADABLE_ELSEWHERE signed=false count=1 gone=1 kept",
            ),
            lines.map { it.substringBefore(" ==>").substringBefore(" expected:") },
        )
    }

    // ---- attack 5: a count that cannot be made ----

    /** The index of the signed changes cannot be read: "cannot tell", untied and in the state the end now counts. */
    @Test fun anIndexThatCannotBeReadMakesTheCountCannotTell() = runBlocking<Unit> {
        val plain = world()
        plain.e.stopAndOpen()
        val kp = plain.e.keys()
        plain.e.signedWaiting(kp)
        plain.reads.failGet = { it == kp.index }
        val untied = plain.e.forgetCheck().unsentChanges
        val former = world()
        former.e.stopAndOpen()
        val kf = former.e.keys()
        former.e.signedWaiting(kf)
        former.besides(FORMER_ADDRESS)
        former.reads.failGet = { it == kf.index }
        assertEquals("untied=null former=null", "untied=$untied former=${former.e.forgetCheck().unsentChanges}")
    }

    // ---- attack 4: the earlier account's forget in the same two states ----

    private val strong = "correct horse Battery 9 staple"
    private val alice = "alice@example.com"

    private fun device(server: FakeInstance, state: DeviceState): EngineAppApi = EngineAppApi(
        AppEngine(AppPlatform.ANDROID, "Pixel", BearerTransport(mapOf(server.origin to server)), state, MemoryDeviceState(), crypto,
            { server.now }, baked = null, storeBuild = false, stores = null,
            main = Dispatchers.Unconfined, work = Dispatchers.Unconfined),
    ).also { it.start() }

    private inline fun <reified T : EntryScreen> EngineAppApi.at(): T = assertIs<T>(snapshot.entry, "on ${snapshot.entry}")

    private suspend fun register(a: EngineAppApi, email: String): String {
        a.entry.openOwnServer(a.at())
        assertEquals(ServerResult.DONE, a.entry.submitServerAddress(a.at(), "h.example"))
        (a.snapshot.entry as? EntryScreen.TrustGate)?.let { assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(it)) }
        assertEquals(ServerResult.DONE, a.entry.createAccountHere(a.at()))
        assertEquals(SignUpStartResult.DONE, a.entry.startSignUp(a.at(), email, true))
        assertEquals(CodeResult.DONE, a.entry.verifySignUpCode(a.at(), "482915"))
        assertEquals(CreateAccountResult.DONE, a.entry.createAccount(a.at(), NewAccountInput("", "P", strong, true)))
        val kit = a.at<EntryScreen.Kit>()
        val doc = assertNotNull(a.kit.kitDocument(kit.kit))
        a.kit.proceedToConfirm(kit.kit)
        val confirm = a.at<EntryScreen.Kit>().kit
        assertEquals(KitConfirmResult.DONE, a.kit.confirmKit(confirm, confirm.groupsToType.map { doc.groups[it - 1] }))
        return assertNotNull(a.keeper.session).userId
    }

    /** An earlier account at the server, signed out, with a signed change waiting and its state [how]: the count and what went. */
    private suspend fun earlier(how: String): String {
        val server = FakeInstance(crypto)
        val state = MemoryDeviceState()
        val d = device(server, state)
        val a = register(d, alice)
        assertEquals(PlainResult.DONE, d.signOut())
        server.accounts.remove(alice)
        register(device(server, MemoryDeviceState()), alice)
        val o = server.origin
        val signed = StoredVaultLogs.recordKey(a, "BBBBBBBBBBBBBBBBBBBBBB", "pending")
        state.set(signed, "a signed change")
        state.set("ovh.log|$a|pending-index", "BBBBBBBBBBBBBBBBBBBBBB")
        when (how) {
            FORMER_ADDRESS -> state.set(EngineAppApi.HELD_KEY, (state.get(EngineAppApi.HELD_KEY)?.let { "$it\n" } ?: "") + "https://old.example|$a")
            REMEMBERED_ELSEWHERE -> state.set("${EngineAppApi.REMEMBERED_PREFIX}https://other.example|$alice", alice)
            ADDRESS_ELSEWHERE -> state.set("${SessionKeeper.EMAIL_BINDING_PREFIX}https://other.example|$alice", "$a|key")
            else -> error(how)
        }
        d.entry.openSignIn(d.at())
        d.entry.openPasswordSignIn(d.at())
        assertEquals(ServerResult.DONE, d.entry.chooseOwnServer(d.at(), o))
        (d.snapshot.entry as? EntryScreen.TrustGate)?.let { assertEquals(ServerResult.DONE, d.entry.confirmTrustGate(it)) }
        assertEquals(SignInAnswer.IDENTITY_FAULT, d.entry.submitSignIn(d.at(), alice, strong))
        assertTrue(d.entry.askToForgetEarlierAccount(assertNotNull(d.snapshot.earlierAccount)))
        val known = assertNotNull(d.snapshot.earlierAccount)
        val count = known.unsentChanges
        val r = d.entry.forgetEarlierAccount(known)
        return "$how count=$count r=$r signed=${state.get(signed) != null}"
    }

    /**
     * The forgetting of an earlier account counts a signed change where its sweep removes it: a former address held with no
     * pin is "cannot tell" (a copy is held there), a record elsewhere under the address with no address record there is
     * counted, and an address record elsewhere that names the account keeps it, uncounted.
     */
    @Test fun theEarlierAccountsForgetCountsWhatItsSweepRemoves() = runBlocking<Unit> {
        assertEquals(
            listOf(
                "$FORMER_ADDRESS count=null r=FORGOTTEN signed=false",
                "$REMEMBERED_ELSEWHERE count=1 r=FORGOTTEN signed=false",
                "$ADDRESS_ELSEWHERE count=0 r=FORGOTTEN signed=true",
            ),
            listOf(earlier(FORMER_ADDRESS), earlier(REMEMBERED_ELSEWHERE), earlier(ADDRESS_ELSEWHERE)),
        )
    }

    private companion object {
        const val FORMER_ADDRESS = "formerAddress"
        const val REMEMBERED_ELSEWHERE = "rememberedElsewhere"
        const val ADDRESS_ELSEWHERE = "addressElsewhere"
        const val UNREADABLE_ELSEWHERE = "unreadableAddressElsewhere"
    }
}
