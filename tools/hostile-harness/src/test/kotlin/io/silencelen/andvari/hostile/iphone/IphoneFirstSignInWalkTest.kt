package io.silencelen.andvari.hostile.iphone

import io.silencelen.andvari.cli.e2e.Steps
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.hostile.World
import io.silencelen.andvari.hostile.proxy.Gate
import io.silencelen.andvari.hostile.proxy.hold
import io.silencelen.andvari.hostile.world
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The iPhone's first screens over the REAL engine and the real server in its test mode ([IphoneWalk]): an account made
 * on the iPhone with its mailed code and its kit typed back through the model's own hold, the lock and the unlock that
 * follow, a member's password sign-in on a fresh iPhone, a kit confirm that a lock overtakes, and when the engine shows
 * a new account's first kit.
 */
class IphoneFirstSignInWalkTest {
    /** An open server: anyone with a mailed code makes an account (the proof of work kept cheap for a test). */
    private fun openWorld(block: suspend World.() -> Unit) = world("public", "open", extraEnv = mapOf("ANDVARI_SIGNUP_POW_BITS" to "10"), block = block)

    /**
     * On an open server the iPhone types the address, confirms the Trust Gate and makes an account with the mailed code:
     * the kit is on show; its groups are read through the model's hold and typed back through it, and the vault opens.
     * Nothing the model reaches holds a group of the kit then. The person's lock locks in that same call: no content is
     * handed, and the one handed before lists nothing. The unlock through the model hands a content that is another
     * instance than before (the engine makes one at every unlock), listing what was saved before the lock.
     */
    @Test fun anAccountMadeOnTheIphoneOpensLocksAndOpensAgainWithWhatWasSaved() = openWorld {
        operator()
        IphoneWalk(this, "iphone").use { p ->
            val groups = p.signUp("iris@example.org")
            assertEquals(11, groups.size, "the kit's eleven groups were read through the hold")
            val reached = p.onMain { reached(p.m) + deeplyReached(p.m, listOf(p, p.engineApi, p.api), stopAtTheEngine = true) }
            assertEquals(emptyList(), holding(reached, groups), "nothing the model reaches holds a group of the kit")

            assertEquals(ActionResult.Ok, p.save("Bank"), "saved: ${proxy.tail()}")
            assertEquals(ActionResult.Ok, p.sync())
            assertEquals(listOf("Bank"), p.names())
            val before = p.content()
            val engineBefore = p.onMain { assertNotNull(p.api.content) }

            val locked = p.onMain {
                p.m.lock()
                Triple(p.api.snapshot.phase, p.m.content.value, p.m.contentNow())
            }
            assertEquals(AppPhase.LOCKED, locked.first, "locked in the same call")
            assertNull(locked.second, "the model's flow hands no content")
            assertNull(locked.third, "no content is handed to the app")
            assertEquals(emptyList(), p.names(before), "the content handed before lists nothing")

            p.unlock()
            val after = p.content()
            assertNotSame(before, after, "the model hands another content")
            assertNotSame(engineBefore, p.onMain { p.api.content }, "the engine made another content at the unlock")
            assertEquals(ActionResult.Ok, p.sync())
            assertEquals(listOf("Bank"), p.names(after), "what was saved before the lock is listed")
            assertNull(p.m.wentWrong.value)
            p.crashes.none()
        }
    }

    /** A member made with the command-line tool signs in on a fresh iPhone by password: the vault opens, nothing is said. */
    @Test fun aMemberSignsInOnAFreshIphoneByPassword() = world {
        operator()
        member("bob")
        IphoneWalk(this, "iphone").use { p ->
            p.signIn("bob@example.org")
            assertEquals(AppPhase.UNLOCKED, p.snapshot().phase)
            assertNotNull(p.contentFlow(), "the content is handed")
            assertNull(p.onMain { p.m.saidOn(p.api.snapshot) }, "nothing is said")
            assertNull(p.m.wentWrong.value, "nothing went wrong")
            p.crashes.none()
        }
    }

