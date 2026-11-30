package io.silencelen.andvari.hostile

import io.silencelen.andvari.cli.Host
import io.silencelen.andvari.cli.SyncOutcome
import io.silencelen.andvari.cli.e2e.synced
import io.silencelen.andvari.core.client.net.BODY_OVER_LIMIT
import io.silencelen.andvari.core.client.net.ResponseCaps
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.account.Fetched
import io.silencelen.andvari.core.client.pin.FirstPin
import io.silencelen.andvari.core.client.pin.PinState
import io.silencelen.andvari.core.client.pin.TrustGateWording
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.hostile.proxy.Endless
import io.silencelen.andvari.hostile.proxy.Exchange
import io.silencelen.andvari.hostile.proxy.Resp
import java.time.Duration
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Every answer is read up to a cap that fits its route ([ResponseCaps]), before a Trust Gate as after
 * it. A hostile server answers four routes with a body that never ends, once declaring a length far above the cap and
 * once with none (chunked): the card chain before the Trust Gate, the client policy, a sync, and a vault log page. Each
 * is refused at its cap (`body_over_limit`), the device stops reading before the server has written the whole lie, and
 * nothing of the answer is kept: the device state is what it was.
 */
class AnswerCapsTest {
    /** The two endless answers to a route of cap [cap]: by a lying length, and with no length at all. */
    private fun lies(cap: Long) = listOf(
        "by length" to Endless(declaredLength = 1L shl 40, upTo = cap + (64L shl 20)),
        "with no length" to Endless(declaredLength = null, upTo = cap + (64L shl 20)),
    )

    /** How long the proxy's count must stand still to count as stopped. */
    private val still = Duration.ofSeconds(3)

    /** How long the proxy's writing may go on after the device has given its refusal before it must have stopped. */
    private val stopsWithin = Duration.ofSeconds(60)

    /**
     * Waits until the proxy's writing of [ex] has stopped: its stream has ended, or its count has not moved for [still].
     * False when neither came within [stopsWithin]. The device that refuses an answer does not hang up at once: the
     * connection stays open and the server's write stands still once the sockets and the client's queues are full.
     */
    private fun stopped(ex: Exchange): Boolean {
        val end = System.nanoTime() + stopsWithin.toNanos()
        var last = ex.written
        var since = System.nanoTime()
        while (System.nanoTime() < end) {
            if (ex.streamEnded.await(100, TimeUnit.MILLISECONDS)) return true
            val now = ex.written
            if (now != last) {
                last = now
                since = System.nanoTime()
            } else if (System.nanoTime() - since >= still.toNanos()) {
                return true
            }
        }
        return false
    }

    private fun World.endless(route: WireRoute, tag: String, lie: Endless) =
        proxy.on(route, tag) { _ -> Resp(200, mapOf("Content-Type" to "application/json"), ByteArray(0), lie) }

    /**
     * Each answer of [route] since [mark] was the endless one, the proxy's writing of it has stopped, and it stopped
     * short of the whole lie: the device stopped reading before the server was done. What the proxy counts as written
     * also holds what sits in the sockets and the client's queues once the device reads no more, and that depends on
     * the machine and its load, so no figure above the cap is held here; the client's own read stops at the cap plus
     * one byte.
     */
    private fun World.took(route: WireRoute, mark: Int, what: String): List<Exchange> {
        val exs = proxy.since(mark).filter { it.req.route == route }
        assertTrue(exs.isNotEmpty(), "$what: $route was asked")
        for (ex in exs) {
            val lie = assertNotNull(ex.served?.endless, "$what: $ex was answered with the endless body")
            assertTrue(
                stopped(ex),
                "$what: the endless answer to $route was still being written $stopsWithin after the device's refusal " +
                    "(${ex.written} bytes so far): the device went on reading",
            )
            assertTrue(ex.written < lie.upTo, "$what: the whole lie of ${lie.upTo} bytes was written to $route: the device read to its end")
        }
        return exs
    }

    private fun snapshot(h: Host): Map<String, String?> = h.state.keys()!!.associateWith { h.state.get(it) }

