package io.silencelen.andvari.hostile.iphone

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.crypto.KeysGoneException
import io.silencelen.andvari.core.iphone.IphoneTrustModel
import io.silencelen.andvari.core.iphone.ModelLine
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.hostile.proxy.Gate
import io.silencelen.andvari.hostile.proxy.hold
import io.silencelen.andvari.hostile.world
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The iPhone's lock over the REAL engine and the real server in its test mode: a lock that overtakes a save whose push
 * the server has not answered, and a lock of the engine that fails.
 */
class IphoneLockWalkTest {
    /**
     * A save on its way: the iPhone's push is held at the server's door, the save having been called as a screen calls
     * it (launched on the main thread over the content the model handed), and the person locks while it waits. The lock
     * locks in that same call and nothing is handed. Once the server answers, the save's answer reaches no content,
     * nothing is said on the lock screen but the model's own lock line, and nothing escapes. After an unlock and a sync on
     * the iPhone and on a second device of the account, the item is listed exactly once on each.
     */
    @Test fun aLockThatOvertakesASaveOnItsWayHandsNothingAndTheItemIsListedOnce() = world {
        operator()
        member("bob")
        IphoneWalk(this, "iphone").use { p ->
            IphoneWalk(this, "second").use { q ->
                p.signIn("bob@example.org")
                q.signIn("bob@example.org")
                val gate = Gate()
                val mark = proxy.mark()
                proxy.on(WireRoute.PUSH, "iphone", times = 1, handler = hold(gate))
                val before = p.content()
                val save = p.scope.screenCall { before.saveLogin(null, login("Bank"), null) }
                withContext(Dispatchers.IO) { gate.awaitArrival() }

                val locked = p.onMain {
                    p.m.lock()
                    Triple(p.api.snapshot.phase, p.m.content.value, p.m.contentNow())
                }
                assertEquals(AppPhase.LOCKED, locked.first, "locked in the same call")
                assertNull(locked.second, "the model's flow hands no content")
                assertNull(locked.third, "no content is handed to the app")
                assertEquals(emptyList(), p.names(before), "the content handed before lists nothing")

                gate.release()
                val answer = runCatching { withTimeout(30_000) { save.await() } }
                p.draw()
                assertNull(p.contentFlow(), "after the save's answer ($answer) the model's flow hands no content")
                assertNull(p.contentNow(), "after the save's answer no content is handed to the app")
                assertEquals(emptyList(), p.names(before), "after the save's answer the content handed before lists nothing")
                val said = p.onMain { p.m.saidOn(p.api.snapshot) }
                assertTrue(said == null || said.words.own == ModelLine.LOCK_OVERTOOK, "nothing is said on the lock screen but the lock's own line: ${said?.words?.own}")
                assertNull(p.m.wentWrong.value, "nothing went wrong")
                p.crashes.none()

                val held = assertNotNull(proxy.since(mark).firstOrNull { it.req.tag == "iphone" && it.req.route == WireRoute.PUSH }, "the held push is recorded")
                p.unlock()
                assertEquals(ActionResult.Ok, p.sync())
                assertEquals(ActionResult.Ok, q.sync())
                assertEquals(listOf("Bank"), p.names(), "listed once on the iPhone")
                assertEquals(listOf("Bank"), q.names(), "listed once on the second device")
                val pushes = proxy.since(mark).filter { it.req.tag == "iphone" && it.req.route == WireRoute.PUSH }
                println("the overtaken save answered $answer; the held push reached the server ${held.forwards} time(s) " +
                    "(answer ${held.upstream?.status}); pushes of the iPhone since: ${pushes.map { "${it.forwards}/${it.upstream?.status}" }}")
                p.crashes.none()
                q.crashes.none()
            }
        }
    }

