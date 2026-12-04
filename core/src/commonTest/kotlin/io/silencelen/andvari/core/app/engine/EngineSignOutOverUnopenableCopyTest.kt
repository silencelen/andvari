package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.QuickEnrolResult
import io.silencelen.andvari.core.app.QuickUnlockResult
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.SignOutCheck
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.engine.RestoredStopRig.Env
import io.silencelen.andvari.core.app.engine.RestoredStopRig.STRONG
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.at
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cacheName
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cardReadCarriedNothing
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.jumpNow
import io.silencelen.andvari.core.app.engine.RestoredStopRig.login
import io.silencelen.andvari.core.app.engine.RestoredStopRig.signInAgain
import io.silencelen.andvari.core.app.engine.RestoredStopRig.signUp
import io.silencelen.andvari.core.app.engine.RestoredStopRig.stoppedThroughCourse
import io.silencelen.andvari.core.app.engine.RestoredStopRig.unlock
import io.silencelen.andvari.core.app.engine.RestoredStopRig.writeMark
import io.silencelen.andvari.core.client.items.ItemStore
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.session.KeptPolicies
import io.silencelen.andvari.core.client.session.QuickUnlockKeeper
import io.silencelen.andvari.core.client.session.SessionKeeper
import io.silencelen.andvari.core.client.session.TestClocks
import io.silencelen.andvari.core.client.session.TestKeyWrap
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The sign-out over this device's copy of the account where an opening of that copy failed and no vault has opened since
 * (its mark of a stop cannot be read, or it says stopped and the file then cannot be opened or read again): the check says
 * so instead of asking about a backup file that cannot be made, offers to try the opening again first, and the copy is
 * deleted only at the second answer, the confirmation of that check. Its neighbours stay as they were.
 */
class EngineSignOutOverUnopenableCopyTest {
    private val crypto = createCryptoProvider()

    private val allowed = setOf(WireRoute.ACCOUNT_KEYS, WireRoute.ACCOUNT_RECOVERY_REQUESTS, WireRoute.REFRESH, WireRoute.LOGOUT, WireRoute.END_SESSION)

    /** The routes asked through the keeper's own client, each answered with no answer. */
    private val asked = listOf(WireRoute.CLIENT_POLICY, WireRoute.ACCOUNT_STATE_GET, WireRoute.ACCOUNT_KEYS, WireRoute.DEVICES, WireRoute.ACCOUNT_RECOVERY_REQUESTS, WireRoute.SYNC)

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

    /** What left since [Env.server]'s record was cleared, and what leaves when asked now, beyond the routes a stopped copy may send. */
    private suspend fun beyondAllowed(e: Env): List<WireRoute> = (e.server.seen.toList() + ask(e)).filter { it !in allowed }

    /**
     * The one read of the server's card that a new start makes in front of its first request that carries a credential
     * (design §4.4), where it falls among [routes]: listed once, and only when it is this process's only read of the
     * card, made before any credential and carrying nothing.
     */
    private fun Env.cardReadOfThisStart(routes: List<WireRoute>): List<WireRoute> =
        if (WireRoute.INSTANCE !in routes || server.sent.count { it.route == WireRoute.INSTANCE } != 1) emptyList()
        else { cardReadCarriedNothing(); listOf(WireRoute.INSTANCE) }

    private fun Env.markOf(name: String): String? = files.caches[name]?.clientState(ItemStore.RESTORED_STOP)

    /** A copy at rest with "Bank" synced and "Unsent" waiting, locked, stopped by its mark. */
    private suspend fun stoppedWithUnsent(): Env {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        e.server.down = true
        assertEquals(ActionResult.Ok, assertNotNull(e.app.content).saveLogin(null, login("Unsent"), null))
        e.app.lock()
        e.writeMark()
        e.server.down = false
        return e
    }

    /** The app closed with no session kept, the platform's consent off; a new process at its first screen. */
    private fun restartSignedOut(first: Env): Env {
        first.app.close()
        first.secure.set(SessionKeeper.KEY, null)
        first.consent.on = false
        val e = RestoredStopRig.env(crypto, from = first)
        assertEquals(AppPhase.ENTRY, e.app.snapshot.phase)
        return e
    }

    /** A copy at rest (stopped through its own course where [stopped]), locked, and the app started again into the lock screen. */
    private fun restartedLocked(stopped: Boolean, consentOn: Boolean): Env = runBlocking {
        val before = RestoredStopRig.env(crypto)
        if (stopped) before.stoppedThroughCourse() else before.copyAtRest()
        before.app.lock()
        before.app.close()
        before.consent.on = consentOn
        val e = RestoredStopRig.env(crypto, from = before)
        assertEquals(AppPhase.LOCKED, e.app.snapshot.phase)
        e
    }

    /** The three causes of the dead end: the opening of the account's own copy fails, and no vault opens. */
    private enum class Cause(val atUnlock: Boolean) {
        MARK_UNREADABLE_AT_SIGN_IN(false), FILE_UNOPENABLE_AT_UNLOCK(true), FILE_UNREADABLE_AGAIN_AT_UNLOCK(true)
    }

    /** The causes whose failed opening comes at an unlock. */
    private val atUnlock = Cause.entries.filter { it.atUnlock }

