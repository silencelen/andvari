package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.DeletionResult
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.engine.RestoredStopRig.JUMP
import io.silencelen.andvari.core.app.engine.RestoredStopRig.STRONG
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.at
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cacheName
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.login
import io.silencelen.andvari.core.app.engine.RestoredStopRig.signUp
import io.silencelen.andvari.core.app.engine.RestoredStopRig.stoppedByMark
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.VaultCache
import io.silencelen.andvari.core.client.items.ItemStore
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.ClientPolicy
import io.silencelen.andvari.core.model.wire.SignupMode
import io.silencelen.andvari.core.model.wire.SignupPolicy
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * What the sign-out's check knows of a copy's stop with no vault open over it: what is kept of the stop of which account,
 * when that goes, and the one read of the copy at rest (only of a copy this device holds, only where an opening would open
 * it at rest, closing what it opened).
 */
class EngineRestoredStopKeptAndReadTest {
    private val crypto = createCryptoProvider()

    private fun policy(instance: FakeInstance, allows: Boolean) = ClientPolicy(emptyMap(), KdfParams.DEFAULT, 300, 30, allows, 3600, 30, 1, 1, instance.now,
        SignupPolicy(SignupMode.OPEN, false, true, 0), false)

    /** An app over [from]'s server and stores, with [files] for its cache files (null: none, as a platform without them). */
    private fun appOver(from: RestoredStopRig.Env, files: VaultCacheFiles?): EngineAppApi {
        val engine = AppEngine(AppPlatform.ANDROID, "Device", BearerTransport(mapOf(from.instance.origin to from.server)),
            from.state, from.secure, crypto, { from.instance.now }, baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined,
            work = Dispatchers.Unconfined, cacheFiles = files, keepsAtRest = { from.consent.on }, contentStores = ContentStores(crypto, from.records, from.queue))
        return EngineAppApi(engine).also { it.start() }
    }

    /** A process with no cache files at all, a first one or over [from]'s server and stores (a restart). */
    private fun envWithoutFiles(from: RestoredStopRig.Env? = null): RestoredStopRig.Env {
        val instance = from?.instance ?: FakeInstance(crypto)
        val server = from?.server ?: RestoredStopRig.Server(instance)
        val state = from?.state ?: MemoryDeviceState()
        val secure = from?.secure ?: MemoryDeviceState()
        val records = from?.records ?: RestoredStopRig.Records()
        val queue = from?.queue ?: InMemorySaveQueue()
        val consent = from?.consent ?: RestoredStopRig.Consent()
        val files = RestoredStopRig.Files()
        val engine = AppEngine(AppPlatform.ANDROID, "Device", BearerTransport(mapOf(instance.origin to server)), state, secure, crypto,
            { instance.now }, baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
            cacheFiles = null, keepsAtRest = { consent.on }, contentStores = ContentStores(crypto, records, queue))
        val app = EngineAppApi(engine).also { it.start() }
        return RestoredStopRig.Env(instance, server, files, state, secure, records, queue, consent, app)
    }

    /** Cache files over [inner] that count the closes of what they open. */
    private class CountingFiles(val inner: RestoredStopRig.Files) : VaultCacheFiles {
        var closes = 0
        override fun open(fileName: String, userId: String): VaultCache {
            val c = inner.open(fileName, userId)
            return object : VaultCache by c {
                override fun close() {
                    closes++
                    c.close()
                }
            }
        }
        override fun delete(fileName: String): Boolean = inner.delete(fileName)
    }

