package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.AccountSnapshot
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.InstanceCardState
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.RoleInVault
import io.silencelen.andvari.core.app.VaultLogState
import io.silencelen.andvari.core.app.fake.FakeAccount
import io.silencelen.andvari.core.app.fake.FakeDesktopAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * A copy stopped at a jump of the server's change counter, drawn on the computer over the fake, by key: what the window
 * says of it, and "Keep me signed in" turned off on a stopped computer.
 */
class RestoredStopDrawnTest {
    /**
     * The switch as a test sees it. Its switch-off plays what the computer's own does through the shared code
     * (`atRestConsentChanged` before any file goes): the fake's [io.silencelen.andvari.core.app.fake.FakeScript.keepSignedInTurnedOff].
     */
    private class Switch(var on: Boolean = false) {
        var keptFor: String? = null
        val sets = ArrayList<Boolean>()
        var api: FakeDesktopAppApi? = null

        val keeping = object : SignInKeeping {
            override val on: Boolean get() = this@Switch.on
            override val keptFor: String? get() = this@Switch.keptFor

            override fun set(on: Boolean, account: String?) {
                sets += on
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

    /** The fake's stop of the open copy, as a jump of the server's counter makes it. */
    private fun At.stop() {
        api.script.jumpStopsTheCopy()
        m.onSnapshot(api.snapshot)
    }

    /** The account the fake's LOCKED scene keeps. */
    private fun At.account(): FakeAccount = api.script.publicInstance.accounts.values.single()

    /** A login saved while the server answers: it is sent, and nothing waits. */
    private fun At.saved(name: String) {
        val c = assertNotNull(m.content.value)
        assertEquals(ActionResult.Ok, runBlocking { c.saveLogin(null, LoginInput(name, "me", "pw-$name", listOf("https://$name.test"), "", "", false), null) })
    }

    private fun At.lockAndUnlock() {
        m.lockNow()
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.LOCKED, api.snapshot.phase)
        m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
    }

    private val stopKeys = listOf(CopyKey.RESTORED_STOPPED, CopyKey.RESTORED_KEEP_SAVES, CopyKey.RESTORED_ASK_OPERATOR)
    private val stopShown = stopKeys.map { UiText.of(it).shown() }

    private fun At.snapshotAccount(): AccountSnapshot = assertNotNull(api.snapshot.account)

    private fun At.lines(): List<String> = restoredStopLines(api.snapshot, snapshotAccount()).map { it.shown() }

    /** The whole window ([TrustApp]) as drawn, its texts top to bottom. */
    private fun At.window(): List<String> {
        val d = RestoreTestKit.Drawn { TrustApp(m, null, "log") }
        try {
            return d.lines()
        } finally {
            d.close()
        }
    }

    /** Whether [drawn] holds the three lines, one after another in their order. */
    private fun holdsTheThreeInOrder(drawn: List<String>): Boolean {
        val at = drawn.indexOf(stopShown[0])
        return at >= 0 && drawn.subList(at, minOf(drawn.size, at + 3)) == stopShown
    }

    private fun holdsNoneOfThem(drawn: List<String>): Boolean = stopShown.none { it in drawn }

    // ---- the three lines above the vault ----

    @Test
    fun aStoppedCopySaysTheThreeLinesAboveTheVaultInOrder() {
        val a = unlocked()
        a.stop()
        assertEquals(stopKeys, a.snapshotAccount().restoredStop.map { it.key })
        assertFalse(a.snapshotAccount().serverStopped, "not a fork")
        assertEquals(stopShown, a.lines(), "each line as handed, in order")
        val drawn = a.window()
        assertTrue(holdsTheThreeInOrder(drawn), drawn.toString())
        assertFalse(UiText.of(CopyKey.CARD_FORK).shown() in drawn, "no fork is said")
        assertFalse(forked(a.api.snapshot))
        val c = assertNotNull(a.m.content.value)
        assertEquals(Placeholder.SYNC_STOPPED, assertIs<UiText.Ph>(syncLine(c.state)).placeholder)
    }

    /**
     * A fork with the stop: the fork is said first and alone (the card's line and its "Forget this server", as today), and
     * the stop's lines are not drawn over it.
     */
    @Test
    fun aForkWithTheStopSaysTheForkAndNotTheLines() {
        val a = unlocked()
        a.stop()
        assertEquals(stopShown, a.lines(), "the stop's lines, before the fork")
        a.api.script.cardForked()
        a.api.script.changed()
        a.m.onSnapshot(a.api.snapshot)
        assertTrue(forked(a.api.snapshot))
        assertIs<InstanceCardState.Stopped>(assertNotNull(a.api.snapshot.instance).card)
        assertEquals(stopKeys, a.snapshotAccount().restoredStop.map { it.key }, "the copy is still stopped")
        assertEquals(emptyList(), a.lines())
        val drawn = a.window()
        assertTrue(UiText.of(CopyKey.CARD_FORK).shown() in drawn, drawn.toString())
        assertTrue(UiText.of(CopyKey.FORGET_THIS_SERVER).shown() in drawn, drawn.toString())
        assertTrue(holdsNoneOfThem(drawn), drawn.toString())
    }

    /** A session the server ended, with the stop: the end is said (as today), and the stop's lines are not drawn. */
    @Test
    fun aSessionTheServerEndedWithTheStopSaysTheEndAndNotTheLines() {
        val a = unlocked()
        a.stop()
        a.api.script.sessionEndedByServer()
        a.m.onSnapshot(a.api.snapshot)
        a.m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        a.m.onSnapshot(a.api.snapshot)
        assertEquals(AppPhase.UNLOCKED, a.api.snapshot.phase)
        assertTrue(a.snapshotAccount().signedOutByServer)
        assertEquals(stopKeys, a.snapshotAccount().restoredStop.map { it.key }, "the copy is still stopped")
        assertEquals(emptyList(), a.lines())
        val drawn = a.window()
        assertTrue(serverEndText(a.api.snapshot).shown() in drawn, drawn.toString())
        assertTrue(holdsNoneOfThem(drawn), drawn.toString())
    }

    /** A damaged pin with the stop: the card's words and its "Forget this server" (as today), and no lines. */
    @Test
    fun aDamagedPinWithTheStopSaysTheCardAndNotTheLines() {
        val a = unlocked()
        a.stop()
        a.api.script.pinRecordDamaged(null)
        a.m.onSnapshot(a.api.snapshot)
        assertIs<InstanceCardState.Damaged>(assertNotNull(a.api.snapshot.instance).card)
        assertEquals(stopKeys, a.snapshotAccount().restoredStop.map { it.key }, "the copy is still stopped")
        assertEquals(emptyList(), a.lines())
        val drawn = a.window()
        assertTrue(UiText.of(CopyKey.FORGET_THIS_SERVER).shown() in drawn, drawn.toString())
        assertTrue(holdsNoneOfThem(drawn), drawn.toString())
    }

    // ---- the backup beside the fork card ----

    private fun At.forkTheCard() {
        api.script.cardForked()
        api.script.changed()
        m.onSnapshot(api.snapshot)
        assertTrue(forked(api.snapshot))
    }

    private val backupLabel = UiText.ph(Placeholder.EXPORT_BACKUP).shown()

    /** The fork keeps the backup only over a stopped copy whose vault is open, and not where the server ended the session. */
    @Test
    fun theForkKeepsTheBackupOnlyOverAnOpenStoppedCopy() {
        val plain = unlocked()
        plain.forkTheCard()
        assertFalse(forkKeepsTheBackup(plain.api.snapshot, plain.snapshotAccount(), open = true), "a fork without the stop: as before")
        val notForked = unlocked()
        notForked.stop()
        assertFalse(forked(notForked.api.snapshot))
        assertFalse(forkKeepsTheBackup(notForked.api.snapshot, notForked.snapshotAccount(), open = true), "no fork: Settings keeps the backup")
        val a = unlocked()
        a.stop()
        a.forkTheCard()
        assertTrue(forkKeepsTheBackup(a.api.snapshot, a.snapshotAccount(), open = true), "a fork with the stop, the vault open")
        assertFalse(forkKeepsTheBackup(a.api.snapshot, a.snapshotAccount(), open = false), "the vault not open: no backup can be made")
    }

    /** A fork without the stop draws as before: no backup beside the card. A fork with the stop draws it, and it opens the panel. */
    @Test
    fun aForkDrawsTheBackupBesideItsCardOnlyWithTheStop() {
        val plain = unlocked()
        plain.forkTheCard()
        val before = plain.window()
        assertTrue(UiText.of(CopyKey.CARD_FORK).shown() in before, before.toString())
        assertFalse(backupLabel in before, before.toString())

        val a = unlocked()
        a.stop()
        a.forkTheCard()
        val d = RestoreTestKit.Drawn { TrustApp(a.m, null, "log") }
        try {
            val drawn = d.lines()
            val card = drawn.indexOf(UiText.of(CopyKey.CARD_FORK).shown())
            assertTrue(card >= 0 && drawn.indexOf(backupLabel) > card, "beside the fork card, under it: $drawn")
            assertEquals(1, drawn.count { it == backupLabel }, drawn.toString())
            assertTrue(d.press(backupLabel))
        } finally {
            d.close()
        }
        a.m.onSnapshot(a.api.snapshot)
        assertEquals(ExportKind.BACKUP, assertNotNull(assertNotNull(a.m.content.value).state.exporting).kind)
        assertTrue(forked(a.api.snapshot))
    }

    /** A session the server ended, with the stop: its own question offers the backup, so no second button is drawn. */
    @Test
    fun anEndedSessionWithTheStopGetsNoSecondBackupButton() {
        val a = unlocked()
        a.stop()
        a.api.script.sessionEndedByServer()
        a.m.onSnapshot(a.api.snapshot)
        a.m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        a.m.onSnapshot(a.api.snapshot)
        assertTrue(forked(a.api.snapshot))
        assertTrue(a.snapshotAccount().signedOutByServer)
        assertEquals(stopKeys, a.snapshotAccount().restoredStop.map { it.key })
        assertFalse(forkKeepsTheBackup(a.api.snapshot, a.snapshotAccount(), open = true))
        val drawn = a.window()
        assertTrue(serverEndText(a.api.snapshot).shown() in drawn, drawn.toString())
        assertFalse(backupLabel in drawn, drawn.toString())
    }

    /** The lock screen under a fork with the stop, as before: the fork card, no "Sign out" (design point 7) and no backup. */
    @Test
    fun theLockScreenUnderAForkWithTheStopIsAsBefore() {
        val a = unlocked()
        a.stop()
        a.forkTheCard()
        a.m.lockNow()
        a.m.onSnapshot(a.api.snapshot)
        assertEquals(AppPhase.LOCKED, a.api.snapshot.phase)
        val drawn = a.window()
        assertTrue(UiText.of(CopyKey.CARD_FORK).shown() in drawn, drawn.toString())
        assertFalse(UiText.ph(Placeholder.SIGN_OUT).shown() in drawn, drawn.toString())
        assertFalse(backupLabel in drawn, drawn.toString())
    }

    @Test
    fun aCopyThatIsNotStoppedSaysNoLineAndTheSameSceneStoppedSaysThree() {
        val a = unlocked()
        assertEquals(emptyList(), a.snapshotAccount().restoredStop)
        assertEquals(emptyList(), a.lines())
        assertTrue(holdsNoneOfThem(a.window()))
        a.stop()
        assertEquals(stopShown, a.lines())
        assertTrue(holdsTheThreeInOrder(a.window()))
    }

    @Test
    fun theLinesStayAcrossALockAndAnUnlock() {
        val a = unlocked()
        a.stop()
        a.lockAndUnlock()
        assertEquals(stopShown, a.lines())
        assertTrue(holdsTheThreeInOrder(a.window()))
    }

    /**
     * A shared vault whose history forked (closed to changes), in a stopped copy: the lines stand, the copy's items
     * read, its backup opens and its sign-out is reached.
     */
    @Test
    fun aSharedVaultWhoseHistoryForkedInAStoppedCopyKeepsTheLinesTheItemsTheBackupAndTheSignOut() {
        val api = FakeScenes.desktopAt(FakeScene.LOCKED)
        api.script.publicInstance.accounts.values.single().addVault("Family", RoleInVault.WRITER).log = VaultLogState.FROZEN
        val sw = Switch()
        sw.api = api
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }, sw.keeping)
        m.onSnapshot(api.snapshot)
        m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        m.onSnapshot(api.snapshot)
        val a = At(api, m, sw)
        a.saved("Bank")
        a.stop()
        assertEquals(VaultLogState.FROZEN, a.snapshotAccount().vaults.single { it.name == "Family" }.log)
        assertEquals(stopShown, a.lines())
        assertTrue(holdsTheThreeInOrder(a.window()))
        val c = assertNotNull(m.content.value)
        val bank = assertNotNull(c.state.items.firstOrNull { it.name == "Bank" })
        assertNotNull(c.itemDetail(bank.itemId))
        assertEquals(ActionResult.Ok, runBlocking { c.openExport(ExportKind.BACKUP) })
        c.closeExport()
        assertFalse(forked(api.snapshot), "Settings and its sign-out are offered")
        assertNotNull(api.signOutCheck())
    }

