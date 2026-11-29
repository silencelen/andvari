package io.silencelen.andvari.hostile.iphone

import io.silencelen.andvari.cli.e2e.Steps
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.client.account.Reauthed
import io.silencelen.andvari.core.iphone.SignOutAsk
import io.silencelen.andvari.core.iphone.SignOutStep
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.hostile.World
import io.silencelen.andvari.hostile.proxy.Rule
import io.silencelen.andvari.hostile.proxy.drop
import io.silencelen.andvari.hostile.world
import kotlinx.coroutines.delay
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The iPhone's sign-out with a change the server never got, over the REAL engine and the real server in its test mode:
 * the iPhone's pushes are dropped at the proxy (no answer, and the server never sees them) while a save is made, so one
 * change waits. The sign-out asks through the model's one ask ([SignOutAsk]).
 */
class IphoneSignOutWalkTest {
    /** The world's operator, made by [oneChangeNotSent]. */
    private lateinit var operatorHost: io.silencelen.andvari.cli.Host

    /** Wait, a bounded while, for [what] to hold on the iPhone's main thread. */
    private suspend fun IphoneWalk.until(what: String, holds: () -> Boolean) {
        for (i in 0 until 400) {
            if (onMain { holds() }) return
            delay(50)
        }
        error("$what never came: ${world.proxy.tail()}")
    }

    /** Bob signed in on the iPhone with his copy at rest, a save made while the pushes are dropped: the drop's rule. */
    private suspend fun World.oneChangeNotSent(p: IphoneWalk): Rule {
        operatorHost = operator()
        member("bob")
        p.signIn("bob@example.org")
        p.lock()
        p.unlock()
        val dropped = proxy.on(WireRoute.PUSH, "iphone", handler = drop)
        assertEquals(ActionResult.Ok, p.save("Bank"), "saved here: ${proxy.tail()}")
        p.sync()
        assertEquals(1, p.onMain { p.api.signOutCheck()?.unsentChanges }, "one change not sent")
        return dropped
    }

    /** The sign-out's ask opened through the model: it asks twice, and its second step names the one change. */
    private suspend fun IphoneWalk.toTheSecondStep(): SignOutAsk {
        val ask = onMain { m.signOutAsk().also { it.open() } }
        assertEquals(SignOutStep.FIRST, ask.state.value.step)
        assertTrue(ask.asksTwice, "it asks twice")
        onMain { ask.confirm() }
        assertEquals(SignOutStep.SECOND, ask.state.value.step, "the second step")
        assertEquals(1, ask.state.value.check?.unsentChanges, "it names the one change")
        return ask
    }

    /** No PUSH of the iPhone reached the server since [mark]. */
    private fun World.noPushReached(mark: Int) =
        assertTrue(proxy.since(mark).none { it.req.tag == "iphone" && it.req.route == WireRoute.PUSH && it.forwards > 0 }, "the server never got the change")

    /**
     * Up to the second step; then "Send first" once the drop is taken away: the change reaches the server and a second
     * device lists it; then the sign-out asks once and signs out.
     */
    @Test fun sendFirstSendsTheChangeAndTheSignOutThenAsksOnce() = world {
        IphoneWalk(this, "iphone").use { p ->
            val mark = proxy.mark()
            val dropped = oneChangeNotSent(p)
            val ask = p.toTheSecondStep()
            dropped.remove()
            p.onMain { ask.sendFirst() }
            p.until("the send's answer") { !ask.state.value.sending && ask.state.value.check?.unsentChanges == 0 }
            val pushes = proxy.since(mark).filter { it.req.tag == "iphone" && it.req.route == WireRoute.PUSH && it.upstream?.ok == true }
            assertTrue(pushes.isNotEmpty(), "the change reached the server: ${proxy.tail()}")
            IphoneWalk(this, "second").use { q ->
                q.signIn("bob@example.org")
                assertEquals(ActionResult.Ok, q.sync())
                assertEquals(listOf("Bank"), q.names(), "the second device lists it")
            }
            assertEquals(SignOutStep.FIRST, ask.state.value.step)
            assertFalse(ask.asksTwice, "the sign-out now asks once")
            p.onMain { ask.confirm() }
            p.until("the sign-out") { p.api.snapshot.phase == AppPhase.ENTRY }
            p.draw()
            assertNull(p.contentFlow(), "no content is handed")
            p.crashes.none()
        }
    }

    /**
     * Up to the second step, then signed out all the same: the server never got the change, no content is handed, the
     * copy is gone (the bed's cache files were asked to delete it) and the first screen keeps no account.
     */
    @Test fun aSignOutConfirmedTwiceDeletesTheCopyAndTheServerNeverGotTheChange() = world {
        IphoneWalk(this, "iphone").use { p ->
            val mark = proxy.mark()
            oneChangeNotSent(p)
            val ask = p.toTheSecondStep()
            p.onMain { ask.confirm() }
            p.until("the sign-out") { p.api.snapshot.phase == AppPhase.ENTRY }
            p.draw()
            noPushReached(mark)
            assertNull(p.contentFlow(), "no content is handed")
            assertNull(p.contentNow(), "none reaches the app")
            assertTrue(p.copyAtRest.deleted.isNotEmpty(), "the copy's file was asked to go")
            assertTrue(p.copyAtRest.copies().isEmpty(), "the copy is gone")
            p.onMain { p.api.at<EntryScreen.FirstRun>() }
            assertNull(p.snapshot().keptSignedOut, "the first screen keeps no account")
            p.crashes.none()
        }
    }

    /**
     * The server's end with the change not sent (the operator revokes the iPhone), then the sign-out of the kept account
     * from the first screen: the ask asks twice. With the copy not open the engine's check cannot tell how many changes
     * wait, so the ask names no number (its documented null); the copy at rest holds the one change.
     */
    @Test fun theKeptAccountsSignOutFromTheFirstScreenAsksTwice() = world {
        IphoneWalk(this, "iphone").use { p ->
            oneChangeNotSent(p)
            val device = p.onMain { assertNotNull(p.engineApi.keeper.session).deviceId }
            assertIs<Reauthed.Done<*>>(operatorHost.operator(operatorHost.session(origin)!!).revokeDevice(device, Steps.PASSWORD.toCharArray()), "the operator revokes the iPhone")
            p.sync()
            p.draw()
            p.until("the server's end") { p.api.snapshot.phase != AppPhase.UNLOCKED }
            p.toFirstScreenAfterTheEnd()
            assertNotNull(p.snapshot().keptSignedOut, "the first screen keeps the account")
            assertEquals(1, p.copyAtRest.copies().sumOf { it.pending().size }, "its copy holds the one change not sent")
            val ask = p.onMain { p.m.signOutAsk().also { it.open() } }
            assertEquals(SignOutStep.FIRST, ask.state.value.step, "the ask opens on the first screen")
            assertTrue(ask.asksTwice, "it asks twice")
            assertNull(ask.state.value.check?.unsentChanges, "the engine cannot tell the number while the copy is not open")
            p.onMain { ask.confirm() }
            assertEquals(SignOutStep.SECOND, ask.state.value.step, "the second step")
            p.onMain { ask.close() }
            assertNull(p.m.wentWrong.value)
            p.crashes.none()
        }
    }
}