    /**
     * The kit's confirm is held at the server's door, and the person locks while it waits; then the server answers.
     * After the answer nothing the model reaches holds a group the person typed, and neither does anything the engine
     * holds. The bed: while the groups are typed the model's walk finds them, and while the kit is on show the engine's
     * walk finds its groups.
     */
    @Test fun aKitConfirmThatALockOvertookLeavesNoTypedGroupInTheModelOrTheEngine() = openWorld {
        operator()
        IphoneWalk(this, "iphone").use { p ->
            p.signUpToKit("iris@example.org")
            val groups = p.readKit()
            val confirm = p.typeKit(groups)
            val typed = confirm.groupsToType.map { groups[it - 1] }
            fun modelHolds() = holding(reached(p.m) + deeplyReached(p.m, listOf(p, p.engineApi, p.api), stopAtTheEngine = true), typed)
            fun engineHolds() = holding(deeplyReached(p.engineApi, listOf(p), stopAtTheEngine = false), typed, exact = true)
            assertTrue(p.onMain { modelHolds() }.isNotEmpty(), "the bed: the typed groups are found in the model while they are typed")
            assertTrue("String" in p.onMain { engineHolds() }, "the bed: the kit's groups are found in the engine, as text, while it is on show")

            val gate = Gate()
            proxy.on(WireRoute.RECOVERY_SELF_CONFIRM, "iphone", handler = hold(gate))
            val answer = p.confirmTyped(confirm)
            withContext(Dispatchers.IO) { gate.awaitArrival() }
            p.lock()
            p.draw()
            assertEquals(AppPhase.LOCKED, p.snapshot().phase, "the lock locked while the confirm waited")
            gate.release()
            val answered = withTimeoutOrNull(30_000) { answer.await() }
            p.draw()
            assertEquals(emptyList(), p.onMain { modelHolds() }, "after the answer ($answered) nothing the model reaches holds a typed group")
            assertEquals(emptyList(), p.onMain { engineHolds() }, "after the answer ($answered) nothing the engine holds keeps a typed group")
            p.crashes.none()
        }
    }

    /**
     * Whether the engine shows a new account's first kit while the registration's call is still under way: it does not.
     * The kit is published as the call ends, and no request of the iPhone follows its publication inside the call, so
     * there is no moment where the kit is on show with the registration still asking the server.
     */
    @Test fun theEngineShowsTheFirstKitOnlyAsTheRegistrationEnds() = openWorld {
        operator()
        IphoneWalk(this, "iphone").use { p ->
            var kitAt: Int? = null
            val watch = p.onMain { p.engineApi.observe { s -> if (kitAt == null && s.entry is EntryScreen.Kit) kitAt = proxy.mark() } }
            // Up to the account's form, as the walk above goes.
            val email = "iris@example.org"
            val mailed = server
            p.step { entry.openOwnServer(at()) }
            val own = p.onMain { p.api.at<EntryScreen.OwnServer>() }
            p.intent { entry.submitServerAddress(own, origin) }
            val trustGate = p.onMain { p.api.at<EntryScreen.TrustGate>() }
            p.intent { entry.confirmTrustGate(trustGate) }
            val serverScreen = p.onMain { p.api.at<EntryScreen.Server>() }
            p.intent { entry.createAccountHere(serverScreen) }
            val asks = p.onMain { p.api.at<EntryScreen.SignUpEmail>() }
            p.intent { entry.startSignUp(asks, email, true) }
            val code = Steps.awaitCode(mailed, email)
            val codeScreen = p.onMain { p.api.at<EntryScreen.SignUpCode>() }
            p.intent { entry.verifySignUpCode(codeScreen, code) }
            val form = p.onMain { p.api.at<EntryScreen.CreateAccount>() }
            val start = proxy.mark()
            assertNull(kitAt, "no kit before the registration")
            assertEquals(CreateAccountResult.DONE, p.intent { entry.createAccount(form, NewAccountInput(email, "Iris", Steps.PASSWORD, true)) })
            val end = proxy.mark()
            watch.close()
            val shownAt = assertNotNull(kitAt, "the kit was published")
            fun sent(from: Int) = proxy.since(from).take(end - from).filter { it.req.tag == "iphone" }.map { it.req.route }
            assertTrue(WireRoute.REGISTER in sent(start), "the registration was sent: ${sent(start)}")
            assertEquals(emptyList(), sent(shownAt), "no request of the iPhone follows the kit's publication inside the call: ${sent(start)}")
            p.onMain { p.api.at<EntryScreen.Kit>() }
            assertNull(p.onMain { p.m.saidOn(p.api.snapshot) }, "nothing is said beside the kit")
            assertNull(p.m.kitRefusal.value, "no refusal")
            p.crashes.none()
        }
    }
}