    @Test
    fun afterASignOutAndASignInAgainNoLine() {
        val a = unlocked()
        val me = a.account()
        a.stop()
        assertEquals(stopShown, a.lines())
        a.m.signOut(assertNotNull(a.api.signOutCheck()))
        assertEquals(AppPhase.ENTRY, a.api.snapshot.phase)
        a.api.script.signedInAs(me)
        a.m.onSnapshot(a.api.snapshot)
        assertEquals(AppPhase.UNLOCKED, a.api.snapshot.phase)
        assertEquals(emptyList(), a.snapshotAccount().restoredStop)
        assertEquals(emptyList(), a.lines())
        assertTrue(holdsNoneOfThem(a.window()))
    }

    /** What is so: on a stopped copy Settings, its backup, its sign-out and its quiet "Forget this server" are offered, and the lock screen offers "Sign out". */
    @Test
    fun aStoppedCopyKeepsSettingsItsBackupItsSignOutAndTheLockScreensSignOut() {
        val a = unlocked()
        a.stop()
        val s = a.api.snapshot
        // Settings (with "Vault backup" and "Sign out") is a page of its own wherever no fork holds ([SignedInPages]).
        assertFalse(forked(s))
        val card = assertNotNull(s.instance).card
        // The server's section offers its quiet "Forget this server" for any card but a fork or a damaged pin.
        assertTrue(card !is InstanceCardState.Stopped && card !is InstanceCardState.Damaged)
        assertNotNull(a.m.content.value, "the backup card draws over the open content")
        a.m.lockNow()
        a.m.onSnapshot(a.api.snapshot)
        assertEquals(AppPhase.LOCKED, a.api.snapshot.phase)
        assertTrue(UiText.ph(Placeholder.SIGN_OUT).shown() in a.window(), "the lock screen offers Sign out")
    }