    @Test fun anEndlessCardChainBeforeTheTrustGateIsRefusedAtItsCapAndNothingIsPinned() = world {
        operator()
        for ((what, lie) in lies(ResponseCaps.CARD_CHAIN)) {
            val bob = device("bob-${what.replace(' ', '-')}")
            val tag = tag(bob)
            val rule = endless(WireRoute.INSTANCE, tag, lie)
            val before = snapshot(bob)
            val mark = proxy.mark()
            val gate = bob.trust.beginTrustGate(origin, TrustGateWording.TYPED_ADDRESS)
            assertTrue(gate !is FirstPin.NeedsTrustGate && gate !is FirstPin.Pinned, "$what: no Trust Gate from an endless chain: $gate")
            val direct = bob.client(origin).call(WireRoute.INSTANCE, decode = { error("nothing of it is decoded") })
            assertEquals(BODY_OVER_LIMIT, assertIs<WireResult.Refused>(direct, "$what: $direct").code)
            took(WireRoute.INSTANCE, mark, what)
            assertEquals(PinState.None, bob.trust.pinState(origin), "$what: nothing is pinned")
            assertEquals(before, snapshot(bob), "$what: nothing of the answer is kept")
            // The honest chain still pins.
            rule.remove()
            assertIs<FirstPin.NeedsTrustGate>(bob.trust.beginTrustGate(origin, TrustGateWording.TYPED_ADDRESS), what)
        }
    }

    @Test fun anEndlessPolicyIsRefusedAtItsCap() = world {
        operator()
        val ah = member("alice")
        for ((what, lie) in lies(ResponseCaps.of(WireRoute.CLIENT_POLICY))) {
            val rule = endless(WireRoute.CLIENT_POLICY, "alice", lie)
            val before = snapshot(ah)
            val mark = proxy.mark()
            val offer = ah.onboarding(origin).signupOffer()
            assertTrue(offer !is Fetched.Ok, "$what: $offer")
            val direct = ah.client(origin).call(WireRoute.CLIENT_POLICY, decode = { error("nothing of it is decoded") })
            assertEquals(BODY_OVER_LIMIT, assertIs<WireResult.Refused>(direct, "$what: $direct").code)
            took(WireRoute.CLIENT_POLICY, mark, what)
            assertEquals(before, snapshot(ah), "$what: nothing of the answer is kept")
            rule.remove()
        }
        assertIs<Fetched.Ok<*>>(ah.onboarding(origin).signupOffer(), "the honest policy still reads")
    }

    @Test fun anEndlessSyncIsRefusedAtItsCapAndTheCopyStaysAsItWas() = world {
        operator()
        val ah = member("alice")
        val a = account(ah)
        a.synced()
        val items = a.items(a.personalVaultId!!)
        for ((what, lie) in lies(ResponseCaps.SYNC)) {
            val rule = endless(WireRoute.SYNC, "alice", lie)
            val before = snapshot(ah)
            val mark = proxy.mark()
            val r = a.sync()
            assertTrue(r !is SyncOutcome.Synced, "$what: $r")
            took(WireRoute.SYNC, mark, what)
            assertEquals(before, snapshot(ah), "$what: nothing of the answer is kept")
            assertEquals(items, a.items(a.personalVaultId!!), "$what: the copy is unchanged")
            rule.remove()
        }
        a.synced()
    }

    @Test fun anEndlessLogPageIsRefusedAtItsCapAndTheVerifiedLogStaysAsItWas() = world {
        operator()
        val ah = member("alice")
        val bh = member("bob")
        val v = sharedVault(ah, bh)
        val b = account(bh)
        b.synced()
        val status = b.logs.status(v)
        for ((what, lie) in lies(ResponseCaps.LOG_PAGE)) {
            val rule = endless(WireRoute.LOG_FETCH, "bob", lie)
            val before = snapshot(bh)
            val mark = proxy.mark()
            b.logs.refresh(v, null, null, force = true)
            took(WireRoute.LOG_FETCH, mark, what)
            assertEquals(status, b.logs.status(v), "$what: the verified log is unchanged")
            assertEquals(before, snapshot(bh), "$what: nothing of the answer is kept")
            rule.remove()
        }
        b.synced()
        assertTrue(b.writeAllowed(v), "the shared vault still works")
    }
}
