package io.silencelen.andvari.core.app

import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The fake's ask before a secret is shown, copied or filled: the gate the screens are built and tested against
 * while the engine's own is not wired. Grace of 30 seconds from the yes on the fake's clock, wrong answers counted per
 * account on the device, a lock that drops the action for good, and the setting that is asked before it goes off.
 */
class FakeAskAgainTest {
    private val graceMs = 30_000L

    /** An open vault on the phone [platform], or on a computer when it is null. */
    private fun open(platform: AppPlatform? = null): FakeAppApi {
        val app = if (platform == null) FakeScenes.desktopAt(FakeScene.VAULTS) else FakeScenes.onPlatform(platform, FakeScene.VAULTS)
        assertEquals(AppPhase.UNLOCKED, app.phase(), "the scene opened the vault")
        return app
    }

    private fun FakeAppApi.phase(): AppPhase = snapshot.phase

    private fun FakeAppApi.asking(): AskState.Asking = assertIs<AskState.Asking>(snapshot.ask, "an ask is on show")

    private fun FakeAppApi.answer(password: String) = answerAskWithPassword(password.toCharArray())

    @Test
    fun theSettingIsOnByDefaultAndNothingIsAskedBeforeAUse() {
        val app = open()
        assertTrue(app.snapshot.askAgainOn)
        assertNull(app.snapshot.ask)
        assertNull(app.snapshot.askNotice)
        assertTrue(app is AskAgainApi)
    }

    @Test
    fun aShowWithTheGraceClosedAsksAndRunsOnlyAfterTheYes() {
        val app = open()
        var ran = 0
        app.useSecret("item-1", SecretUse.SHOW) { ran++ }
        assertEquals(0, ran, "nothing is shown before the yes")
        val ask = app.asking()
        assertEquals("item-1", ask.itemId)
        assertEquals(SecretUse.SHOW, ask.use)
        assertEquals(AskMethod.PASSWORD, ask.method, "a computer asks for the master password")
        assertEquals(0, ask.wrongTries)
        assertNull(ask.waitUntilMs)
        app.answer(PW)
        assertEquals(1, ran, "the yes completes the action")
        assertNull(app.snapshot.ask)
        app.useSecret("item-1", SecretUse.CLIPBOARD_COPY) { ran++ }
        assertEquals(2, ran, "inside the grace a copy passes with no ask")
        assertNull(app.snapshot.ask)
    }

    @Test
    fun theGraceRunsThirtySecondsFromTheYesAndUsesDoNotExtendIt() {
        val app = open()
        var ran = 0
        app.useSecret("item-1", SecretUse.SHOW) { ran++ }
        app.answer(PW)
        app.script.advance(20_000L)
        app.useSecret("item-1", SecretUse.SHOW) { ran++ }
        app.script.advance(graceMs - 20_000L - 1)
        app.useSecret("item-1", SecretUse.CLIPBOARD_COPY) { ran++ }
        assertEquals(3, ran, "every use inside the 30 seconds passes")
        app.script.advance(1)
        app.useSecret("item-1", SecretUse.SHOW) { ran++ }
        assertEquals(3, ran, "at 30 seconds from the yes the grace is over, uses in it did not extend it")
        assertEquals(SecretUse.SHOW, app.asking().use)
    }

    @Test
    fun aWrongPasswordCountsATryKeepsAskingAndIsWiped() {
        val app = open()
        var ran = 0
        app.useSecret("item-1", SecretUse.CLIPBOARD_COPY) { ran++ }
        val typed = "pw-bad".toCharArray()
        app.answerAskWithPassword(typed)
        assertTrue(typed.all { it == Char(0) }, "the typed password is wiped after the check")
        assertEquals(0, ran)
        val ask = app.asking()
        assertEquals(1, ask.wrongTries)
        assertEquals(SecretUse.CLIPBOARD_COPY, ask.use)
        app.answer("pw-bad")
        assertEquals(2, app.asking().wrongTries)
        app.answer(PW)
        assertEquals(1, ran)
        assertNull(app.snapshot.ask)
    }

    @Test
    fun cancelDropsTheAskAndTheActionNeverRuns() {
        val app = open()
        var ran = 0
        app.useSecret("item-1", SecretUse.SHOW) { ran++ }
        app.cancelAsk()
        assertNull(app.snapshot.ask)
        app.answer(PW)
        assertEquals(0, ran, "an answer after the cancel opens nothing")
        app.useSecret("item-1", SecretUse.SHOW) { ran++ }
        assertEquals(0, ran, "and no grace was opened")
        assertNotNull(app.snapshot.ask)
    }

