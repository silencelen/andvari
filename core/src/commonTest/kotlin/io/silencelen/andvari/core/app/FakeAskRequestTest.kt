package io.silencelen.andvari.core.app

import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The fake's one road for a screen to get a secret ([AskAgainApi.requestSecret]): inside the grace the value comes at
 * once, outside it the ask goes on show and the value comes after the yes; a cancel, a lock or the lock after five wrong
 * answers gives null. After that lock the next unlock is by master password only, over a restart too, and only a
 * master-password unlock clears the count and the notice.
 */
class FakeAskRequestTest {
    private val stored = "pw-a1"

    /** An open vault on the phone [platform], or on a computer when it is null, holding one login. */
    private fun open(platform: AppPlatform? = null): Pair<FakeAppApi, String> {
        val app = if (platform == null) FakeScenes.desktopAt(FakeScene.VAULTS) else FakeScenes.onPlatform(platform, FakeScene.VAULTS)
        assertEquals(AppPhase.UNLOCKED, app.snapshot.phase, "the scene opened the vault")
        val id = assertNotNull(app.fakeContent).seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Bank", "me", stored, "https://bank.example")
        return app to id
    }

    private fun FakeAppApi.asking(): AskState.Asking = assertIs<AskState.Asking>(snapshot.ask, "an ask is on show")

    private fun FakeAppApi.answer(password: String) = answerAskWithPassword(password.toCharArray())

    /** What each call back of [requestSecret] handed over, in order. */
    private class Results {
        val got = ArrayList<String?>()
        val onResult: (String?) -> Unit = { got.add(it) }
    }

    @Test
    fun outsideTheGraceTheAskGoesOnShowAndTheValueComesAfterTheYes() {
        val (app, id) = open()
        val r = Results()
        app.requestSecret(id, SecretField.PASSWORD, SecretUse.SHOW, r.onResult)
        assertTrue(r.got.isEmpty(), "nothing before the yes")
        val ask = app.asking()
        assertEquals(id, ask.itemId)
        assertEquals(SecretUse.SHOW, ask.use)
        app.answer(PW)
        assertEquals(listOf<String?>(stored), r.got, "the value comes once, after the yes")
        assertNull(app.snapshot.ask)
    }

    @Test
    fun insideTheGraceTheValueComesAtOnce() {
        val (app, id) = open()
        val r = Results()
        app.requestSecret(id, SecretField.PASSWORD, SecretUse.SHOW, r.onResult)
        app.answer(PW)
        app.script.advance(29_000L)
        app.requestSecret(id, SecretField.PASSWORD, SecretUse.CLIPBOARD_COPY, r.onResult)
        assertEquals(listOf<String?>(stored, stored), r.got, "inside the grace the copy has the value at once")
        assertNull(app.snapshot.ask, "and nothing is asked")
    }

    @Test
    fun aCancelGivesNull() {
        val (app, id) = open()
        val r = Results()
        app.requestSecret(id, SecretField.PASSWORD, SecretUse.CLIPBOARD_COPY, r.onResult)
        app.cancelAsk()
        assertEquals(listOf<String?>(null), r.got)
        app.answer(PW)
        assertEquals(listOf<String?>(null), r.got, "an answer after the cancel hands nothing over")
    }

    @Test
    fun aLockWhileAskingGivesNullAndTheUnlockDoesNotHandItOver() {
        val (app, id) = open()
        val r = Results()
        app.requestSecret(id, SecretField.PASSWORD, SecretUse.SHOW, r.onResult)
        app.lock()
        assertEquals(listOf<String?>(null), r.got)
        assertEquals(VaultUnlockResult.DONE, await { app.unlock(assertNotNull(app.snapshot.locked), PW) })
        app.answer(PW)
        assertEquals(listOf<String?>(null), r.got, "the request is not resumed after the unlock")
    }

    @Test
    fun theLockAfterFiveWrongAnswersGivesNull() {
        val (app, id) = open()
        val r = Results()
        app.requestSecret(id, SecretField.PASSWORD, SecretUse.SHOW, r.onResult)
        repeat(4) { app.answer("pw-bad") }
        assertTrue(r.got.isEmpty(), "a wrong answer keeps the ask on show")
        app.answer("pw-bad")
        assertEquals(AppPhase.LOCKED, app.snapshot.phase)
        assertEquals(listOf<String?>(null), r.got)
    }

    @Test
    fun aRequestWhileLockedGivesNullAtOnce() {
        val (app, id) = open()
        app.lock()
        val r = Results()
        app.requestSecret(id, SecretField.PASSWORD, SecretUse.SHOW, r.onResult)
        assertEquals(listOf<String?>(null), r.got)
        assertNull(app.snapshot.ask)
    }

