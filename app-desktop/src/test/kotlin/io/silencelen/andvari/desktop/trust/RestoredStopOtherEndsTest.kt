package io.silencelen.andvari.desktop.trust

import androidx.compose.runtime.Composable
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.DeletionResult
import io.silencelen.andvari.core.app.InstanceCardState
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
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * What is so of the other ends of a copy stopped at a jump of the server's change counter on the computer, over the
 * fake: "Forget this server", the account's deletion, the forgetting after a deletion of unknown outcome, the policy's
 * switch-off, and "Keep me signed in" turned off from the lock screen's questions. Each pins the screens as they are.
 */
class RestoredStopOtherEndsTest {
    /** The switch as a test sees it; its switch-off plays the shared code's end of the stop (the fake's, while open). */
    private class Switch(var on: Boolean = false, val unknownAtStart: Boolean = false) {
        var keptFor: String? = null
        val sets = ArrayList<Boolean>()
        var api: FakeDesktopAppApi? = null

        /** A stopped copy at rest in the store: its switch-off is refused, as the computer's store refuses it. */
        var stoppedAtRest = false

        val keeping = object : SignInKeeping {
            override val on: Boolean get() = this@Switch.on
            override val unknown: Boolean get() = unknownAtStart && sets.isEmpty()
            override val keptFor: String? get() = this@Switch.keptFor
            override val stoppedCopyAtRest: Boolean get() = stoppedAtRest

            override fun set(on: Boolean, account: String?) {
                sets += on
                if (!on && stoppedAtRest) return
                this@Switch.on = on
                this@Switch.keptFor = account
                if (!on) api?.script?.keepSignedInTurnedOff()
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

    private fun At.keepOn() {
        m.setKeepSignIn(true)
        assertTrue(sw.on)
        sw.sets.clear()
    }

    private fun At.lock() {
        m.lockNow()
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.LOCKED, api.snapshot.phase)
    }

    private val backupLine = UiText.of(CopyKey.RESTORED_KEEP_SAVES_FORGET_ACCOUNT).shown()

    private fun drawn(content: @Composable () -> Unit): List<String> {
        val d = RestoreTestKit.Drawn(content)
        try {
            return d.lines()
        } finally {
            d.close()
        }
    }

    /**
     * Settings' quiet "Forget this server" on a stopped copy: offered, its question asks about the backup file and offers
     * it while the vault is open, and its confirmation ends the account here; the next sign-in is not stopped, and the
     * switch goes off as a person's own end does.
     */
    @Test
    fun forgetThisServerOnAStoppedCopyIsOfferedAsksItsOwnQuestionAndEndsTheStop() {
        val a = unlocked()
        a.keepOn()
        val me = a.api.script.publicInstance.accounts.values.single()
        a.stop()
        val instance = assertNotNull(a.api.snapshot.instance)
        assertTrue(instance.card !is InstanceCardState.Stopped && instance.card !is InstanceCardState.Damaged, "the server's section offers it")
        val question = drawn { ForgetServerQuestion(a.m, instance) {} }
        assertFalse(UiText.ph(Placeholder.FORGET_DELETES_COPY).shown() in question, "the check's lines stand in its place")
        assertTrue(UiText.of(CopyKey.RESTORED_KEEP_SAVES_FORGET).shown() in question, question.toString())
        assertTrue(UiText.ph(Placeholder.EXPORT_BACKUP).shown() in question, "the way to the backup, while the vault is open")
        // The plain call over a stopped copy forgets nothing until its check is confirmed.
        a.m.forgetServer(instance)
        a.m.onSnapshot(a.api.snapshot)
        assertEquals(AppPhase.UNLOCKED, a.api.snapshot.phase, "nothing is forgotten")
        assertEquals(emptyList(), a.sw.sets, "and the switch is as it was")
        val check = assertNotNull(a.m.forgetCheck(instance), "its check")
        assertTrue(check.restoredStop)
        assertTrue(check.backupOffered)
        a.m.forgetServerConfirmed(check)
        a.m.onSnapshot(a.api.snapshot)
        assertEquals(AppPhase.ENTRY, a.api.snapshot.phase)
        assertEquals(listOf(false), a.sw.sets, "the model was asked, so the switch goes off as a person's own end does")
        a.api.script.signedInAs(me)
        a.m.onSnapshot(a.api.snapshot)
        assertEquals(emptyList(), assertNotNull(a.api.snapshot.account).restoredStop, "the stop is over")
    }

    /** The account's deletion on a stopped copy is refused as the stopped server's refusal: nothing is sent, nothing is deleted. */
    @Test
    fun theAccountsDeletionOnAStoppedCopyIsRefusedAsTheStoppedServersRefusalAndNothingLeaves() {
        val a = unlocked()
        a.stop()
        val answer = kotlinx.coroutines.runBlocking { a.api.settings.openDeletion() }
        assertEquals(io.silencelen.andvari.core.app.PlainResult.SERVER_STOPPED, answer)
        assertEquals(CopyKey.RESTORED_NOT_ASKED, answer.sentence)
        a.m.onSnapshot(a.api.snapshot)
        assertEquals(AppPhase.UNLOCKED, a.api.snapshot.phase)
        assertTrue(assertNotNull(a.api.snapshot.account).restoredStop.isNotEmpty(), "the copy stays stopped")
        assertNull(a.api.snapshot.account?.deletion?.plan, "no plan was fetched: nothing was sent")
    }

    /**
     * The forgetting after a deletion of unknown outcome, on the lock screen of a stopped copy: offered as today, its
     * second step starts with the check's backup line, then its confirmation, then the line about changes not sent; no way
     * to the backup is offered while locked; and the forgetting ends the account here.
     */
    @Test
    fun theForgettingAfterAnUnknownDeletionOnACopyThatStoppedAfterItAsksAndEndsTheStop() {
        val a = unlocked()
        a.api.script.deletionOutcomeUnknown = true
        a.stop()
        a.lock()
        val offer = assertNotNull(a.m.forgetUnknownCheck(), "offered on the lock screen")
        assertTrue(offer.restoredStop, "its check carries the stop")
        assertEquals(CopyKey.RESTORED_KEEP_SAVES_FORGET_ACCOUNT, assertNotNull(offer.restoredLine).key)
        assertEquals(backupLine, UiText.of(assertNotNull(offer.restoredLine)).shown())
        assertEquals(listOf(backupLine) + confirmAndUnsent(offer), forgetUnknownConfirmLines(offer).map { it.shown() })
        assertFalse(forgetUnknownBackupOffered(a.m, offer), "no way to the backup while locked")
        a.m.askToForgetAfterUnknownDeletion(offer)
        assertNotNull(a.m.forgetAfterUnknownDeletion(offer))
        a.m.onSnapshot(a.api.snapshot)
        assertEquals(AppPhase.ENTRY, a.api.snapshot.phase)
        assertNull(a.api.snapshot.keptSignedOut)
    }

    private fun confirmAndUnsent(offer: io.silencelen.andvari.core.app.ForgetUnknownDeletion): List<String> =
        listOf(UiText.of(offer.confirmLine).shown(), UiText.of(offer.unsentLine).shown())

    /**
     * The same forgetting where the copy is not stopped: the lines are the confirmation and the line about changes not
     * sent, as before, with no backup line and no way to the backup, open or locked. Where the copy is stopped and the
     * vault is open, the backup is offered right under the backup line; its button closes the second step, forgets
     * nothing, and opens the backup's panel.
     */
    @Test
    fun theForgettingAfterAnUnknownDeletionOffersTheBackupOnlyOnAStoppedCopyWhileTheVaultIsOpen() {
        val twin = unlocked()
        twin.api.script.deletionOutcomeUnknown = true
        twin.m.onSnapshot(twin.api.snapshot)
        val plain = assertNotNull(twin.m.forgetUnknownCheck(), "offered with the vault open")
        assertFalse(plain.restoredStop)
        assertNull(plain.restoredLine)
        assertEquals(confirmAndUnsent(plain), forgetUnknownConfirmLines(plain).map { it.shown() })
        assertFalse(forgetUnknownBackupOffered(twin.m, plain), "open, not stopped")
        twin.lock()
        val plainLocked = assertNotNull(twin.m.forgetUnknownCheck())
        assertEquals(confirmAndUnsent(plainLocked), forgetUnknownConfirmLines(plainLocked).map { it.shown() })
        assertFalse(forgetUnknownBackupOffered(twin.m, plainLocked), "locked, not stopped")

        val a = unlocked()
        a.api.script.deletionOutcomeUnknown = true
        a.stop()
        val open = assertNotNull(a.m.forgetUnknownCheck(), "offered with the vault open")
        assertTrue(open.restoredStop)
        assertTrue(forgetUnknownBackupOffered(a.m, open), "open and stopped")
        a.m.askToForgetAfterUnknownDeletion(open)
        val backup = UiText.ph(Placeholder.EXPORT_BACKUP).shown()
        val d = RestoreTestKit.Drawn { ForgetUnknownDeletionOffer(a.m, a.api.snapshot) }
        try {
            val lines = d.lines()
            val at = lines.indexOf(backupLine)
            assertTrue(at >= 0, lines.toString())
            assertEquals(backup, lines[at + 1], lines.toString())
            assertEquals(UiText.of(open.confirmLine).shown(), lines[at + 2], lines.toString())
            assertTrue(d.press(backup), "the backup's button is there")
        } finally {
            d.close()
        }
        assertNotNull(a.api.snapshot.account, "nothing was forgotten")
        assertNotNull(a.m.content.value?.state?.exporting, "the backup's panel opened")
        assertNull(a.m.forgetUnknownAsked.value, "the second step closed")
        assertEquals(AppPhase.UNLOCKED, a.api.snapshot.phase)
        assertNotNull(a.m.forgetUnknownCheck(), "the offer stands")
        a.lock()
        val locked = assertNotNull(a.m.forgetUnknownCheck())
        assertTrue(locked.restoredStop)
        assertFalse(forgetUnknownBackupOffered(a.m, locked), "locked and stopped")
        a.m.askToForgetAfterUnknownDeletion(locked)
        val lockedLines = drawn { ForgetUnknownDeletionOffer(a.m, a.api.snapshot) }
        assertTrue(backupLine in lockedLines, lockedLines.toString())
        assertFalse(backup in lockedLines, "no way to the backup while locked: $lockedLines")
    }

    /**
     * The policy's switch-off ([TrustModel] `keepFollows`) over a stopped copy at rest: a policy that forbids a copy, with
     * no removal owed, leaves the switch as it is and says nothing (the operator's rule waits for the person's own end).
     * Over a copy that is not stopped the same policy switches it off at once and says so, as before.
     */
    @Test
    fun thePolicyOverAStoppedCopyAtRestLeavesTheSwitchAndSaysNothing() {
        val twin = unlocked()
        twin.keepOn()
        twin.api.script.publicInstance.offlineCacheAllowed = false
        twin.m.syncNow()
        twin.m.onSnapshot(twin.api.snapshot)
        assertTrue(twin.m.keepForbidden())
        assertFalse(twin.m.policyRemovalOwed())
        assertEquals(listOf(false), twin.sw.sets, "a copy that is not stopped: switched off by the policy")
        assertEquals(Placeholder.KEEP_FORBIDDEN, (twin.m.saidOn(twin.api.snapshot)?.text as? UiText.Ph)?.placeholder)

        val a = unlocked()
        a.keepOn()
        a.stop()
        a.sw.stoppedAtRest = true
        assertNotNull(a.api.keepOffCheck(), "a question could be asked")
        a.api.script.publicInstance.offlineCacheAllowed = false
        a.m.syncNow()
        a.m.onSnapshot(a.api.snapshot)
        assertTrue(a.m.keepForbidden())
        assertFalse(a.m.policyRemovalOwed())
        assertEquals(emptyList(), a.sw.sets, "nothing switched")
        assertTrue(a.m.keepSignIn.value)
        assertNull(a.m.keepOffAsked.value, "no question")
        assertNull(a.m.saidOn(a.api.snapshot), "nothing said")
        a.m.onSnapshot(a.api.snapshot)
        assertEquals(emptyList(), a.sw.sets, "nor at the next snapshot")
        assertNull(a.m.saidOn(a.api.snapshot))
    }

    /**
     * Locked, "do not keep me signed in" of the no-key-store question asks about the backup file first: the shared code
     * hands its question while the vault is locked too, so nothing is switched off before its answer.
     */
    @Test
    fun lockedTheNoKeyStoreAnswerAsksTheQuestionFirst() {
        val a = unlocked()
        a.keepOn()
        a.stop()
        assertNotNull(a.api.keepOffCheck(), "while open the shared code hands its question")
        a.lock()
        val handed = assertNotNull(a.api.keepOffCheck(), "while locked it hands it too")
        assertTrue(a.api.signOutCheck()?.restoredStop == true, "the copy is still stopped")
        a.m.answerNoKeyStore(false)
        assertSame(handed, a.m.keepOffAsked.value, "the question comes up")
        assertEquals(emptyList(), a.sw.sets, "nothing switched off")
        assertTrue(a.sw.on)
    }

    /**
     * A switch over a store that holds a copy at rest, [stopped] or not: where stopped, its switch-off is refused, as the
     * computer's store refuses it (nothing is written or deleted). Each try is recorded.
     */
    private class AtRest(val stopped: Boolean) {
        var on = true
        var keptFor: String? = null
        val tries = ArrayList<Boolean>()

        val keeping = object : SignInKeeping {
            override val on: Boolean get() = this@AtRest.on
            override val keptFor: String? get() = this@AtRest.keptFor
            override val stoppedCopyAtRest: Boolean get() = stopped

            override fun set(on: Boolean, account: String?) {
                tries += on
                if (!on && stopped) return
                this@AtRest.on = on
                this@AtRest.keptFor = account
            }
        }
    }

    private fun unlockedOver(keeping: SignInKeeping): Pair<FakeDesktopAppApi, TrustModel> {
        val api = FakeScenes.desktopAt(FakeScene.LOCKED)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }, keeping)
        m.onSnapshot(api.snapshot)
        m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
        return api to m
    }