    /** The dead end of [cause]: the app, the copy's file name, what the failing act threw ([failure]), and [heal], which lets the file open again. */
    private class DeadEnd(val e: Env, val name: String, val failure: Throwable?, val heal: () -> Unit)

    private suspend fun deadEnd(cause: Cause): DeadEnd = when (cause) {
        Cause.MARK_UNREADABLE_AT_SIGN_IN -> {
            val first = stoppedWithUnsent()
            val name = first.cacheName()
            val e = restartSignedOut(first)
            e.files.deleted.clear()
            e.files.unreadable += name
            val failure = runCatching { e.signInAgain() }.exceptionOrNull()
            DeadEnd(e, name, failure) { e.files.unreadable -= name }
        }
        Cause.FILE_UNOPENABLE_AT_UNLOCK, Cause.FILE_UNREADABLE_AGAIN_AT_UNLOCK -> {
            val e = restartedLocked(stopped = true, consentOn = false)
            val name = e.cacheName()
            if (cause == Cause.FILE_UNOPENABLE_AT_UNLOCK) e.files.openFails = true else e.files.rereadFails = true
            val un = runCatching { e.app.unlock(assertNotNull(e.app.snapshot.locked), STRONG) }
            assertTrue(un.isFailure, "$cause: the unlock fails: ${un.getOrNull()}")
            // The failure reaches the caller as the copy's own failure, not as another answer.
            val failure = assertIs<IllegalStateException>(un.exceptionOrNull(), "$cause: the copy's own failure")
            DeadEnd(e, name, failure) { e.files.openFails = false; e.files.rereadFails = false }
        }
    }.also { d ->
        assertNull(d.e.app.content, "$cause: no vault opens")
        assertNull(d.e.app.vault?.takeIf { !it.closed }, "$cause: no vault is open")
        assertFalse(d.name in d.e.files.deleted, "$cause: the copy stays")
        assertNotNull(d.e.markOf(d.name), "$cause: with its mark")
        d.e.server.seen.clear()
    }

    /** The check of the dead end: it says the copy cannot be opened, offers both answers, and asks for no backup file. */
    private fun assertDeadEndCheck(e: Env, what: String): SignOutCheck {
        val check = assertNotNull(e.app.signOutCheck(), "$what: a check")
        assertTrue(check.unopenableCopy, "$what: the check says the copy cannot be opened")
        assertEquals(CopyKey.SIGN_OUT_COPY_UNOPENABLE, check.unopenableLine?.key, "$what: its line")
        assertEquals(CopyKey.SIGN_OUT_UNOPENABLE_TRY_AGAIN, check.tryAgainLabel?.key, "$what: the first answer")
        assertEquals(CopyKey.SIGN_OUT_UNOPENABLE_DELETE, check.deleteCopyLabel?.key, "$what: the second answer")
        assertNull(check.restoredLine, "$what: no backup file is asked for")
        assertNull(check.line, "$what: no line that sends the person to an unlock for a backup file")
        assertFalse(check.canSendFirst, "$what: nothing can be sent first")
        assertTrue(check.needsConfirmation, "$what: the sign-out needs the second answer")
        // The first answer leads to the unlock exactly where the lock screen is shown.
        assertEquals(e.app.snapshot.phase == AppPhase.LOCKED, check.unlockTriesAgain, "$what: the first answer is the unlock where locked")
        assertSame(check, e.app.signOutCheck(), "$what: the same check while it holds")
        return check
    }

    /** The device locked inside as on its screen: the lock screen published, the engine's own phase, no keys held. */
    private fun assertReallyLocked(e: Env, what: String) {
        assertEquals(AppPhase.LOCKED, e.app.snapshot.phase, "$what: the lock screen is shown")
        assertNotNull(e.app.snapshot.locked, "$what: with its screen")
        assertEquals(AppPhase.LOCKED, e.app.phase, "$what: the engine is locked inside too")
        assertNull(e.app.keeper.established, "$what: no keys are held")
        assertNull(e.app.content, "$what: no content")
    }

    /** How many times [e] publishes a snapshot while [act] runs. */
    private suspend fun publishesDuring(e: Env, act: suspend () -> Unit): Int {
        var published = 0
        val sub = e.app.observe { published++ }
        val before = published
        try {
            act()
        } finally {
            sub.close()
        }
        return published - before
    }

    /**
     * The copy healed, opened again by the road the check names: the first answer where the device holds its keys, the
     * unlock where it is locked (the first answer cannot open it there).
     */
    private suspend fun openAgain(d: DeadEnd, check: SignOutCheck, what: String) {
        if (check.unlockTriesAgain) {
            assertEquals(PlainResult.FAILED, d.e.app.tryOpeningAgain(check), "$what: locked, the first answer cannot open it")
            d.e.unlock()
        } else {
            assertEquals(PlainResult.DONE, d.e.app.tryOpeningAgain(check), "$what: the copy opens")
        }
    }

    /** Neither of the new lines nor answers. */
    private fun assertOrdinary(check: SignOutCheck, what: String) {
        assertFalse(check.unopenableCopy, "$what: not the dead end")
        assertFalse(check.unlockTriesAgain, "$what: no unlock is asked for the copy")
        assertNull(check.unopenableLine, what)
        assertNull(check.tryAgainLabel, what)
        assertNull(check.deleteCopyLabel, what)
    }

