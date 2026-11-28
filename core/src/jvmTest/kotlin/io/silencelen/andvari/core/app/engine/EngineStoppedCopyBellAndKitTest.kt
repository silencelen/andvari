package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.app.engine.RestoredStopRig.jumpNow
import io.silencelen.andvari.core.app.engine.RestoredStopRig.stoppedThroughCourse
import io.silencelen.andvari.core.app.engine.RestoredStopRig.unlock
import io.silencelen.andvari.core.client.items.BellLink
import io.silencelen.andvari.core.client.items.BellSocket
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * What a copy stopped at a jump of its server's change counter starts by itself: no bell (its ticket and socket), and no
 * fresh kit at an unlock. Each beside its twin on a copy that is not stopped, where it goes.
 */
class EngineStoppedCopyBellAndKitTest {
    private val crypto = createCryptoProvider()

    private val allowed = setOf(WireRoute.ACCOUNT_KEYS, WireRoute.ACCOUNT_RECOVERY_REQUESTS, WireRoute.REFRESH, WireRoute.LOGOUT, WireRoute.END_SESSION)

    private val ticket = """{"ticket":"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=","expiresInSeconds":30}"""

    /** A bell socket that records each socket it was asked to open, and opens none. */
    private class Bells : BellSocket {
        val opened = ArrayList<String>()
        override suspend fun <T> open(origin: String, ticket: String, block: suspend (BellLink) -> T): T? {
            opened += origin
            return null
        }
    }

    private fun bellOf(e: RestoredStopRig.Env): Bells = Bells().also { (e.app.engine.transport as BearerTransport).bell = it }

    /**
     * The bell already rings when the stop arrives: it is closed then, and while the copy stays stopped it does not start
     * again, at a return to the foreground or a network's return, nor at the next unlock: no ticket, no socket.
     */
    @Test fun theBellClosesWhenTheStopArrivesAndDoesNotStartOverAStoppedCopy() = runBlocking<Unit> {
        for (stopped in listOf(false, true)) {
            val e = RestoredStopRig.env(crypto)
            e.server.override[WireRoute.EVENTS_TICKET] = WireResult.Ok(ticket, 200)
            val bells = bellOf(e)
            e.copyAtRest()
            assertTrue(e.app.snapshot.account?.liveUpdates?.running == true, "the bell rings before the stop")
            if (stopped) e.jumpNow()
            e.server.seen.clear()
            bells.opened.clear()
            e.app.returnedToForeground()
            e.app.networkReturned()
            val runningAfterReturn = e.app.snapshot.account?.liveUpdates?.running
            e.app.lock()
            e.unlock()
            val tickets = e.server.seen.count { it == WireRoute.EVENTS_TICKET }
            val live = e.app.snapshot.account?.liveUpdates
            println("BELL stopped=$stopped tickets=$tickets bells=${bells.opened.size} running=$runningAfterReturn live=$live")
            if (stopped) {
                assertEquals(false, runningAfterReturn, "the bell is closed when the stop arrives")
                assertFalse(live?.running == true, "no bell is started over a stopped copy")
                assertEquals(0, tickets, "no ticket over a stopped copy")
                assertEquals(0, bells.opened.size, "no socket over a stopped copy")
            } else {
                assertTrue(tickets > 0, "a copy that is not stopped asks a ticket")
                assertTrue(bells.opened.isNotEmpty(), "and opens its socket")
            }
        }
    }

    /** The unlock of an account whose kit is not confirmed makes a fresh kit; over a stopped copy none, and it opens. */
    @Test fun theUnlockMakesNoKitOverAStoppedCopy() = runBlocking<Unit> {
        for (stopped in listOf(false, true)) {
            val e = RestoredStopRig.env(crypto)
            if (stopped) e.stoppedThroughCourse() else e.copyAtRest()
            e.instance.accounts.values.single().recoveryConfirmed = false
            e.app.lock()
            e.unlock()
            if (e.app.snapshot.phase == AppPhase.UNLOCKED) {
                e.app.lock()
                e.server.seen.clear()
                e.unlock()
            }
            val seen = e.server.seen.toList()
            println("KIT stopped=$stopped phase=${e.app.snapshot.phase} entry=${e.app.snapshot.entry} seen=$seen")
            if (stopped) {
                assertEquals(AppPhase.UNLOCKED, e.app.snapshot.phase, "a stopped copy opens all the same")
                assertEquals(emptyList(), seen.filter { it !in allowed }, "and makes no kit unasked")
            } else {
                assertEquals(AppPhase.ENTRY, e.app.snapshot.phase, "a copy that is not stopped shows a fresh kit first")
                assertTrue(e.app.snapshot.entry is EntryScreen.Kit)
            }
        }
    }
}
