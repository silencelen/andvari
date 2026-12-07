package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The person taps the print press of the kit on show: the page is handed as Swift asks for it at the tap. */
private fun pressPrintOn(screens: IphoneScreens, s: AppSnapshot) {
    val prefix = if (s.entry is EntryScreen.Kit) IphoneKitRows.ENTRY else IphoneKitRows.VAULT
    val rows = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
    val press = assertIs<IphoneRow.Press>(rows.single { it.id == prefix + "print" })
    assertNotNull(press.tap.page(), "the bed: a page is handed")
}

/** The journey's kit on its reveal, with the screens drawn over the model, so that the case can press the print press. */
private class PrintAwayBed(clock: HandClock = HandClock(), scene: FakeScene = FakeScene.KIT_REVEAL) {
    val b = KitBed(scene, clock = clock)
    val screens = IphoneScreens(b.m, b.crashes.scope, {})

    /** The person taps the kit's print press: the page is handed as Swift asks for it at the tap. */
    fun pressPrint() {
        b.seen()
        pressPrintOn(screens, b.api.snapshot)
    }

    /** The groups of the kit on show, read through the model's hold. */
    fun groups(): List<String> {
        val kit = assertNotNull(b.kit, "the bed: a kit")
        assertTrue(b.m.kitHold.reveal(kit), "the bed: the kit is drawn")
        return (0 until b.m.kitHold.groupCount).map { assertNotNull(b.m.kitHold.group(it)).concatToString() }
    }

    fun locked(what: String) {
        assertEquals(AppPhase.LOCKED, b.api.snapshot.phase, what)
    }
}

/** The engine's fake whose snapshots reach the model only when the case hands them on, as [PrintHeldBed.seen] does. */
private class PrintHeldSnapshots(val locks: Locks) : AppApi by locks {
    val shown = MutableStateFlow(locks.snapshot)

    override val snapshots: StateFlow<AppSnapshot> = shown
}

/**
 * The model over [scene] with a snapshot the model has not been handed yet, so that the trip is tried on what the
 * engine shows with no drawing of the model's taken first.
 */
private class PrintHeldBed(scene: FakeScene) {
    val crashes = Crashes()
    val clock = HandClock()
    val fake: FakeAppApi = fake(scene)
    val api = PrintHeldSnapshots(Locks(fake))
    val m: IphoneTrustModel = model(api, crashes, clock.read)
    val screens = IphoneScreens(m, crashes.scope, {})

    fun seen() {
        api.shown.value = api.snapshot
        m.onSnapshot(api.snapshot)
    }

    fun pressPrint() {
        seen()
        pressPrintOn(screens, api.snapshot)
    }
}

/**
 * The print of the recovery kit sends the app to the background (the phone's own screen lock while the print panel is
 * up): the trip does not lock the kit before the vault away, so the paper just printed stays the kit, within the kit's
 * own idle limit. A kit made in Settings locks with the open vault.
 */
class IphoneKitPrintAwayTest {
    /** Attack: the print's trip to the background locks the kit, and the next unlock makes a new one, so the paper is void. */
    @Test
    fun theTripOfThePrintKeepsTheSameKitBehindTheCover() {
        // Bounded: two ways the print panel leaves, with and without the inactive step first.
        for (inactiveFirst in listOf(false, true)) {
            val a = PrintAwayBed()
            val before = a.groups()
            val limit = assertNotNull(assertNotNull(a.b.kit).idleLockAfterMs, "$inactiveFirst: the bed: the kit's limit")
            a.pressPrint()
            if (inactiveFirst) a.b.m.wentAway()
            assertTrue(a.b.m.backgrounded(), "$inactiveFirst: the kit is covered at once")
            assertEquals(0, a.b.api.locks, "$inactiveFirst: nothing locks while away")
            a.b.clock.now += limit / 2
            a.b.m.returnedToForeground()
            a.b.seen()
            assertEquals(0, a.b.api.locks, "$inactiveFirst: nothing locks at the return")
            assertIs<EntryScreen.Kit>(a.b.api.snapshot.entry, "$inactiveFirst: the kit step stands")
            assertTrue(a.b.m.kitCovered.value, "$inactiveFirst: covered at the return")
            a.b.m.uncoverKit()
            a.b.seen()
            assertFalse(a.b.m.kitCovered.value, "$inactiveFirst: shown again")
            assertEquals(before, a.groups(), "$inactiveFirst: the same kit")
            a.b.crashes.none()
        }
    }

