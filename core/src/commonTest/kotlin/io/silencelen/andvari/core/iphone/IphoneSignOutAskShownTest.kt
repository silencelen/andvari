package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.OpenedInvite
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.SendFirstResult
import io.silencelen.andvari.core.app.SignOutCheck
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The sign-out's confirmation the model holds open, as the screens read it ([IphoneTrustModel.signOutAskShown]): it
 * follows that one ask at every step and closes with it whichever way it closes; no other ask writes it; the layer's
 * calls act on that ask only; and each change reaches the screens once, as its own part.
 */
class IphoneSignOutAskShownTest {
    /** The fake, its own copy one that cannot be opened: one check for good, and a try of the opening that fails. */
    private class Unopenable(val inner: FakeAppApi) : AppApi by inner {
        var hold: CompletableDeferred<Unit>? = null
        var tries = 0

        private val unopenable: SignOutCheck by lazy {
            val c = assertNotNull(inner.signOutCheck(), "the bed: the fake's check")
            SignOutCheck(1, false, c.origin, c.userId, unopenableCopy = true)
        }

        override fun signOutCheck(): SignOutCheck = unopenable

        override suspend fun tryOpeningAgain(check: SignOutCheck): PlainResult {
            tries++
            hold?.await()
            return PlainResult.FAILED
        }

        fun release() {
            val h = hold
            hold = null
            h?.complete(Unit)
        }
    }

    private fun bed(scene: FakeScene = FakeScene.VAULTS, clock: () -> Long = { 0L }): Pair<Ends, IphoneTrustModel> {
        val api = Ends(fake(scene))
        return api to model(api, clock = clock)
    }

    /** What the model shows is [ask]'s own state, field by field, and [ask] is open. */
    private fun assertShows(ask: SignOutAsk, m: IphoneTrustModel, label: String) {
        val own = ask.state.value
        val shown = m.signOutAskShown.value
        assertTrue(own.step != SignOutStep.CLOSED, "$label: the bed: the ask is open")
        assertEquals(own.step, shown.step, "$label: the step")
        assertSame(own.check, shown.check, "$label: the check")
        assertEquals(own.sendAnswer, shown.sendAnswer, "$label: the send's answer")
        assertEquals(own.sending, shown.sending, "$label: a send under way")
        assertEquals(own.switching, shown.switching, "$label: the switch")
        assertEquals(own.trying, shown.trying, "$label: a try under way")
    }

    private fun assertClosed(m: IphoneTrustModel, label: String) {
        val s = m.signOutAskShown.value
        assertEquals(SignOutStep.CLOSED, s.step, "$label: closed")
        assertNull(s.check, "$label: no check")
        assertNull(s.sendAnswer, "$label: no send's answer")
        assertFalse(s.sending, "$label: no send under way")
        assertFalse(s.switching, "$label: no switch")
        assertFalse(s.trying, "$label: no try under way")
    }

    /** Attack: the flow stands still, or lags, at a step of the open ask. */
    @Test
    fun theFlowFollowsTheOpenAskThroughEveryStep() {
        val (api, m) = bed()
        val a = IphoneActions(m)
        assertClosed(m, "at the start")
        a.openSignOutAsk()
        val plain = assertNotNull(m.signOutAskOpenNow, "the bed: one is open")
        assertEquals(SignOutStep.FIRST, plain.step)
        assertShows(plain, m, "opened through the layer")
        assertSame(m.signOutAskShown.value, a.signOutAskShown, "the layer reads the flow")
        plain.close()

        api.fake.offlineSave("Bank")
        val ask = m.signOutAsk().also { it.open() }
        assertShows(ask, m, "the first step")
        ask.confirm()
        assertEquals(SignOutStep.SECOND, ask.step, "the bed: the second step")
        assertShows(ask, m, "the second step")
        ask.back()
        assertShows(ask, m, "back to the first step")
        api.hold = CompletableDeferred()
        ask.sendFirst()
        assertTrue(ask.state.value.sending, "the bed: a send under way")
        assertShows(ask, m, "a send under way")
        api.release()
        assertFalse(ask.state.value.sending, "the bed: the send answered")
        assertEquals(SendFirstResult.NOT_ALL_SENT, ask.state.value.sendAnswer, "the bed: the send's answer")
        assertShows(ask, m, "after the send's answer")
        assertEquals(1, api.count("sendFirst"))
        assertEquals(0, api.count("signOut"))

        val u = Unopenable(fake(FakeScene.VAULTS))
        val um = model(u)
        val uAsk = um.signOutAsk().also { it.open() }
        assertTrue(uAsk.check?.unopenableCopy == true, "the bed: the copy cannot be opened")
        assertShows(uAsk, um, "the copy that cannot be opened")
        u.hold = CompletableDeferred()
        uAsk.tryAgain()
        assertTrue(uAsk.state.value.trying, "the bed: a try under way")
        assertShows(uAsk, um, "a try under way")
        u.release()
        assertFalse(uAsk.state.value.trying, "the bed: the try answered")
        assertShows(uAsk, um, "after the try's answer")
        assertEquals(1, u.tries)
    }

