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
import io.silencelen.andvari.core.client.items.ItemStore
import io.silencelen.andvari.core.client.log.StoredVaultLogs
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.client.session.SessionKeeper
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The count of "Forget this server" over a stopped copy, and of the forgetting of an earlier account, where every end first
 * settles the person's own unfinished ends ([EngineAppApi.settleOwnEnds]): an end of the account at another server takes
 * the copy held there (or at an address without a pin) unless that copy is stopped. A copy held there neither certainly
 * stays nor certainly goes, so where only it keeps the account known the count is "cannot tell" (null). Each case says the
 * count before the end and whether one signed change to a shared vault is still there at the end, after one further sweep
 * and after one further start (a new process over the same stores). Over every pair of the kinds of sighting, and every
 * triple with an end of the person's own at another server, the count is never smaller than what goes.
 */
class EngineForgetCountsOwnEndSettlingTest {
    private val other = "https://other.example"
    private val bob = "0b6f0c2e-6c1d-4c8e-9a51-3f1d2c7e8a90"

    /** A device state whose reads of the keys [failGet] names throw. */
    private class Flaky(val inner: MemoryDeviceState) : DeviceState {
        @Volatile var failGet: (String) -> Boolean = { false }
        override fun get(key: String): String? = if (failGet(key)) throw IllegalStateException("cannot read $key now") else inner.get(key)
        override fun keys(): Set<String> = inner.keys()
        override fun set(key: String, value: String?) = inner.set(key, value)
    }

    private class World(val e: Env, val flaky: Flaky, val crypto: CryptoProvider)

    /** A computer's process over [e]'s server, files and stores, with the device state [flaky]. */
    private fun process(e: Env, flaky: Flaky, crypto: CryptoProvider): EngineAppApi {
        val engine = AppEngine(AppPlatform.LINUX, "Device", BearerTransport(mapOf(e.instance.origin to e.server)),
            flaky, e.secure, crypto,
            { e.instance.now }, baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
            cacheFiles = e.files, keepsAtRest = { e.consent.on }, contentStores = ContentStores(crypto, e.records, e.queue))
        return EngineDesktopAppApi(engine).also { it.start() }
    }