    /** Attack: the print's trip outlives the kit's limit in a suspended app, and the kit is on show again at the return. */
    @Test
    fun aReturnPastTheKitsLimitLocksInTheReturnItself() {
        val a = PrintAwayBed()
        val limit = assertNotNull(assertNotNull(a.b.kit).idleLockAfterMs, "the bed: the kit's limit")
        a.pressPrint()
        // A touch after the press: the kit's limit counts from it.
        a.b.clock.now += limit / 2
        a.b.m.touched()
        val touchedAt = a.b.clock.now
        a.b.m.backgrounded()
        assertEquals(0, a.b.api.locks, "the bed: nothing locked yet")
        a.b.clock.now = touchedAt + limit
        assertEquals(AppPhase.ENTRY, a.b.api.snapshot.phase, "the bed: nothing locked while away")
        a.b.m.returnedToForeground()
        assertEquals(1, a.b.api.locks, "locked in the return itself")
        a.locked("after the limit")
        a.b.crashes.none()
    }

    /** Attack: a clock that went back before the print's trip lets the kit through it. */
    @Test
    fun aClockThatWentBackLocksTheKitAtTheTrip() {
        val back = PrintAwayBed(HandClock(10_000L))
        back.pressPrint()
        back.b.clock.now = 9_000L
        back.b.m.backgrounded()
        back.locked("a clock that went back")
        back.b.crashes.none()
    }

    /** Attack: the trip after the print lets the open vault through once the kit step ended. */
    @Test
    fun theOpenVaultAfterTheKitStepLocksAtTheTrip() {
        val h = PrintHeldBed(FakeScene.KIT_REVEAL)
        h.pressPrint()
        val reveal = assertNotNull((h.api.snapshot.entry as? EntryScreen.Kit)?.kit, "the bed: the kit")
        assertTrue(h.m.kitHold.reveal(reveal), "the bed: the kit is drawn")
        val groups = (0 until h.m.kitHold.groupCount).map { assertNotNull(h.m.kitHold.group(it)).copyOf() }
        h.m.act { this.kit.proceedToConfirm(reveal) }
        h.seen()
        val confirm = assertNotNull((h.api.snapshot.entry as? EntryScreen.Kit)?.kit, "the bed: the kit to type back")
        h.m.kitHold.startTyping(confirm)
        confirm.groupsToType.forEachIndexed { i, g -> h.m.kitHold.type(confirm, i, groups[g - 1]) }
        h.m.confirmTypedKit(confirm)
        assertFalse(h.api.snapshot.entry is EntryScreen.Kit, "the bed: the kit step ended")
        assertEquals(null, h.api.snapshot.account?.kit, "the bed: no kit with the vault open")
        assertEquals(AppPhase.UNLOCKED, h.api.snapshot.phase, "the bed: the vault is open")
        h.m.backgrounded()
        assertEquals(AppPhase.LOCKED, h.api.snapshot.phase, "the trip with no kit on show")
        assertEquals(1, h.api.locks.locks)
        h.crashes.none()
    }

    /** Attack: the print of a kit made in Settings lets the open vault, and its content, through the trip unlocked. */
    @Test
    fun aKitFromSettingsLocksWithTheVaultOnThePrintsTrip() {
        val a = PrintAwayBed(scene = FakeScene.VAULTS)
        a.b.m.run({ recovery.makeKit(FakeScenes.PASSWORD) })
        a.b.seen()
        assertNotNull(a.b.api.snapshot.account?.kit, "the bed: a kit made in Settings")
        assertEquals(AppPhase.UNLOCKED, a.b.api.snapshot.phase, "the bed: the vault is open")
        a.pressPrint()
        assertTrue(a.b.m.backgrounded(), "the kit is covered at once")
        a.locked("the trip after the print of a kit from Settings")
        assertEquals(1, a.b.api.locks)
        a.b.crashes.none()
    }
}