    /** Attack: a closing leaves the flow showing an ask that is gone, above all a closing the model makes from outside. */
    @Test
    fun everyClosingBringsItBackToClosed() {
        val roads: List<Pair<String, (Ends, IphoneTrustModel, SignOutAsk) -> Unit>> = listOf(
            "its own close" to { _, _, ask -> ask.close() },
            "the layer's close" to { _, m, _ -> IphoneActions(m).closeSignOutAsk() },
            "the sign-out that ran" to { api, _, ask ->
                ask.confirm()
                ask.confirm()
                assertEquals(1, api.count("signOut"), "the bed: signed out")
            },
            "the model's lock" to { _, m, _ -> m.lock() },
            "the phase left" to { api, _, _ -> api.fake.lock() },
            "the app went away" to { _, m, _ -> m.wentAway() },
            "the app went to the background" to { _, m, _ -> m.backgrounded() },
            "the server ended the session" to { api, m, _ ->
                api.fake.script.sessionEndedByServer()
                m.onSnapshot(api.snapshot)
            },
            "another opening, never drawn" to { api, _, _ ->
                api.fake.lock()
                runBlocking { api.fake.unlock(assertNotNull(api.fake.snapshot.locked), FakeScenes.PASSWORD) }
                assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
            },
            "the model ended" to { _, m, _ -> m.close() },
        )
        for ((road, close) in roads) {
            val (api, m) = bed()
            api.fake.offlineSave("Bank")
            val ask = m.signOutAsk().also { it.open() }
            assertShows(ask, m, "$road: the bed")
            close(api, m, ask)
            assertEquals(SignOutStep.CLOSED, ask.step, "$road: the bed: the ask closed")
            assertClosed(m, road)
        }

        // Another ask opens: the removal of the operator's account held on this phone.
        val (api, m) = bed()
        api.fake.script.handoverMadeThisAccountTheOperator()
        m.onSnapshot(api.snapshot)
        val ask = m.signOutAsk().also { it.open() }
        assertShows(ask, m, "another ask: the bed")
        m.askRemoveHeldOperator()
        assertTrue(m.removeHeldAsked.value, "the bed: the removal is asked")
        assertEquals(SignOutStep.CLOSED, ask.step)
        assertClosed(m, "another ask opened")
    }

