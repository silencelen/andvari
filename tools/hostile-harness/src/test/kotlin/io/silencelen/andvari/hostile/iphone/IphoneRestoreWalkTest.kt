package io.silencelen.andvari.hostile.iphone

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.client.items.AfterRestore
import io.silencelen.andvari.core.client.items.ItemStore
import io.silencelen.andvari.core.ios.IosHostChoices
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.hostile.World
import io.silencelen.andvari.hostile.adminRestored
import io.silencelen.andvari.hostile.proxy.drop
import io.silencelen.andvari.hostile.restoreFrom
import io.silencelen.andvari.hostile.takeSnapshot
import io.silencelen.andvari.hostile.world
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The iPhone after its server was put back from a backup, over the REAL engine and the real server in its test mode,
 * restored as the self-hosting guide restores it (the nightly snapshot put back, `andvari admin restored`, the server
 * started on it). The iPhone app of 1.0.0 does not stop then: it takes what the server holds
 * ([IosHostChoices.afterRestore]), and the bed hands the engine that same value. A second case runs the same course
 * with the computers' default, which stops, to show the restore is seen at all.
 */
class IphoneRestoreWalkTest {
    /** The iPhone signed in with its copy at rest, "Bank" saved and synced, the snapshot taken, "Only here" saved and synced, the server put back. The id of "Only here". */
    private suspend fun World.restoredUnder(p: IphoneWalk): String {
        p.signIn("bob@example.org")
        // The next opening keeps its copy at rest.
        p.lock()
        p.unlock()
        assertTrue(p.copyAtRest.copies().isNotEmpty(), "the bed: the copy is at rest")
        assertEquals(ActionResult.Ok, p.save("Bank"))
        assertEquals(ActionResult.Ok, p.sync())
        val snapshot = takeSnapshot()
        assertEquals(ActionResult.Ok, p.save("Only here"))
        assertEquals(ActionResult.Ok, p.sync())
        val onlyHere = p.onMain { p.content().state.items.single { it.name == "Only here" }.itemId }
        // While the server restarts, what the iPhone asks on its own (its event socket's ticket) finds no server, as on a
        // phone: the connection closes with no answer, and the proxy does not try to reach a server that is not there.
        val away = proxy.on(null, "iphone", handler = drop)
        restoreFrom(snapshot) { env -> adminRestored(env).also { assertEquals(0, it.code, "${it.out} ${it.err}") } }
        away.remove()
        // `andvari admin restored` ends every session (the self-hosting guide, "Every session ends"): the iPhone's next
        // contact signs it out, with nothing handed, and its person signs in again by password.
        assertTrue(p.sync() != ActionResult.Ok, "the session the restore ended does not sync")
        p.draw()
        val ended = p.snapshot()
        assertTrue(ended.phase != AppPhase.UNLOCKED, "the session ended: ${ended.phase} ${ended.entry} ${ended.locked}")
        assertNull(p.contentFlow(), "no content is handed after the end")
        assertNull(p.contentNow(), "none reaches the app")
        p.toFirstScreenAfterTheEnd()
        p.signIn("bob@example.org")
        return onlyHere
    }