    private fun saidPlaceholder(m: TrustModel): Placeholder? = (m.said.value?.text as? UiText.Ph)?.placeholder

    /**
     * Attack: the tick unticked where the shared code hands no question while a stopped copy is at rest (the store would
     * refuse the switch-off). Nothing is switched, the switch reads on, and the person is told why. A copy at rest that is
     * not stopped: off at once, as today.
     */
    @Test
    fun theTickWithNoQuestionOverAStoppedCopyAtRestSaysWhyTheSwitchStaysOn() {
        val twin = AtRest(stopped = false)
        val (_, t) = unlockedOver(twin.keeping)
        twin.tries.clear()
        t.setKeepSignIn(false)
        assertEquals(listOf(false), twin.tries, "a copy that is not stopped: switched off at once")
        assertFalse(t.keepSignIn.value)
        assertNotEquals(Placeholder.KEEP_STAYS_ON_STOPPED_OPEN, saidPlaceholder(t))
        assertNotEquals(Placeholder.KEEP_STAYS_ON_STOPPED_OTHER, saidPlaceholder(t))

        // The copy at rest is another account's: the open account's own copy is not stopped (form c).
        val sw = AtRest(stopped = true)
        val (api, m) = unlockedOver(sw.keeping)
        assertNull(api.keepOffCheck(), "no question is handed")
        assertTrue(assertNotNull(api.snapshot.account).restoredStop.isEmpty(), "the open copy is not stopped")
        assertTrue(m.keepSignIn.value)
        sw.tries.clear()
        m.setKeepSignIn(false)
        assertNull(m.keepOffAsked.value, "nothing asked")
        assertTrue(m.keepSignIn.value, "the switch reads on")
        assertEquals(emptyList(), sw.tries, "nothing is switched")
        assertKeepStaysForm(Placeholder.KEEP_STAYS_ON_STOPPED_OTHER, saidPlaceholder(m), "and why is said")
    }

