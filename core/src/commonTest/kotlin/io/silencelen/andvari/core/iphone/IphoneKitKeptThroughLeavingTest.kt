package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.KitScreen
import io.silencelen.andvari.core.app.KitStep
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The journey's kit before the vault opens, with the screens drawn over the model, and its own idle limit at hand. */
private class LeavingBed(scene: FakeScene = FakeScene.KIT_REVEAL) {
    val b = KitBed(scene)
    val screens = IphoneScreens(b.m, b.crashes.scope, {})

    init {
        b.seen()
        b.m.tick()
    }

    /** The kit's own idle limit, as the engine gives it. */
    val limit: Long get() = assertNotNull(assertNotNull(b.kit, "the bed: a kit").idleLockAfterMs, "the bed: the kit's limit")

    /** The groups of the kit on show, read through the model's hold. */
    fun groups(): List<String> {
        val kit = assertNotNull(b.kit, "the bed: a kit")
        assertTrue(b.m.kitHold.reveal(kit), "the bed: the kit is drawn")
        return (0 until b.m.kitHold.groupCount).map { assertNotNull(b.m.kitHold.group(it)).concatToString() }
    }

    /** The ids of the rows the screens build now. */
    fun rowIds(): List<String> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }.map { it.id }

    fun locked(what: String) {
        assertEquals(AppPhase.LOCKED, b.api.snapshot.phase, what)
    }

    /** The kit on show moved to its confirm step, with every group it asks for typed right through the hold. */
    fun typedOnConfirm(): KitScreen {
        val reveal = assertNotNull(b.kit, "the bed: a kit")
        val typed = groups().map { it.toCharArray() }
        b.m.act { this.kit.proceedToConfirm(reveal) }
        b.seen()
        val confirm = assertNotNull(b.kit, "the bed: a kit to confirm")
        assertEquals(KitStep.CONFIRM, confirm.step, "the bed: the confirm step")
        b.m.kitHold.startTyping(confirm)
        confirm.groupsToType.forEachIndexed { i, g -> b.m.kitHold.type(confirm, i, typed[g - 1]) }
        return confirm
    }

    /** No row of the kit step, the lock screen drawn, and no row or content of the vault. */
    fun lockScreenOnly(what: String) {
        val ids = rowIds()
        assertTrue(ids.none { it.startsWith(IphoneKitRows.ENTRY) }, "$what: no row of the kit step: $ids")
        assertTrue(ids.any { it.startsWith("lock.") }, "$what: the lock screen: $ids")
        assertTrue(ids.none { it.startsWith("vault.") }, "$what: no row of the vault: $ids")
        assertNull(b.m.content.value, "$what: no content handed")
        assertNull(b.m.contentNow(), "$what: no content handed now")
    }
}

/**
 * A recovery kit shown before the vault opens is kept through a trip to the background: it is covered at once, its own
 * idle limit keeps running while the app is away, and a return in time shows the same kit behind the cover. A limit
 * that ran out locks, at the trip or at the return. Every other trip to the background locks at once.
 */
class IphoneKitKeptThroughLeavingTest {
    /** Attack: the person leaves to read the kit just saved, and the return finds another kit, or the old one in the clear. */
    @Test
    fun aReturnInsideTheLimitShowsTheSameKitBehindTheCover() {
        val a = LeavingBed()
        val before = a.groups()
        val entry = a.b.api.snapshot.entry
        assertIs<EntryScreen.Kit>(entry, "the bed: the kit before the vault")
        assertTrue(a.b.m.backgrounded(), "the kit is covered at once")
        assertEquals(0, a.b.api.locks, "nothing locks at the trip")
        a.b.clock.now += a.limit / 2
        a.b.m.returnedToForeground()
        a.b.seen()
        a.b.m.tick()
        assertEquals(0, a.b.api.locks, "nothing locks at the return")
        assertEquals(AppPhase.ENTRY, a.b.api.snapshot.phase)
        assertSame(entry, a.b.api.snapshot.entry, "the same kit step, not a new one")
        assertTrue(a.b.m.kitCovered.value, "the cover stands at the return")
        assertEquals(0, a.b.m.kitHold.groupCount, "nothing of the kit is held under the cover")
        a.b.m.uncoverKit()
        a.b.seen()
        assertFalse(a.b.m.kitCovered.value, "shown again after the press")
        assertEquals(before, a.groups(), "the same kit")
        a.b.crashes.none()
    }