    /** "Keep me signed in" turned on, from Settings' tick. */
    private fun At.keepOn() {
        m.setKeepSignIn(true)
        assertTrue(sw.on)
        sw.sets.clear()
    }

    // ---- "Keep me signed in" turned off ----

    /** On a stopped computer the shared code hands its question, and the switch asks it first: it stays on. */
    @Test
    fun keepMeSignedInTurnedOffOnAStoppedComputer() {
        val a = unlocked()
        a.keepOn()
        a.stop()
        val handed = assertNotNull(a.api.keepOffCheck(), "the shared code hands its question")
        a.m.setKeepSignIn(false)
        assertSame(handed, a.m.keepOffAsked.value)
        assertTrue(a.sw.on, "not off yet")
        assertEquals(emptyList(), a.sw.sets)
        assertEquals(stopKeys, a.snapshotAccount().restoredStop.map { it.key }, "the stop holds")
    }

    /** A copy that is not stopped: the same steps turn the switch off at once. */
    private fun At.offAtOnce() {
        keepOn()
        assertNull(api.keepOffCheck())
        m.setKeepSignIn(false)
        assertFalse(sw.on, "off at once")
        assertEquals(listOf(false), sw.sets)
        assertNull(m.keepOffAsked.value, "nothing asked")
    }