    /** The choice of the line, over every input: a, b, c, and each twin. */
    @Test
    fun theLineOfASwitchThatStaysOnIsChosenByWhoseCopyAndByTheRoad() {
        assertEquals(Placeholder.KEEP_STAYS_ON_STOPPED_OPEN, keepStaysLine(signedIn = true, ownCopyStopped = true, unreadableRoad = false))
        assertEquals(Placeholder.KEEP_STAYS_ON_STOPPED_OPEN, keepStaysLine(signedIn = false, ownCopyStopped = false, unreadableRoad = false))
        assertEquals(Placeholder.KEEP_STAYS_ON_STOPPED_OPEN, keepStaysLine(signedIn = false, ownCopyStopped = true, unreadableRoad = false))
        assertEquals(Placeholder.KEEP_STAYS_ON_STOPPED_OTHER, keepStaysLine(signedIn = true,ownCopyStopped = false, unreadableRoad = false))
        assertEquals(Placeholder.KEEP_STAYS_ON_STOPPED_UNREADABLE_OWN, keepStaysLine(signedIn = true, ownCopyStopped = true, unreadableRoad = true))
        assertEquals(Placeholder.KEEP_STAYS_ON_STOPPED_OTHER, keepStaysLine(signedIn = true, ownCopyStopped = false, unreadableRoad = true))
        assertEquals(Placeholder.KEEP_STAYS_ON_STOPPED_UNREADABLE, keepStaysLine(signedIn = false, ownCopyStopped = false, unreadableRoad = true))
        assertEquals(Placeholder.KEEP_STAYS_ON_STOPPED_UNREADABLE, keepStaysLine(signedIn = false, ownCopyStopped = true, unreadableRoad = true))
    }