    // ---- 1. the dead end, each of its causes ----

    @Test fun theDeadEndSaysTheCopyCannotBeOpenedForEachCause() = runBlocking<Unit> {
        for (cause in Cause.entries) {
            val d = deadEnd(cause)
            // The phase the failed opening leaves, pinned: a failed sign-in leaves the account signed in with no vault, a
            // failed unlock leaves the device locked; the flag does not follow the phase.
            val left = if (cause == Cause.MARK_UNREADABLE_AT_SIGN_IN) AppPhase.UNLOCKED else AppPhase.LOCKED
            assertEquals(left, d.e.app.snapshot.phase, "$cause: the phase the failure leaves")
            assertDeadEndCheck(d.e, cause.name)
        }
    }

    // ---- 2. the first answer while it still fails ----

    @Test fun tryingAgainWhileItStillFailsChangesNothing() = runBlocking<Unit> {
        for (cause in Cause.entries) {
            val d = deadEnd(cause)
            val check = assertDeadEndCheck(d.e, "$cause")
            assertEquals(PlainResult.FAILED, d.e.app.tryOpeningAgain(check), "$cause: the opening fails again")
            assertNull(d.e.app.content, "$cause: no vault opens")
            assertFalse(d.name in d.e.files.deleted, "$cause: the copy stays")
            assertNotNull(d.e.markOf(d.name), "$cause: with its mark")
            val beyond = beyondAllowed(d.e)
            assertEquals(d.e.cardReadOfThisStart(beyond), beyond, "$cause: nothing beyond the allowed routes leaves")
            assertSame(check, assertDeadEndCheck(d.e, "$cause, after"), "$cause: the same check stays valid")
            assertEquals(PlainResult.FAILED, d.e.app.tryOpeningAgain(check), "$cause: and again")
            assertEquals(PlainResult.DONE, d.e.app.signOutConfirmed(check), "$cause: its confirmation still works")
            assertTrue(d.name in d.e.files.deleted, "$cause: and deletes the copy")
            assertEquals(AppPhase.ENTRY, d.e.app.snapshot.phase)
        }
    }

    // ---- 3. the sign-out alone ----

