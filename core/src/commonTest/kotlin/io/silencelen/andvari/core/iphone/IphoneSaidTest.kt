package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.ReplacePasswordResult
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.VaultActionResult
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.crypto.KeysGoneException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Where an answer is said on the iPhone's model, and where the update notice stands. */
class IphoneSaidTest {
    /**
     * Attack: an answer given on one screen is carried to the next (a refusal lingering where it is not about anything).
     * It is said on the screen it was asked on, as the result with the result's own words, and not on another screen.
     */
    @Test
    fun anAnswerIsShownOnlyOnTheScreenItWasGivenOn() {
        val api = fake(FakeScene.SIGN_IN)
        val m = model(api)
        val screen = assertIs<EntryScreen.SignIn>(api.snapshot.entry)
        m.run({ entry.submitSignIn(screen, FakeScenes.EMAIL, "wrong") })
        val said = assertNotNull(m.saidOn(api.snapshot), "said on the sign-in")
        assertEquals(SignInAnswer.WRONG, said.result)
        assertEquals(m.placeOf(api.snapshot), said.place)
        assertEquals(EntryScreen.SignIn::class, said.place.screen, "the place names the screen's kind by its class")
        assertNull(said.words.own, "a result's words, not the model's own line")
        api.entry.back()
        assertNull(m.saidOn(api.snapshot), "not carried to another screen")
        assertNotNull(m.said.value, "it was said, on the screen it was asked on")
    }

    /**
     * Attack: the late answer of a screen the person has left is shown on the screen they are on now. Asked on the
     * sign-in, answered after the person went back: nothing is said on the later screen; the same answer, not late, is.
     */
    @Test
    fun aLateAnswerOfAnEarlierScreenIsNeverShownOnALaterOne() {
        val api = fake(FakeScene.SIGN_IN)
        val m = model(api)
        val screen = assertIs<EntryScreen.SignIn>(api.snapshot.entry)
        api.script.holdNext()
        m.run({ entry.submitSignIn(screen, FakeScenes.EMAIL, "wrong") })
        assertTrue(api.script.holding)
        api.entry.back()
        val later = api.snapshot
        assertFalse(later.entry is EntryScreen.SignIn, "the person is on another screen")
        api.script.releaseHold()
        m.onSnapshot(api.snapshot)
        assertNull(m.saidOn(api.snapshot), "the earlier screen's answer is not shown here")
        // On the screen it was asked on, the same answer is said.
        val again = fake(FakeScene.SIGN_IN)
        val m2 = model(again)
        m2.run({ entry.submitSignIn(assertIs(snapshot.entry), FakeScenes.EMAIL, "wrong") })
        assertNotNull(m2.saidOn(again.snapshot))
    }

