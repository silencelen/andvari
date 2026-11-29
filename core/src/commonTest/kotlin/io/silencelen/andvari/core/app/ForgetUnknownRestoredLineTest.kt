package io.silencelen.andvari.core.app

import io.silencelen.andvari.core.app.engine.RestoredStopRig
import io.silencelen.andvari.core.app.engine.RestoredStopRig.EMAIL
import io.silencelen.andvari.core.app.engine.RestoredStopRig.STRONG
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cacheName
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.jumpNow
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireResult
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
 * The backup line of the forgetting of an account on this device after a deletion whose outcome is not known, over a copy
 * stopped at a jump of the server's counter, is its own line ([CopyKey.RESTORED_KEEP_SAVES_FORGET_ACCOUNT]): the sign-out's
 * line and the line of "Forget this server" stay as they were. Keys only, over the stand-in and over the real engine.
 */
class ForgetUnknownRestoredLineTest {
    private val crypto = createCryptoProvider()

    private fun standIn(stopped: Boolean): FakeAppApi {
        val f = FakeScenes.at(FakeScene.VAULTS)
        f.script.deletionOutcomeUnknown = true
        f.script.changed()
        if (stopped) f.script.jumpStopsTheCopy()
        return f
    }

    private fun RestoredStopRig.Env.deletionPlanned() {
        val personal = assertNotNull(app.keeper.established?.account?.personalVaultId)
        server.override[WireRoute.ACCOUNT_DELETE_PREVIEW] = WireResult.Ok(
            """{"blockers":[],"deletedVaults":["$personal"],"leftVaults":[],"memberships":[],"totpRequired":false}""", 200)
    }

    /** A copy at rest whose account's deletion was sent and not answered; stopped where [stopped], open unless [lock]. */
    private suspend fun engine(stopped: Boolean, lock: Boolean): RestoredStopRig.Env {
        val e = RestoredStopRig.env(crypto)
        e.copyAtRest()
        e.deletionPlanned()
        e.server.override[WireRoute.ACCOUNT_DELETE] = WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
        assertEquals(PlainResult.DONE, e.app.settings.openDeletion())
        assertEquals(DeletionResult.OUTCOME_UNKNOWN, e.app.settings.deleteAccount(assertNotNull(e.app.snapshot.account?.deletion), EMAIL, STRONG, null))
        if (stopped) e.jumpNow()
        if (lock) e.app.lock()
        return e
    }

    @Test fun overAStoppedCopyOnTheStandInTheForgettingHasItsOwnLine() {
        val open = standIn(stopped = true)
        val check = assertNotNull(open.forgetAfterUnknownDeletionCheck())
        assertTrue(check.restoredStop)
        assertEquals(CopyKey.RESTORED_KEEP_SAVES_FORGET_ACCOUNT, check.restoredLine?.key, "open")
        open.lock()
        assertEquals(CopyKey.RESTORED_KEEP_SAVES_FORGET_ACCOUNT, assertNotNull(open.forgetAfterUnknownDeletionCheck()).restoredLine?.key, "locked")
    }

    @Test fun overAStoppedCopyOnTheEngineTheForgettingHasItsOwnLine() = runBlocking<Unit> {
        val open = engine(stopped = true, lock = false)
        val check = assertNotNull(open.app.forgetAfterUnknownDeletionCheck())
        assertTrue(check.restoredStop, "open")
        assertEquals(CopyKey.RESTORED_KEEP_SAVES_FORGET_ACCOUNT, check.restoredLine?.key, "open")
        val locked = engine(stopped = true, lock = true)
        assertEquals(CopyKey.RESTORED_KEEP_SAVES_FORGET_ACCOUNT, assertNotNull(locked.app.forgetAfterUnknownDeletionCheck()).restoredLine?.key, "locked")
    }

    @Test fun overACopyThatIsNotStoppedTheForgettingHasNoBackupLine() = runBlocking<Unit> {
        val f = standIn(stopped = false)
        val check = assertNotNull(f.forgetAfterUnknownDeletionCheck())
        assertFalse(check.restoredStop)
        assertNull(check.restoredLine, "stand-in")
        val e = engine(stopped = false, lock = false)
        val real = assertNotNull(e.app.forgetAfterUnknownDeletionCheck())
        assertFalse(real.restoredStop)
        assertNull(real.restoredLine, "engine")
    }

    @Test fun theSignOutAndForgetThisServerKeepTheirOwnLinesOverTheSameStoppedCopy() = runBlocking<Unit> {
        val f = standIn(stopped = true)
        assertEquals(CopyKey.RESTORED_KEEP_SAVES, assertNotNull(f.signOutCheck()).restoredLine?.key, "stand-in sign-out")
        assertEquals(CopyKey.RESTORED_KEEP_SAVES_FORGET, assertNotNull(f.instance.forgetServerCheck(assertNotNull(f.snapshot.instance))).restoredLine?.key, "stand-in forget server")
        val e = engine(stopped = true, lock = false)
        assertEquals(CopyKey.RESTORED_KEEP_SAVES, assertNotNull(e.app.signOutCheck()).restoredLine?.key, "engine sign-out")
        assertEquals(CopyKey.RESTORED_KEEP_SAVES_FORGET, assertNotNull(e.app.instance.forgetServerCheck(assertNotNull(e.app.snapshot.instance))).restoredLine?.key, "engine forget server")
    }

    @Test fun theAnsweredForgettingEndsTheStoppedCopyAndTheUnansweredOneDeletesNothing() = runBlocking<Unit> {
        val e = engine(stopped = true, lock = true)
        val name = e.cacheName()
        val account = e.account()
        e.files.deleted.clear()
        val check = assertNotNull(e.app.forgetAfterUnknownDeletionCheck())
        assertEquals(CopyKey.RESTORED_KEEP_SAVES_FORGET_ACCOUNT, check.restoredLine?.key)
        assertEquals(emptyList(), e.files.deleted, "asked, not answered: nothing is deleted")
        assertTrue(account in e.app.heldCopies(), "the account is still held")
        assertEquals(PlainResult.DONE, e.app.forgetAfterUnknownDeletion(check))
        assertTrue(name in e.files.deleted, "answered: the stopped copy is deleted")
        assertFalse(account in e.app.heldCopies(), "and no longer held")
    }
}