    /** Attack: the app stays away past the kit's limit and the kit is drawn again at the return. */
    @Test
    fun aReturnPastTheLimitLocksBeforeAnyRowOfTheKitIsBuilt() {
        val a = LeavingBed()
        val limit = a.limit
        a.b.m.backgrounded()
        assertEquals(0, a.b.api.locks, "the bed: nothing locked at the trip")
        a.b.clock.now += limit
        assertEquals(AppPhase.ENTRY, a.b.api.snapshot.phase, "the bed: nothing locked while away")
        a.b.m.returnedToForeground()
        assertEquals(1, a.b.api.locks, "locked in the return itself")
        a.locked("after the limit")
        a.b.seen()
        assertTrue(a.rowIds().none { it.startsWith(IphoneKitRows.ENTRY) }, "no row of the kit")
        assertEquals(0, a.b.m.kitHold.groupCount, "no group of the kit held")
        assertNull(a.b.m.kitHold.qrPayload(), "no code of the kit held")
        assertNull(a.b.m.content.value, "no content handed")
        assertNull(a.b.kit, "no kit on show")
        a.b.crashes.none()
    }

    /** Attack: a trip taken once the kit's limit is due keeps the kit for the return. */
    @Test
    fun aLimitAlreadyDueLocksAtTheTrip() {
        val a = LeavingBed()
        a.b.clock.now += a.limit
        a.b.m.backgrounded()
        a.locked("the limit was due at the trip")
        assertEquals(1, a.b.api.locks)
        a.b.crashes.none()
    }

    /**
     * Attack: a trip or a return starts the kit's count again, so that trips in a row keep the kit past its limit. The
     * limit counts from the last touch before the first trip, whatever trips come after it.
     */
    @Test
    fun tripsInARowDoNotPushTheLimitOut() {
        // Bounded: two returns, one just inside the limit and one at it.
        for (over in listOf(false, true)) {
            val a = LeavingBed()
            val limit = a.limit
            a.b.clock.now = limit / 4
            a.b.m.touched()
            val lastTouch = a.b.clock.now
            a.b.clock.now = limit / 2
            a.b.m.backgrounded()
            a.b.clock.now = limit * 5 / 8
            a.b.m.returnedToForeground()
            a.b.seen()
            a.b.m.tick()
            assertEquals(0, a.b.api.locks, "$over: the bed: the first return keeps the kit")
            a.b.clock.now = limit * 3 / 4
            a.b.m.backgrounded()
            assertEquals(0, a.b.api.locks, "$over: the bed: the second trip keeps the kit")
            a.b.clock.now = lastTouch + limit - (if (over) 0L else 1L)
            a.b.m.returnedToForeground()
            a.b.seen()
            if (over) {
                a.locked("$over: past the limit counted from the last touch")
                assertEquals(1, a.b.api.locks, "$over: one lock")
            } else {
                assertEquals(0, a.b.api.locks, "$over: inside the limit")
                assertIs<EntryScreen.Kit>(a.b.api.snapshot.entry, "$over: the kit step stands")
                assertTrue(a.b.m.kitCovered.value, "$over: covered, no press since")
            }
            a.b.crashes.none()
        }
    }

