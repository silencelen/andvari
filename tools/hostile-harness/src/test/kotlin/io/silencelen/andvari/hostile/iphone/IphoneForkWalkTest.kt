package io.silencelen.andvari.hostile.iphone

import io.silencelen.andvari.cli.CardOps
import io.silencelen.andvari.cli.CardWrite
import io.silencelen.andvari.cli.e2e.Steps
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.hostile.Adversary
import io.silencelen.andvari.hostile.proxy.serveCards
import io.silencelen.andvari.hostile.world
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A fork of the instance's card chain under the iPhone, over the REAL engine and the real server in its test mode
 * (design §4.4: "a fork stops traffic, not reading"): the operator's key also signed another card at the position the
 * iPhone pinned, and the server serves it to the iPhone.
 */
class IphoneForkWalkTest {
    /**
     * The iPhone open with "Bank"; another card at its pinned position served to it. At its next sync the content is
     * stopped and still lists "Bank"; a save is refused in place with nothing sent; after a lock and an unlock the
     * content lists "Bank" again, still read-only. Nothing escapes.
     */
    @Test fun underAForkTheIphoneKeepsItsItemsReadOnlyThroughALock() = world {
        val oh = operator()
        member("bob")
        val other = Adversary.signCard(oh, origin, oh.trust.pinFor(origin)!!, server.now()) { it.copy(name = "the other card one") }
        assertIs<CardWrite.Stored>(CardOps(oh, oh.session(origin)!!).sign(Steps.PASSWORD.toCharArray(), name = "card one"))
        IphoneWalk(this, "iphone").use { p ->
            p.signIn("bob@example.org")
            // The next opening keeps its copy at rest (the first one after a password sign-in keeps it in memory only).
            p.lock()
            p.unlock()
            assertTrue(p.copyAtRest.copies().isNotEmpty(), "the bed: the copy is at rest")
            assertEquals(ActionResult.Ok, p.save("Bank"))
            assertEquals(ActionResult.Ok, p.sync())
            assertEquals(listOf("Bank"), p.names())

            proxy.serveCards("iphone") { genuine -> genuine.take(1) + other }
            p.sync()
            p.draw()
            println("under the fork the iPhone is at ${p.snapshot().phase}; stopped ${p.contentFlow()?.let { c -> p.onMain { c.state.serverStopped } }}")
            assertEquals(AppPhase.UNLOCKED, p.snapshot().phase, "the vault stays open for reading")
            assertTrue(p.onMain { p.content().state.serverStopped }, "the content is stopped")
            assertEquals(listOf("Bank"), p.names(), "and still lists what it holds")

            val mark = proxy.mark()
            val refused = p.save("Other")
            println("a save under the fork answered $refused")
            assertTrue(refused is ActionResult.Failed || refused is ActionResult.NotDone, "the save is refused in place: $refused")
            assertTrue(proxy.since(mark).none { it.req.tag == "iphone" && it.req.route == WireRoute.PUSH }, "no push is sent")
            assertEquals(listOf("Bank"), p.names())

            p.lock()
            p.unlock()
            assertEquals(listOf("Bank"), p.names(), "after a lock and an unlock it lists what it holds")
            assertTrue(p.onMain { p.content().state.serverStopped }, "still read-only")
            val after = proxy.mark()
            val again = p.save("Other")
            assertTrue(again !is ActionResult.Ok, "a save is still refused: $again")
            assertTrue(proxy.since(after).none { it.req.tag == "iphone" && it.req.route == WireRoute.PUSH }, "no push is sent")
            assertNull(p.m.wentWrong.value)
            p.crashes.none()
        }
    }
}