    /**
     * The same save with the copy kept at rest (from the second opening on): the push is held, the person locks, and
     * the server then answers. The save answers not done with no message and the model says nothing; the held push
     * reaches the server once; no change waits in the copy afterwards; the iPhone and a second device each list the
     * item once.
     */
    @Test fun aLockThatOvertakesASaveWithTheCopyAtRestKeepsItSentOnceAndListedOnce() = world {
        operator()
        member("bob")
        IphoneWalk(this, "iphone").use { p ->
            IphoneWalk(this, "second").use { q ->
                p.signIn("bob@example.org")
                q.signIn("bob@example.org")
                p.lock()
                p.unlock()
                assertTrue(p.copyAtRest.copies().isNotEmpty(), "the bed: the copy is at rest")
                val gate = Gate()
                val mark = proxy.mark()
                proxy.on(WireRoute.PUSH, "iphone", times = 1, handler = hold(gate))
                val before = p.content()
                val save = p.scope.screenCall { before.saveLogin(null, login("Bank"), null) }
                withContext(Dispatchers.IO) { gate.awaitArrival() }

                val locked = p.onMain {
                    p.m.lock()
                    Triple(p.api.snapshot.phase, p.m.content.value, p.m.contentNow())
                }
                assertEquals(AppPhase.LOCKED, locked.first, "locked in the same call")
                assertNull(locked.second, "the model's flow hands no content")
                assertNull(locked.third, "no content is handed to the app")

                gate.release()
                val answer = withTimeout(30_000) { save.await() }
                p.draw()
                assertEquals(ActionResult.NotDone(null), answer, "the overtaken save answers not done, with no message")
                assertNull(p.contentFlow(), "after the save's answer the model's flow hands no content")
                assertNull(p.contentNow(), "after the save's answer no content is handed to the app")
                val said = p.onMain { p.m.saidOn(p.api.snapshot) }
                assertTrue(said == null || said.words.own == ModelLine.LOCK_OVERTOOK, "nothing is said but the lock's own line: ${said?.words?.own}")
                assertNull(p.m.wentWrong.value, "nothing went wrong")

                val held = assertNotNull(proxy.since(mark).firstOrNull { it.req.tag == "iphone" && it.req.route == WireRoute.PUSH }, "the held push is recorded")
                assertEquals(1, held.forwards, "the held push reached the server once")
                assertEquals(true, held.upstream?.ok, "and the server took it")
                p.unlock()
                assertEquals(ActionResult.Ok, p.sync())
                assertEquals(ActionResult.Ok, q.sync())
                assertEquals(0, p.copyAtRest.copies().sumOf { it.pending().size }, "no change waits after it")
                assertEquals(listOf("Bank"), p.names(), "listed once on the iPhone")
                assertEquals(listOf("Bank"), q.names(), "listed once on the second device")
                p.crashes.none()
                q.crashes.none()
            }
        }
    }

    /**
     * The engine's own lock throws: the copy at rest cannot be closed once (the bed's cache throws at its close, which
     * the engine's lock reaches through the item engine's store). The engine locks all the same and throws the close's
     * fault on. On each road a lock takes, the person's lock, the app going to the background, and the keys gone in a
     * screen's step after an answer, nothing of the vault is handed: not by the model's flow, not by
     * [IphoneTrustModel.contentNow], not after a touch nor after a drawing, and the content handed before lists nothing.
     * The fault is said above the screen with the general line and no vault, and nothing escapes. A later lock leaves
     * it locked, and the next unlock hands a content again.
     */
    @Test fun aLockOfTheEngineThatFailsLeavesNothingHanded() = world {
        operator()
        member("bob")
        val roads = listOf<Pair<String, suspend (IphoneWalk) -> Unit>>(
            "the person's lock" to { w -> w.onMain { w.m.lock() } },
            "the background" to { w -> w.onMain { w.m.backgrounded() } },
            "the keys gone in the screen's step" to { w -> w.onMain { w.m.run({ vaults.createVault("Trips") }) { throw KeysGoneException() } }.join() },
        )
        val left = ArrayList<String>()
        for ((i, road) in roads.withIndex()) {
            val (name, act) = road
            IphoneWalk(this, "road$i").use { p ->
                p.signIn("bob@example.org")
                // The next opening keeps its copy at rest.
                p.lock()
                p.unlock()
                assertTrue(p.copyAtRest.copies().isNotEmpty(), "$name: the bed: the copy is at rest")
                assertEquals(ActionResult.Ok, p.save("Bank"))
                assertEquals(ActionResult.Ok, p.sync())
                val kept = p.content()
                assertTrue("Bank" in p.names(kept), "$name: the bed: the content lists the item")
                p.copyAtRest.failNextClose = true
                act(p)
                assertEquals(AppPhase.LOCKED, p.snapshot().phase, "$name: the engine locked although its close threw")
                assertTrue(!p.copyAtRest.failNextClose, "$name: the bed: the lock reached the copy's close")
                suspend fun handed(after: String) {
                    if (p.contentFlow() != null) left += "$name: the model's flow hands the content$after"
                    if (p.contentNow() != null) left += "$name: the content is handed to the app$after"
                    if ("Bank" in p.names(kept)) left += "$name: the kept content's state lists ${p.names(kept)}$after"
                }
                handed("")
                p.onMain { p.m.touched() }
                handed(" after a touch")
                p.draw()
                handed(" after a drawing")
                assertEquals(AppPhase.LOCKED, p.snapshot().phase, "$name: the engine stays locked")
                assertEquals(ModelLine.WENT_WRONG, assertNotNull(p.m.wentWrong.value, "$name: the failed lock is said").line)
                assertNull(p.m.wentWrong.value?.vaultId, "$name: as the general line, with no vault")
                p.crashes.none()

                // The person comes back to the app to lock it.
                if (name == "the background") p.onMain { p.m.returnedToForeground() }
                p.lock()
                assertEquals(AppPhase.LOCKED, p.snapshot().phase, "$name: the person's lock leaves it locked")
                p.unlock()
                val next = assertNotNull(p.contentFlow(), "$name: the new opening's content is handed again")
                assertNotSame<VaultContent>(kept, next, "$name: and it is the new opening's")
                assertNotNull(p.contentNow(), "$name: and it reaches the app")
                p.crashes.none()
            }
        }
        assertEquals(emptyList(), left, "a lock of the engine that failed leaves nothing handed")
    }
}