    @Test
    fun turningTheSettingOffIsAskedFirstAndOnIsAtOnce() {
        val app = open()
        app.setAskAgain(false)
        val ask = app.asking()
        assertEquals(SecretUse.SETTING_OFF, ask.use)
        assertNull(ask.itemId)
        assertTrue(app.snapshot.askAgainOn, "still on until the yes")
        app.answer(PW)
        assertFalse(app.snapshot.askAgainOn)
        app.script.advance(graceMs * 10)
        var ran = 0
        app.useSecret("item-1", SecretUse.SHOW) { ran++ }
        assertEquals(1, ran, "with the setting off nothing is asked")
        app.setAskAgain(true)
        assertTrue(app.snapshot.askAgainOn)
        assertNull(app.snapshot.ask, "turning it on asks nothing")
        app.useSecret("item-1", SecretUse.SHOW) { ran++ }
        assertEquals(1, ran, "on again, and the grace is ended")
        app.asking()
    }

    @Test
    fun turningTheSettingOnEndsTheGrace() {
        val app = open()
        var ran = 0
        app.useSecret("item-1", SecretUse.SHOW) { ran++ }
        app.answer(PW)
        app.setAskAgain(true)
        app.useSecret("item-1", SecretUse.SHOW) { ran++ }
        assertEquals(1, ran)
        app.asking()
    }

    @Test
    fun thePhonesCountFillAndTheOthersDoNot() {
        for (platform in listOf(AppPlatform.ANDROID, AppPlatform.IOS)) {
            val phone = open(platform)
            assertTrue(phone.askCountsFill, "$platform")
            var ran = 0
            phone.useSecret("item-1", SecretUse.FILL) { ran++ }
            assertEquals(0, ran, "$platform asks before a fill")
            assertEquals(SecretUse.FILL, phone.asking().use)
        }
        val desktop = open()
        assertFalse(desktop.askCountsFill)
        var ran = 0
        desktop.useSecret("item-1", SecretUse.FILL) { ran++ }
        assertEquals(1, ran, "a computer does not ask before a fill")
        assertNull(desktop.snapshot.ask)
        desktop.useSecret("item-1", SecretUse.SHOW) { ran++ }
        assertEquals(1, ran, "but it asks before a show")
    }

    @Test
    fun aLockWhileAskingDropsTheActionForGood() {
        val app = open()
        var ran = 0
        app.useSecret("item-1", SecretUse.SHOW) { ran++ }
        app.lock()
        assertEquals(AppPhase.LOCKED, app.phase())
        assertNull(app.snapshot.ask)
        assertEquals(VaultUnlockResult.DONE, await { app.unlock(assertNotNull(app.snapshot.locked), PW) })
        assertNull(app.snapshot.ask, "the ask is not back after the unlock")
        app.answer(PW)
        assertEquals(0, ran, "and the action never completes")
    }

    @Test
    fun aLockEndsTheGrace() {
        val app = open()
        var ran = 0
        app.useSecret("item-1", SecretUse.SHOW) { ran++ }
        app.answer(PW)
        app.lock()
        assertEquals(VaultUnlockResult.DONE, await { app.unlock(assertNotNull(app.snapshot.locked), PW) })
        app.useSecret("item-1", SecretUse.SHOW) { ran++ }
        assertEquals(1, ran)
        app.asking()
    }

    @Test
    fun theFifthWrongAnswerLocksTheVaultWithANotice() {
        val app = open()
        var ran = 0
        app.useSecret("item-1", SecretUse.SHOW) { ran++ }
        repeat(4) { app.answer("pw-bad") }
        assertEquals(4, app.asking().wrongTries)
        assertEquals(AppPhase.UNLOCKED, app.phase())
        app.answer("pw-bad")
        assertEquals(AppPhase.LOCKED, app.phase(), "the fifth wrong answer locks")
        assertEquals(AskNotice.ASK_LOCKED_AFTER_WRONG_ANSWERS, app.snapshot.askNotice)
        assertNull(app.snapshot.ask)
        assertEquals(0, ran)
        assertEquals(VaultUnlockResult.DONE, await { app.unlock(assertNotNull(app.snapshot.locked), PW) })
        assertNull(app.snapshot.askNotice, "a full unlock takes the notice away")
        assertEquals(0, ran, "the action was dropped")
        app.useSecret("item-1", SecretUse.SHOW) { ran++ }
        assertEquals(0, app.asking().wrongTries, "a correct full unlock sets the count back")
    }

