package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.DesktopAppApi
import io.silencelen.andvari.core.app.fake.FakeDesktopAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The forms of the line that say the switch stays on over a stopped copy kept at rest. */
internal val KEEP_STAYS_FORMS: List<Placeholder> = listOf(
    Placeholder.KEEP_STAYS_ON_STOPPED_OPEN,
    Placeholder.KEEP_STAYS_ON_STOPPED_OTHER,
    Placeholder.KEEP_STAYS_ON_STOPPED_UNREADABLE,
    Placeholder.KEEP_STAYS_ON_STOPPED_UNREADABLE_OWN,
)

/**
 * Holds that the line said is [expected] among the forms that say the switch stays on, and none of the others;
 * with a null [expected] no one of them is said.
 */
internal fun assertKeepStaysForm(expected: Placeholder?, said: Placeholder?, message: String = "") {
    for (form in KEEP_STAYS_FORMS) {
        if (form == expected) assertEquals(form, said, "$message: the form said") else assertNotEquals(form, said, "$message: ${form.name} said")
    }
}

/** The lines said while "Keep me signed in" stays on over a stopped copy, and the line of the server's rule over one. */
class KeepStaysOnStoppedWordsTest {
    private class Switch(var on: Boolean = false) {
        var keptFor: String? = null
        var api: FakeDesktopAppApi? = null
        var stoppedAtRest = false

        val keeping = object : SignInKeeping {
            override val on: Boolean get() = this@Switch.on
            override val unknown: Boolean get() = false
            override val keptFor: String? get() = this@Switch.keptFor
            override val stoppedCopyAtRest: Boolean get() = stoppedAtRest

            override fun set(on: Boolean, account: String?) {
                if (!on && stoppedAtRest) return
                this@Switch.on = on
                this@Switch.keptFor = account
                if (!on) api?.script?.keepSignedInTurnedOff()
            }

            // As the home's keep-off: a stopped copy spared with its stop stays at rest and the switch goes off;
            // otherwise as set(false, null), which leaves the switch on over a stopped copy at rest.
            override fun setOff(ask: io.silencelen.andvari.core.app.content.SwitchAsk, askedCopy: String?, spareStopped: Boolean, carries: () -> String?) {
                if (!spareStopped) {
                    set(false, null)
                    return
                }
                this@Switch.on = false
                this@Switch.keptFor = null
                api?.script?.keepSignedInTurnedOff()
            }
        }
    }

    private class At(val api: FakeDesktopAppApi, val m: TrustModel, val sw: Switch)

