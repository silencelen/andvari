package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CompletableDeferred
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The person's ends (a sign-out or the switch, the account's deletion, a forgetting, the removal of the operator's
 * account held here) as the whole model runs them: one at a time whichever screen asks, and none left unable to run
 * again by a fault at the tap.
 */
class IphoneEndsTest {
    /** As [Ends], with one read of the snapshot (the [failAt]th after [reads] was set to 0) that throws: the engine's fault. */
    private class OneFaultyRead(val inner: Ends) : AppApi by inner {
        var reads = 0
        var failAt = 0
        override val snapshot: AppSnapshot
            get() {
                reads++
                if (failAt > 0 && reads == failAt) throw IllegalStateException("the snapshot cannot be read once")
                return inner.snapshot
            }
    }

    /**
     * Attack: the mark of an end under way belongs to one confirmation, so a second confirmation (another screen's, or
     * the same screen's made again) runs a second end while the first is still under way. No second end starts while
     * one is under way, whichever confirmation asks; once the first is answered, an end can be asked again (the bed).
     */
    @Test
    fun aSecondConfirmationWhileAnEndIsUnderWayRunsNoSecondEnd() {
        val crashes = Crashes()
        val api = Ends(fake(FakeScene.VAULTS))
        val m = model(api, crashes)
        val first = m.signOutAsk().also { it.open() }
        api.hold = CompletableDeferred()
        first.confirm()
        assertEquals(1, api.count("signOut"), "the bed: the first end is under way")
        val second = m.signOutAsk().also { it.open() }
        second.confirm()
        second.confirm()
        assertEquals(1, api.count("signOut"), "a second confirmation runs no second end")
        api.release()
        crashes.none()

        // A deletion under way: no sign-out starts beside it, from a confirmation opened before it or after it, and the one
        // opened before stays as it was (nothing closed it, nothing was sent).
        val d = Ends(fake(FakeScene.DELETION))
        val dm = model(d, crashes)
        val screen = assertNotNull(d.snapshot.account?.deletion)
        val before = dm.signOutAsk().also { it.open() }
        assertEquals(SignOutStep.FIRST, before.step, "the bed: the confirmation opens")
        d.hold = CompletableDeferred()
        dm.deleteAccount(screen, FakeScenes.EMAIL, FakeScenes.PASSWORD, null)
        assertEquals(1, d.count("delete"), "the bed: the deletion is under way")
        before.confirm()
        assertEquals(SignOutStep.FIRST, before.step, "a confirmation of before does nothing while the deletion runs")
        val beside = dm.signOutAsk().also { it.open() }
        assertEquals(SignOutStep.CLOSED, beside.step, "no confirmation opens while an end is under way")
        beside.confirm()
        beside.confirm()
        assertEquals(0, d.count("signOut"), "no sign-out beside the deletion under way")
        d.release()
        crashes.none()

        // Once the end is answered, another can run (the bed of the first part).
        val again = Ends(fake(FakeScene.VAULTS))
        val am = model(again, crashes)
        val one = am.signOutAsk().also { it.open() }
        again.hold = CompletableDeferred()
        again.throwNext = IllegalStateException("the sign-out failed")
        one.confirm()
        again.hold = null
        val two = am.signOutAsk().also { it.open() }
        two.confirm()
        assertEquals(2, again.count("signOut"), "the bed: after the first end's answer, the next one runs")
        crashes.none()
    }

