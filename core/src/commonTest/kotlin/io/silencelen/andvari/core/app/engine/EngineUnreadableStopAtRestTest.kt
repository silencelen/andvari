package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.STRONG
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.at
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cacheName
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cardReadCarriedNothing
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cardReadFirst
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.login
import io.silencelen.andvari.core.app.engine.RestoredStopRig.signUp
import io.silencelen.andvari.core.app.engine.RestoredStopRig.stoppedThroughCourse
import io.silencelen.andvari.core.app.engine.RestoredStopRig.unlock
import io.silencelen.andvari.core.client.items.ItemStore
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.session.SessionKeeper
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A stop that cannot be read counts as a stop, also where no copy would be kept at rest now (the platform's consent is
 * off): a device that holds a copy whose mark it cannot read sends that server only the allowed routes, at the lock
 * screen as after an unlock, which then fails as it fails over storage that cannot be read with the consent on. Its
 * neighbours stay as they were: a readable mark decides, with the consent on or off; a device that holds no copy of the
 * account, another account and another server are not held; and the ends still reach such a copy.
 */
class EngineUnreadableStopAtRestTest {
    private val crypto = createCryptoProvider()

    private val allowed = setOf(WireRoute.ACCOUNT_KEYS, WireRoute.ACCOUNT_RECOVERY_REQUESTS, WireRoute.REFRESH, WireRoute.LOGOUT, WireRoute.END_SESSION)

    /** The routes asked through the keeper's own client, each answered with no answer. */
    private val asked = listOf(WireRoute.CLIENT_POLICY, WireRoute.ACCOUNT_STATE_GET, WireRoute.ACCOUNT_KEYS, WireRoute.DEVICES, WireRoute.ACCOUNT_RECOVERY_REQUESTS, WireRoute.SYNC)

    /** What leaves of [asked] over a copy that is held. */
    private val askedHeld = asked.filter { it in allowed }

    /** The routes a stopped copy must not send after an unlock over it. */
    private val afterUnlock = listOf(WireRoute.SYNC, WireRoute.INSTANCE, WireRoute.USAGE_GET, WireRoute.LINK_ANSWERS, WireRoute.DEVICES, WireRoute.PUSH)

    private suspend fun ask(e: Env): List<WireRoute> {
        for (r in asked) e.server.override[r] = WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
        e.server.seen.clear()
        val client = e.app.keeper.clientFor(e.server.origin)
        for (r in asked) client.call(r) { it }
        val seen = e.server.seen.toList()
        for (r in asked) e.server.override.remove(r)
        e.server.seen.clear()
        return seen
    }

    /** The last process of [restarted], and the name of the copy's file. */
    private class Bed(val e: Env, val name: String)

    /**
     * A copy at rest (stopped through the stop's own course where [stopped]), locked, and the app ended; started again
     * with the platform's consent [consentOn], into the lock screen; its file cannot be read where [unreadable].
     */
    private fun restarted(stopped: Boolean, consentOn: Boolean, unreadable: Boolean): Bed = runBlocking {
        val before = RestoredStopRig.env(crypto)
        if (stopped) before.stoppedThroughCourse() else before.copyAtRest()
        val name = before.cacheName()
        before.app.lock()
        before.app.close()
        before.consent.on = consentOn
        val e = RestoredStopRig.env(crypto, from = before)
        assertEquals(AppPhase.LOCKED, e.app.snapshot.phase)
        if (unreadable) e.files.unreadable += name
        Bed(e, name)
    }

    private fun Bed.markAtRest(): String? = e.files.caches[name]?.clientState(ItemStore.RESTORED_STOP)

    private suspend fun Env.tryUnlock(): Result<VaultUnlockResult> = runCatching { app.unlock(assertNotNull(app.snapshot.locked), STRONG) }

    /**
     * The check's bed: the consent off, a stopped copy at rest whose file cannot be read. At the lock screen only the
     * allowed routes leave; the unlock fails and no vault opens; nothing more leaves, a save included; the copy stays at
     * rest with its mark.
     */
    @Test fun withTheConsentOffAnUnreadableStopRefusesAtTheLockAndAfterTheUnlock() = runBlocking<Unit> {
        val b = restarted(stopped = true, consentOn = false, unreadable = true)
        val e = b.e
        assertEquals(cardReadFirst(askedHeld), ask(e), "at the lock screen only the allowed routes leave")
        e.cardReadCarriedNothing()
        val pushed = e.server.items.size
        e.server.seen.clear()
        val un = e.tryUnlock()
        assertTrue(un.isFailure, "the unlock fails, as over storage that cannot be read with the consent on: ${un.getOrNull()}")
        assertNull(e.app.content, "no vault opens")
        runCatching { e.app.content?.saveLogin(null, login("After"), null) }
        runCatching { e.app.content?.syncQuietly() }
        runCatching { e.app.devices.openDevices() }
        val opened = e.server.seen.toList() + ask(e)
        assertEquals(emptyList(), opened.filter { it !in allowed }, "after the unlock nothing more leaves")
        assertEquals(emptyList(), afterUnlock.filter { it in opened }, "no sync, server card, usage, link answers, devices or save")
        assertEquals(pushed, e.server.items.size, "nothing is saved at the server")
        runCatching { e.app.lock() }
        assertEquals(emptyList(), ask(e).filter { it !in allowed }, "locked again: the same")
        assertNotNull(b.markAtRest(), "the stopped copy stays at rest with its mark")
    }