    private fun unlocked(sw: Switch = Switch()): At {
        val api = FakeScenes.desktopAt(FakeScene.LOCKED)
        sw.api = api
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }, sw.keeping)
        m.onSnapshot(api.snapshot)
        m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
        return At(api, m, sw)
    }

    private fun At.stop() {
        api.script.jumpStopsTheCopy()
        m.onSnapshot(api.snapshot)
        assertTrue(assertNotNull(api.snapshot.account).restoredStop.isNotEmpty())
    }

    private fun At.lock() {
        m.lockNow()
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.LOCKED, api.snapshot.phase)
    }

    private fun said(m: TrustModel): Placeholder? = (m.said.value?.text as? UiText.Ph)?.placeholder

    /** The rule against copies with a removal owed, no line from the engine, a stopped copy at rest; then the untick. */
    private fun At.ruleThenUntick(): Placeholder? {
        sw.stoppedAtRest = true
        api.script.publicInstance.offlineCacheAllowed = false
        api.script.policyForbidsCopy()
        m.syncNow()
        m.onSnapshot(api.snapshot)
        assertTrue(m.keepForbidden() && m.policyRemovalOwed())
        m.setKeepSignIn(false)
        return (m.saidOn(api.snapshot)?.text as? UiText.Ph)?.placeholder
    }

    @Test
    fun lockedOverAnotherAccountsStoppedCopyTheUntickSaysTheOtherForm() {
        val a = unlocked(Switch(on = true))
        a.sw.keptFor = assertNotNull(a.api.snapshot.account).accountId
        a.sw.stoppedAtRest = true
        assertTrue(assertNotNull(a.api.snapshot.account).restoredStop.isEmpty(), "own copy not stopped")
        a.lock()
        a.m.setKeepSignIn(false)
        assertNull(a.m.keepOffAsked.value, "nothing asked")
        assertKeepStaysForm(Placeholder.KEEP_STAYS_ON_STOPPED_OTHER, said(a.m), "locked, the tick")
    }

    @Test
    fun lockedOverAnotherAccountsStoppedCopyTheNoOfTheMissingKeyStoreSparesTheStoppedCopyAndSwitchesOff() {
        val a = unlocked(Switch(on = true))
        a.sw.keptFor = assertNotNull(a.api.snapshot.account).accountId
        a.sw.stoppedAtRest = true
        a.lock()
        a.m.answerNoKeyStore(false)
        assertNull(a.m.keepOffAsked.value, "nothing asked")
        // Nothing is asked, so the stopped copy stays with its stop and the switch goes off: no stays-on form.
        assertKeepStaysForm(null, said(a.m), "locked, the missing key store's no")
        assertFalse(a.sw.on, "the switch is off")
        assertFalse(a.m.keepSignIn.value, "the switch reads off")
        assertTrue(a.sw.stoppedAtRest, "the stopped copy stays at rest")
    }

    @Test
    fun theRuleOverAnotherAccountsStoppedCopySaysTheLineOfAnAccountWhoseCopyIsNotStopped() {
        val a = unlocked(Switch(on = true))
        assertTrue(assertNotNull(a.api.snapshot.account).restoredStop.isEmpty(), "own copy not stopped")
        assertEquals(Placeholder.KEEP_FORBIDDEN, a.ruleThenUntick())
    }

    @Test
    fun theRuleOverTheOpenAccountsOwnStoppedCopySaysTheStoppedLine() {
        val a = unlocked(Switch(on = true))
        a.stop()
        assertEquals(Placeholder.KEEP_FORBIDDEN_STOPPED, a.ruleThenUntick())
    }

    @Test
    fun lockedOverTheLockedAccountsOwnStoppedCopyTheUntickRaisesTheQuestionAndSaysNoLine() {
        val a = unlocked(Switch(on = true))
        a.sw.keptFor = assertNotNull(a.api.snapshot.account).accountId
        a.stop()
        a.sw.stoppedAtRest = true
        a.lock()
        a.m.setKeepSignIn(false)
        assertNotNull(a.m.keepOffAsked.value, "the question comes first")
        assertKeepStaysForm(null, said(a.m), "locked over its own copy")
    }

    @Test
    fun theOpenAccountsOwnStoppedCopyKeptWithNoQuestionToAskSaysTheFirstForm() {
        val sw = Switch(on = true)
        val fake = FakeScenes.desktopAt(FakeScene.LOCKED)
        sw.api = fake
        val api = object : DesktopAppApi by fake {
            override fun keepOffCheck(): io.silencelen.andvari.core.app.KeepOffCheck? = null
        }
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }, sw.keeping)
        m.onSnapshot(api.snapshot)
        m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        fake.script.jumpStopsTheCopy()
        m.onSnapshot(api.snapshot)
        sw.stoppedAtRest = true
        assertTrue(assertNotNull(api.snapshot.account).restoredStop.isNotEmpty(), "its copy is the stopped one")
        m.setKeepSignIn(false)
        assertNull(m.keepOffAsked.value, "nothing asked")
        assertKeepStaysForm(Placeholder.KEEP_STAYS_ON_STOPPED_OPEN, said(m), "own stopped copy")
    }

    /**
     * Locked, the shared code handing no keep-off question; the sign-out's check is read through [check] (the shared
     * code's own answer unless a case replaces it). The switch is kept for the account, its copy stopped (or not) first.
     */
    private fun lockedNoQuestion(
        ownStopped: Boolean,
        check: (FakeDesktopAppApi) -> io.silencelen.andvari.core.app.SignOutCheck? = { it.signOutCheck() },
    ): At {
        val sw = Switch(on = true)
        val fake = FakeScenes.desktopAt(FakeScene.LOCKED)
        sw.api = fake
        val api = object : DesktopAppApi by fake {
            override fun keepOffCheck(): io.silencelen.andvari.core.app.KeepOffCheck? = null
            override fun signOutCheck(): io.silencelen.andvari.core.app.SignOutCheck? = check(fake)
        }
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }, sw.keeping)
        m.onSnapshot(api.snapshot)
        m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
        sw.keptFor = assertNotNull(api.snapshot.account).accountId
        val a = At(fake, m, sw)
        if (ownStopped) a.stop()
        sw.stoppedAtRest = true
        a.lock()
        return a
    }

    @Test
    fun lockedOverTheLockedAccountsOwnStoppedCopyWithNoQuestionHandedTheUntickSaysTheFirstForm() {
        val a = lockedNoQuestion(ownStopped = true)
        val before = a.api.signOutCheck()
        assertNotNull(before)
        assertTrue(before.restoredStop, "the check says its own copy is stopped")
        a.m.setKeepSignIn(false)
        assertNull(a.m.keepOffAsked.value, "nothing asked")
        assertKeepStaysForm(Placeholder.KEEP_STAYS_ON_STOPPED_OPEN, said(a.m), "locked, own stopped copy, the tick")
        assertTrue(before === a.api.signOutCheck(), "reading the check leaves the same object")
    }

    @Test
    fun lockedOverTheLockedAccountsOwnStoppedCopyWithNoQuestionHandedTheNoOfTheMissingKeyStoreSparesTheStoppedCopyAndSwitchesOff() {
        val a = lockedNoQuestion(ownStopped = true)
        a.m.answerNoKeyStore(false)
        assertNull(a.m.keepOffAsked.value, "nothing asked")
        // Nothing is asked, so the stopped copy stays with its stop and the switch goes off: no stays-on form.
        assertKeepStaysForm(null, said(a.m), "locked, own stopped copy, the missing key store's no")
        assertFalse(a.sw.on, "the switch is off")
        assertFalse(a.m.keepSignIn.value, "the switch reads off")
        assertTrue(a.sw.stoppedAtRest, "the stopped copy stays at rest")
    }

    @Test
    fun lockedOverAnotherAccountsStoppedCopyWithNoQuestionHandedTheUntickStillSaysTheOtherForm() {
        val a = lockedNoQuestion(ownStopped = false)
        assertFalse(assertNotNull(a.api.signOutCheck()).restoredStop, "its own copy is not stopped")
        a.m.setKeepSignIn(false)
        assertKeepStaysForm(Placeholder.KEEP_STAYS_ON_STOPPED_OTHER, said(a.m), "locked, another account's copy, the tick")
    }

    @Test
    fun lockedWhereTheSignOutCheckHandsNothingTheUntickSaysTheFirstForm() {
        val a = lockedNoQuestion(ownStopped = false, check = { null })
        a.m.setKeepSignIn(false)
        assertKeepStaysForm(Placeholder.KEEP_STAYS_ON_STOPPED_OPEN, said(a.m), "locked, no check")
    }

    @Test
    fun lockedWhereReadingTheSignOutCheckThrowsTheUntickSaysTheFirstFormAndSwitchesNothing() {
        val a = lockedNoQuestion(ownStopped = false, check = { throw IllegalStateException("cannot read") })
        a.m.setKeepSignIn(false)
        assertNull(a.m.keepOffAsked.value, "nothing asked")
        assertKeepStaysForm(Placeholder.KEEP_STAYS_ON_STOPPED_OPEN, said(a.m), "locked, the check throws")
        assertTrue(a.sw.on, "nothing is switched off")
        assertTrue(a.m.keepSignIn.value, "the switch reads on")
    }

    @Test
    fun nobodySignedInOverAStoppedCopyTheUntickSaysTheFirstForm() {
        val sw = Switch(on = true)
        val api = FakeScenes.desktopAt(FakeScene.FIRST_RUN)
        sw.api = api
        sw.stoppedAtRest = true
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }, sw.keeping)
        m.onSnapshot(api.snapshot)
        assertNull(api.snapshot.account)
        assertNull(api.snapshot.locked)
        m.setKeepSignIn(false)
        assertKeepStaysForm(Placeholder.KEEP_STAYS_ON_STOPPED_OPEN, said(m), "nobody signed in")
    }

    @Test
    fun nobodySignedInOverAStoppedCopyTheSignOutCheckIsNotReadAndTheFirstFormIsSaid() {
        val handed = lockedNoQuestion(ownStopped = false).api.signOutCheck()
        assertNotNull(handed)
        assertFalse(handed.restoredStop, "a check that, if read, would say the copy is another account's")
        val sw = Switch(on = true)
        val fake = FakeScenes.desktopAt(FakeScene.FIRST_RUN)
        sw.api = fake
        sw.stoppedAtRest = true
        var reads = 0
        val api = object : DesktopAppApi by fake {
            override fun keepOffCheck(): io.silencelen.andvari.core.app.KeepOffCheck? = null
            override fun signOutCheck(): io.silencelen.andvari.core.app.SignOutCheck? {
                reads++
                return handed
            }
        }
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }, sw.keeping)
        m.onSnapshot(api.snapshot)
        assertNull(api.snapshot.account)
        assertNull(api.snapshot.locked)
        m.setKeepSignIn(false)
        assertKeepStaysForm(Placeholder.KEEP_STAYS_ON_STOPPED_OPEN, said(m), "nobody signed in, a check at hand")
        assertEquals(0, reads, "the check is not read with nobody signed in")
        assertTrue(sw.on, "nothing is switched off")
    }

    @Test
    fun theLinesOverAStoppedCopyHaveWordsWithNoSlotAllDifferAndSomeShareTheirFirstSentence() {
        val five = listOf(
            Placeholder.KEEP_STAYS_ON_STOPPED_OPEN,
            Placeholder.KEEP_STAYS_ON_STOPPED_UNREADABLE,
            Placeholder.KEEP_STAYS_ON_STOPPED_OTHER,
            Placeholder.KEEP_FORBIDDEN_STOPPED,
            Placeholder.KEEP_STAYS_ON_STOPPED_UNREADABLE_OWN,
        )
        for (p in five) assertFalse(UiText.ph(p).isPlaceholder, "${p.name} has its words")
        val words = five.map { UiText.ph(it).shown() }
        for ((p, w) in five.zip(words)) assertFalse('{' in w, "${p.name} holds a slot")
        assertEquals(five.size, words.toSet().size, "all differ")
        val open = words[0]
        val unreadable = words[1]
        val own = words[4]
        val firstSentence = open.substring(0, open.indexOf('.') + 1)
        assertTrue(unreadable.startsWith("$firstSentence "), "the first two begin with the same sentence")
        assertTrue(own.startsWith("$firstSentence "), "the new form begins with the same sentence")
    }
}