    /** Attack: an ask the model does not hold open writes what the screens show. */
    @Test
    fun anAskThatIsNotTheOpenOneChangesNothing() {
        val (api, m) = bed()
        api.fake.offlineSave("Bank")
        val open = m.signOutAsk().also { it.open() }
        open.confirm()
        assertEquals(SignOutStep.SECOND, open.step, "the bed: the second step")
        val shown = m.signOutAskShown.value

        // A second ask made while one is open, and never opened.
        val other = m.signOutAsk()
        other.close()
        other.confirm()
        other.back()
        other.refresh()
        other.sendFirst()
        other.tryAgain()
        assertSame(shown, m.signOutAskShown.value, "a second ask, never opened")
        assertShows(open, m, "the open one still")

        // An ask that was closed, used again without opening.
        val next = m.signOutAsk().also { it.open() }
        assertEquals(SignOutStep.CLOSED, open.step, "the bed: the first closed as the next opened")
        assertShows(next, m, "the next one")
        val now = m.signOutAskShown.value
        open.close()
        open.back()
        open.confirm()
        open.refresh()
        open.sendFirst()
        open.tryAgain()
        assertSame(now, m.signOutAskShown.value, "a closed ask, used again")

        // A send's answer that comes after its ask closed.
        api.hold = CompletableDeferred()
        next.sendFirst()
        assertTrue(next.state.value.sending, "the bed: a send under way")
        val last = m.signOutAsk().also { it.open() }
        api.release()
        assertEquals(1, api.count("sendFirst"), "the bed: one send")
        assertShows(last, m, "the answer to a closed ask")
        assertFalse(m.signOutAskShown.value.sending, "no send shown under way")
        assertNull(m.signOutAskShown.value.sendAnswer, "no answer shown")
        assertEquals(0, api.count("signOut"))
    }

    /** Attack: a call of the layer reaches an ask that is not open, or acts otherwise than the ask's own answer. */
    @Test
    fun theLayersCallsActOnTheOpenAskOnly() {
        // None open: nothing is done, and nothing ends.
        val (api, m) = bed()
        api.fake.offlineSave("Bank")
        val a = IphoneActions(m)
        val made = m.signOutAsk()
        val closed = m.signOutAsk().also { it.open() }
        closed.close()
        repeat(2) {
            a.confirmSignOutAsk()
            a.sendFirstBeforeSignOut()
            a.tryOpeningBeforeSignOut()
            a.closeSignOutAsk()
        }
        assertEquals(0, api.count("signOut"), "no end")
        assertEquals(0, api.count("sendFirst"), "no send")
        assertEquals(0, api.count("tryOpening"), "no try")
        assertEquals(SignOutStep.CLOSED, made.step, "the ask made is not opened")
        assertEquals(SignOutStep.CLOSED, closed.step, "the ask closed stays closed")
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
        assertClosed(m, "none open")

        val (plainApi, plainM) = bed()
        IphoneActions(plainM).confirmSignOutAsk()
        assertEquals(0, plainApi.count("signOut"), "nothing waiting, none open: no end")
        assertEquals(AppPhase.UNLOCKED, plainApi.snapshot.phase)

        // One open: the layer's confirmation moves or ends as the ask's own does.
        for (waiting in listOf(false, true)) {
            // The layer's second step waits out its hold ([IphoneTrustModel.SIGN_OUT_SECOND_YES_HOLD_MS]); the ask's own does not.
            var now = 0L
            val (la, lm) = bed(clock = { now })
            val (oa, om) = bed()
            if (waiting) {
                la.fake.offlineSave("Bank")
                oa.fake.offlineSave("Bank")
            }
            val layer = IphoneActions(lm)
            layer.openSignOutAsk()
            val own = om.signOutAsk().also { it.open() }
            repeat(2) { i ->
                now += IphoneTrustModel.SIGN_OUT_SECOND_YES_HOLD_MS
                layer.confirmSignOutAsk()
                own.confirm()
                val label = "changes waiting $waiting, confirmation ${i + 1}"
                assertEquals(own.step, lm.signOutAskShown.value.step, "$label: the same step")
                assertEquals(oa.count("signOut"), la.count("signOut"), "$label: the same ends")
                assertEquals(oa.snapshot.phase, la.snapshot.phase, "$label: the same phase")
            }
            assertEquals(1, la.count("signOut"), "changes waiting $waiting: signed out once")
            assertClosed(lm, "changes waiting $waiting: after the end")
        }

        // One open: the send and the try reach it.
        val (sa, sm) = bed()
        sa.fake.offlineSave("Bank")
        val sl = IphoneActions(sm)
        sl.openSignOutAsk()
        sl.sendFirstBeforeSignOut()
        assertEquals(1, sa.count("sendFirst"), "the send reached the open ask")
        assertEquals(SendFirstResult.NOT_ALL_SENT, sm.signOutAskShown.value.sendAnswer)

        val u = Unopenable(fake(FakeScene.VAULTS))
        val um = model(u)
        val ul = IphoneActions(um)
        ul.tryOpeningBeforeSignOut()
        assertEquals(0, u.tries, "none open: no try")
        ul.openSignOutAsk()
        ul.tryOpeningBeforeSignOut()
        assertEquals(1, u.tries, "the try reached the open ask")
        assertEquals(SignOutStep.FIRST, um.signOutAskShown.value.step)
    }