    @Test
    fun wrongAnswersAreCountedAcrossARestartAndAQuickUnlockKeepsThem() {
        val app = open(AppPlatform.IOS)
        app.useSecret("item-1", SecretUse.SHOW) { }
        app.useMasterPasswordForAsk()
        app.answer("pw-bad")
        app.answer("pw-bad")
        app.script.restart()
        assertEquals(AppPhase.LOCKED, app.phase())
        assertEquals(QuickUnlockResult.DONE, await { app.quickUnlock(assertNotNull(app.snapshot.locked)) })
        app.useSecret("item-1", SecretUse.SHOW) { }
        assertEquals(2, app.asking().wrongTries, "the count is the device's, not the process's")
        app.useMasterPasswordForAsk()
        repeat(3) { app.answer("pw-bad") }
        assertEquals(AppPhase.LOCKED, app.phase(), "the fifth counts over the restart")
        assertEquals(AskNotice.ASK_LOCKED_AFTER_WRONG_ANSWERS, app.snapshot.askNotice)
    }

    @Test
    fun aPhoneWithQuickUnlockAsksByBiometricAndTheYesIsTheKeysUse() {
        val app = open(AppPlatform.ANDROID)
        var ran = 0
        app.useSecret("item-1", SecretUse.CLIPBOARD_COPY) { ran++ }
        assertEquals(AskMethod.BIOMETRIC, app.asking().method)
        val first = assertNotNull(app.askChallenge())
        val current = assertNotNull(app.askChallenge())
        assertFalse(first.bytes().contentEquals(current.bytes()), "each call makes a fresh challenge")

        app.answerAskWithBiometric(answer(current, works = false))
        assertEquals(0, ran, "a key that cannot be used opens nothing")
        assertEquals(0, app.asking().wrongTries, "a failed biometric is not a wrong answer")

        val again = assertNotNull(app.askChallenge())
        app.answerAskWithBiometric(answer(first, works = true))
        assertEquals(0, ran, "an answer to another challenge opens nothing")
        app.answerAskWithBiometric(answer(again, works = true))
        assertEquals(1, ran, "the key's use on the fresh challenge is the yes")
        assertNull(app.snapshot.ask)
    }

    @Test
    fun useMasterPasswordTurnsABiometricAskIntoAPasswordOne() {
        val app = open(AppPlatform.ANDROID)
        var ran = 0
        app.useSecret("item-1", SecretUse.SHOW) { ran++ }
        val before = app.asking()
        app.useMasterPasswordForAsk()
        val after = app.asking()
        assertEquals(AskMethod.PASSWORD, after.method)
        assertEquals(before.use, after.use)
        assertNull(app.askChallenge(), "a password ask has no challenge")
        app.answer(PW)
        assertEquals(1, ran)
    }

    @Test
    fun aComputerHasNoChallengeAndAnswersWithoutAnAskChangeNothing() {
        val app = open()
        assertNull(app.askChallenge(), "no ask on show")
        app.answer(PW)
        app.cancelAsk()
        app.useMasterPasswordForAsk()
        assertNull(app.snapshot.ask)
        app.useSecret("item-1", SecretUse.SHOW) { }
        assertNull(app.askChallenge(), "a computer asks by password")
        assertSame(AskMethod.PASSWORD, app.asking().method)
    }

    private fun answer(to: AskChallenge, works: Boolean): BiometricAnswer = object : BiometricAnswer {
        override val challenge: AskChallenge = to

        override fun useKey(input: ByteArray): ByteArray {
            if (!works) throw IllegalStateException("the key was not authenticated")
            return derShaped(input)
        }
    }

    /** A well-formed ECDSA P-256 signature shape in DER (SEQUENCE of two positive 32-byte INTEGERs) made from [input]. */
    private fun derShaped(input: ByteArray): ByteArray {
        fun int32(from: Int): ByteArray = ByteArray(32) { i -> input[(from + i) % input.size] }.also { it[0] = ((it[0].toInt() and 0x7f) or 0x01).toByte() }
        val r = int32(0)
        val s = int32(16)
        return byteArrayOf(0x30, 68, 0x02, 32) + r + byteArrayOf(0x02, 32) + s
    }
}