    /** The consent on with a readable mark: held; the unlock opens the copy at rest, stopped. */
    @Test fun withTheConsentOnAReadableStopHolds() = runBlocking<Unit> {
        val e = restarted(stopped = true, consentOn = true, unreadable = false).e
        assertEquals(cardReadFirst(askedHeld), ask(e), "at the lock screen")
        e.cardReadCarriedNothing()
        e.unlock()
        val v = assertNotNull(e.app.vault)
        assertTrue(v.keptAtRest && v.items.stoppedAtJump, "the copy at rest opens, stopped")
        runCatching { e.app.devices.openDevices() }
        assertEquals(emptyList(), (e.server.seen.toList() + ask(e)).filter { it !in allowed }, "after the unlock")
    }

    /** The consent on with an unreadable mark: refused at the lock, and the unlock fails. */
    @Test fun withTheConsentOnAnUnreadableStopRefusesAndTheUnlockFails() = runBlocking<Unit> {
        val e = restarted(stopped = true, consentOn = true, unreadable = true).e
        assertEquals(cardReadFirst(askedHeld), ask(e), "at the lock screen")
        e.cardReadCarriedNothing()
        e.server.seen.clear()
        assertTrue(e.tryUnlock().isFailure, "the unlock fails")
        assertNull(e.app.content)
        assertEquals(emptyList(), (e.server.seen.toList() + ask(e)).filter { it !in allowed }, "after the unlock")
    }

    /** The consent off with a readable mark that says stopped: held; the copy at rest opens as it is, stopped. */
    @Test fun withTheConsentOffAReadableStopHolds() = runBlocking<Unit> {
        val b = restarted(stopped = true, consentOn = false, unreadable = false)
        val e = b.e
        assertEquals(cardReadFirst(askedHeld), ask(e), "at the lock screen")
        e.cardReadCarriedNothing()
        e.unlock()
        val v = assertNotNull(e.app.vault)
        assertTrue(v.keptAtRest && v.items.stoppedAtJump, "the copy at rest opens as it is, stopped")
        runCatching { e.app.devices.openDevices() }
        assertEquals(emptyList(), (e.server.seen.toList() + ask(e)).filter { it !in allowed }, "after the unlock")
        assertNotNull(b.markAtRest())
    }

    /**
     * The consent off with a readable mark that says not stopped: the copy is free, at the lock screen and after the
     * unlock (the mend does not hold every device whose consent is off).
     */
    @Test fun withTheConsentOffAMarkThatSaysNotStoppedLeavesTheCopyFree() = runBlocking<Unit> {
        val e = restarted(stopped = false, consentOn = false, unreadable = false).e
        assertEquals(cardReadFirst(asked), ask(e), "at the lock screen every route asked leaves")
        e.cardReadCarriedNothing()
        e.unlock()
        val v = assertNotNull(e.app.vault)
        assertFalse(v.items.stoppedAtJump, "not stopped")
        e.server.seen.clear()
        assertEquals(ActionResult.Ok, assertNotNull(e.app.content).syncQuietly())
        assertTrue(WireRoute.SYNC in e.server.seen, "the vault syncs: ${e.server.seen}")
        assertEquals(asked, ask(e), "after the unlock too")
    }