    /** Attack: the print or the leaving of a kit made in Settings lets the open vault through the trip unlocked. */
    @Test
    fun aKitMadeInSettingsLocksWithTheVaultAtTheTrip() {
        val a = LeavingBed(FakeScene.VAULTS)
        a.b.m.run({ recovery.makeKit(FakeScenes.PASSWORD) })
        a.b.seen()
        assertNotNull(a.b.api.snapshot.account?.kit, "the bed: a kit made in Settings")
        assertEquals(AppPhase.UNLOCKED, a.b.api.snapshot.phase, "the bed: the vault is open")
        assertTrue(a.b.m.backgrounded(), "the kit is covered at once")
        a.locked("the trip of a kit from Settings")
        assertEquals(1, a.b.api.locks)
        a.b.crashes.none()
    }

    /** Attack: the wider keep lets the open vault, or a verified recovery's new-password step, wait in the background. */
    @Test
    fun theOpenVaultLocksAndTheNewPasswordStepStartsOverAtTheTrip() {
        val open = LeavingBed(FakeScene.VAULTS)
        assertNull(open.b.kit, "the bed: no kit")
        assertEquals(AppPhase.UNLOCKED, open.b.api.snapshot.phase, "the bed: the vault is open")
        open.b.m.backgrounded()
        open.locked("the open vault")
        assertEquals(1, open.b.api.locks)
        open.b.crashes.none()

        val replace = KitBed(FakeScene.REPLACE_PASSWORD)
        replace.seen()
        assertIs<EntryScreen.ReplacePassword>(replace.api.snapshot.entry, "the bed: the new-password step")
        replace.m.backgrounded()
        assertFalse(replace.api.snapshot.entry is EntryScreen.ReplacePassword, "started over")
        assertFalse(replace.api.snapshot.phase == AppPhase.UNLOCKED, "nothing opened")
        replace.crashes.none()
    }

    /** Attack: a link held over the kit opens over it after the trip, or the trip drops the kit step under it. */
    @Test
    fun aLinkHeldOverTheKitStaysHeldThroughTheTrip() {
        val a = LeavingBed()
        a.b.m.openLink(a.b.fake.script.connectInvite(a.b.fake.script.publicInstance, "Cy"))
        assertNotNull(a.b.m.heldLink, "the bed: a link never opens over the kit")
        val entry = assertIs<EntryScreen.Kit>(a.b.api.snapshot.entry, "the bed: the kit step")
        a.b.m.backgrounded()
        a.b.clock.now += 1_000L
        a.b.m.returnedToForeground()
        a.b.seen()
        assertNotNull(a.b.m.heldLink, "the link is still held")
        assertSame(entry, a.b.api.snapshot.entry, "the kit step is intact")
        assertEquals(0, a.b.api.locks)
        a.b.crashes.none()
    }

    /** Attack: the step on which the kit was not made waits in the background, with the master password typed into it. */
    @Test
    fun theStepOfAKitNotMadeLocksAtTheTripAndKeepsNoTypedText() {
        val a = LeavingBed(FakeScene.KIT_NOT_MADE)
        assertEquals(KitStep.NOT_MADE, assertNotNull(a.b.kit, "the bed: a kit").step, "the bed: not made")
        val field = IphoneKitRows.ENTRY + "password"
        assertTrue(field in a.rowIds(), "the bed: the field is drawn")
        val typed = "words typed before the trip"
        a.screens.typed(field, typed)
        a.b.m.backgrounded()
        a.locked("locked at the trip")
        assertEquals(1, a.b.api.locks, "one lock, at the trip")
        a.b.m.returnedToForeground()
        a.b.seen()
        a.lockScreenOnly("after the return")
        assertTrue(a.screens.form.keptTexts.values.none { it.contains(typed) }, "the typed text is kept nowhere")
        assertNull(a.b.kit, "no kit on show")
        a.b.crashes.none()
    }