    /** Attack: the switch is shown as a plain sign-out, or the layer's opening turns it into one. */
    @Test
    fun aSwitchsAskIsShownAsTheSwitch() {
        val (api, m) = bed(FakeScene.OPENED_OTHER_INSTANCE)
        val opened = assertIs<OpenedInvite.OtherInstance>(api.snapshot.account?.opened)
        val sw = m.switchAsk(opened).also { it.open() }
        assertTrue(m.signOutAskShown.value.switching, "the switch")
        assertShows(sw, m, "the switch")
        val a = IphoneActions(m)
        a.openSignOutAsk()
        assertSame(sw, m.signOutAskOpenNow, "the switch's ask stays the one open")
        assertTrue(m.signOutAskShown.value.switching, "still the switch")
        assertShows(sw, m, "after the layer's opening")
        a.confirmSignOutAsk()
        assertEquals(0, api.count("switch"), "the plain yes never switches")
        assertSame(sw, m.signOutAskOpenNow, "the switch's ask stays after the plain yes")
        sw.confirm()
        assertEquals(1, api.count("switch"), "the switch's own act")
        assertEquals(0, api.count("signOut"), "no plain sign-out")
        assertClosed(m, "after the switch")
    }

    /** Attack: a change of the flow reaches the screens twice, not at all, or as another part. */
    @Test
    fun eachChangeReachesTheScreensOnceAsItsOwnPart() {
        val crashes = Crashes()
        val api = Ends(fake(FakeScene.VAULTS))
        api.fake.offlineSave("Bank")
        var now = 0L
        val m = model(api, crashes, { now })
        val calls = ArrayList<IphoneScreenPart>()
        val screens = IphoneScreens(m, crashes.scope, { calls += it })
        val seen = ArrayList<SignOutAskState>()
        crashes.scope.launch { m.signOutAskShown.collect { seen += it } }
        assertEquals(1, seen.size, "the bed: the value at the start")

        val pure: List<Pair<String, () -> Unit>> = listOf(
            "the opening" to { screens.actions.openSignOutAsk() },
            "the second step" to { screens.actions.confirmSignOutAsk() },
            "back" to { assertNotNull(m.signOutAskOpenNow).back() },
            "the close" to { screens.actions.closeSignOutAsk() },
            "opened again" to { screens.actions.openSignOutAsk() },
        )
        for ((name, step) in pure) {
            calls.clear()
            val before = seen.size
            step()
            assertEquals(before + 1, seen.size, "$name: the bed: one change")
            assertEquals(listOf(IphoneScreenPart.SIGN_OUT_ASK), calls, "$name: once, and nothing else")
        }

        calls.clear()
        val before = seen.size
        m.onSnapshot(api.snapshot)
        assertEquals(before, seen.size, "a drawing that changes nothing: the bed: no change")
        assertFalse(IphoneScreenPart.SIGN_OUT_ASK in calls, "a drawing that changes nothing: not called")

        calls.clear()
        val atEnd = seen.size
        screens.actions.confirmSignOutAsk()
        now += IphoneTrustModel.SIGN_OUT_SECOND_YES_HOLD_MS
        screens.actions.confirmSignOutAsk()
        assertEquals(1, api.count("signOut"), "the bed: signed out")
        assertEquals(seen.size - atEnd, calls.count { it == IphoneScreenPart.SIGN_OUT_ASK }, "the end: once per change")
        assertTrue(seen.size > atEnd, "the end: a change")
        crashes.none()
    }
}