    /**
     * Attack: the Settings sign-out is under way, a lock lands, and the lock screen's own confirmation, answered in its
     * two steps, signs out a second time beside the first. Nothing more is sent while the first end runs.
     */
    @Test
    fun theLockScreensSignOutWhileTheSettingsOneIsUnderWaySendsNothing() {
        val crashes = Crashes()
        val api = Ends(fake(FakeScene.VAULTS))
        val m = model(api, crashes)
        val settings = m.signOutAsk().also { it.open() }
        api.hold = CompletableDeferred()
        settings.confirm()
        assertEquals(1, api.count("signOut"), "the bed: the Settings sign-out is under way")
        m.act { lock() }
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.LOCKED, api.snapshot.phase)
        val lockScreen = m.signOutAsk().also { it.open() }
        assertEquals(SignOutStep.CLOSED, lockScreen.step, "the lock screen's confirmation does not open meanwhile")
        lockScreen.confirm()
        lockScreen.confirm()
        assertEquals(1, api.count("signOut"), "the lock screen's sign-out runs nothing while the first is under way")
        api.release()
        crashes.none()
    }

    /**
     * Attack: one read of the snapshot throws at the person's tap, before the end is launched: the fault leaves the
     * model's public call (on the iPhone, the app ends), and the end's mark, set before the launch, is never cleared, so
     * the deletion, the forgetting, the removal or the sign-out can never run again. At every read from the tap on,
     * nothing escapes, and the next tap runs the end. The bed: with no fault, the first tap runs it.
     */
    @Test
    fun aFaultAtTheTapLeavesNoEndBlockedAndNothingEscapes() {
        class End(val name: String, val scene: FakeScene, val counted: String, val setup: (OneFaultyRead, IphoneTrustModel) -> (() -> Unit))
        val ends = listOf(
            End("the deletion", FakeScene.DELETION, "delete") { a, m ->
                val screen = assertNotNull(a.inner.snapshot.account?.deletion)
                ({ m.deleteAccount(screen, FakeScenes.EMAIL, FakeScenes.PASSWORD, null) })
            },
            End("the forgetting", FakeScene.DELETION_OUTCOME_UNKNOWN, "forgetUnknown") { _, m ->
                ({
                    m.askToForgetUnknownDeletion()
                    m.forgetUnknownDeletion()
                })
            },
            End("the removal", FakeScene.VAULTS, "removeHeld") { a, m ->
                a.inner.fake.script.handoverMadeThisAccountTheOperator()
                m.onSnapshot(a.inner.snapshot)
                ({
                    m.askRemoveHeldOperator()
                    m.removeHeldOperator()
                })
            },
            End("the sign-out, one confirmation", FakeScene.VAULTS, "signOut") { _, m ->
                val ask = m.signOutAsk()
                ({
                    ask.open()
                    ask.confirm()
                })
            },
        )
        val stuck = ArrayList<String>()
        val escaped = ArrayList<String>()
        for (e in ends) {
            val clean = OneFaultyRead(Ends(fake(e.scene)))
            val cm = model(clean)
            e.setup(clean, cm)()
            assertEquals(1, clean.inner.count(e.counted), "the bed: ${e.name} runs at the first tap")
            for (n in 1..8) {
                val a = OneFaultyRead(Ends(fake(e.scene)))
                val m = model(a)
                val tap = e.setup(a, m)
                a.reads = 0
                a.failAt = n
                runCatching { tap() }.exceptionOrNull()?.let { escaped += "${e.name} at read $n: ${it::class.simpleName}" }
                a.failAt = 0
                if (a.inner.count(e.counted) == 0) {
                    runCatching { tap() }.exceptionOrNull()?.let { escaped += "${e.name} at read $n, again: ${it::class.simpleName}" }
                    if (a.inner.count(e.counted) == 0) stuck += "${e.name} at read $n"
                }
            }
        }
        assertTrue(stuck.isEmpty() && escaped.isEmpty(), "blocked: $stuck; escaped: $escaped")
    }

    /**
     * Attack: "try sending them first" is under way when a lock closes the confirmation, and its answer then shows the
     * confirmation again over the lock screen, at its first step. The ask stays closed. The bed: answered while the ask
     * is open, the first step is shown again with the new check.
     */
    @Test
    fun aSendFirstAnsweredAfterTheAskClosedLeavesItClosed() {
        val crashes = Crashes()
        val api = Ends(fake(FakeScene.VAULTS))
        val m = model(api, crashes)
        api.fake.offlineSave("Bank")
        val open = m.signOutAsk().also { it.open() }
        open.sendFirst()
        assertEquals(1, api.count("sendFirst"))
        assertEquals(SignOutStep.FIRST, open.step, "the bed: answered while open, the first step again")

        val (api2, m2) = Ends(fake(FakeScene.VAULTS)).let { it to model(it, crashes) }
        api2.fake.offlineSave("Bank")
        val ask = m2.signOutAsk().also { it.open() }
        api2.hold = CompletableDeferred()
        ask.sendFirst()
        assertEquals(1, api2.count("sendFirst"), "the bed: the send is under way")
        m2.act { lock() }
        assertEquals(SignOutStep.CLOSED, ask.step, "the lock closed it")
        api2.release()
        assertEquals(SignOutStep.CLOSED, ask.step, "the send's answer does not show it again")
        crashes.none()
    }

    /**
     * Attack: "try sending them first" throws, and its mark of a send under way stays set, so the person can never try
     * again. The mark goes, and the next tap sends again.
     */
    @Test
    fun aSendFirstThatThrowsCanBeTriedAgain() {
        val crashes = Crashes()
        val api = Ends(fake(FakeScene.VAULTS))
        val m = model(api, crashes)
        api.fake.offlineSave("Bank")
        val ask = m.signOutAsk().also { it.open() }
        api.throwNext = IllegalStateException("the send failed")
        ask.sendFirst()
        assertEquals(1, api.count("sendFirst"))
        assertEquals(false, ask.state.value.sending, "no send left under way")
        ask.sendFirst()
        assertEquals(2, api.count("sendFirst"), "the next tap sends again")
        crashes.none()
    }

    /**
     * Attack: the removal of the operator's account held here is under way, and the person asks for it again and
     * confirms: a second removal runs beside the first. It runs once.
     */
    @Test
    fun theHeldAccountsRemovalUnderWayRunsOnce() {
        val crashes = Crashes()
        val api = Ends(fake(FakeScene.VAULTS))
        val m = model(api, crashes)
        api.fake.script.handoverMadeThisAccountTheOperator()
        m.onSnapshot(api.snapshot)
        m.askRemoveHeldOperator()
        api.hold = CompletableDeferred()
        m.removeHeldOperator()
        assertEquals(1, api.count("removeHeld"), "the bed: the removal is under way")
        m.askRemoveHeldOperator()
        m.removeHeldOperator()
        api.release()
        assertEquals(1, api.count("removeHeld"), "the removal runs once")
        crashes.none()
    }

    /**
     * Attack: "try sending them first" is tapped while the snapshot cannot be read: nothing is launched, but the mark of
     * a send under way stays, and the confirmation waits for a send that never runs. No send is left under way.
     */
    @Test
    fun aFaultAtTheTapOfSendingFirstLeavesNoSendUnderWay() {
        val s =OneFaultyRead(Ends(fake(FakeScene.VAULTS)))
        val sm = model(s)
        s.inner.fake.offlineSave("Bank")
        val ask = sm.signOutAsk().also { it.open() }
        assertNotNull(ask.check?.sendFirstLabel, "the bed: sending first is offered")
        s.reads = 0
        s.failAt = 1
        ask.sendFirst()
        s.failAt = 0
        assertEquals(false, ask.state.value.sending, "no send left under way after a fault at the tap")
    }

    /**
     * Attack: the snapshot cannot be read when the app says one of the model's lines, or hands it a tapped link, and
     * the fault leaves the model's call. Each is said above the screen, nothing escapes, and the link is kept for the
     * next chance (the bed: with the snapshot readable, the line is said and the link opened).
     */
    @Test
    fun aFaultReadingTheSnapshotWhenALineIsSaidOrALinkTappedNeverEscapes() {
        val crashes = Crashes()
        val inner = Ends(fake(FakeScene.VAULTS))
        val api = OneFaultyRead(inner)
        val m = model(api, crashes)
        val link = "$JOIN_BASE/l#invite"
        api.reads = 0
        api.failAt = 1
        val said = runCatching { m.say(ModelLine.WENT_WRONG) }.exceptionOrNull()
        api.reads = 0
        api.failAt = 1
        val opened = runCatching { m.openLink(link) }.exceptionOrNull()
        api.failAt = 0
        assertEquals(listOf<String?>(null, null), listOf(said, opened).map { it?.let { t -> t::class.simpleName } }, "nothing escapes")
        assertEquals(ModelLine.WENT_WRONG, m.wentWrong.value?.line, "said above the screen")
        assertEquals(link, m.heldLink, "the link is kept for the next chance")
        m.say(ModelLine.WENT_WRONG)
        assertEquals(ModelLine.WENT_WRONG, ownSaid(api, m), "the bed: the line is said in place")
        crashes.none()
    }

    /**
     * Attack: the person taps the account's deletion while the snapshot cannot be read, so nothing is launched, but the
     * model keeps its mark of the person's own end. When the server later ends the session, the first screen says the
     * person ended it, and the person is told a lie about who closed their account's session. A deletion never launched
     * leaves no end of the person's: the server's end is said as the server's.
     */
    @Test
    fun aDeletionNeverLaunchedLeavesTheServersLaterEndSaidAsTheServers() {
        val crashes = Crashes()
        val fake = fake(FakeScene.DELETION)
        val api = OneFaultyRead(Ends(fake))
        val m = model(api, crashes)
        val screen = assertNotNull(fake.snapshot.account?.deletion)
        api.reads = 0
        api.failAt = 1
        m.deleteAccount(screen, FakeScenes.EMAIL, FakeScenes.PASSWORD, null)
        api.failAt = 0
        assertEquals(AppPhase.UNLOCKED, fake.snapshot.phase, "the bed: nothing was launched, the vault is open")
        fake.script.sessionEndedByServer()
        fake.signInAgain(assertNotNull(fake.snapshot.locked))
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.ENTRY, fake.snapshot.phase)
        assertEquals(ModelLine.SESSION_ENDED_OVERTOOK, m.overtookWords(api.snapshot), "the server's end, not the person's: a deletion never launched leaves no end of theirs")
        crashes.none()
    }
}