    /**
     * The server's rule while the shared code owes the removal of the copy and the tick is unticked: over a stopped copy
     * kept at rest the line says the copy stays; over a copy that is not stopped it is the plain rule, as before.
     */
    @Test
    fun theServersRuleOverAStoppedCopyAtRestSaysThatTheCopyStaysAndOtherwiseThePlainRule() {
        val plain = unlocked(Switch(on = true))
        plain.api.script.publicInstance.offlineCacheAllowed = false
        plain.api.script.policyForbidsCopy()
        plain.m.syncNow()
        plain.m.onSnapshot(plain.api.snapshot)
        assertTrue(plain.m.keepForbidden() && plain.m.policyRemovalOwed())
        plain.m.setKeepSignIn(false)
        assertEquals(Placeholder.KEEP_FORBIDDEN, (plain.m.saidOn(plain.api.snapshot)?.text as? UiText.Ph)?.placeholder)

        val held = unlocked(Switch(on = true))
        held.stop()
        held.sw.stoppedAtRest = true
        held.api.script.publicInstance.offlineCacheAllowed = false
        held.api.script.policyForbidsCopy()
        held.m.syncNow()
        held.m.onSnapshot(held.api.snapshot)
        assertTrue(held.m.keepForbidden() && held.m.policyRemovalOwed())
        held.m.setKeepSignIn(false)
        assertEquals(Placeholder.KEEP_FORBIDDEN_STOPPED, (held.m.saidOn(held.api.snapshot)?.text as? UiText.Ph)?.placeholder)
    }

