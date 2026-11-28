package io.silencelen.andvari.core.app

import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/** The fake's stop at a jump of the server's counter is played only while the vault is open, as its script says. */
class FakeRestoredStopWhileLockedTest {
    private val lines = listOf(CopyKey.RESTORED_STOPPED, CopyKey.RESTORED_KEEP_SAVES, CopyKey.RESTORED_ASK_OPERATOR)

    /** The stop asked for while locked stops nothing: unlocked again, the account carries no stop. */
    @Test fun theStopAskedForWhileLockedStopsNothing() {
        val twin = FakeScenes.desktopAt(FakeScene.OPENED_OTHER_INSTANCE)
        twin.script.jumpStopsTheCopy()
        assertEquals(lines, assertNotNull(twin.snapshot.account).restoredStop.map { it.key }, "open: the copy stops")

        val app = FakeScenes.desktopAt(FakeScene.OPENED_OTHER_INSTANCE)
        app.lock()
        app.script.jumpStopsTheCopy()
        app.script.unlock()
        assertEquals(AppPhase.UNLOCKED, app.snapshot.phase)
        assertEquals(emptyList(), assertNotNull(app.snapshot.account).restoredStop)
    }

    /** "Keep me signed in" turned off while locked ends nothing: the stop holds at the unlock. */
    @Test fun theSwitchOffWhileLockedEndsNothing() {
        val twin = FakeScenes.desktopAt(FakeScene.OPENED_OTHER_INSTANCE)
        twin.script.jumpStopsTheCopy()
        twin.script.keepSignedInTurnedOff()
        assertEquals(emptyList(), assertNotNull(twin.snapshot.account).restoredStop, "open: the switch-off ends the stop")

        val app = FakeScenes.desktopAt(FakeScene.OPENED_OTHER_INSTANCE)
        app.script.jumpStopsTheCopy()
        app.lock()
        app.script.keepSignedInTurnedOff()
        app.script.unlock()
        assertEquals(lines, assertNotNull(app.snapshot.account).restoredStop.map { it.key })
    }
}