    /** A copy at rest with "Bank" synced, opened by a second process whose device state is [Flaky]. */
    private suspend fun world(crypto: CryptoProvider): World {
        val first = RestoredStopRig.env(crypto, desktop = true).also { it.server.fileMaxBytes = 1_000_000 }
        first.copyAtRest()
        first.app.lock()
        first.app.close()
        val flaky = Flaky(first.state)
        val app = process(first, flaky, crypto)
        val e = Env(first.instance, first.server, first.files, first.state, first.secure, first.records, first.queue, first.consent, app)
        e.unlock()
        assertTrue(assertNotNull(e.app.vault).keptAtRest, "the copy is kept at rest")
        return World(e, flaky, crypto)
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

    /** [text], a JSON list of entries, joined to the list already kept under [key]. */
    private fun merge(state: DeviceState, key: String, text: String) =
        state.set(key, state.get(key)?.let { it.removeSuffix("]") + "," + text.removePrefix("[") } ?: text)

    /** A pin for [other]: the origin's own pin record, under [other]'s address (so another server this device knows). */
    private fun pinOther(state: DeviceState, o: String) {
        if (state.get("ovh.pin|$other") != null) return
        val text = assertNotNull(state.get("ovh.pin|$o"), "the origin's pin")
        state.set("ovh.pin|$other", text.replace("\"$o\"", "\"$other\""))
    }

    private fun forgetting(at: String, email: String, u: String) = """[["$at","$email","$u"]]"""
    private fun deletion(at: String, u: String) = """[["$at","$u","alice@example.com","tie:no","others:no","take"]]"""

    /** Where records cannot be read now ([failGet]), and how a start puts them right ([recover]). */
    private class Setting(var failGet: (String) -> Boolean = { false }, var recover: () -> Unit = {})

    /** The device of account [u] at [o], with the sightings [hows] set in [state] and [secure]. */
    private fun arrange(hows: List<String>, state: DeviceState, secure: DeviceState, o: String, u: String, fullSession: String?, app: EngineAppApi?, files: RestoredStopRig.Files?): Setting {
        val s = Setting()
        fun unreadable(key: String) { val f = s.failGet; s.failGet = { it == key || f(it) } }
        for (how in hows) when (how) {
            "none" -> Unit
            "sessionOther" -> secure.set(SessionKeeper.KEY, """{"userId":"$u","origin":"$other"}""")
            "fullSessionOther" -> secure.set(SessionKeeper.KEY, assertNotNull(fullSession).replace("\"$o\"", "\"$other\""))
            "sessionHere" -> secure.set(SessionKeeper.KEY, """{"userId":"$u","origin":"$o"}""")
            "sessionNotJson" -> secure.set(SessionKeeper.KEY, "not a session")
            "sessionNoUserId" -> secure.set(SessionKeeper.KEY, """{"origin":"$other"}""")
            "heldPinnedOther" -> { pinOther(state, o); append(state, EngineAppApi.HELD_KEY, "$other|$u") }
            "heldPinlessOther" -> append(state, EngineAppApi.HELD_KEY, "$other|$u")
            "heldHere" -> append(state, EngineAppApi.HELD_KEY, "$o|$u")
            // A copy held at another server this device knows, whose copy at rest is stopped.
            "heldStoppedOther" -> {
                pinOther(state, o)
                append(state, EngineAppApi.HELD_KEY, "$other|$u")
                val cache = assertNotNull(files, "a rig with cache files").open(EngineVault.cacheName(assertNotNull(app), other, u), u)
                ItemStore(cache).setRestoredStop(0, RestoredStopRig.JUMP)
            }
            "addressOther" -> state.set("${SessionKeeper.EMAIL_BINDING_PREFIX}$other|alice@example.com", "$u|key")
            "addressHere" -> state.set("${SessionKeeper.EMAIL_BINDING_PREFIX}$o|bob@example.com", "$u|key")
            "ownEndOther" -> append(state, SessionKeeper.OWN_ENDS_KEY, "$other|$u|SIGNED_OUT")
            "ownEndAndOutcomeOther" -> {
                append(state, SessionKeeper.OWN_ENDS_KEY, "$other|$u|SIGNED_OUT")
                state.set("${EngineAccountSettings.OUTCOME_UNKNOWN_KEY}$other|$u", "1")
            }
            "ownEndHere" -> append(state, SessionKeeper.OWN_ENDS_KEY, "$o|$u|SIGNED_OUT")
            "forgettingOther" -> merge(state, EngineAppApi.FORGETTING_KEY, forgetting(other, "alice@example.com", u))
            "forgettingHere" -> merge(state, EngineAppApi.FORGETTING_KEY, forgetting(o, "bob@example.com", u))
            "outcomeOther" -> state.set("${EngineAccountSettings.OUTCOME_UNKNOWN_KEY}$other|$u", "1")
            "outcomeHere" -> state.set("${EngineAccountSettings.OUTCOME_UNKNOWN_KEY}$o|$u", "1")
            "deletionOther" -> merge(state, EngineAccountSettings.DELETION_KEY, deletion(other, u))
            "deletionHere" -> merge(state, EngineAccountSettings.DELETION_KEY, deletion(o, u))
            "unreadableOutcomeOther" -> {
                val key = "${EngineAccountSettings.OUTCOME_UNKNOWN_KEY}$other|not-an-id"
                state.set(key, "1")
                val r = s.recover
                s.recover = { r(); state.set(key, null) }
            }
            "unreadableAddressHereOtherAddress" -> {
                val key = "${SessionKeeper.EMAIL_BINDING_PREFIX}$o|bob@example.com"
                state.set(key, "$bob|key")
                unreadable(key)
            }
            "unreadableAddressOther" -> {
                val key = "${SessionKeeper.EMAIL_BINDING_PREFIX}$other|bob@example.com"
                state.set(key, "$bob|key")
                unreadable(key)
            }
            else -> error(how)
        }
        return s
    }

    /** One state's line: the count, the end's result, and whether the signed change is still there at each point. */
    private class Line(val hows: List<String>, val count: Int?, val r: Any, val end: Boolean, val sweep: Boolean, val start: Boolean, val failure: String? = null) {
        /** What went of the one signed change, at the end or afterwards. */
        val gone: Int get() = if (end && sweep && start) 0 else 1
        private fun k(b: Boolean) = if (b) "kept" else "gone"
        override fun toString() = failure?.let { "${hows.joinToString("+")} FAILED $it" }
            ?: "${hows.joinToString("+")} count=$count r=$r end=${k(end)} sweep=${k(sweep)} start=${k(start)}"
    }

    /** "Forget this server" over the stopped copy with one signed change waiting, in the states [hows]. */
    private suspend fun forgetServer(hows: List<String>): Line = withTimeout(120_000) {
        val w = world(createCryptoProvider())
        val e = w.e
        e.stopAndOpen()
        val (o, u) = e.account()
        val signed = StoredVaultLogs.recordKey(u, "BBBBBBBBBBBBBBBBBBBBBB", "pending")
        e.state.set(signed, "a signed change")
        e.state.set("ovh.log|$u|pending-index", "BBBBBBBBBBBBBBBBBBBBBB")
        val s = arrange(hows, w.flaky, e.secure, o, u, e.secure.get(SessionKeeper.KEY), e.app, e.files)
        w.flaky.failGet = s.failGet
        val fc = assertNotNull(e.app.instance.forgetServerCheck(assertNotNull(e.app.snapshot.instance)))
        val r = e.app.instance.forgetServerConfirmed(fc)
        val end = e.state.get(signed) != null
        w.flaky.failGet = { false }
        s.recover()
        e.app.sweepAccounts()
        val sweep = e.state.get(signed) != null
        e.app.close()
        process(e, w.flaky, w.crypto)
        Line(hows, fc.unsentChanges, r, end, sweep, e.state.get(signed) != null)
    }

    private val strong = "correct horse Battery 9 staple"
    private val alice = "alice@example.com"

    private fun device(server: FakeInstance, state: DeviceState, crypto: CryptoProvider, secure: DeviceState = MemoryDeviceState()): EngineAppApi = EngineAppApi(
        AppEngine(AppPlatform.ANDROID, "Pixel", BearerTransport(mapOf(server.origin to server)), state, secure, crypto,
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

    /**
     * The forgetting of an earlier account, with one signed change waiting, in the states [hows]; [besideKept] where this
     * process keeps the session of another account its server ended, while the secure store holds the earlier account's
     * session at [besideKept] (another process's).
     */
    private suspend fun earlier(hows: List<String>, besideKept: String? = null): Line = withTimeout(120_000) {
        val crypto = createCryptoProvider()
        val server = FakeInstance(crypto)
        val flaky = Flaky(MemoryDeviceState())
        val d = device(server, flaky, crypto)
        val a = register(d, alice)
        val fullSession = d.engine.secure.get(SessionKeeper.KEY)
        assertEquals(PlainResult.DONE, d.signOut())
        server.accounts.remove(alice)
        register(device(server, MemoryDeviceState(), crypto), alice)
        val o = server.origin
        if (besideKept != null) {
            register(d, "carol@example.com")
            d.keeper.endedByServer(o)
            d.signInAgain(assertNotNull(d.snapshot.locked))
        }
        val signed = StoredVaultLogs.recordKey(a, "BBBBBBBBBBBBBBBBBBBBBB", "pending")
        flaky.set(signed, "a signed change")
        flaky.set("ovh.log|$a|pending-index", "BBBBBBBBBBBBBBBBBBBBBB")
        d.entry.openSignIn(d.at())
        d.entry.openPasswordSignIn(d.at())
        assertEquals(ServerResult.DONE, d.entry.chooseOwnServer(d.at(), o))
        (d.snapshot.entry as? EntryScreen.TrustGate)?.let { assertEquals(ServerResult.DONE, d.entry.confirmTrustGate(it)) }
        val answer = d.entry.submitSignIn(d.at(), alice, strong)
        if (besideKept != null && answer != SignInAnswer.IDENTITY_FAULT) {
            return@withTimeout Line(listOf("besideKept"), null, "SIGN-IN $answer offer=${d.snapshot.earlierAccount != null}", true, true, true)
        }
        assertEquals(SignInAnswer.IDENTITY_FAULT, answer)
        if (besideKept != null) {
            assertNotNull(d.keeper.session, "another account's session is kept")
            d.engine.secure.set(SessionKeeper.KEY, assertNotNull(fullSession).replace("\"$o\"", "\"$besideKept\""))
        }
        val s = arrange(hows, flaky, d.engine.secure, o, a, fullSession, null, null)
        flaky.failGet = s.failGet
        assertTrue(d.entry.askToForgetEarlierAccount(assertNotNull(d.snapshot.earlierAccount)))
        val known = assertNotNull(d.snapshot.earlierAccount)
        // The keeper's forgetting throws over an address record it cannot read: the count before it is still the case's.
        val r: Any = runCatching { d.entry.forgetEarlierAccount(known) }.getOrElse { "THREW" }
        val end = flaky.get(signed) != null
        flaky.failGet = { false }
        s.recover()
        d.sweepAccounts()
        val sweep = flaky.get(signed) != null
        d.close()
        device(server, flaky, crypto, d.engine.secure)
        Line(hows, known.unsentChanges, r, end, sweep, flaky.get(signed) != null)
    }

    private fun one(at: suspend (List<String>) -> Line, vararg hows: String): String = runBlocking { at(hows.toList()) }.toString()

    // ---- a copy held where an own end stands ----

    @Test fun aCopyHeldWhereAnOwnEndStandsAtAnotherServerIsCannotTellAtForgetThisServer() {
        assertEquals("ownEndOther+heldPinnedOther count=null r=DONE end=gone sweep=gone start=gone",
            one(::forgetServer, "ownEndOther", "heldPinnedOther"))
    }

    @Test fun aCopyHeldWhereAnOwnEndStandsAtAnotherServerIsCannotTellAtTheEarlierAccountsForget() {
        assertEquals("ownEndOther+heldPinnedOther count=null r=FORGOTTEN end=gone sweep=gone start=gone",
            one({ earlier(it) }, "ownEndOther", "heldPinnedOther"))
    }

    // ---- the tie that holds ----

    @Test fun aCopyHeldUnderAPinWithNoOwnEndKeepsTheChangeUncounted() {
        assertEquals("heldPinnedOther count=0 r=DONE end=kept sweep=kept start=kept", one(::forgetServer, "heldPinnedOther"))
        assertEquals("heldPinnedOther count=0 r=FORGOTTEN end=kept sweep=kept start=kept", one({ earlier(it) }, "heldPinnedOther"))
    }

    @Test fun anOwnEndOverAStoppedCopyAtAnotherServerIsCannotTell() {
        assertEquals("ownEndOther+heldStoppedOther count=null r=DONE end=kept sweep=kept start=kept",
            one(::forgetServer, "ownEndOther", "heldStoppedOther"))
    }

    // ---- an end of the account begun and not finished that this end leaves standing: the further start finishes it ----

    @Test fun anAddressBesideADeletionBegunAtAnotherServerIsCannotTell() {
        assertEquals("addressOther+deletionOther count=null r=DONE end=kept sweep=kept start=gone",
            one(::forgetServer, "addressOther", "deletionOther"))
    }

    @Test fun aPinlessCopyBesideAForgettingBegunAtAnotherServerIsCannotTell() {
        assertEquals("heldPinlessOther+forgettingOther count=null r=DONE end=kept sweep=kept start=gone",
            one(::forgetServer, "heldPinlessOther", "forgettingOther"))
    }

    @Test fun aForgettingUnderAnotherAddressAtTheEndedServerIsCannotTell() {
        assertEquals("forgettingHere+outcomeHere count=null r=FORGOTTEN end=kept sweep=kept start=gone",
            one({ earlier(it) }, "forgettingHere", "outcomeHere"))
    }

    /** A sighting at a server where no such mark of the account stands keeps the number, a mark elsewhere or not. */
    @Test fun aTieAtAServerWithNoUnfinishedEndStaysANumber() {
        assertEquals("addressOther count=0 r=DONE end=kept sweep=kept start=kept", one(::forgetServer, "addressOther"))
        assertEquals("addressOther count=0 r=FORGOTTEN end=kept sweep=kept start=kept", one({ earlier(it) }, "addressOther"))
        assertEquals("addressOther+forgettingHere count=0 r=FORGOTTEN end=kept sweep=kept start=kept",
            one({ earlier(it) }, "addressOther", "forgettingHere"))
        assertEquals("heldPinnedOther+forgettingHere count=0 r=FORGOTTEN end=kept sweep=kept start=kept",
            one({ earlier(it) }, "heldPinnedOther", "forgettingHere"))
    }

    /** A deletion whose outcome is not known at another server, alone: the start here cannot learn it, and it stays. */
    @Test fun aDeletionOfUnknownOutcomeAtAnotherServerIsCannotTell() {
        assertEquals("outcomeOther count=null r=DONE end=kept sweep=kept start=kept", one(::forgetServer, "outcomeOther"))
        assertEquals("outcomeOther count=null r=FORGOTTEN end=kept sweep=kept start=kept", one({ earlier(it) }, "outcomeOther"))
    }

    // ---- the earlier account's session in the secure store beside another account's kept session ----

    /**
     * This process keeps another account's session that its server ended, and the sign-in screens are on show: the sign-in
     * of the earlier account's address is refused (another account is kept), so its forgetting is never offered beside a
     * kept session, and no count is made there.
     */
    @Test fun theEarlierAccountsForgetIsNotOfferedBesideAnotherKeptSession() {
        val l = listOf("https://h.example", other).map { at -> runBlocking { earlier(listOf("none"), besideKept = at) } }
        println("besideKept:\n" + l.joinToString("\n"))
        assertTrue(l.all { it.r == "SIGN-IN ANOTHER_ACCOUNT_KEPT offer=false" }, l.joinToString("\n"))
    }

    // ---- the walk over pairs, and over triples with an end of the person's own at another server ----

    private val ownEndElsewhere = setOf("ownEndOther", "ownEndAndOutcomeOther")
    /** The marks of an end of the account not finished: an own end not settled, a forgetting or a deletion begun, an unknown outcome. */
    private val unfinished = setOf("ownEndOther", "ownEndHere", "ownEndAndOutcomeOther", "forgettingOther", "forgettingHere",
        "outcomeOther", "outcomeHere", "deletionOther", "deletionHere")
    private val sessions = setOf("sessionOther", "fullSessionOther", "sessionHere", "sessionNotJson", "sessionNoUserId")
    private val cannotRead = setOf("unreadableOutcomeOther", "unreadableAddressOther", "unreadableAddressHereOtherAddress", "sessionNoUserId")

    /** Why the states [c] cannot be on one device at once; null where they can. */
    private fun impossible(c: List<String>): String? = when {
        c.count { it in sessions } > 1 -> "one session record names two servers or accounts"
        "heldPinnedOther" in c && "heldPinlessOther" in c -> "one address both pinned and not"
        c.containsAll(ownEndElsewhere) -> "one end of the person's own recorded twice"
        else -> null
    }

    private fun combos(states: List<String>): List<List<String>> {
        val out = ArrayList<List<String>>()
        for (i in states.indices) for (j in i + 1 until states.size) {
            out += listOf(states[i], states[j])
            for (k in j + 1 until states.size) {
                val t = listOf(states[i], states[j], states[k])
                if (t.any { it in ownEndElsewhere }) out += t
            }
        }
        return out
    }

    private fun walk(name: String, states: List<String>, at: suspend (List<String>) -> Line) {
        val all = combos(states)
        val skipped = all.mapNotNull { c -> impossible(c)?.let { c to it } }
        val todo = all.filter { impossible(it) == null }
        val started = System.nanoTime()
        val pool = Executors.newFixedThreadPool(6)
        val lines = try {
            todo.map { c ->
                pool.submit(Callable {
                    runCatching { runBlocking { at(c) } }.getOrElse { Line(c, null, "", true, true, true, "${it::class.simpleName}: ${it.message?.take(200)}") }
                })
            }.map { it.get(20, TimeUnit.MINUTES) }
        } finally {
            pool.shutdownNow()
        }
        val seconds = (System.nanoTime() - started) / 1_000_000_000
        val failed = lines.filter { it.failure != null }
        val ok = lines.filter { it.failure == null }
        // What goes counts through the further start too: a forgetting or a deletion begun that this end leaves standing is
        // finished there, and what then goes is never more than the count.
        val smaller = ok.filter { it.count != null && it.count < it.gone }
        val larger = ok.filter { it.count != null && it.count > it.gone }
        val nulls = ok.filter { it.count == null }
        val byMark = nulls.filter { l -> l.hows.any { it in unfinished } }
        val byUnreadable = nulls.filter { l -> l.hows.any { it in cannotRead } }
        val byHeldHere = nulls.filter { l -> "heldHere" in l.hows }
        val nullsOther = nulls - (byMark + byUnreadable + byHeldHere).toSet()
        val report = buildString {
            appendLine("WALK $name: ${all.size} sets (${all.count { it.size == 2 }} pairs, ${all.count { it.size == 3 }} triples), ${skipped.size} skipped, ${lines.size} run in ${seconds}s")
            appendLine("WALK $name: failed=${failed.size} smaller=${smaller.size} larger=${larger.size} nulls=${nulls.size} (with an unfinished end of the account: ${byMark.size}, " +
                "with a record that cannot be read: ${byUnreadable.size}, with heldHere: ${byHeldHere.size}, none of these: ${nullsOther.size})")
            skipped.groupBy({ it.second }, { it.first }).forEach { (why, c) -> appendLine("SKIPPED $name ${c.size} ($why)") }
            failed.forEach { appendLine("FAILED $name $it") }
            smaller.forEach { appendLine("SMALLER $name $it") }
            larger.forEach { appendLine("LARGER $name $it") }
            nullsOther.forEach { appendLine("NULL-OTHER $name $it") }
            nulls.forEach { appendLine("NULL $name $it") }
        }
        println(report)
        assertTrue(failed.isEmpty() && smaller.isEmpty() && larger.isEmpty() && nullsOther.isEmpty(), report)
    }

    private val atForgetServer = listOf("sessionOther", "sessionNotJson", "sessionHere", "heldPinnedOther", "heldPinlessOther",
        "addressOther", "addressHere", "ownEndOther", "ownEndHere", "ownEndAndOutcomeOther", "forgettingOther", "forgettingHere",
        "outcomeOther", "outcomeHere", "deletionOther", "deletionHere", "unreadableOutcomeOther", "unreadableAddressOther")

    private val atEarlier = listOf("sessionOther", "fullSessionOther", "sessionNotJson", "sessionHere", "sessionNoUserId", "heldPinnedOther",
        "heldHere", "addressOther", "addressHere", "ownEndOther", "ownEndHere", "ownEndAndOutcomeOther", "forgettingOther", "forgettingHere",
        "outcomeOther", "outcomeHere", "deletionOther", "deletionHere", "unreadableOutcomeOther", "unreadableAddressHereOtherAddress")

    @Test fun theWalkNeverCountsShortAtForgetThisServer() = walk("F", atForgetServer, ::forgetServer)

    @Test fun theWalkNeverCountsShortAtTheEarlierAccountsForget() = walk("E", atEarlier) { earlier(it) }
}