    /**
     * Locked, "no" to the unreadable settings over a stopped copy at rest: nothing is written (the store keeps the settings
     * as they are), the question stays, and why is said. What is so: the shared code would hand its question here, and
     * this answer does not raise it (only a stand-in reaches this: the real stores are at the first screen then).
     */
    @Test
    fun lockedTheUnreadableSettingsAnswerOverAStoppedCopyAtRestKeepsTheQuestionAndSaysWhy() {
        val sw = Switch(on = false, unknownAtStart = true)
        val a = unlocked(sw)
        assertTrue(a.m.keepUnknown.value)
        a.stop()
        a.lock()
        sw.stoppedAtRest = true
        assertTrue(a.api.signOutCheck()?.restoredStop == true, "the copy is still stopped")
        assertNotNull(a.api.keepOffCheck(), "the shared code hands its question")
        a.m.answerKeepUnknown(false)
        assertNull(a.m.keepOffAsked.value, "this answer does not raise it")
        assertEquals(emptyList(), sw.sets, "nothing is written")
        assertTrue(a.m.keepUnknown.value, "the question stays")
        assertEquals(Placeholder.KEEP_STAYS_ON_STOPPED_UNREADABLE_OWN, (a.m.saidOn(a.api.snapshot)?.text as? UiText.Ph)?.placeholder, "why is said")
    }