    @Test
    fun aSecondRequestReplacesTheFirstWhichGetsNull() {
        val (app, id) = open()
        val first = Results()
        val second = Results()
        app.requestSecret(id, SecretField.PASSWORD, SecretUse.SHOW, first.onResult)
        app.requestSecret(id, SecretField.PASSWORD, SecretUse.CLIPBOARD_COPY, second.onResult)
        assertEquals(listOf<String?>(null), first.got)
        assertEquals(SecretUse.CLIPBOARD_COPY, app.asking().use)
        app.answer(PW)
        assertEquals(listOf<String?>(null), first.got)
        assertEquals(listOf<String?>(stored), second.got)
    }

    @Test
    fun withTheSettingOffTheValueComesAtOnce() {
        val (app, id) = open()
        app.setAskAgain(false)
        app.answer(PW)
        assertFalse(app.snapshot.askAgainOn)
        app.script.advance(120_000L)
        val r = Results()
        app.requestSecret(id, SecretField.PASSWORD, SecretUse.SHOW, r.onResult)
        assertEquals(listOf<String?>(stored), r.got)
    }

    @Test
    fun aPasswordOfAnotherLengthOrOneCharacterOffIsWrong() {
        val (app, id) = open()
        val r = Results()
        app.requestSecret(id, SecretField.PASSWORD, SecretUse.SHOW, r.onResult)
        app.answer(PW + "x")
        app.answer(PW.dropLast(1))
        app.answer(PW.dropLast(1) + (PW.last() + 1))
        app.answer("")
        assertEquals(4, app.asking().wrongTries)
        assertTrue(r.got.isEmpty())
        app.answer(PW)
        assertEquals(listOf<String?>(stored), r.got)
    }

    @Test
    fun afterTheAskLockTheNextUnlockIsByMasterPasswordOnlyOverARestart() {
        val (app, id) = open(AppPlatform.ANDROID)
        app.lock()
        assertTrue(assertNotNull(app.snapshot.locked).quickUnlock, "quick unlock is offered before")
        assertEquals(QuickUnlockResult.DONE, await { app.quickUnlock(assertNotNull(app.snapshot.locked)) })
        app.requestSecret(id, SecretField.PASSWORD, SecretUse.SHOW) { }
        app.useMasterPasswordForAsk()
        repeat(5) { app.answer("pw-bad") }
        assertEquals(AppPhase.LOCKED, app.snapshot.phase)
        assertFalse(assertNotNull(app.snapshot.locked).quickUnlock, "no quick unlock after the ask lock")
        assertEquals(QuickUnlockResult.USE_PASSWORD, await { app.quickUnlock(assertNotNull(app.snapshot.locked)) })
        assertEquals(AppPhase.LOCKED, app.snapshot.phase)

        app.script.restart()
        assertEquals(AppPhase.LOCKED, app.snapshot.phase)
        assertFalse(assertNotNull(app.snapshot.locked).quickUnlock, "still none after a restart")
        assertEquals(QuickUnlockResult.USE_PASSWORD, await { app.quickUnlock(assertNotNull(app.snapshot.locked)) })
        assertEquals(AskNotice.ASK_LOCKED_AFTER_WRONG_ANSWERS, app.snapshot.askNotice, "the notice stays over the restart")

        assertEquals(VaultUnlockResult.WRONG_PASSWORD, await { app.unlock(assertNotNull(app.snapshot.locked), "pw-bad") })
        assertEquals(AskNotice.ASK_LOCKED_AFTER_WRONG_ANSWERS, app.snapshot.askNotice, "a wrong unlock clears nothing")
        assertEquals(VaultUnlockResult.DONE, await { app.unlock(assertNotNull(app.snapshot.locked), PW) })
        assertNull(app.snapshot.askNotice, "the master-password unlock clears the notice")
        app.requestSecret(id, SecretField.PASSWORD, SecretUse.SHOW) { }
        app.useMasterPasswordForAsk()
        assertEquals(0, app.asking().wrongTries, "and the count")
        app.cancelAsk()

        app.lock()
        assertTrue(assertNotNull(app.snapshot.locked).quickUnlock, "quick unlock is offered again after it")
    }

    @Test
    fun aQuickUnlockNeitherClearsTheCountNorTheNotice() {
        val (app, id) = open(AppPlatform.ANDROID)
        app.requestSecret(id, SecretField.PASSWORD, SecretUse.SHOW) { }
        app.useMasterPasswordForAsk()
        repeat(3) { app.answer("pw-bad") }
        app.lock()
        assertEquals(QuickUnlockResult.DONE, await { app.quickUnlock(assertNotNull(app.snapshot.locked)) })
        app.requestSecret(id, SecretField.PASSWORD, SecretUse.SHOW) { }
        app.useMasterPasswordForAsk()
        assertEquals(3, app.asking().wrongTries, "the quick unlock left the count")
        repeat(2) { app.answer("pw-bad") }
        assertEquals(AppPhase.LOCKED, app.snapshot.phase)
        assertEquals(AskNotice.ASK_LOCKED_AFTER_WRONG_ANSWERS, app.snapshot.askNotice)
    }
}