    /** From the first screen through a sign-up at this server for [email] to the kit on show; nothing is composed yet. */
    private suspend fun RestoredStopRig.Env.toTheKit(email: String) {
        val a = app
        a.entry.openOwnServer(a.at())
        assertEquals(ServerResult.DONE, a.entry.submitServerAddress(a.at(), "h.example"))
        (a.snapshot.entry as? EntryScreen.TrustGate)?.let { assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(it)) }
        assertEquals(ServerResult.DONE, a.entry.createAccountHere(a.at()))
        assertEquals(SignUpStartResult.DONE, a.entry.startSignUp(a.at(), email, true))
        assertEquals(CodeResult.DONE, a.entry.verifySignUpCode(a.at(), "482915"))
        assertEquals(CreateAccountResult.DONE, a.entry.createAccount(a.at(), NewAccountInput("", "Alice", STRONG, true)))
        a.at<EntryScreen.Kit>()
    }

    /** The open vault, composed in memory, meets the jump at its next pull: it stops there, with no copy at rest. */
    private suspend fun RestoredStopRig.Env.stopInMemory() {
        signUp()
        val v = assertNotNull(app.vault)
        assertFalse(v.keptAtRest, "the first opening is in memory")
        assertEquals(ActionResult.Ok, assertNotNull(app.content).saveLogin(null, login("Bank"), null))
        assertEquals(ActionResult.Ok, assertNotNull(app.content).syncQuietly())
        server.rev += JUMP
        server.lastJumpRev = server.rev
        assertNotNull(app.content).syncQuietly()
        assertTrue(assertNotNull(app.vault).items.stoppedAtJump, "the copy in memory stopped at the jump")
    }

    /**
     * At the kit of a new account, which this device holds no copy of, under a kept policy that allows a copy and with
     * every open of a cache file failing: nothing is read at rest, and nothing asks about a backup file.
     */
    @Test fun atTheKitOfANewAccountNothingIsReadAtRestAndNothingAsks() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.toTheKit(RestoredStopRig.EMAIL)
        val origin = e.instance.origin
        e.app.policies.record(origin, policy(e.instance, allows = true), e.instance.now)
        assertTrue(e.app.policies.get(origin)?.offlineCacheAllowed == true, "a policy that allows a copy is kept")
        e.files.failOpen = true
        val check = assertNotNull(e.app.signOutCheck(), "a sign-out acts at the kit")
        assertEquals(0, check.unsentChanges, "no copy is held: nothing to lose")
        assertFalse(check.restoredStop, "no backup question at the kit of a new account")
        assertNull(check.restoredLine)
        e.files.failOpen = false
        val opened = e.files.opened.size
        assertFalse(assertNotNull(e.app.signOutCheck()).restoredStop)
        assertEquals(opened, e.files.opened.size, "no cache file is opened, so none is made")
    }

    /**
     * A copy in memory stopped at a jump, its session ended by the server (its stop is kept for the check), then a policy
     * that forbids copies: the policy's run, which needs no opening there, drops the account's data, and what was kept of
     * the stop goes with it. The check then asks no backup question.
     */
    @Test fun whenThePolicysRunDropsTheAccountsDataTheStopKeptOfItGoes() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.stopInMemory()
        val (origin, userId) = e.account()
        e.app.bellRevoked(origin, userId)
        assertEquals(AppPhase.LOCKED, e.app.snapshot.phase)
        assertTrue(assertNotNull(e.app.signOutCheck()).restoredStop, "before: the stop kept at the session's end")
        e.server.offlineCache = false
        e.app.policies.record(origin, policy(e.instance, allows = false), e.instance.now)
        e.app.policyWipe.running?.join()
        assertNull(e.files.caches[e.cacheName()], "the policy's run left nothing at rest")
        val check = assertNotNull(e.app.signOutCheck())
        assertFalse(check.restoredStop, "nothing of the copy is held: no backup question")
    }

    /** A computer whose stopped copy is in memory only: turning "Keep me signed in" off deletes no copy at rest, so it asks nothing. */
    @Test fun aComputerWhoseStoppedCopyIsInMemoryIsAskedNothingAtTheSwitch() = runBlocking<Unit> {
        val twin = RestoredStopRig.env(crypto, desktop = true)
        twin.stoppedByMark()
        assertNotNull((twin.app as EngineDesktopAppApi).keepOffCheck(), "a stopped copy at rest: asked")

        val e = RestoredStopRig.env(crypto, desktop = true)
        e.stopInMemory()
        assertNull((e.app as EngineDesktopAppApi).keepOffCheck(), "no copy at rest: nothing to ask")
    }

    /** A platform without cache files, after a restart into the lock screen: nothing is at rest, so nothing is stopped there. */
    @Test fun withoutCacheFilesALockedCheckAfterARestartHasNoStop() = runBlocking<Unit> {
        val first = envWithoutFiles()
        first.signUp()
        first.app.lock()
        val e = envWithoutFiles(from = first)
        assertEquals(AppPhase.LOCKED, e.app.snapshot.phase)
        val check = assertNotNull(e.app.signOutCheck())
        assertNull(check.unsentChanges, "held: cannot tell")
        assertFalse(check.restoredStop)
        assertNull(check.restoredLine)
    }

    /** After a restart into the lock screen over a stopped copy, the one read at rest closes the file it opened. */
    @Test fun theReadAtRestClosesTheFileItOpened() = runBlocking<Unit> {
        val first = RestoredStopRig.env(crypto)
        first.stoppedByMark()
        first.app.lock()
        val files = CountingFiles(first.files)
        val app = appOver(first, files)
        assertEquals(AppPhase.LOCKED, app.snapshot.phase)
        val opened = first.files.opened.size
        val closes = files.closes
        assertTrue(assertNotNull(app.signOutCheck()).restoredStop)
        assertEquals(opened + 1, first.files.opened.size, "one read")
        assertEquals(closes + 1, files.closes, "what the read opened is closed")
    }

    /**
     * Locked on a computer, the platform's consent to keep a copy switched off and its files deleted: no opening would open
     * a copy at rest, so the check opens no cache file and makes none.
     */
    @Test fun withTheConsentOffTheCheckOpensNoFileAndMakesNone() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto, desktop = true)
        e.stoppedByMark()
        val name = e.cacheName()
        e.app.lock()
        e.consent.on = false
        e.app.atRestConsentChanged()
        e.files.delete(name)
        val opened = e.files.opened.size
        assertFalse(assertNotNull(e.app.signOutCheck()).restoredStop)
        assertEquals(opened, e.files.opened.size, "nothing opened")
        assertNull(e.files.caches[name], "no file made")
    }

    /**
     * The stop kept of a copy is that account's only: a start that settles the record of an end of the person's own over
     * a stopped copy (a record is not the person's answer) leaves the copy, and its stop is known from then on; a sign-up
     * of another account at the same server follows, and the check at the new account's kit asks nothing.
     */
    @Test fun theStopKeptOfOneAccountIsNotAnothersAtItsKit() = runBlocking<Unit> {
        val before = RestoredStopRig.env(crypto)
        before.stoppedByMark()
        val first = before.account()
        val name = before.cacheName()
        before.app.lock()
        before.app.close()
        before.secure.set(io.silencelen.andvari.core.client.session.SessionKeeper.KEY, null)
        before.state.set(io.silencelen.andvari.core.client.session.SessionKeeper.OWN_ENDS_KEY, "${first.first}|${first.second}|SIGNED_OUT")
        val e = RestoredStopRig.env(crypto, from = before)
        assertEquals(AppPhase.ENTRY, e.app.snapshot.phase)
        assertNotNull(e.files.caches[name]?.clientState(ItemStore.RESTORED_STOP), "the stopped copy stays at rest")
        e.toTheKit("bob@example.com")
        assertFalse(e.account() == first, "another account is kept now")
        val check = assertNotNull(e.app.signOutCheck(), "a sign-out acts at the kit")
        assertFalse(check.restoredStop, "the other account's stop is not this one's")
        assertNull(check.restoredLine)
    }

    /** A locked copy that is not stopped, after a restart into the lock screen: its check reads the copy at rest once. */
    @Test fun afterARestartTheCheckOfACopyNotStoppedReadsItOnce() = runBlocking<Unit> {
        val first = RestoredStopRig.env(crypto)
        first.copyAtRest()
        first.app.lock()
        val e = RestoredStopRig.env(crypto, from = first)
        assertEquals(AppPhase.LOCKED, e.app.snapshot.phase)
        val opened = e.files.opened.size
        val check = assertNotNull(e.app.signOutCheck())
        assertFalse(check.restoredStop, "read, and not stopped")
        assertEquals(opened + 1, e.files.opened.size, "the copy at rest was read once")
        assertFalse(assertNotNull(e.app.signOutCheck()).restoredStop)
        assertEquals(opened + 1, e.files.opened.size, "and what it said is kept")
    }
}
