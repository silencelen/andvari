package io.silencelen.andvari.core.app

import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The fake app interface plays the sign-out over this device's copy that cannot be opened, for the apps' tests, as the
 * engine answers: while [io.silencelen.andvari.core.app.fake.FakeScript.openingFails] is on and no vault is open,
 * the check says so and the first answer fails; once it is off, the first answer opens the vault. The second answer, the
 * check's confirmation, signs out.
 */
class FakeSignOutOverUnopenableCopyTest {
    /** Opened, stopped at a jump of the server's counter, locked, and its copy cannot be opened now. */
    private fun deadEnd(): FakeAppApi {
        val app = FakeScenes.at(FakeScene.OPENED_OTHER_INSTANCE)
        app.script.jumpStopsTheCopy()
        app.lock()
        app.script.openingFails(true)
        return app
    }

    private fun assertDeadEndCheck(app: FakeAppApi): SignOutCheck {
        val check = assertNotNull(app.signOutCheck())
        assertTrue(check.unopenableCopy)
        assertEquals(CopyKey.SIGN_OUT_COPY_UNOPENABLE, check.unopenableLine?.key)
        assertEquals(CopyKey.SIGN_OUT_UNOPENABLE_TRY_AGAIN, check.tryAgainLabel?.key)
        assertEquals(CopyKey.SIGN_OUT_UNOPENABLE_DELETE, check.deleteCopyLabel?.key)
        assertNull(check.restoredLine)
        assertNull(check.line)
        assertFalse(check.canSendFirst)
        assertTrue(check.needsConfirmation)
        assertEquals(app.snapshot.phase == AppPhase.LOCKED, check.unlockTriesAgain, "the first answer is the unlock where locked")
        assertSame(check, app.signOutCheck())
        return check
    }

    /** An unlock with the stored account's own password, as it came back. */
    private fun unlocking(app: FakeAppApi): Result<VaultUnlockResult> =
        runCatching { await { app.unlock(assertNotNull(app.snapshot.locked, "a lock screen"), assertNotNull(app.storedSession).second.password) } }

    /** As the engine after a failed unlock: the unlock throws, the device stays locked, and the check leads to the unlock. */
    @Test fun aFailedUnlockLeavesTheDeviceLockedAndFailsTheSameWayEachTime() {
        val app = deadEnd()
        val check = assertDeadEndCheck(app)
        assertTrue(check.unlockTriesAgain)
        var first: Throwable? = null
        repeat(3) { n ->
            val r = unlocking(app)
            val failure = assertNotNull(r.exceptionOrNull(), "unlock ${n + 1}: fails, never STALE: ${r.getOrNull()}")
            val was = first ?: failure.also { first = it }
            assertEquals(was::class, failure::class, "unlock ${n + 1}: the same failure")
            assertEquals(was.message, failure.message, "unlock ${n + 1}: the same failure")
            assertEquals(AppPhase.LOCKED, app.snapshot.phase, "unlock ${n + 1}: still locked")
            assertNull(app.content)
            assertSame(check, assertDeadEndCheck(app), "unlock ${n + 1}: the same check")
        }
        app.script.openingFails(false)
        assertEquals(PlainResult.FAILED, await { app.tryOpeningAgain(check) }, "healed, locked: the first answer cannot open it")
        assertEquals(AppPhase.LOCKED, app.snapshot.phase)
        assertSame(check, app.signOutCheck(), "the same check after the try")
    }

    @Test fun theDeadEndIsPlayedAndTryingAgainFailsWhileItHolds() {
        val app = deadEnd()
        val check = assertDeadEndCheck(app)
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, await { app.signOut() })
        assertEquals(PlainResult.FAILED, await { app.tryOpeningAgain(check) })
        assertNull(app.content)
        assertSame(check, assertDeadEndCheck(app), "the same check stays valid")
        assertEquals(PlainResult.DONE, await { app.signOutConfirmed(check) }, "the second answer")
        assertEquals(AppPhase.ENTRY, app.snapshot.phase)
    }

    /** Locked, the unlock is the try: once the copy opens again, the unlock opens the vault and the old check is spent. */
    @Test fun onceItOpensTheUnlockOpensTheVault() {
        val app = deadEnd()
        val check = assertDeadEndCheck(app)
        app.script.openingFails(false)
        assertEquals(PlainResult.FAILED, await { app.tryOpeningAgain(check) }, "locked: the first answer cannot open it")
        assertEquals(VaultUnlockResult.DONE, unlocking(app).getOrThrow())
        assertEquals(AppPhase.UNLOCKED, app.snapshot.phase)
        assertEquals(PlainResult.STALE, await { app.tryOpeningAgain(check) }, "the old check's first answer is stale")
        assertNotNull(app.content)
        val next = assertNotNull(app.signOutCheck())
        assertFalse(next.unopenableCopy)
        assertFalse(next.unlockTriesAgain)
        assertNull(next.unopenableLine)
        assertEquals(CopyKey.RESTORED_KEEP_SAVES, next.restoredLine?.key)
        assertEquals(PlainResult.UNSENT_NOT_CONFIRMED, await { app.signOutConfirmed(check) }, "the old answer deletes nothing")
        assertEquals(AppPhase.UNLOCKED, app.snapshot.phase)
    }

    @Test fun withTheSwitchOffOrTheVaultOpenNothingChanges() {
        val app = FakeScenes.at(FakeScene.OPENED_OTHER_INSTANCE)
        app.script.openingFails(true)
        val open = assertNotNull(app.signOutCheck())
        assertFalse(open.unopenableCopy, "the vault is open")
        assertFalse(open.unlockTriesAgain, "the vault is open")
        assertEquals(PlainResult.STALE, await { app.tryOpeningAgain(open) })
        app.script.openingFails(false)
        app.lock()
        val locked = assertNotNull(app.signOutCheck())
        assertFalse(locked.unopenableCopy, "the switch is off")
        assertEquals(PlainResult.STALE, await { app.tryOpeningAgain(locked) })
        assertEquals(AppPhase.LOCKED, app.snapshot.phase)
    }
}