    @Test fun theSignOutAloneDeletesNothing() = runBlocking<Unit> {
        for (cause in Cause.entries) {
            val d = deadEnd(cause)
            val check = assertDeadEndCheck(d.e, "$cause")
            assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, d.e.app.signOut(), "$cause: the sign-out asks first")
            assertFalse(d.name in d.e.files.deleted, "$cause: nothing is deleted")
            assertNotNull(d.e.markOf(d.name), "$cause: the mark stays")
            assertEquals(emptyList(), d.e.server.seen.toList(), "$cause: nothing is sent")
            assertSame(check, d.e.app.signOutCheck(), "$cause: the check stays")
        }
    }

    // ---- 4. the first answer after the file opens again ----

    /** Where the device is locked the unlock is the try (the first answer cannot open the copy without the keys). */
    @Test fun tryingAgainAfterTheFileOpensOpensTheStoppedCopy() = runBlocking<Unit> {
        for (cause in Cause.entries) {
            val d = deadEnd(cause)
            val check = assertDeadEndCheck(d.e, "$cause")
            d.heal()
            openAgain(d, check, "$cause")
            assertEquals(AppPhase.UNLOCKED, d.e.app.snapshot.phase, "$cause: unlocked")
            val v = assertNotNull(d.e.app.vault, "$cause: a vault is open")
            assertTrue(!v.closed && v.keptAtRest && v.items.stoppedAtJump, "$cause: the stopped copy itself, at rest, stopped")
            assertNotNull(d.e.app.content, "$cause: its content is there")
            val next = assertNotNull(d.e.app.signOutCheck(), "$cause: the next check")
            assertOrdinary(next, "$cause: the next check")
            assertEquals(CopyKey.RESTORED_KEEP_SAVES, next.restoredLine?.key, "$cause: it asks about the backup file")
            assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, d.e.app.signOutConfirmed(check), "$cause: the old question's answer deletes nothing")
            assertFalse(d.name in d.e.files.deleted, "$cause: the copy stays")
            assertEquals(AppPhase.UNLOCKED, d.e.app.snapshot.phase, "$cause: still unlocked")
            assertEquals(emptyList(), ask(d.e).filter { it !in allowed }, "$cause: the stopped copy sends nothing more")
        }
    }

    /** Once the copy has opened, a lock after it closes the vault, and the check of the lock screen is the ordinary one. */
    @Test fun aLockAfterTheCopyOpenedAgainIsNotTheDeadEnd() = runBlocking<Unit> {
        for (cause in Cause.entries) {
            val d = deadEnd(cause)
            val check = assertDeadEndCheck(d.e, "$cause")
            d.heal()
            openAgain(d, check, "$cause")
            d.e.app.lock()
            assertEquals(AppPhase.LOCKED, d.e.app.snapshot.phase, "$cause: locked")
            val locked = assertNotNull(d.e.app.signOutCheck(), "$cause: a check at the lock screen")
            assertOrdinary(locked, "$cause: locked after the copy opened")
            assertEquals(CopyKey.RESTORED_KEEP_SAVES, locked.restoredLine?.key, "$cause: it asks about the backup file")
            assertFalse(d.name in d.e.files.deleted, "$cause: the copy stays")
        }
    }

    /** The flag follows the failed opening, not the phase: a lock over the dead end leaves the check as it was. */
    @Test fun aLockOverTheDeadEndKeepsTheDeadEndCheck() = runBlocking<Unit> {
        for (cause in Cause.entries) {
            val d = deadEnd(cause)
            d.e.app.lock()
            assertEquals(AppPhase.LOCKED, d.e.app.snapshot.phase, "$cause: locked")
            assertDeadEndCheck(d.e, "$cause, locked")
            assertFalse(d.name in d.e.files.deleted, "$cause: the copy stays")
            assertEquals(emptyList(), d.e.server.seen.toList().filter { it !in allowed }, "$cause: the lock sends nothing beyond the allowed routes")
        }
    }

    // ---- 5. the second answer ----

    @Test fun theSecondAnswerDeletesTheCopy() = runBlocking<Unit> {
        for (cause in Cause.entries) {
            val d = deadEnd(cause)
            val check = assertDeadEndCheck(d.e, "$cause")
            assertFalse(d.name in d.e.files.deleted, "$cause: nothing deleted before")
            assertEquals(PlainResult.DONE, d.e.app.signOutConfirmed(check), "$cause: the second answer")
            assertTrue(d.name in d.e.files.deleted, "$cause: the copy goes")
            assertEquals(AppPhase.ENTRY, d.e.app.snapshot.phase, "$cause: signed out")
        }
    }

    // ---- 6. never a deletion from the first answer ----

    /** Over the sign-in's dead end, where the device holds its keys and the first answer can open the copy. */
    @Test fun theFirstAnswerOnAStaleCheckIsStale() = runBlocking<Unit> {
        val d = deadEnd(Cause.MARK_UNREADABLE_AT_SIGN_IN)
        val check = assertDeadEndCheck(d.e, "the dead end")
        val foreign = assertDeadEndCheck(deadEnd(Cause.MARK_UNREADABLE_AT_SIGN_IN).e, "another app's dead end")
        d.heal()
        assertEquals(PlainResult.STALE, d.e.app.tryOpeningAgain(foreign), "a check this app did not hand")
        assertNull(d.e.app.content, "nothing opened")
        assertFalse(d.name in d.e.files.deleted, "nothing deleted")
        assertEquals(PlainResult.DONE, d.e.app.tryOpeningAgain(check), "its own check opens it")
    }

    @Test fun theFirstAnswerOnACheckThatDoesNotSayItIsStale() = runBlocking<Unit> {
        // The stopped copy open: its check does not say it.
        val open = restartedLocked(stopped = true, consentOn = true)
        open.unlock()
        val v = assertNotNull(open.app.vault)
        val check = assertNotNull(open.app.signOutCheck())
        assertOrdinary(check, "open")
        assertEquals(PlainResult.STALE, open.app.tryOpeningAgain(check), "open: stale")
        assertSame(v, open.app.vault, "open: nothing opened again")
        assertFalse(open.cacheName() in open.files.deleted, "open: nothing deleted")

        // Locked over a copy whose mark cannot be read, before any try: the unlock is the try there.
        val locked = restartedLocked(stopped = true, consentOn = true)
        val name = locked.cacheName()
        locked.files.unreadable += name
        val lc = assertNotNull(locked.app.signOutCheck())
        assertOrdinary(lc, "locked")
        assertEquals(PlainResult.STALE, locked.app.tryOpeningAgain(lc), "locked: stale")
        assertNull(locked.app.vault, "locked: nothing opened")
        assertFalse(name in locked.files.deleted, "locked: nothing deleted")
    }

    @Test fun theFirstAnswerOnADeviceThatHoldsNoCopyIsStale() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto)
        e.consent.on = false
        e.files.openFails = true
        e.signUp()
        val v = assertNotNull(e.app.vault)
        val check = assertNotNull(e.app.signOutCheck())
        assertOrdinary(check, "no copy held")
        assertEquals(PlainResult.STALE, e.app.tryOpeningAgain(check))
        assertSame(v, e.app.vault, "nothing opened again")
        assertEquals(emptyList(), e.files.deleted, "nothing deleted")
    }

    // ---- 7. twins unchanged ----

    @Test fun theStoppedCopyOpenIsAsBefore() = runBlocking<Unit> {
        val e = restartedLocked(stopped = true, consentOn = true)
        e.unlock()
        val check = assertNotNull(e.app.signOutCheck())
        assertOrdinary(check, "open")
        assertTrue(check.restoredStop)
        assertEquals(CopyKey.RESTORED_KEEP_SAVES, check.restoredLine?.key)
        assertEquals(0, check.unsentChanges)
        assertNull(check.line)
    }

    @Test fun aCopyNotStoppedThatCannotBeOpenedIsAsBefore() = runBlocking<Unit> {
        val e = restartedLocked(stopped = false, consentOn = false)
        e.files.openFails = true
        e.unlock()
        val v = assertNotNull(e.app.vault)
        assertFalse(v.keptAtRest || v.items.stoppedAtJump, "in memory, not stopped")
        val check = assertNotNull(e.app.signOutCheck())
        assertOrdinary(check, "in memory")
        assertNull(check.restoredLine)
    }

    @Test fun lockedOverACopyWhoseMarkCannotBeReadIsAsBefore() = runBlocking<Unit> {
        val e = restartedLocked(stopped = true, consentOn = true)
        e.files.unreadable += e.cacheName()
        val check = assertNotNull(e.app.signOutCheck())
        assertOrdinary(check, "locked")
        assertEquals(CopyKey.RESTORED_KEEP_SAVES, check.restoredLine?.key)
        assertEquals(CopyKey.RESTORED_UNSENT_UNKNOWN, check.line?.key)
    }

    /**
     * A vault in memory beside the account's own copy whose mark cannot be read: not the dead end. As today, the check
     * asks as over a stop and cannot count; its confirmation is that stop's own end and deletes the copy.
     */
    @Test fun aVaultInMemoryBesideACopyWhoseMarkCannotBeReadIsAsBefore() = runBlocking<Unit> {
        val first = stoppedWithUnsent()
        val name = first.cacheName()
        val e = restartSignedOut(first)
        e.files.memoryOnly = true
        assertEquals(SignInAnswer.DONE, e.signInAgain())
        e.files.unreadable += name
        val check = assertNotNull(e.app.signOutCheck())
        assertOrdinary(check, "in memory beside")
        assertEquals(CopyKey.RESTORED_KEEP_SAVES, check.restoredLine?.key, "in memory beside: restoredLine")
        assertEquals(CopyKey.RESTORED_UNSENT_UNKNOWN, check.line?.key, "in memory beside: line")
        e.files.deleted.clear()
        assertEquals(PlainResult.DONE, e.app.signOutConfirmed(check))
        assertTrue(name in e.files.deleted, "in memory beside: the confirmation deletes the copy at rest")
    }

    /**
     * A copy kept closed for a kept policy that cannot be read: not the dead end. As today, the check reads the stopped
     * copy's own mark and asks about the backup file; its confirmation deletes the copy.
     */
    @Test fun aCopyKeptClosedForAnUnreadablePolicyIsAsBefore() = runBlocking<Unit> {
        val before = RestoredStopRig.env(crypto)
        before.stoppedThroughCourse()
        before.app.lock()
        val (origin, _) = before.account()
        val name = before.cacheName()
        before.app.close()
        before.state.set(KeptPolicies.KEY_PREFIX + origin, "{damaged")
        val e = RestoredStopRig.env(crypto, from = before)
        e.server.override[WireRoute.CLIENT_POLICY] = WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
        e.unlock()
        assertEquals(AppPhase.UNLOCKED, e.app.snapshot.phase)
        assertNull(e.app.content, "the copy is kept closed")
        assertEquals(CopyKey.POLICY_UNREADABLE_COPY_CLOSED, e.app.snapshot.closedForPolicy?.key)
        val check = assertNotNull(e.app.signOutCheck())
        assertOrdinary(check, "kept closed")
        assertEquals(CopyKey.RESTORED_KEEP_SAVES, check.restoredLine?.key, "kept closed: restoredLine")
        assertEquals(CopyKey.RESTORED_UNSENT_UNKNOWN, check.line?.key, "kept closed: line")
        e.files.deleted.clear()
        assertEquals(PlainResult.DONE, e.app.signOutConfirmed(check))
        assertTrue(name in e.files.deleted, "kept closed: the confirmation deletes the copy at rest")
    }

    // ---- 8. another account ----

    @Test fun nothingOfTheFirstAccountCarriesOverToAnother() = runBlocking<Unit> {
        val d = deadEnd(Cause.MARK_UNREADABLE_AT_SIGN_IN)
        val check = assertDeadEndCheck(d.e, "the dead end")
        val (_, first) = d.e.account()
        assertEquals(PlainResult.DONE, d.e.app.signOutConfirmed(check))
        d.e.signUpAs("bob@example.com")
        assertTrue(d.e.account().second != first, "another account")
        val next = assertNotNull(d.e.app.signOutCheck())
        assertOrdinary(next, "another account")
    }

    private suspend fun Env.signUpAs(email: String) {
        val a = app
        a.entry.openOwnServer(a.at())
        assertEquals(ServerResult.DONE, a.entry.submitServerAddress(a.at(), "h.example"))
        (a.snapshot.entry as? EntryScreen.TrustGate)?.let { assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(it)) }
        assertEquals(ServerResult.DONE, a.entry.createAccountHere(a.at()))
        assertEquals(SignUpStartResult.DONE, a.entry.startSignUp(a.at(), email, true))
        assertEquals(CodeResult.DONE, a.entry.verifySignUpCode(a.at(), "482915"))
        assertEquals(CreateAccountResult.DONE, a.entry.createAccount(a.at(), NewAccountInput("", "Bob", STRONG, true)))
        val kit = a.at<EntryScreen.Kit>()
        val doc = assertNotNull(a.kit.kitDocument(kit.kit))
        a.kit.proceedToConfirm(kit.kit)
        val confirm = a.at<EntryScreen.Kit>().kit
        assertEquals(KitConfirmResult.DONE, a.kit.confirmKit(confirm, confirm.groupsToType.map { doc.groups[it - 1] }))
        assertEquals(AppPhase.UNLOCKED, a.snapshot.phase)
    }

    // ---- 9. a cancellation ----

    @Test fun aCancellationDuringTheTryIsThrownOn() = runBlocking<Unit> {
        val d = deadEnd(Cause.FILE_UNOPENABLE_AT_UNLOCK)
        val check = assertDeadEndCheck(d.e, "the dead end")
        var got: Result<PlainResult>? = null
        launch {
            assertNotNull(coroutineContext[Job]).cancel()
            got = runCatching { d.e.app.tryOpeningAgain(check) }
        }.join()
        assertIs<CancellationException>(assertNotNull(got).exceptionOrNull(), "thrown on, not answered: $got")
        assertFalse(d.name in d.e.files.deleted, "nothing deleted")
        assertSame(check, d.e.app.signOutCheck(), "the check stays")
    }

    /**
     * Once the composition has succeeded, a cancellation meanwhile is thrown on only after the opening is finished: the
     * open vault is published and the steps after an opening run.
     */
    @Test fun aCancellationAfterTheCopyOpenedFinishesTheOpeningFirst() = runBlocking<Unit> {
        val d = deadEnd(Cause.MARK_UNREADABLE_AT_SIGN_IN)
        val check = assertDeadEndCheck(d.e, "the dead end")
        d.heal()
        d.e.server.seen.clear()
        var got: Result<PlainResult>? = null
        var published = 0
        launch {
            val job = assertNotNull(coroutineContext[Job])
            d.e.files.duringOpen = { job.cancel() }
            published = publishesDuring(d.e) { got = runCatching { d.e.app.tryOpeningAgain(check) } }
        }.join()
        d.e.files.duringOpen = null
        assertIs<CancellationException>(assertNotNull(got).exceptionOrNull(), "thrown on, not answered: $got")
        val v = assertNotNull(d.e.app.vault, "the vault is open")
        assertTrue(!v.closed && v.keptAtRest && v.items.stoppedAtJump, "the stopped copy itself")
        assertTrue(published > 0, "the opening is published")
        assertNotNull(d.e.app.snapshot.account, "the open account is on show")
        assertTrue(WireRoute.ACCOUNT_KEYS in d.e.server.seen, "the steps after an opening ran: ${d.e.server.seen}")
        assertOrdinary(assertNotNull(d.e.app.signOutCheck()), "after the opening")
        assertFalse(d.name in d.e.files.deleted, "nothing deleted")
    }

    // ---- 10. a failed opening at an unlock leaves the device locked ----

    @Test fun aFailedUnlockLeavesTheDeviceReallyLockedForEachCause() = runBlocking<Unit> {
        for (cause in atUnlock) {
            val d = deadEnd(cause)
            assertReallyLocked(d.e, "$cause")
            val check = assertDeadEndCheck(d.e, "$cause")
            assertTrue(check.unlockTriesAgain, "$cause: the first answer leads to the unlock")
            // What only an unlocked engine does: a lock here finds nothing to lock and publishes nothing.
            assertEquals(0, publishesDuring(d.e) { d.e.app.lock() }, "$cause: a lock answers as on a locked device")
            assertReallyLocked(d.e, "$cause, after the lock")
            assertSame(check, d.e.app.signOutCheck(), "$cause: the same check")
            // Without the keys the first answer cannot open the copy, even once it has healed.
            d.heal()
            assertEquals(PlainResult.FAILED, d.e.app.tryOpeningAgain(check), "$cause: healed, the first answer still cannot open it")
            assertReallyLocked(d.e, "$cause, after the try")
            assertSame(check, d.e.app.signOutCheck(), "$cause: the same check after the try")
            assertFalse(d.name in d.e.files.deleted, "$cause: the copy stays")
            assertNotNull(d.e.markOf(d.name), "$cause: with its mark")
        }
    }

    @Test fun anUnlockWhileItStillFailsFailsTheSameWayEachTime() = runBlocking<Unit> {
        for (cause in atUnlock) {
            val d = deadEnd(cause)
            val check = assertDeadEndCheck(d.e, "$cause")
            val first = assertNotNull(d.failure, "$cause: the first failure")
            repeat(3) { n ->
                val what = "$cause, unlock ${n + 2}"
                val again = runCatching { d.e.app.unlock(assertNotNull(d.e.app.snapshot.locked, "$what: a lock screen"), STRONG) }
                val failure = assertNotNull(again.exceptionOrNull(), "$what: the unlock fails again, never STALE: ${again.getOrNull()}")
                assertEquals(first::class, failure::class, "$what: the same failure")
                assertEquals(first.message, failure.message, "$what: the same failure")
                assertReallyLocked(d.e, what)
                assertSame(check, assertDeadEndCheck(d.e, what), "$what: the same check")
                assertFalse(d.name in d.e.files.deleted, "$what: the copy stays")
                assertNotNull(d.e.markOf(d.name), "$what: with its mark")
            }
        }
    }

    @Test fun onceHealedTheUnlockOpensTheCopyAsAnOrdinaryUnlock() = runBlocking<Unit> {
        for (cause in atUnlock) {
            val d = deadEnd(cause)
            val check = assertDeadEndCheck(d.e, "$cause")
            d.heal()
            d.e.unlock()
            assertEquals(AppPhase.UNLOCKED, d.e.app.snapshot.phase, "$cause: unlocked")
            val v = assertNotNull(d.e.app.vault, "$cause: a vault is open")
            assertTrue(!v.closed && v.keptAtRest && v.items.stoppedAtJump, "$cause: the stopped copy itself, at rest, stopped")
            val next = assertNotNull(d.e.app.signOutCheck(), "$cause: the next check")
            assertOrdinary(next, "$cause: the next check")
            assertEquals(CopyKey.RESTORED_KEEP_SAVES, next.restoredLine?.key, "$cause: it asks about the backup file")
            assertEquals(PlainResult.STALE, d.e.app.tryOpeningAgain(check), "$cause: the old check's first answer is stale")
            assertSame(v, d.e.app.vault, "$cause: nothing opened again")
            assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, d.e.app.signOutConfirmed(check), "$cause: the old check's second answer deletes nothing")
            assertFalse(d.name in d.e.files.deleted, "$cause: the copy stays")
            assertEquals(AppPhase.UNLOCKED, d.e.app.snapshot.phase, "$cause: still unlocked")
        }
    }

    @Test fun theSecondAnswerFromTheLockedDeadEndDeletesTheCopy() = runBlocking<Unit> {
        for (cause in atUnlock) {
            val d = deadEnd(cause)
            assertReallyLocked(d.e, "$cause")
            val check = assertDeadEndCheck(d.e, "$cause")
            assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, d.e.app.signOut(), "$cause: the sign-out alone asks first")
            assertFalse(d.name in d.e.files.deleted, "$cause: and deletes nothing")
            assertEquals(PlainResult.DONE, d.e.app.signOutConfirmed(check), "$cause: the second answer")
            assertTrue(d.name in d.e.files.deleted, "$cause: the copy goes")
            assertEquals(AppPhase.ENTRY, d.e.app.snapshot.phase, "$cause: signed out")
        }
    }

    /** A failed opening at a sign-in stays as it was: signed in with no vault, the keys held, and the first answer opens. */
    @Test fun theSignInDeadEndIsAsItWas() = runBlocking<Unit> {
        val d = deadEnd(Cause.MARK_UNREADABLE_AT_SIGN_IN)
        assertEquals(AppPhase.UNLOCKED, d.e.app.snapshot.phase, "published as signed in")
        assertEquals(AppPhase.UNLOCKED, d.e.app.phase, "signed in inside")
        assertNotNull(d.e.app.keeper.established, "the keys are held")
        val check = assertDeadEndCheck(d.e, "the sign-in's dead end")
        assertFalse(check.unlockTriesAgain, "the first answer is the try itself")
        d.heal()
        assertEquals(PlainResult.DONE, d.e.app.tryOpeningAgain(check), "the copy opens")
        assertNotNull(d.e.app.content, "its content is there")
    }

    /** A lock over the sign-in's dead end: from there the unlock is the try, as after a failed unlock. */
    @Test fun aLockOverTheSignInDeadEndLeadsToTheUnlock() = runBlocking<Unit> {
        val d = deadEnd(Cause.MARK_UNREADABLE_AT_SIGN_IN)
        d.e.app.lock()
        assertReallyLocked(d.e, "locked")
        val check = assertDeadEndCheck(d.e, "locked")
        assertTrue(check.unlockTriesAgain, "the first answer leads to the unlock")
        var first: Throwable? = null
        repeat(3) { n ->
            val what = "unlock ${n + 1}"
            val r = runCatching { d.e.app.unlock(assertNotNull(d.e.app.snapshot.locked, "$what: a lock screen"), STRONG) }
            val failure = assertNotNull(r.exceptionOrNull(), "$what: the unlock fails, never STALE: ${r.getOrNull()}")
            val was = first ?: failure.also { first = it }
            assertEquals(was::class, failure::class, "$what: the same failure")
            assertEquals(was.message, failure.message, "$what: the same failure")
            assertReallyLocked(d.e, what)
            assertSame(check, assertDeadEndCheck(d.e, what), "$what: the same check")
        }
        d.heal()
        assertEquals(PlainResult.FAILED, d.e.app.tryOpeningAgain(check), "healed, locked: the first answer cannot open it")
        d.e.unlock()
        val v = assertNotNull(d.e.app.vault, "a vault is open")
        assertTrue(!v.closed && v.keptAtRest && v.items.stoppedAtJump, "the stopped copy itself")
        assertOrdinary(assertNotNull(d.e.app.signOutCheck()), "after the unlock")
        assertEquals(PlainResult.STALE, d.e.app.tryOpeningAgain(check), "the old check's first answer is stale")
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, d.e.app.signOutConfirmed(check), "the old check's second answer deletes nothing")
        assertFalse(d.name in d.e.files.deleted, "the copy stays")
    }

    /** The first answer while it still fails: FAILED each time, the phase and the check as they were, nothing deleted or sent. */
    @Test fun tryingAgainWhileItFailsLeavesThePhaseAsItWas() = runBlocking<Unit> {
        for (cause in Cause.entries) {
            val d = deadEnd(cause)
            val c = assertDeadEndCheck(d.e, "$cause")
            val phase = d.e.app.snapshot.phase
            repeat(3) {
                assertEquals(PlainResult.FAILED, d.e.app.tryOpeningAgain(c), "$cause: FAILED")
                assertNull(d.e.app.content, "$cause: nothing opens")
                assertFalse(d.name in d.e.files.deleted, "$cause: nothing deleted")
                assertNotNull(d.e.markOf(d.name), "$cause: mark stays")
                assertEquals(phase, d.e.app.snapshot.phase, "$cause: phase as it was")
                assertSame(c, d.e.app.signOutCheck(), "$cause: the same check next")
            }
            val sent = d.e.server.seen.toList()
            val beyond = (sent + ask(d.e)).filter { it !in allowed }
            assertEquals(d.e.cardReadOfThisStart(beyond), beyond, "$cause: beyond allowed (sent by tries: $sent)")
        }
    }

    /** On a locked device the first answer is FAILED and changes nothing: nothing published, deleted or sent. */
    @Test fun tryingAgainOnALockedDevicePublishesNothing() = runBlocking<Unit> {
        for (cause in Cause.entries) {
            val d = deadEnd(cause)
            if (!cause.atUnlock) d.e.app.lock()
            val check = assertDeadEndCheck(d.e, "$cause")
            d.e.server.seen.clear()
            val published = publishesDuring(d.e) { assertEquals(PlainResult.FAILED, d.e.app.tryOpeningAgain(check), "$cause: FAILED") }
            assertEquals(0, published, "$cause: nothing published")
            assertEquals(emptyList(), d.e.server.seen.toList(), "$cause: nothing sent")
            assertFalse(d.name in d.e.files.deleted, "$cause: nothing deleted")
            assertNotNull(d.e.markOf(d.name), "$cause: mark stays")
            assertSame(check, d.e.app.signOutCheck(), "$cause: the same check")
        }
    }

    /** A cancellation in the middle of a failing unlock is thrown on as itself, and the device is locked afterwards. */
    @Test fun aCancellationInTheMiddleOfAFailingUnlockIsThrownOn() = runBlocking<Unit> {
        for (cause in atUnlock) {
            val d = deadEnd(cause)
            val check = assertDeadEndCheck(d.e, "$cause")
            var got: Result<Any>? = null
            launch {
                val job = assertNotNull(coroutineContext[Job])
                d.e.files.duringOpen = { job.cancel() }
                got = runCatching { d.e.app.unlock(assertNotNull(d.e.app.snapshot.locked), STRONG) }
            }.join()
            d.e.files.duringOpen = null
            assertIs<CancellationException>(assertNotNull(got).exceptionOrNull(), "$cause: thrown on, not answered: $got")
            assertReallyLocked(d.e, "$cause")
            assertSame(check, d.e.app.signOutCheck(), "$cause: the check stays")
            assertFalse(d.name in d.e.files.deleted, "$cause: nothing deleted")
        }
    }

    /**
     * Quick unlock: a failed opening there leaves the same locked state and keeps the quick-unlock record, so once the
     * copy has healed a quick unlock opens it.
     */
    @Test fun aFailedQuickUnlockLeavesTheDeviceLockedAndKeepsTheQuickUnlock() = runBlocking<Unit> {
        val clocks = TestClocks()
        val e = RestoredStopRig.env(crypto, keyWrap = TestKeyWrap(), clocks = clocks)
        clocks.wall = e.instance.now
        e.copyAtRest()
        val setting = assertNotNull(e.app.snapshot.account).quickUnlock
        assertEquals(QuickEnrolResult.DONE, e.app.settings.turnOnQuickUnlock(setting), "enrolled")
        e.jumpNow()
        e.app.lock()
        val name = e.cacheName()
        val sealed = assertNotNull(e.secure.get(QuickUnlockKeeper.KEY_SEALED), "the quick unlock is kept")
        e.files.openFails = true
        var first: Throwable? = null
        repeat(3) { n ->
            val what = "quick unlock ${n + 1}"
            val r = runCatching { e.app.quickUnlock(assertNotNull(e.app.snapshot.locked, "$what: a lock screen")) }
            val failure = assertIs<IllegalStateException>(r.exceptionOrNull(), "$what: the copy's own failure, never STALE: ${r.getOrNull()}")
            val was = first ?: failure.also { first = it }
            assertEquals(was.message, failure.message, "$what: the same failure")
            assertReallyLocked(e, what)
            assertEquals(sealed, e.secure.get(QuickUnlockKeeper.KEY_SEALED), "$what: the quick-unlock record stays")
            assertTrue(assertDeadEndCheck(e, what).unlockTriesAgain, "$what: the first answer leads to the unlock")
            assertFalse(name in e.files.deleted, "$what: the copy stays")
        }
        e.files.openFails = false
        assertEquals(QuickUnlockResult.DONE, e.app.quickUnlock(assertNotNull(e.app.snapshot.locked)), "healed: the quick unlock opens")
        val v = assertNotNull(e.app.vault, "a vault is open")
        assertTrue(!v.closed && v.keptAtRest && v.items.stoppedAtJump, "the stopped copy itself")
        assertOrdinary(assertNotNull(e.app.signOutCheck()), "after the quick unlock")
    }
}