    /**
     * The restore ends the iPhone's session, as it ends every session (the self-hosting guide): its next contact puts it
     * on the lock screen of a session the server ended, with nothing handed, and its person signs in again by password.
     * The first sync after that: the vault stays open and writable, it lists exactly what the server holds,
     * and it keeps no copy of what the server no longer holds; its copy carries no stop mark, no line of the stop is
     * drawn (the stopped copy's approved lines are never shown on the iPhone), nothing is said and nothing went wrong; a
     * new save reaches the server. After a lock and an unlock it is still not stopped and still lists the server's items.
     */
    @Test fun theIphoneTakesWhatTheRestoredServerHoldsAndKeepsNoCopyOfTheRest() = world {
        operator()
        member("bob")
        IphoneWalk(this, "iphone").use { p ->
            assertEquals(AfterRestore.TAKE_WHAT_THE_SERVER_HOLDS, IosHostChoices.afterRestore)
            assertEquals(AfterRestore.TAKE_WHAT_THE_SERVER_HOLDS, p.engine.afterRestore, "the engine holds the iPhone's choice")
            val onlyHere = restoredUnder(p)

            assertEquals(ActionResult.Ok, p.sync(), "the iPhone's next sync: ${proxy.tail()}")
            p.draw()
            assertEquals(AppPhase.UNLOCKED, p.snapshot().phase)
            assertFalse(p.onMain { p.content().state.serverStopped }, "the content is not stopped")
            assertEquals(listOf("Bank"), p.names(), "exactly the server's items")
            for (copy in p.copyAtRest.copies()) {
                assertNull(copy.clientState(ItemStore.RESTORED_STOP), "no stop mark in the copy")
                assertTrue(copy.allItems().none { it.itemId == onlyHere }, "the copy keeps no item the server no longer holds")
                assertTrue(copy.envelopes().none { it.itemId == onlyHere && (!it.deleted || it.blob != null) }, "nor its envelope")
            }
            assertEquals(emptyList(), assertNotNull(p.snapshot().account).restoredStop, "no line of the stop")
            assertNull(p.onMain { p.m.saidOn(p.api.snapshot) }, "nothing is said")
            assertNull(p.m.wentWrong.value, "nothing went wrong")

            val mark = proxy.mark()
            assertEquals(ActionResult.Ok, p.save("After"), "a new save: ${proxy.tail()}")
            assertEquals(ActionResult.Ok, p.sync())
            val pushes = proxy.since(mark).filter { it.req.tag == "iphone" && it.req.route == WireRoute.PUSH }
            assertTrue(pushes.isNotEmpty() && pushes.all { it.upstream?.ok == true }, "the new save reached the server: ${pushes.map { it.upstream?.status }}")

            p.lock()
            p.unlock()
            assertEquals(ActionResult.Ok, p.sync())
            assertFalse(p.onMain { p.content().state.serverStopped }, "still not stopped after a lock and an unlock")
            assertEquals(listOf("After", "Bank"), p.names(), "still the server's items")
            assertEquals(emptyList(), assertNotNull(p.snapshot().account).restoredStop)
            assertNull(p.m.wentWrong.value)
            p.crashes.none()
        }
    }

    /**
     * The steps of the course above that do not depend on what the first sync after the restore lists, from a fresh
     * world: after that sync the iPhone has not stopped and its copy carries no stop mark, no line of the stop is drawn
     * and nothing went wrong; a new save reaches the server; after a lock and an unlock it is still not stopped.
     */
    @Test fun afterARestoreTheIphoneStaysOpenAndWritableThroughALock() = world {
        operator()
        member("bob")
        IphoneWalk(this, "iphone").use { p ->
            restoredUnder(p)
            val first = p.sync()
            p.draw()
            println("the iPhone's first sync after the restore answered $first and lists ${p.names()}")
            assertEquals(AppPhase.UNLOCKED, p.snapshot().phase)
            assertFalse(p.onMain { p.content().state.serverStopped }, "the content is not stopped")
            for (copy in p.copyAtRest.copies()) assertNull(copy.clientState(ItemStore.RESTORED_STOP), "no stop mark in the copy")
            assertEquals(emptyList(), assertNotNull(p.snapshot().account).restoredStop, "no line of the stop")
            assertNull(p.m.wentWrong.value, "nothing went wrong")

            val mark = proxy.mark()
            assertEquals(ActionResult.Ok, p.save("After"), "a new save: ${proxy.tail()}")
            p.sync()
            val pushes = proxy.since(mark).filter { it.req.tag == "iphone" && it.req.route == WireRoute.PUSH }
            assertTrue(pushes.isNotEmpty() && pushes.all { it.upstream?.ok == true }, "the new save reached the server: ${pushes.map { it.upstream?.status }}")

            p.lock()
            p.unlock()
            val again = p.sync()
            println("after a lock and an unlock the sync answered $again and lists ${p.names()}")
            assertFalse(p.onMain { p.content().state.serverStopped }, "still not stopped after a lock and an unlock")
            assertEquals(emptyList(), assertNotNull(p.snapshot().account).restoredStop)
            assertNull(p.m.wentWrong.value)
            p.crashes.none()
        }
    }

    /** The bed sees the restore: an engine built with the computers' default stops, and the account lists the lines of the stop. */
    @Test fun anEngineWithTheComputersDefaultStopsAtTheSameRestore() = world {
        operator()
        member("bob")
        IphoneWalk(this, "iphone", afterRestore = AfterRestore.STOP).use { p ->
            assertEquals(AfterRestore.STOP, p.engine.afterRestore)
            restoredUnder(p)
            p.sync()
            p.draw()
            assertTrue(p.onMain { p.content().state.serverStopped }, "the copy stops")
            assertTrue(assertNotNull(p.snapshot().account).restoredStop.isNotEmpty(), "the account lists the lines of the stop")
            p.crashes.none()
        }
    }
}