    /** Lock the open vault through the model and open it again with the master password. */
    private fun lockAndOpenAgain(api: FakeAppApi, m: IphoneTrustModel) {
        m.act { lock() }
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.LOCKED, api.snapshot.phase)
        m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "opened again")
        assertNull(m.saidOn(api.snapshot), "nothing said on the new opening yet")
    }

    /**
     * Attack: an intent asked in the open vault is answered after a lock and a new opening of the same vault, and its
     * refusal is shown on the new opening as if it were about it. It is said as the lock that overtook it (the lock's
     * line, where it lands), never with the result's own words, and the new opening stays open. In the same bed, the
     * same answer within one opening is said as the result.
     */
    @Test
    fun aLateAnswerOfAnEarlierOpeningIsSaidAsTheLockThatOvertookIt() {
        val (api, m) = openVault()
        api.script.forceNext(VaultActionResult.NOT_ALLOWED)
        m.run({ vaults.createVault("Trips") })
        assertEquals(VaultActionResult.NOT_ALLOWED, m.saidOn(api.snapshot)?.result, "it could: within one opening, the result")

        api.script.holdNext()
        var after: VaultActionResult? = null
        m.run({ vaults.createVault("Trips") }) { after = it }
        assertTrue(api.script.holding, "the vault's intent is held")
        lockAndOpenAgain(api, m)
        api.script.forceNext(VaultActionResult.NOT_ALLOWED)
        api.script.releaseHold()
        val said = assertNotNull(m.saidOn(api.snapshot), "said where it lands")
        assertNull(said.result, "not the earlier opening's answer: ${said.result}")
        assertEquals(ModelLine.LOCK_OVERTOOK, said.words.own)
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the new opening stays open")
        assertEquals(VaultActionResult.NOT_ALLOWED, after, "the screen's own step still sees its answer, as with any overtaking lock")
    }

    /**
     * Attack: the earlier opening's answer is a late STALE (the engine's answer to work a lock overtook), and it is said
     * with the STALE result's own words on the new opening, or it locks the new opening. It is the lock's line where it
     * lands; the new opening stays open. The keys being gone, thrown late from the earlier opening, is the same.
     */
    @Test
    fun aLateStaleOrLockOfAnEarlierOpeningIsTheLocksLineAndLeavesTheNewOpeningOpen() {
        val (api, m) = openVault()
        val gate = CompletableDeferred<Unit>()
        m.run({ gate.await(); VaultActionResult.STALE })
        lockAndOpenAgain(api, m)
        gate.complete(Unit)
        val said = assertNotNull(m.saidOn(api.snapshot))
        assertNull(said.result, "not the STALE result's own words")
        assertEquals(ModelLine.LOCK_OVERTOOK, said.words.own)
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)

        val (api2, m2) = openVault()
        val thrown = CompletableDeferred<Unit>()
        m2.run<VaultActionResult>({ thrown.await(); throw KeysGoneException() })
        lockAndOpenAgain(api2, m2)
        thrown.complete(Unit)
        assertEquals(AppPhase.UNLOCKED, api2.snapshot.phase, "the earlier opening's keys being gone does not lock the new one")
        assertEquals(ModelLine.LOCK_OVERTOOK, ownSaid(api2, m2))
    }

    /**
     * Attack: the first account's intent still waits (a slow or hostile server) while the person signs out and another
     * account's vault opens, and the first account's answer (a refusal, a late STALE, the keys gone, a fault) is said or
     * shown on the other account's vault, or its screen's step runs there, or it locks the other account's vault.
     * Nothing of it is said or shown, its step does not run, and the other account's vault stays open. In the same bed,
     * the other account's own answer is said.
     */
    @Test
    fun anAnswerOfOneAccountIsNeverSaidInAnotherAccountsOpening() {
        val (api, m) = openVault()
        api.script.holdNext()
        var refusedAfter = false
        m.run({ vaults.createVault("Trips") }) { refusedAfter = true }
        assertTrue(api.script.holding)
        val stale = CompletableDeferred<Unit>()
        var staleAfter = false
        m.run({ stale.await(); VaultActionResult.STALE }) { staleAfter = true }
        val gone = CompletableDeferred<Unit>()
        m.run<VaultActionResult>({ gone.await(); throw KeysGoneException() })
        val fault = CompletableDeferred<Unit>()
        m.run<VaultActionResult>({ fault.await(); throw IllegalStateException("a fault of the first account's work") })
        m.run({ signOut() })
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.ENTRY, api.snapshot.phase)
        signInThroughTheModel(api, m)
        assertNull(m.saidOn(api.snapshot))

        api.script.forceNext(VaultActionResult.NOT_ALLOWED)
        api.script.releaseHold()
        stale.complete(Unit)
        gone.complete(Unit)
        fault.complete(Unit)
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the other account's vault stays open")
        assertEquals(OTHER_EMAIL, api.snapshot.account?.email)
        assertNull(m.saidOn(api.snapshot), "nothing of the first account's answers is said: ${m.saidOn(api.snapshot)?.result} ${m.saidOn(api.snapshot)?.words?.own}")
        assertNull(m.said.value?.result, "nor held to be shown")
        assertFalse(refusedAfter, "the first account's screen step does not run")
        assertFalse(staleAfter)

        api.script.forceNext(VaultActionResult.NOT_ALLOWED)
        m.run({ vaults.createVault("Trips") })
        assertEquals(VaultActionResult.NOT_ALLOWED, m.saidOn(api.snapshot)?.result, "it could: the other account's own answer is said")
    }

    /**
     * Attack: the vault is locked and opened again without the model asking either (the engine's own lock, an unlock
     * the app asked of the engine directly), so the model never saw the opening end and says the earlier opening's
     * answer as the new one's. The model follows the snapshots the engine publishes: the answer is the lock's line.
     */
    @Test
    fun anOpeningEndedOutsideTheModelIsFollowedFromTheSnapshots() {
        val (api, m) = openVault()
        val gate = CompletableDeferred<Unit>()
        m.run({ gate.await(); VaultActionResult.NOT_ALLOWED })
        api.lock()
        assertEquals(VaultUnlockResult.DONE, runBlocking { api.unlock(assertNotNull(api.snapshot.locked), FakeScenes.PASSWORD) })
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
        gate.complete(Unit)
        val said = assertNotNull(m.saidOn(api.snapshot))
        assertNull(said.result, "not the earlier opening's answer: ${said.result}")
        assertEquals(ModelLine.LOCK_OVERTOOK, said.words.own)
    }

    /**
     * Attack: two intents of one opening answered in the next each say the lock again, so the line comes back after the
     * person dismissed it. The lock's line is said once for that opening: the second answer says nothing more.
     */
    @Test
    fun twoAnswersOfOneEarlierOpeningSayTheLockOnce() {
        val (api, m) = openVault()
        val first = CompletableDeferred<Unit>()
        val second = CompletableDeferred<Unit>()
        m.run({ first.await(); VaultActionResult.STALE })
        m.run({ second.await(); VaultActionResult.NOT_ALLOWED })
        lockAndOpenAgain(api, m)
        first.complete(Unit)
        assertEquals(ModelLine.LOCK_OVERTOOK, ownSaid(api, m), "said once where it lands")
        m.clearSaid()
        second.complete(Unit)
        assertNull(m.saidOn(api.snapshot), "not said again: ${m.saidOn(api.snapshot)?.result} ${m.saidOn(api.snapshot)?.words?.own}")
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
    }

    /**
     * Attack: the rule of an opening reaches intents that were not asked in the open vault, or the open vault's own end:
     * the unlock (asked on the lock screen, answered in a new opening) said as overtaken, a refusal on the lock screen
     * lost, or the sign-out's own answer (it ends the opening it was asked in) said as a lock or kept from its step. As
     * before: the unlock opens with nothing said, a wrong password is said on the lock screen, the sign-out's step sees
     * its answer and the first screen says nothing of a lock.
     */
    @Test
    fun anIntentNotAskedInAnEarlierOpeningIsSaidAsBefore() {
        val api = fake(FakeScene.LOCKED)
        val m = model(api)
        m.run({ unlock(assertNotNull(snapshot.locked), "not the password") })
        assertEquals(VaultUnlockResult.WRONG_PASSWORD, m.saidOn(api.snapshot)?.result, "said on the lock screen")
        var unlocked: VaultUnlockResult? = null
        m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) }) { unlocked = it }
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
        assertNull(m.saidOn(api.snapshot), "the unlock is not said as overtaken")
        assertEquals(VaultUnlockResult.DONE, unlocked, "the unlock's step sees its answer")
        var answered: PlainResult? = null
        m.run({ signOut() }) { answered = it }
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.ENTRY, api.snapshot.phase)
        assertEquals(true, answered?.done, "the sign-out's step sees its answer")
        assertNull(ownSaid(api, m), "no line of a lock on the first screen")
    }

    /**
     * Attack: an answer the model notes with no words of the screen's own is said otherwise than the Android app says
     * it (a kept account's refusal said with the kept account's line, which only a screen's own words choose). As on
     * Android: nothing for a done result, the result's sentence where it carries one, otherwise the result's own words.
     * In the same bed, the words a screen takes from the model by default do name the kept account.
     */
    @Test
    fun aNoteWithoutWordsOfItsOwnSaysTheResultAsAndroidDoes() {
        val api = fake(FakeScene.SIGN_IN)
        val m = model(api)
        val place = m.placeOf(api.snapshot)
        m.note(place, SignInAnswer.ANOTHER_ACCOUNT_KEPT)
        val kept = assertNotNull(m.saidOn(api.snapshot))
        assertEquals(SignInAnswer.ANOTHER_ACCOUNT_KEPT, kept.result)
        assertNull(kept.words.own, "the result's own words, not a line of the model's: ${kept.words.own}")
        assertNull(kept.words.kept)
        assertNull(kept.words.key)
        m.note(place, ReplacePasswordResult.ANOTHER_ACCOUNT_KEPT)
        val sentence = assertNotNull(m.saidOn(api.snapshot))
        assertEquals(ReplacePasswordResult.ANOTHER_ACCOUNT_KEPT.sentence, sentence.words.key, "the result's sentence")
        assertNull(sentence.words.own)
        m.note(place, SignInAnswer.DONE)
        assertNull(m.saidOn(api.snapshot), "nothing for a done result")
        assertEquals(ModelLine.KEPT_ACCOUNT_SIGN_OUT_FIRST, m.wordsFor(SignInAnswer.ANOTHER_ACCOUNT_KEPT)?.own, "it could: the kept account's line")
    }

    /**
     * Attack: an answer asked in one part of a screen (the password change) is drawn in another part, or under the
     * screen's top. It is said in its section only; an answer asked plainly is in none.
     */
    @Test
    fun anAnswerInASectionIsSaidOnlyInThatSection() {
        val (api, m) = openVault()
        api.script.forceNext(io.silencelen.andvari.core.app.PasswordChangeResult.WRONG_PASSWORD)
        m.runIn(SaidSection.PASSWORD_CHANGE, { settings.changeMasterPassword("not it", "a much longer master password, 2026!") })
        val s = api.snapshot
        val said = assertNotNull(m.saidIn(s, SaidSection.PASSWORD_CHANGE), "said in the password change's section")
        assertEquals(SaidSection.PASSWORD_CHANGE, said.section)
        assertNull(m.saidIn(s, SaidSection.DELETION), "not in another section")
        assertNull(m.saidIn(s, SaidSection.DEVICE_LINK))
        api.script.forceNext(VaultActionResult.NOT_ALLOWED)
        m.run({ vaults.createVault("Trips") })
        val plain = assertNotNull(m.saidOn(api.snapshot))
        assertNull(plain.section, "a plain answer is under the screen's top")
        assertNull(m.saidIn(api.snapshot, SaidSection.PASSWORD_CHANGE), "and the section's answer went with it")
    }

    /**
     * Attack: the update notice stands over a screen it does not belong to (the journey, where the entry screen says the
     * answer in place), or stands where the engine's instance does not say so. It is on the lock screen and the open
     * vault, only while the instance says the update is needed; a later answer clears it.
     */
    @Test
    fun theUpdateNoticeIsOnTheLockScreenAndTheOpenVaultOnly() {
        val (api, m) = openVault()
        assertFalse(m.updateNoticeOn(api.snapshot), "the instance does not say so")
        val server = assertNotNull(api.script.server(assertNotNull(api.snapshot.instance).label.origin))
        server.tooNewForThisBuild = true
        m.run({ vaults.createVault("Trips") })
        assertEquals(VaultActionResult.UPDATE_REQUIRED, m.said.value?.result)
        assertTrue(assertNotNull(api.snapshot.instance).updateRequired)
        assertTrue(m.updateNoticeOn(api.snapshot), "above the open vault")
        val open = api.snapshot
        m.act { lock() }
        assertEquals(AppPhase.LOCKED, api.snapshot.phase)
        assertTrue(m.updateNoticeOn(api.snapshot), "on the lock screen")
        // The same instance in every other phase: never there.
        for (phase in listOf(AppPhase.ENTRY, AppPhase.STARTING)) {
            val s = AppSnapshot(phase, null, null, null, open.instance, null, false)
            assertTrue(assertNotNull(s.instance).updateRequired)
            assertFalse(m.updateNoticeOn(s), "not in $phase")
        }
        server.tooNewForThisBuild = false
        m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        m.run({ vaults.createVault("Trips") })
        assertFalse(m.updateNoticeOn(api.snapshot), "a later answer that is not 'update required' clears it")
    }
}
