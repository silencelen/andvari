package io.silencelen.andvari.core.app.engine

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
import io.silencelen.andvari.core.app.engine.RestoredStopRig.unlock
import io.silencelen.andvari.core.app.engine.RestoredStopRig.writeMark
import io.silencelen.andvari.core.client.DeviceState
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.log.StoredVaultLogs
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.client.session.SessionKeeper
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The count of "Forget this server" over a stopped copy, and of the forgetting of an earlier account, set against every kind
 * of record by which the sweep of accounts this device no longer knows ([AccountSweep]) knows an account: the session this
 * process keeps, the session the secure store holds (another process's sign-in), a copy held, an address record, an end of
 * the person's own not settled, a forgetting begun, a deletion of unknown outcome and a deletion begun. Each kind stands
 * alone at another server and at the ended server itself, with one signed change to a shared vault waiting. The count says
 * 1 exactly where the signed change is gone after the end and after one further sweep, 0 exactly where it is still there
 * after both, and "cannot tell" (null) where a record that decides whether the account is still known cannot be read.
 */
class EngineForgetCountsEverySightingTest {
    private val crypto = createCryptoProvider()
    private val other = "https://other.example"
    private val bob = "0b6f0c2e-6c1d-4c8e-9a51-3f1d2c7e8a90"

    /** A device state whose reads of the keys [failGet] names throw. */
    private class Flaky(val inner: MemoryDeviceState) : DeviceState {
        var failGet: (String) -> Boolean = { false }
        override fun get(key: String): String? = if (failGet(key)) throw IllegalStateException("cannot read $key now") else inner.get(key)
        override fun keys(): Set<String> = inner.keys()
        override fun set(key: String, value: String?) = inner.set(key, value)
    }

    private class World(val e: Env, val flaky: Flaky)

    /** A copy at rest with "Bank" synced, opened by a second process whose device state is [Flaky]. */
    private fun world(): World = runBlocking {
        val first = RestoredStopRig.env(crypto, desktop = true).also { it.server.fileMaxBytes = 1_000_000 }
        first.copyAtRest()
        first.app.lock()
        first.app.close()
        val flaky = Flaky(first.state)
        val engine = AppEngine(AppPlatform.LINUX, "Device", BearerTransport(mapOf(first.instance.origin to first.server)),
            flaky, first.secure, crypto,
            { first.instance.now }, baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
            cacheFiles = first.files, keepsAtRest = { first.consent.on }, contentStores = ContentStores(crypto, first.records, first.queue))
        val app = EngineDesktopAppApi(engine).also { it.start() }
        val e = Env(first.instance, first.server, first.files, first.state, first.secure, first.records, first.queue, first.consent, app)
        e.unlock()
        assertTrue(assertNotNull(e.app.vault).keptAtRest, "the copy is kept at rest")
        World(e, flaky)
    }

    private suspend fun Env.stopAndOpen() {
        app.lock()
        writeMark()
        server.down = false
        unlock()
        assertTrue(assertNotNull(app.vault).items.stoppedAtJump, "stopped")
    }

    private fun append(state: DeviceState, key: String, line: String) =
        state.set(key, (state.get(key)?.let { "$it\n" } ?: "") + line)

    /** A pin for [other]: the origin's own pin record, under [other]'s address (so another server this device knows). */
    private fun pinOther(state: DeviceState, o: String) {
        val text = assertNotNull(state.get("ovh.pin|$o"), "the origin's pin")
        state.set("ovh.pin|$other", text.replace("\"$o\"", "\"$other\""))
    }

    private fun forgetting(at: String, email: String, u: String) = """[["$at","$email","$u"]]"""
    private fun deletion(at: String, u: String) = """[["$at","$u","alice@example.com","tie:no","others:no","take"]]"""

    /**
     * Account [u] at [o], ended there, by one kind of sighting set as [how] in [state] and [secure]; [failGet] and [recover]
     * set where a record cannot be read now (lifted, and put right as a start puts it right, before the further sweep).
     */
    private class Setting(var failGet: (String) -> Boolean = { false }, var recover: () -> Unit = {})

    private fun arrange(how: String, state: DeviceState, secure: DeviceState, o: String, u: String, fullSession: String?): Setting {
        val s = Setting()
        when (how) {
            "none" -> Unit
            // The session the secure store holds: another process's sign-in of the same account id at another server.
            "sessionOther" -> secure.set(SessionKeeper.KEY, """{"userId":"$u","origin":"$other"}""")
            "fullSessionOther" -> secure.set(SessionKeeper.KEY, assertNotNull(fullSession).replace("\"$o\"", "\"$other\""))
            "sessionHere" -> secure.set(SessionKeeper.KEY, """{"userId":"$u","origin":"$o"}""")
            "sessionNotJson" -> secure.set(SessionKeeper.KEY, "not a session")
            "sessionNoUserId" -> secure.set(SessionKeeper.KEY, """{"origin":"$other"}""")
            // A copy held.
            "heldPinnedOther" -> { pinOther(state, o); append(state, EngineAppApi.HELD_KEY, "$other|$u") }
            "heldPinlessOther" -> append(state, EngineAppApi.HELD_KEY, "$other|$u")
            "heldHere" -> append(state, EngineAppApi.HELD_KEY, "$o|$u")
            // An address record naming the account.
            "addressOther" -> state.set("${SessionKeeper.EMAIL_BINDING_PREFIX}$other|alice@example.com", "$u|key")
            "addressHere" -> state.set("${SessionKeeper.EMAIL_BINDING_PREFIX}$o|bob@example.com", "$u|key")
            // An end of the person's own not settled.
            // Every end settles every end of the person's own before its sweep, and with it the mark of a deletion of
            // unknown outcome of that account at that server.
            "ownEndOther" -> append(state, SessionKeeper.OWN_ENDS_KEY, "$other|$u|SIGNED_OUT")
            "ownEndAndOutcomeOther" -> {
                append(state, SessionKeeper.OWN_ENDS_KEY, "$other|$u|SIGNED_OUT")
                state.set("${EngineAccountSettings.OUTCOME_UNKNOWN_KEY}$other|$u", "1")
            }
            "ownEndHere" -> append(state, SessionKeeper.OWN_ENDS_KEY, "$o|$u|SIGNED_OUT")
            // A forgetting begun.
            "forgettingOther" -> state.set(EngineAppApi.FORGETTING_KEY, forgetting(other, "alice@example.com", u))
            "forgettingHere" -> state.set(EngineAppApi.FORGETTING_KEY, forgetting(o, "bob@example.com", u))
            // A deletion whose outcome is not known.
            "outcomeOther" -> state.set("${EngineAccountSettings.OUTCOME_UNKNOWN_KEY}$other|$u", "1")
            "outcomeHere" -> state.set("${EngineAccountSettings.OUTCOME_UNKNOWN_KEY}$o|$u", "1")
            // A deletion begun.
            "deletionOther" -> state.set(EngineAccountSettings.DELETION_KEY, deletion(other, u))
            "deletionHere" -> state.set(EngineAccountSettings.DELETION_KEY, deletion(o, u))
            // Records that decide whether the account is known and cannot be read.
            "unreadableOutcomeOther" -> {
                val key = "${EngineAccountSettings.OUTCOME_UNKNOWN_KEY}$other|not-an-id"
                state.set(key, "1")
                s.recover = { state.set(key, null) }
            }
            // At the ended server under another address than the one the earlier account's forgetting removes.
            "unreadableAddressHereOtherAddress" -> {
                val key = "${SessionKeeper.EMAIL_BINDING_PREFIX}$o|bob@example.com"
                state.set(key, "$bob|key")
                s.failGet = { it == key }
            }
            "unreadableAddressOther" -> {
                val key = "${SessionKeeper.EMAIL_BINDING_PREFIX}$other|bob@example.com"
                state.set(key, "$bob|key")
                s.failGet = { it == key }
            }
            else -> error(how)
        }
        return s
    }

    /**
     * The line of one state: the count, the end's result, whether the signed change is still there at the end and after a
     * further sweep, and a mark where the count and what went differ.
     */
    private fun line(how: String, count: Int?, r: Any, keptAtEnd: Boolean, keptAfter: Boolean): String {
        val wrong = when (count) {
            1 -> keptAtEnd || keptAfter
            0 -> !keptAtEnd || !keptAfter
            null -> false
            else -> true
        }
        return "$how count=$count r=$r end=${if (keptAtEnd) "kept" else "gone"} after=${if (keptAfter) "kept" else "gone"}${if (wrong) " WRONG" else ""}"
    }

    /** "Forget this server" over the stopped copy with one signed change waiting, in the state [how]. */
    private suspend fun forgetServer(how: String): String = withTimeout(120_000) {
        val w = world()
        val e = w.e
        e.stopAndOpen()
        val (o, u) = e.account()
        val signed = StoredVaultLogs.recordKey(u, "BBBBBBBBBBBBBBBBBBBBBB", "pending")
        e.state.set(signed, "a signed change")
        e.state.set("ovh.log|$u|pending-index", "BBBBBBBBBBBBBBBBBBBBBB")
        val s = arrange(how, w.flaky, e.secure, o, u, e.secure.get(SessionKeeper.KEY))
        w.flaky.failGet = s.failGet
        val fc = assertNotNull(e.app.instance.forgetServerCheck(assertNotNull(e.app.snapshot.instance)))
        val r = e.app.instance.forgetServerConfirmed(fc)
        val keptAtEnd = e.state.get(signed) != null
        w.flaky.failGet = { false }
        s.recover()
        e.app.sweepAccounts()
        line(how, fc.unsentChanges, r, keptAtEnd, e.state.get(signed) != null)
    }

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

    /** The forgetting of an earlier account, signed out, with one signed change waiting, in the state [how]. */
    private suspend fun earlier(how: String): String = withTimeout(120_000) {
        val server = FakeInstance(crypto)
        val flaky = Flaky(MemoryDeviceState())
        val d = device(server, flaky)
        val a = register(d, alice)
        val fullSession = d.engine.secure.get(SessionKeeper.KEY)
        assertEquals(PlainResult.DONE, d.signOut())
        server.accounts.remove(alice)
        register(device(server, MemoryDeviceState()), alice)
        val o = server.origin
        val signed = StoredVaultLogs.recordKey(a, "BBBBBBBBBBBBBBBBBBBBBB", "pending")
        flaky.set(signed, "a signed change")
        flaky.set("ovh.log|$a|pending-index", "BBBBBBBBBBBBBBBBBBBBBB")
        d.entry.openSignIn(d.at())
        d.entry.openPasswordSignIn(d.at())
        assertEquals(ServerResult.DONE, d.entry.chooseOwnServer(d.at(), o))
        (d.snapshot.entry as? EntryScreen.TrustGate)?.let { assertEquals(ServerResult.DONE, d.entry.confirmTrustGate(it)) }
        assertEquals(SignInAnswer.IDENTITY_FAULT, d.entry.submitSignIn(d.at(), alice, strong))
        // Set only now: the sign-in itself reads these records.
        val s = arrange(how, flaky, d.engine.secure, o, a, fullSession)
        flaky.failGet = s.failGet
        assertTrue(d.entry.askToForgetEarlierAccount(assertNotNull(d.snapshot.earlierAccount)))
        val known = assertNotNull(d.snapshot.earlierAccount)
        // The keeper's forgetting throws over an address record it cannot read: the count before it is still the case's.
        val r: Any = runCatching { d.entry.forgetEarlierAccount(known) }.getOrElse { "THREW" }
        val keptAtEnd = flaky.get(signed) != null
        flaky.failGet = { false }
        s.recover()
        d.sweepAccounts()
        line(how, known.unsentChanges, r, keptAtEnd, flaky.get(signed) != null)
    }

    private suspend fun lines(at: suspend (String) -> String, vararg how: String): List<String> =
        how.map { h -> runCatching { at(h) }.getOrElse { "$h FAILED ${it::class.simpleName}: ${it.message?.take(160)}" } }

    // ---- the secure store's session at another server, which the end clears ----

    @Test fun theSecureStoresSessionAtAnotherServerIsCountedAtForgetThisServer() = runBlocking<Unit> {
        assertEquals(
            listOf("sessionOther count=1 r=DONE end=gone after=gone", "sessionNotJson count=1 r=DONE end=gone after=gone"),
            lines(::forgetServer, "sessionOther", "sessionNotJson"),
        )
    }

    @Test fun theSecureStoresSessionAtAnotherServerIsCountedAtTheEarlierAccountsForget() = runBlocking<Unit> {
        assertEquals(
            listOf(
                "sessionOther count=1 r=FORGOTTEN end=gone after=gone",
                "fullSessionOther count=1 r=FORGOTTEN end=gone after=gone",
                "sessionNotJson count=1 r=FORGOTTEN end=gone after=gone",
            ),
            lines(::earlier, "sessionOther", "fullSessionOther", "sessionNotJson"),
        )
    }

    // ---- every kind of sighting alone, at another server and at the ended server ----

    @Test fun everyKindOfSightingAtForgetThisServer() = runBlocking<Unit> {
        val l = lines(::forgetServer, "none", "sessionHere", "heldPinnedOther", "heldPinlessOther", "addressOther", "addressHere",
            "ownEndOther", "ownEndHere", "ownEndAndOutcomeOther", "forgettingOther", "forgettingHere", "outcomeOther", "outcomeHere", "deletionOther", "deletionHere")
        assertEquals(
            listOf(
                "none count=1 r=DONE end=gone after=gone",
                "sessionHere count=1 r=DONE end=gone after=gone",
                "heldPinnedOther count=0 r=DONE end=kept after=kept",
                "heldPinlessOther count=1 r=DONE end=gone after=gone",
                "addressOther count=0 r=DONE end=kept after=kept",
                "addressHere count=1 r=DONE end=gone after=gone",
                "ownEndOther count=1 r=DONE end=gone after=gone",
                "ownEndHere count=1 r=DONE end=gone after=gone",
                "ownEndAndOutcomeOther count=1 r=DONE end=gone after=gone",
                "forgettingOther count=null r=DONE end=kept after=kept",
                "forgettingHere count=1 r=DONE end=gone after=gone",
                "outcomeOther count=null r=DONE end=kept after=kept",
                "outcomeHere count=1 r=DONE end=gone after=gone",
                "deletionOther count=null r=DONE end=kept after=kept",
                "deletionHere count=1 r=DONE end=gone after=gone",
            ),
            l,
        )
    }

    @Test fun everyKindOfSightingAtTheEarlierAccountsForget() = runBlocking<Unit> {
        val l = lines(::earlier, "none", "sessionHere", "heldPinnedOther", "heldHere", "addressOther", "addressHere",
            "ownEndOther", "ownEndHere", "ownEndAndOutcomeOther", "forgettingOther", "forgettingHere", "outcomeOther", "outcomeHere", "deletionOther", "deletionHere")
        assertEquals(
            listOf(
                "none count=1 r=FORGOTTEN end=gone after=gone",
                "sessionHere count=1 r=FORGOTTEN end=gone after=gone",
                "heldPinnedOther count=0 r=FORGOTTEN end=kept after=kept",
                "heldHere count=null r=FORGOTTEN end=gone after=gone",
                "addressOther count=0 r=FORGOTTEN end=kept after=kept",
                "addressHere count=0 r=FORGOTTEN end=kept after=kept",
                "ownEndOther count=1 r=FORGOTTEN end=gone after=gone",
                "ownEndHere count=1 r=FORGOTTEN end=gone after=gone",
                "ownEndAndOutcomeOther count=1 r=FORGOTTEN end=gone after=gone",
                "forgettingOther count=null r=FORGOTTEN end=kept after=kept",
                "forgettingHere count=null r=FORGOTTEN end=kept after=kept",
                "outcomeOther count=null r=FORGOTTEN end=kept after=kept",
                "outcomeHere count=1 r=FORGOTTEN end=gone after=gone",
                "deletionOther count=null r=FORGOTTEN end=kept after=kept",
                "deletionHere count=1 r=FORGOTTEN end=gone after=gone",
            ),
            l,
        )
    }

    // ---- a record that decides the tie and cannot be read: "cannot tell", and the confirmed end still ends ----

    @Test fun aTieRecordThatCannotBeReadIsCannotTellAtForgetThisServer() = runBlocking<Unit> {
        val l = lines(::forgetServer, "unreadableOutcomeOther", "unreadableAddressOther")
        assertTrue(l.all { " count=null r=DONE " in it }, l.joinToString("\n"))
    }

    @Test fun aTieRecordThatCannotBeReadIsCannotTellAtTheEarlierAccountsForget() = runBlocking<Unit> {
        val l = lines(::earlier, "unreadableOutcomeOther", "sessionNoUserId", "unreadableAddressHereOtherAddress")
        assertTrue(l.take(2).all { " count=null r=FORGOTTEN " in it }, l.joinToString("\n"))
        assertTrue(l[2].startsWith("unreadableAddressHereOtherAddress count=null "), l.joinToString("\n"))
    }
}