    /** Attack: the step on which the kit is being made waits in the background, and the kit made meanwhile is drawn. */
    @Test
    fun theStepOfAKitBeingMadeLocksAtTheTripAndTheKitMadeAfterIsNeverDrawn() {
        val a = LeavingBed(FakeScene.KIT_MAKING)
        assertEquals(KitStep.MAKING, assertNotNull(a.b.kit, "the bed: a kit").step, "the bed: making")
        a.b.m.backgrounded()
        a.locked("locked at the trip")
        assertEquals(1, a.b.api.locks, "one lock, at the trip")
        a.b.fake.script.finishKitCommit()
        a.locked("still locked once the engine published")
        assertEquals(0, a.b.m.kitHold.groupCount, "no group of a kit held in the background")
        a.b.m.returnedToForeground()
        a.b.seen()
        a.lockScreenOnly("after the return")
        assertEquals(0, a.b.m.kitHold.groupCount, "no group of a kit held")
        assertNull(a.b.m.kitHold.qrPayload(), "no code of a kit held")
        a.b.crashes.none()
    }

    /** Attack: the confirm step, with groups typed, is locked or replaced by a trip of the person to read the kit. */
    @Test
    fun theConfirmStepWithGroupsTypedIsKeptCoveredUntilThePress() {
        val a = LeavingBed()
        val limit = a.limit
        a.typedOnConfirm()
        val entry = assertIs<EntryScreen.Kit>(a.b.api.snapshot.entry, "the bed: the kit step")
        assertTrue(a.b.m.backgrounded(), "covered at once")
        assertEquals(0, a.b.api.locks, "nothing locks at the trip")
        a.b.clock.now += limit / 2
        a.b.m.returnedToForeground()
        a.b.seen()
        a.b.m.tick()
        assertEquals(0, a.b.api.locks, "nothing locks at the return")
        assertSame(entry, a.b.api.snapshot.entry, "the same kit step")
        assertTrue(a.b.m.kitCovered.value, "covered at the return")
        a.b.m.uncoverKit()
        a.b.seen()
        assertFalse(a.b.m.kitCovered.value, "shown after the press")
        assertSame(entry, a.b.api.snapshot.entry, "still the same kit step")
        assertEquals(KitStep.CONFIRM, assertNotNull(a.b.kit).step, "on its confirm step")
        a.b.crashes.none()
    }

    /** Attack: a confirm answered while the app is in the background leaves the vault open behind it. */
    @Test
    fun aConfirmAnsweredInTheBackgroundLocksTheVaultItOpens() = confirmAnsweredInTheBackground(pastLimit = false)

    /** Attack: the same, with the return past the kit's limit: the vault shows at the return. */
    @Test
    fun aConfirmAnsweredInTheBackgroundLocksTheVaultPastTheLimitToo() = confirmAnsweredInTheBackground(pastLimit = true)

    private fun confirmAnsweredInTheBackground(pastLimit: Boolean) {
        val a = LeavingBed()
        val limit = a.limit
        val confirm = a.typedOnConfirm()
        a.b.fake.script.holdNext()
        a.b.m.confirmTypedKit(confirm)
        assertTrue(a.b.fake.script.holding, "the bed: the confirm awaits the engine")
        a.b.m.backgrounded()
        assertEquals(0, a.b.api.locks, "the bed: the confirm step is kept at the trip")
        assertEquals(AppPhase.ENTRY, a.b.api.snapshot.phase, "the bed: nothing opened yet")
        a.b.fake.script.releaseHold()
        assertEquals(1, a.b.api.locks, "the vault the answer opened is locked at once")
        a.locked("locked before any return")
        assertNull(a.b.m.content.value, "no content handed in the background")
        a.b.clock.now += if (pastLimit) limit else limit / 2
        a.b.m.returnedToForeground()
        a.b.seen()
        a.locked("locked at the return")
        assertEquals(1, a.b.api.locks, "one lock")
        a.lockScreenOnly("at the return")
        a.b.crashes.none()
    }
}