    @Test
    fun keepMeSignedInTurnedOffOnAStoppedComputerAsksAboutTheBackupFileFirst() {
        unlocked().offAtOnce()
        val a = unlocked()
        a.keepOn()
        a.stop()
        a.m.setKeepSignIn(false)
        val asked = assertNotNull(a.m.keepOffAsked.value, "the question is up")
        assertEquals(CopyKey.RESTORED_KEEP_OFF_OPEN, asked.line.key)
        assertTrue(a.sw.on)
        assertEquals(emptyList(), a.sw.sets, "the switch was not set")
        assertTrue(a.m.keepSignIn.value)
    }

    /** At a stopped question: up, with the switch on. */
    private fun At.asked(): io.silencelen.andvari.core.app.KeepOffCheck {
        keepOn()
        stop()
        m.setKeepSignIn(false)
        return assertNotNull(m.keepOffAsked.value)
    }

    @Test
    fun turnItOffSwitchesOffOnceAndEndsTheStop() {
        val a = unlocked()
        a.asked()
        a.m.keepOffConfirmed()
        a.m.onSnapshot(a.api.snapshot)
        assertNull(a.m.keepOffAsked.value)
        assertEquals(listOf(false), a.sw.sets, "set(false, null) once")
        assertFalse(a.sw.on)
        assertFalse(a.m.keepSignIn.value)
        // The stand-in plays what the computer's switch-off does through the shared code: the stop is over.
        assertEquals(emptyList(), a.snapshotAccount().restoredStop)
        assertNull(a.api.keepOffCheck())
        assertEquals(AppPhase.UNLOCKED, a.api.snapshot.phase, "the vault goes on from memory")
        assertFalse(assertNotNull(a.m.content.value).state.serverStopped)
    }