    /** Locked, "no" to the unreadable settings with no stopped copy at rest: written as off at once, as before. */
    @Test
    fun lockedTheUnreadableSettingsAnswerWithNoStoppedCopyAtRestIsWrittenAsOff() {
        val sw = Switch(on = false, unknownAtStart = true)
        val a = unlocked(sw)
        a.lock()
        a.m.answerKeepUnknown(false)
        assertEquals(listOf(false), sw.sets, "the answer is written as off")
        assertFalse(a.m.keepUnknown.value)
        assertKeepStaysForm(null, (a.m.said.value?.text as? UiText.Ph)?.placeholder, "nothing says it stays")
    }

    /** The unreadable settings answered "no" over a stopped copy at rest: what must hold on every road. */
    private fun At.answeredNoHolds(expected: Placeholder, message: String) {
        m.answerKeepUnknown(false)
        assertEquals(expected, saidPlaceholder(m), message)
        assertEquals(emptyList(), sw.sets, "$message: nothing is written")
        assertTrue(m.keepUnknown.value, "$message: the question stays")
        assertNull(m.keepOffAsked.value, "$message: the shared code's question is not raised")
    }

    /** Locked over a stopped copy at rest, the sign-out's check read through [check] (the shared code's own unless replaced). */
    private fun lockedUnknownOver(
        ownStopped: Boolean,
        check: (FakeDesktopAppApi) -> io.silencelen.andvari.core.app.SignOutCheck? = { it.signOutCheck() },
    ): At {
        val sw = Switch(on = false, unknownAtStart = true)
        val fake = FakeScenes.desktopAt(FakeScene.LOCKED)
        sw.api = fake
        val api = object : io.silencelen.andvari.core.app.DesktopAppApi by fake {
            override fun signOutCheck(): io.silencelen.andvari.core.app.SignOutCheck? = check(fake)
        }
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }, sw.keeping)
        m.onSnapshot(api.snapshot)
        m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
        val a = At(fake, m, sw)
        if (ownStopped) a.stop()
        sw.stoppedAtRest = true
        a.lock()
        return a
    }

    @Test
    fun openOverItsOwnStoppedCopyTheUnreadableSettingsAnswerSaysTheOwnForm() {
        val sw = Switch(on = false, unknownAtStart = true)
        val a = unlocked(sw)
        a.stop()
        sw.stoppedAtRest = true
        a.answeredNoHolds(Placeholder.KEEP_STAYS_ON_STOPPED_UNREADABLE_OWN, "open, own stopped copy")
    }

    @Test
    fun lockedOverItsOwnStoppedCopyTheUnreadableSettingsAnswerSaysTheOwnFormAndLeavesTheCheckBe() {
        val a = lockedUnknownOver(ownStopped = true)
        val before = assertNotNull(a.api.signOutCheck())
        assertTrue(before.restoredStop, "the check says its own copy is stopped")
        a.answeredNoHolds(Placeholder.KEEP_STAYS_ON_STOPPED_UNREADABLE_OWN, "locked, own stopped copy")
        assertTrue(before === a.api.signOutCheck(), "the check is the same object after the answer")
    }

    @Test
    fun openOverAnotherAccountsStoppedCopyTheUnreadableSettingsAnswerSaysTheOtherForm() {
        val sw = Switch(on = false, unknownAtStart = true)
        val a = unlocked(sw)
        assertTrue(assertNotNull(a.api.snapshot.account).restoredStop.isEmpty(), "its own copy is not stopped")
        sw.stoppedAtRest = true
        a.answeredNoHolds(Placeholder.KEEP_STAYS_ON_STOPPED_OTHER, "open, another account's stopped copy")
    }

    @Test
    fun lockedOverAnotherAccountsStoppedCopyTheUnreadableSettingsAnswerSaysTheOtherForm() {
        val a = lockedUnknownOver(ownStopped = false)
        assertFalse(assertNotNull(a.api.signOutCheck()).restoredStop, "its own copy is not stopped")
        a.answeredNoHolds(Placeholder.KEEP_STAYS_ON_STOPPED_OTHER, "locked, another account's stopped copy")
    }

    @Test
    fun nobodySignedInOverAStoppedCopyTheUnreadableSettingsAnswerSaysTheUnreadableForm() {
        val sw = Switch(on = false, unknownAtStart = true)
        val api = FakeScenes.desktopAt(FakeScene.FIRST_RUN)
        sw.api = api
        sw.stoppedAtRest = true
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }, sw.keeping)
        m.onSnapshot(api.snapshot)
        assertNull(api.snapshot.account)
        assertNull(api.snapshot.locked)
        At(api, m, sw).answeredNoHolds(Placeholder.KEEP_STAYS_ON_STOPPED_UNREADABLE, "nobody signed in")
    }

    @Test
    fun lockedWhereTheCheckHandsNothingTheUnreadableSettingsAnswerSaysTheUnreadableForm() {
        lockedUnknownOver(ownStopped = true, check = { null })
            .answeredNoHolds(Placeholder.KEEP_STAYS_ON_STOPPED_UNREADABLE, "locked, no check")
    }

    @Test
    fun lockedWhereReadingTheCheckThrowsTheUnreadableSettingsAnswerSaysTheUnreadableFormAndEscapesNothing() {
        lockedUnknownOver(ownStopped = true, check = { throw IllegalStateException("cannot read") })
            .answeredNoHolds(Placeholder.KEEP_STAYS_ON_STOPPED_UNREADABLE, "locked, the check throws")
    }

    @Test
    fun lockedWhereReadingTheCheckIsCancelledTheCancellationIsThrownOnAndNothingIsWritten() {
        val a = lockedUnknownOver(ownStopped = true, check = { throw kotlinx.coroutines.CancellationException("cancelled") })
        var thrown: Throwable? = null
        try {
            a.m.answerKeepUnknown(false)
        } catch (t: Throwable) {
            thrown = t
        }
        assertTrue(thrown is kotlinx.coroutines.CancellationException, "the cancellation is thrown on")
        assertEquals(emptyList(), a.sw.sets, "nothing is written")
        assertTrue(a.m.keepUnknown.value, "the question stays")
    }
}