    /**
     * A device that holds no copy of the account is not held, its storage failing included: a fresh sign-up opens and
     * syncs, and reading the mark makes no file.
     */
    @Test fun aDeviceThatHoldsNoCopyIsNotHeld() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.consent.on = false
        e.files.failOpen = true
        e.signUp()
        assertEquals(AppPhase.UNLOCKED, e.app.snapshot.phase)
        e.server.seen.clear()
        assertEquals(ActionResult.Ok, assertNotNull(e.app.content).saveLogin(null, login("Bank"), null))
        assertEquals(ActionResult.Ok, assertNotNull(e.app.content).syncQuietly())
        assertTrue(WireRoute.SYNC in e.server.seen && WireRoute.PUSH in e.server.seen, "the vault syncs and saves: ${e.server.seen}")
        assertEquals(emptyList(), e.files.opened, "no file is opened or made")
        assertTrue(e.files.caches.isEmpty(), "no file is there")
    }

    /**
     * Once the file can be read again the copy's own mark decides: a "cannot tell" is not kept beyond the asking that
     * got it, in the same process (a copy not stopped asks freely again) and at the next start (a stopped copy opens as
     * it is, stopped).
     */
    @Test fun onceTheFileCanBeReadAgainTheMarkDecides() = runBlocking<Unit> {
        val free = restarted(stopped = false, consentOn = false, unreadable = true)
        assertEquals(cardReadFirst(askedHeld), ask(free.e), "unreadable: cannot tell")
        free.e.cardReadCarriedNothing()
        free.e.files.unreadable -= free.name
        assertEquals(asked, ask(free.e), "readable again, in the same process: the copy that is not stopped asks freely")

        val b = restarted(stopped = true, consentOn = false, unreadable = true)
        assertTrue(b.e.tryUnlock().isFailure)
        runCatching { b.e.app.lock() }
        b.e.app.close()
        b.e.files.unreadable -= b.name
        val again = RestoredStopRig.env(crypto, from = b.e)
        assertEquals(AppPhase.LOCKED, again.app.snapshot.phase)
        assertEquals(cardReadFirst(askedHeld), ask(again), "readable at the next start: stopped by its mark")
        again.cardReadCarriedNothing()
        again.unlock()
        val v = assertNotNull(again.app.vault)
        assertTrue(v.keptAtRest && v.items.stoppedAtJump, "the copy opens as it is, stopped")
        assertEquals(emptyList(), ask(again).filter { it !in allowed })
    }

    /**
     * Another server, and another account, are not held by this copy's unreadable mark: the stop is asked only of the
     * copy's own server and account, and a second account signed up here opens, syncs and opens Devices.
     */
    @Test fun anotherAccountAndAnotherServerAreNotHeld() = runBlocking<Unit> {
        val b = restarted(stopped = true, consentOn = false, unreadable = true)
        val (origin, userId) = b.e.account()
        assertNull(b.e.app.copyStopOf(origin, userId), "this copy: cannot tell")
        assertEquals(false, b.e.app.copyStopOf("https://other.example", userId), "the same account id at another server")
        assertEquals(false, b.e.app.copyStopOf(origin, "eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee"), "another account at this server")

        b.e.app.close()
        b.e.secure.set(SessionKeeper.KEY, null)
        b.e.state.set(SessionKeeper.OWN_ENDS_KEY, "$origin|$userId|SIGNED_OUT")
        val e = RestoredStopRig.env(crypto, from = b.e)
        // The record of its sign-out is not its person's answer: the stopped copy whose mark cannot be read stays.
        assertFalse(b.name in e.files.deleted, "the first account's copy is not deleted at the restart")
        assertNotNull(b.markAtRest(), "it is still at rest, with its mark")
        val a = e.app
        a.entry.openOwnServer(a.at())
        assertEquals(ServerResult.DONE, a.entry.submitServerAddress(a.at(), "h.example"))
        (a.snapshot.entry as? EntryScreen.TrustGate)?.let { assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(it)) }
        assertEquals(ServerResult.DONE, a.entry.createAccountHere(a.at()))
        assertEquals(SignUpStartResult.DONE, a.entry.startSignUp(a.at(), "bob@example.com", true))
        assertEquals(CodeResult.DONE, a.entry.verifySignUpCode(a.at(), "482915"))
        assertEquals(CreateAccountResult.DONE, a.entry.createAccount(a.at(), NewAccountInput("", "Bob", STRONG, true)))
        val kit = a.at<EntryScreen.Kit>()
        val doc = assertNotNull(a.kit.kitDocument(kit.kit))
        a.kit.proceedToConfirm(kit.kit)
        val confirm = a.at<EntryScreen.Kit>().kit
        assertEquals(KitConfirmResult.DONE, a.kit.confirmKit(confirm, confirm.groupsToType.map { doc.groups[it - 1] }))
        assertFalse(e.account() == origin to userId, "another account is kept now")
        a.lock()
        e.unlock()
        e.server.seen.clear()
        assertEquals(PlainResult.DONE, a.devices.openDevices())
        assertEquals(ActionResult.Ok, assertNotNull(a.content).syncQuietly())
        for (r in listOf(WireRoute.DEVICES, WireRoute.SYNC)) assertTrue(r in e.server.seen, "the second account asks $r: ${e.server.seen}")
    }

    /**
     * The ends still reach such a copy: its sign-out asks first, says that it cannot count what waits and asks about
     * the stopped copy; "Forget this server" asks first, and then forgets it.
     */
    @Test fun theEndsStillReachAnUnreadableStoppedCopy() = runBlocking<Unit> {
        val b = restarted(stopped = true, consentOn = false, unreadable = true)
        val e = b.e
        val check = assertNotNull(e.app.signOutCheck())
        assertNull(check.unsentChanges, "the sign-out cannot count")
        assertTrue(check.restoredStop, "and asks about the stopped copy")
        assertFalse(check.canSendFirst)
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, e.app.signOut(), "the sign-out asks first")
        assertEquals(AppPhase.LOCKED, e.app.snapshot.phase)
        e.server.seen.clear()
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, e.app.instance.forgetServer(assertNotNull(e.app.snapshot.instance)), "Forget this server asks first")
        assertNotNull(b.markAtRest(), "unconfirmed: the copy stays")
        val forget = assertNotNull(e.app.instance.forgetServerCheck(assertNotNull(e.app.snapshot.instance)))
        assertEquals(PlainResult.DONE, e.app.instance.forgetServerConfirmed(forget))
        assertEquals(emptyList(), e.server.seen.filter { it !in allowed }, "nothing more was sent to that server")
    }
}
