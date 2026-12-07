package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.LockedScreen
import io.silencelen.andvari.core.app.QuickUnlockResult
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The engine's fake, keeping every quick unlock asked for and answering each one with a cancel. */
private class AwayApi(val fake: FakeAppApi) : AppApi by fake {
    val asked = ArrayList<LockedScreen>()

    override suspend fun quickUnlock(screen: LockedScreen): QuickUnlockResult {
        asked += screen
        return QuickUnlockResult.CANCELLED
    }
}

/**
 * The iPhone's model over a locked account that offers quick unlock, built in front, so the launch asks once and is
 * cancelled. Every change the screens' watcher hands is kept in [parts].
 */
private class AwayBed {
    /** The model's clock, in milliseconds; it stands until a test moves it. */
    var now = 0L
    val crashes = Crashes()
    val api = AwayApi(fake(FakeScene.LOCKED)).also { a ->
        a.fake.script.biometricAvailable = true
        a.fake.script.quickUnlock = true
        a.fake.publish()
    }
    val m: IphoneTrustModel = IphoneTrustModel(api, crashes.scope, JOIN_BASE, { now }, { false }, {}, { null }, {}).also {
        it.onSnapshot(api.snapshot)
    }
    val parts = ArrayList<IphoneScreenPart>()
    val screens = IphoneScreens(m, crashes.scope, { parts += it })

    fun seen() = m.onSnapshot(api.snapshot)

    fun shown(): LockedScreen = assertNotNull(api.snapshot.locked, "the bed: the lock screen is on show")

    /**
     * An unlock by the master password still running when [leave] is called, ending after it; the parts handed are
     * kept from the moment before it ends.
     */
    fun unlockEndingAfter(leave: (IphoneTrustModel) -> Unit) {
        assertEquals(1, api.asked.size, "the bed: the launch's ask")
        api.fake.script.holdNext()
        m.run({ unlock(shown(), FakeScenes.PASSWORD) })
        assertTrue(api.snapshot.busy, "the bed: the unlock is running")
        leave(m)
        assertEquals(AppPhase.LOCKED, api.snapshot.phase, "the bed: still locked as the unlock runs")
        parts.clear()
        api.fake.script.releaseHold()
    }

    /** Nothing of the vault was handed since the unlock ended: no content, no content's state, no content now. */
    fun nothingHanded(what: String) {
        assertNull(m.content.value, "$what: no content followed")
        assertFalse(IphoneScreenPart.CONTENT in parts, "$what: no content handed to the screens: $parts")
        assertFalse(IphoneScreenPart.CONTENT_STATE in parts, "$what: no row of the vault built: $parts")
        assertNull(m.contentNow(), "$what: no content handed now")
    }
}

/**
 * A vault that opens while the app is in the background is locked at once, before anything of it is handed: an
 * unlock still running when the app leaves never leaves the vault open behind it. A vault that opens while the app is
 * merely away, or in front, stays open.
 */
class IphoneOpensInBackgroundLocksTest {
    /** Attack: an unlock that ends during the trip to the background leaves the vault open behind the app. */
    @Test
    fun anUnlockEndingInTheBackgroundIsLockedBeforeAnythingIsHanded() {
        val b = AwayBed()
        b.unlockEndingAfter { it.backgrounded() }
        assertEquals(AppPhase.LOCKED, b.api.snapshot.phase, "locked while in the background")
        assertEquals(AppPhase.LOCKED, b.m.snapshots.value.phase, "the snapshot the model holds is locked")
        b.nothingHanded("in the background")
        b.seen()
        b.nothingHanded("a drawing in the background")
        assertEquals(1, b.api.asked.size, "nothing asked in the background")
        b.crashes.none()
    }

    /** Attack: a vault that opens while the app is merely away (a sheet, a banner) locked as if it had left. */
    @Test
    fun anUnlockEndingWhileMerelyAwayStaysOpen() {
        val b = AwayBed()
        b.unlockEndingAfter { it.wentAway() }
        assertEquals(AppPhase.UNLOCKED, b.api.snapshot.phase, "open while merely away")
        assertNotNull(b.m.content.value, "its content followed")
        b.m.returnedToForeground()
        b.seen()
        assertEquals(AppPhase.UNLOCKED, b.api.snapshot.phase, "still open at the return")
        assertNotNull(b.m.contentNow(), "its content handed in front")
        assertEquals(1, b.api.asked.size, "nothing asked over the open vault")
        b.crashes.none()
    }

    /** Attack: the return over a vault that opened in the background, open, or asking more than once. */
    @Test
    fun theReturnAfterAnUnlockEndingInTheBackgroundAsksOnceAndOnlyThen() {
        val b = AwayBed()
        b.unlockEndingAfter { it.backgrounded() }
        b.m.returnedToForeground()
        b.seen()
        assertEquals(AppPhase.LOCKED, b.api.snapshot.phase, "locked at the return")
        assertEquals(2, b.api.asked.size, "one ask at the return")
        assertSame(b.shown(), b.api.asked.last(), "with the lock on show")
        for (i in 0 until 4) {
            b.seen()
            b.m.tick()
        }
        assertEquals(2, b.api.asked.size, "no second ask")
        b.nothingHanded("after the return")
        b.crashes.none()
    }

    /** Attack: an unlock that ends in front locked, or asking by itself. */
    @Test
    fun anUnlockEndingInFrontStaysOpen() {
        val b = AwayBed()
        b.unlockEndingAfter { }
        assertEquals(AppPhase.UNLOCKED, b.api.snapshot.phase, "open in front")
        b.seen()
        b.m.tick()
        b.seen()
        assertEquals(AppPhase.UNLOCKED, b.api.snapshot.phase, "nothing locks it")
        assertNotNull(b.m.contentNow(), "its content handed")
        assertEquals(1, b.api.asked.size, "nothing asked")
        b.crashes.none()
    }
}