    @Test
    fun theWayOutChangesNothing() {
        val a = unlocked()
        a.asked()
        a.m.keepOffStay()
        assertNull(a.m.keepOffAsked.value)
        assertTrue(a.sw.on)
        assertEquals(emptyList(), a.sw.sets)
        assertEquals(stopKeys, a.snapshotAccount().restoredStop.map { it.key })
    }

    @Test
    fun theBackupButtonOpensThePanelAndTheSwitchStaysOn() {
        val a = unlocked()
        a.asked()
        a.m.keepOffBackup()
        assertNull(a.m.keepOffAsked.value)
        assertEquals(ExportKind.BACKUP, assertNotNull(assertNotNull(a.m.content.value).state.exporting).kind)
        assertTrue(a.sw.on)
        assertEquals(emptyList(), a.sw.sets)
    }

    /** The shared code's question read as the switch reads it, counted. */
    private class Counted(val fake: FakeDesktopAppApi) : io.silencelen.andvari.core.app.DesktopAppApi by fake {
        var reads = 0

        override fun keepOffCheck(): io.silencelen.andvari.core.app.KeepOffCheck? = fake.keepOffCheck().also { reads++ }
    }

    @Test
    fun aSecondClickWhileTheQuestionIsUpRaisesNoSecondQuestion() {
        val fake = FakeScenes.desktopAt(FakeScene.LOCKED)
        val api = Counted(fake)
        val sw = Switch()
        sw.api = fake
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }, sw.keeping)
        m.onSnapshot(api.snapshot)
        m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        m.onSnapshot(api.snapshot)
        m.setKeepSignIn(true)
        fake.script.jumpStopsTheCopy()
        m.onSnapshot(api.snapshot)
        val before = api.reads
        m.setKeepSignIn(false)
        val first = assertNotNull(m.keepOffAsked.value)
        assertEquals(before + 1, api.reads, "the first click reads the shared code's question")
        m.setKeepSignIn(false)
        assertSame(first, m.keepOffAsked.value, "one question, the same object")
        assertEquals(before + 1, api.reads, "the second click raises none")
        assertTrue(sw.on)
    }

    /** The policy's owed removal on a stopped computer: its branch comes first and asks nothing. */
    @Test
    fun aPolicyRemovalOwedComesFirstAndNoQuestion() {
        val sw = Switch(on = true)
        val api = FakeScenes.desktopAt(FakeScene.LOCKED)
        api.script.publicInstance.offlineCacheAllowed = false
        api.script.policyForbidsCopy()
        sw.api = api
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }, sw.keeping)
        m.onSnapshot(api.snapshot)
        m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        m.onSnapshot(api.snapshot)
        val a = At(api, m, sw)
        assertTrue(m.keepForbidden() && m.policyRemovalOwed())
        assertTrue(sw.on, "the switch waits for the removal")
        a.stop()
        assertNotNull(api.keepOffCheck(), "a question could be asked")
        m.setKeepSignIn(false)
        assertNull(m.keepOffAsked.value, "no question")
        assertNotNull(m.saidOn(api.snapshot), "the removal's line is said")
        assertTrue(sw.on)
        assertEquals(emptyList(), sw.sets)
    }

    /** A removal owed after the question went up still comes first at "Turn it off": nothing is switched off. */
    @Test
    fun aPolicyRemovalOwedMeanwhileStillComesFirstAtTheAnswer() {
        val a = unlocked()
        a.asked()
        a.api.script.publicInstance.offlineCacheAllowed = false
        a.api.script.policyForbidsCopy()
        a.m.syncNow()
        a.m.onSnapshot(a.api.snapshot)
        assertTrue(a.m.keepForbidden() && a.m.policyRemovalOwed(), "owed meanwhile")
        assertNotNull(a.m.keepOffAsked.value, "the question is still up")
        a.m.keepOffConfirmed()
        assertNull(a.m.keepOffAsked.value)
        assertTrue(a.sw.on, "the removal comes first")
        assertEquals(emptyList(), a.sw.sets)
        assertNotNull(a.m.saidOn(a.api.snapshot))
    }

    @Test
    fun notKeepingWithoutAKeyStoreOnAStoppedComputerAsksTheQuestion() {
        val a = unlocked()
        a.keepOn()
        a.stop()
        a.m.answerNoKeyStore(false)
        assertNotNull(a.m.keepOffAsked.value)
        assertTrue(a.sw.on)
        assertEquals(emptyList(), a.sw.sets)
    }

    @Test
    fun aLockWhileTheQuestionIsUpKeepsItAndTheSwitchStaysOn() {
        val a = unlocked()
        val asked = a.asked()
        a.m.lockNow()
        a.m.onSnapshot(a.api.snapshot)
        assertEquals(AppPhase.LOCKED, a.api.snapshot.phase)
        val now = assertNotNull(a.m.keepOffAsked.value, "the shared code still hands it while locked")
        assertTrue(now.locked, "its content is read again: the locked question")
        assertEquals(CopyKey.RESTORED_KEEP_OFF_LOCKED, now.line.key)
        assertTrue(a.sw.on)
        assertEquals(emptyList(), a.sw.sets)
    }

    // ---- "Turn it off" through the shared code's answer ----

    /**
     * The fake, with each answer to the question before "Keep me signed in" goes off recorded; [answer] stands in for the
     * shared code's (null: the fake's own), and [fails] makes the call throw.
     */
    private class Answered(val fake: FakeDesktopAppApi) : io.silencelen.andvari.core.app.DesktopAppApi by fake {
        val answered = ArrayList<io.silencelen.andvari.core.app.KeepOffCheck>()
        var answer: io.silencelen.andvari.core.app.PlainResult? = null
        var fails = false

        override suspend fun keepOffConfirmed(check: io.silencelen.andvari.core.app.KeepOffCheck): io.silencelen.andvari.core.app.PlainResult {
            answered += check
            if (fails) throw IllegalStateException("the call failed")
            return answer ?: fake.keepOffConfirmed(check)
        }
    }

    private class Through(val api: Answered, val m: TrustModel, val sw: Switch)

    /** Unlocked over [Answered], "Keep me signed in" on, the copy stopped, and the question up. */
    private fun askedThrough(): Pair<Through, io.silencelen.andvari.core.app.KeepOffCheck> {
        val fake = FakeScenes.desktopAt(FakeScene.LOCKED)
        val api = Answered(fake)
        val sw = Switch()
        sw.api = fake
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }, sw.keeping)
        m.onSnapshot(api.snapshot)
        m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        m.onSnapshot(api.snapshot)
        m.setKeepSignIn(true)
        sw.sets.clear()
        fake.script.jumpStopsTheCopy()
        m.onSnapshot(api.snapshot)
        m.setKeepSignIn(false)
        return Through(api, m, sw) to assertNotNull(m.keepOffAsked.value)
    }

    private fun saidPlaceholder(m: TrustModel): Placeholder? = (m.said.value?.text as? UiText.Ph)?.placeholder

    /** "Turn it off", open: the shared code's answer is asked once, for the question on show; then the switch goes off once. */
    @Test
    fun turnItOffAsksTheSharedCodesAnswerForTheQuestionOnShowThenSwitchesOffOnce() {
        val (t, asked) = askedThrough()
        assertEquals(emptyList(), t.api.answered, "nothing answered before the click")
        t.m.keepOffConfirmed()
        t.m.onSnapshot(t.api.snapshot)
        assertEquals(listOf(asked), t.api.answered, "answered once, with the question on show")
        assertEquals(listOf(false), t.sw.sets, "then set(false, null) once")
        assertEquals(emptyList(), assertNotNull(t.api.snapshot.account).restoredStop, "the stop is over")
        assertNull(t.m.keepOffAsked.value)
        assertNull(t.m.keepOffConfirmed(), "a second click: nothing on show, nothing asked")
        assertEquals(1, t.api.answered.size)
    }

    /** "Turn it off" on the lock screen: the same, and the next unlock is not stopped. */
    @Test
    fun lockedTurnItOffEndsTheStopAndTheNextUnlockIsNotStopped() {
        val (t, asked) = askedThrough()
        t.m.lockNow()
        t.m.onSnapshot(t.api.snapshot)
        assertEquals(AppPhase.LOCKED, t.api.snapshot.phase)
        val now = assertNotNull(t.m.keepOffAsked.value, "the question stays over the lock")
        assertTrue(now.locked, "its content is read again: the locked question")
        assertEquals(CopyKey.RESTORED_KEEP_OFF_LOCKED, now.line.key)
        t.m.keepOffConfirmed()
        t.m.onSnapshot(t.api.snapshot)
        assertEquals(listOf(now), t.api.answered)
        assertEquals(listOf(false), t.sw.sets)
        assertFalse(t.sw.on)
        assertNull(t.m.keepOffAsked.value)
        t.m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        t.m.onSnapshot(t.api.snapshot)
        assertEquals(AppPhase.UNLOCKED, t.api.snapshot.phase)
        assertEquals(emptyList(), assertNotNull(t.api.snapshot.account).restoredStop, "the next unlock is not stopped")
    }

    /** A question the shared code no longer hands: nothing is switched, and the question is read and asked again. */
    @Test
    fun aStaleAnswerSwitchesNothingAndAsksAgain() {
        val (t, _) = askedThrough()
        t.api.answer = io.silencelen.andvari.core.app.PlainResult.STALE
        t.m.keepOffConfirmed()
        assertEquals(1, t.api.answered.size)
        assertEquals(emptyList(), t.sw.sets, "nothing switched")
        assertTrue(t.sw.on)
        assertNotNull(t.m.keepOffAsked.value, "asked again: the shared code still hands a question")
    }

    /** The copy could not be deleted: nothing is switched, and the fault is said. */
    @Test
    fun aFailedAnswerSwitchesNothingAndSaysTheFault() {
        val (t, _) = askedThrough()
        t.api.answer = io.silencelen.andvari.core.app.PlainResult.FAILED
        assertNotEquals(Placeholder.SOMETHING_WENT_WRONG, saidPlaceholder(t.m))
        t.m.keepOffConfirmed()
        assertEquals(1, t.api.answered.size)
        assertEquals(emptyList(), t.sw.sets, "the switch-off only on done")
        assertTrue(t.sw.on)
        assertEquals(Placeholder.SOMETHING_WENT_WRONG, saidPlaceholder(t.m))
        assertNull(t.m.keepOffAsked.value)
    }

    /** The call threw: nothing is switched, and the fault is said. */
    @Test
    fun aThrowingAnswerSwitchesNothingAndSaysTheFault() {
        val (t, _) = askedThrough()
        t.api.fails = true
        t.m.keepOffConfirmed()
        assertEquals(1, t.api.answered.size)
        assertEquals(emptyList(), t.sw.sets)
        assertTrue(t.sw.on)
        assertEquals(Placeholder.SOMETHING_WENT_WRONG, saidPlaceholder(t.m))
    }

    /** The way out and the way to the backup screen ask the shared code for no answer and switch nothing. */
    @Test
    fun theWayOutAndTheBackupAskNoAnswer() {
        val (t, _) = askedThrough()
        t.m.keepOffStay()
        assertNull(t.m.keepOffAsked.value)
        t.m.setKeepSignIn(false)
        assertNotNull(t.m.keepOffAsked.value, "asked again")
        t.m.keepOffBackup()
        assertEquals(ExportKind.BACKUP, assertNotNull(assertNotNull(t.m.content.value).state.exporting).kind)
        assertEquals(emptyList(), t.api.answered, "no answer asked")
        assertEquals(emptyList(), t.sw.sets)
        assertTrue(t.sw.on)
    }

    /** A policy's removal owed after the question went up: at "Turn it off" its line, and no answer is asked of the shared code. */
    @Test
    fun aPolicyRemovalOwedMeanwhileAsksNoAnswer() {
        val (t, _) = askedThrough()
        t.api.fake.script.publicInstance.offlineCacheAllowed = false
        t.api.fake.script.policyForbidsCopy()
        t.m.syncNow()
        t.m.onSnapshot(t.api.snapshot)
        assertTrue(t.m.keepForbidden() && t.m.policyRemovalOwed(), "owed meanwhile")
        assertNotNull(t.m.keepOffAsked.value, "the question is still up")
        t.m.keepOffConfirmed()
        assertEquals(emptyList(), t.api.answered, "no answer asked")
        assertEquals(emptyList(), t.sw.sets)
        assertNotNull(t.m.saidOn(t.api.snapshot), "the removal's line is said")
    }

    /** On the lock screen the question is drawn with its line, no way to the backup, and its buttons, the way out first. */
    @Test
    fun lockedTheQuestionIsDrawnWithItsLineNoBackupAndItsButtons() {
        val a = unlocked()
        a.asked()
        a.m.lockNow()
        a.m.onSnapshot(a.api.snapshot)
        assertEquals(AppPhase.LOCKED, a.api.snapshot.phase)
        val drawn = a.window()
        val at = drawn.indexOf(UiText.of(CopyKey.RESTORED_KEEP_OFF_LOCKED).shown())
        assertTrue(at >= 0, drawn.toString())
        assertFalse(UiText.ph(Placeholder.EXPORT_BACKUP).shown() in drawn, "no backup while locked: $drawn")
        for (button in listOf(UiText.of(CopyKey.CANCEL).shown(), UiText.of(CopyKey.KEEP_OPERATOR_TURN_OFF).shown())) {
            assertTrue(drawn.indexOf(button) > at, "$button: $drawn")
        }
    }

    @Test
    fun theQuestionIsDrawnWithItsLineTheBackupAndItsButtonsWayOutFirst() {
        val a = unlocked()
        a.asked()
        val drawn = a.window()
        val line = UiText.of(CopyKey.RESTORED_KEEP_OFF_OPEN).shown()
        val backup = UiText.ph(Placeholder.EXPORT_BACKUP).shown()
        val at = drawn.indexOf(line)
        assertTrue(at >= 0, drawn.toString())
        assertEquals(backup, drawn[at + 1], drawn.toString())
        // Its buttons below its text (the window behind the question is drawn too, so other texts sit between); they share
        // one row, whose order (the way out first) is the row's own.
        for (button in listOf(UiText.of(CopyKey.CANCEL).shown(), UiText.of(CopyKey.KEEP_OPERATOR_TURN_OFF).shown())) {
            assertTrue(drawn.indexOf(button) > at + 1, "$button: $drawn")
        }
        val src = java.io.File("src/main/kotlin/io/silencelen/andvari/desktop/trust/TrustApp.kt").readText().substringAfter("private fun KeepOffQuestion(").substringBefore("\n}\n")
        assertTrue(src.contains("ConfirmationButtons(UiText.of(CopyKey.CANCEL), { model.keepOffStay() }, null, s, UiText.of(CopyKey.KEEP_OPERATOR_TURN_OFF)) { model.keepOffConfirmed() }"), src)
    }
}
