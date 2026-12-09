package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.KitApi
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.KitScreen
import io.silencelen.andvari.core.app.KitStep
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The engine's fake, keeping each kit asked to show again and each confirm with its groups. */
private class AgainRecorder(val inner: FaultyEngine) : AppApi by inner {
    val shownAgain = ArrayList<KitScreen>()
    val confirmed = ArrayList<Pair<KitScreen, List<String>>>()

    override val kit: KitApi = object : KitApi by inner.kit {
        override fun showKitAgain(screen: KitScreen) {
            shownAgain += screen
            inner.kit.showKitAgain(screen)
        }

        override suspend fun confirmKit(screen: KitScreen, typedGroups: List<String>): KitConfirmResult {
            confirmed += screen to typedGroups.toList()
            return inner.kit.confirmKit(screen, typedGroups)
        }
    }
}

/** The iPhone's model and screens over a kit, in the journey or with a vault open. */
private class AgainBed(scene: FakeScene) {
    val crashes = Crashes()
    val clock = HandClock()
    val faulty = FaultyEngine(fake(scene))
    val api = AgainRecorder(faulty)
    val m = model(api, crashes, clock.read)
    val screens = IphoneScreens(m, crashes.scope, {})

    fun seen() = m.onSnapshot(api.snapshot)

    val kit: KitScreen? get() = (api.snapshot.entry as? EntryScreen.Kit)?.kit ?: api.snapshot.account?.kit

    fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }

    fun ids(): List<String> = all().map { it.id }.filter { !it.startsWith("frame.") }

    fun press(id: String): IphoneRow.Press = all().filterIsInstance<IphoneRow.Press>().single { it.id == id }

    /** Every press of the kit's page, the frame's left out. */
    fun presses(): List<IphoneRow.Press> = all().filterIsInstance<IphoneRow.Press>().filter { !it.id.startsWith("frame.") }

    fun fields(p: String): List<String> = List(assertNotNull(kit).groupsToType.size.coerceAtMost(11)) { p + "group" + it }

    /** Sign in with the vault open and make a kit in Settings, which stands on its reveal. */
    fun vaultReveal() {
        m.run({ recovery.makeKit(FakeScenes.PASSWORD) })
        seen()
        assertEquals(KitStep.REVEAL, assertNotNull(api.snapshot.account?.kit, "the bed: a kit with the vault open").step, "the bed: the reveal")
    }

    /** Sign in with the vault open, make a kit in Settings and take it from its reveal to its confirm; its groups. */
    fun vaultConfirm(): List<String> {
        vaultReveal()
        return confirmFromReveal()
    }

    /** The kit on show taken by the engine from its reveal to its confirm; its groups, read past the model. */
    fun confirmFromReveal(): List<String> {
        val k = assertNotNull(kit, "the bed: a kit")
        val groups = assertNotNull(api.inner.kit.kitDocument(k), "the bed: a document").groups
        faulty.kit.proceedToConfirm(k)
        seen()
        assertEquals(KitStep.CONFIRM, assertNotNull(kit).step, "the bed: the confirm")
        return groups
    }

    /** The right groups to type for the kit on show, taken from all its [groups], in the order of the fields. */
    fun right(groups: List<String>): List<String> = assertNotNull(kit).groupsToType.map { groups[it - 1] }

    /** The app leaves by [leave] and comes back. */
    fun leaveAndReturn(leave: String) {
        if (leave == WENT_AWAY) m.wentAway() else m.backgrounded()
        seen()
        m.returnedToForeground()
        seen()
    }
}

private const val WENT_AWAY = "an excursion"
private const val BACKGROUNDED = "a trip to the background"

/**
 * The step that asks for groups of the kit: the kit is shown nowhere from it. The check proves that the person can read
 * the kit from where they saved it, so they leave the app to read it and come back to the same step, its fields kept.
 */
class IphoneKitVerifyShowAgainTest {
    private val asTyped = listOf(" aB-1", "Cd 2 ", "eF3")

    private fun homes(): List<Pair<String, AgainBed>> = listOf(
        IphoneKitRows.ENTRY to AgainBed(FakeScene.KIT_CONFIRM),
        IphoneKitRows.VAULT to AgainBed(FakeScene.VAULTS).also { it.vaultConfirm() },
    )

    private fun noWayBack(ids: List<String>): Boolean = ids.none { it.endsWith("again") || it.endsWith("showAgain") }

    /** Attack: a press back to the kit, or any row but the title, the fields and the main press, stands on the step. */
    @Test
    fun withNoWrongEntryTheStepIsTheTitleTheFieldsAndTheConfirmAndNoPressBack() {
        for ((p, b) in homes()) {
            val kit = assertNotNull(b.kit)
            assertEquals(0, kit.failedTries, "$p: the bed: no wrong entry")
            val expected = listOf(p + "title") + b.fields(p) + listOf(p + "confirm")
            assertEquals(expected, b.ids(), p)
            assertTrue(noWayBack(b.ids()), "$p: no way back: ${b.ids()}")
            b.crashes.none()
        }
    }

    /** Attack: after a wrong entry a press back to the kit comes, or the tries line leaves its place above the fields. */
    @Test
    fun afterAWrongEntryTheTriesLineStandsBetweenTheTitleAndTheFieldsAndNoPressBack() {
        for ((p, b) in homes()) {
            b.press(p + "confirm").tap.press(b.fields(p).associateWith { "x" })
            b.seen()
            assertEquals(1, assertNotNull(b.kit).failedTries, "$p: the bed: one wrong entry")
            val expected = listOf(p + "title", p + "tries", p + "checkSaid") + b.fields(p) + listOf(p + "confirm")
            assertEquals(expected, b.ids(), p)
            assertTrue(noWayBack(b.ids()), "$p: no way back: ${b.ids()}")
            b.crashes.none()
        }
    }

    /**
     * Attack: a press but the main one stands, or a tap on any press of the step shows the kit again or lifts a cover.
     * Every press is tapped with its fields empty, so the main one asks nothing; the engine records a show again, and the
     * idle warning stands witness for a lifted cover, whose touch would end it.
     */
    @Test
    fun theConfirmIsTheOnlyPressAndNoTapShowsTheKitAgainOrUncovers() {
        for ((p, b) in homes()) {
            val presses = b.presses()
            assertEquals(listOf(p + "confirm"), presses.map { it.id }, p)
            assertEquals(IphonePressStyle.MAIN, presses.single().style, p)
            val kit = assertNotNull(b.kit)
            b.clock.now = assertNotNull(kit.idleLockAfterMs, "$p: the bed: a limit") - assertNotNull(kit.idleWarnBeforeMs, "$p: the bed: a warning")
            b.m.tick()
            assertNotNull(b.m.kitIdleWarning.value, "$p: the bed: the idle warning")
            for (press in presses) press.tap.press(emptyMap())
            b.seen()
            assertTrue(b.api.shownAgain.isEmpty(), "$p: no tap shows the kit again")
            assertTrue(b.api.confirmed.isEmpty(), "$p: empty fields ask nothing")
            assertNotNull(b.m.kitIdleWarning.value, "$p: no tap lifts a cover (its touch would end the warning)")
            assertFalse(b.m.kitCovered.value, p)
            assertEquals(KitStep.CONFIRM, assertNotNull(b.kit).step, "$p: still the check")
            b.crashes.none()
        }
    }

    /**
     * Attack: a leave at the check covers it, lets its fields go or draws other rows, so the person who left to read the
     * kit they saved cannot finish. The typed text lives in the phone's own field, which keeps it while the same field
     * stands under the same page and is never let go: the fields' reset counts stand still.
     */
    @Test
    fun theCheckKeepsItsFieldsThroughALeaveAndTheRightGroupsThenConfirmTheKit() {
        val roads: List<Triple<String, String, () -> Pair<AgainBed, List<String>>>> = listOf(
            Triple(WENT_AWAY, IphoneKitRows.ENTRY) { AgainBed(FakeScene.KIT_REVEAL).let { it to it.confirmFromReveal() } },
            Triple(BACKGROUNDED, IphoneKitRows.ENTRY) { AgainBed(FakeScene.KIT_REVEAL).let { it to it.confirmFromReveal() } },
            Triple(WENT_AWAY, IphoneKitRows.VAULT) { AgainBed(FakeScene.VAULTS).let { it to it.vaultConfirm() } },
        )
        for ((leave, p, make) in roads) {
            val (b, groups) = make()
            val what = "$p, $leave"
            val f = b.fields(p)
            val page = b.screens.rows.screenKey
            val resets = f.map { b.screens.form.resetOf(it) }
            b.leaveAndReturn(leave)
            assertFalse(b.m.kitCovered.value, "$what: not covered")
            assertEquals(listOf(p + "title") + f + listOf(p + "confirm"), b.ids(), what)
            assertEquals(page, b.screens.rows.screenKey, "$what: the same page")
            assertEquals(resets, f.map { b.screens.form.resetOf(it) }, "$what: no field let go")
            val right = b.right(groups)
            b.press(p + "confirm").tap.press(f.mapIndexed { i, id -> id to right[i] }.toMap())
            b.seen()
            assertEquals(right, b.api.confirmed.single().second, "$what: the groups as typed")
            assertTrue(b.kit == null || b.kit?.step != KitStep.CONFIRM, "$what: the kit is confirmed")
            b.crashes.none()
        }
    }

    /** Attack: after the return at the check a touch counts for nothing, so the kit's idle limit runs on from before the leave. */
    @Test
    fun afterTheReturnATouchCountsAndTheKitsIdleLimitRunsFromIt() {
        for (leave in listOf(WENT_AWAY, BACKGROUNDED)) {
            val b = AgainBed(FakeScene.KIT_CONFIRM)
            val limit = assertNotNull(assertNotNull(b.kit).idleLockAfterMs, "$leave: the bed: a limit")
            b.leaveAndReturn(leave)
            val touch = limit / 2
            b.clock.now = touch
            b.m.touched()
            b.clock.now = touch + limit - 1
            b.m.tick()
            b.seen()
            assertEquals(KitStep.CONFIRM, (b.api.snapshot.entry as? EntryScreen.Kit)?.kit?.step, "$leave: not locked before the limit counted from the touch")
            b.clock.now = touch + limit
            b.m.tick()
            b.seen()
            assertFalse(b.api.snapshot.entry is EntryScreen.Kit, "$leave: locked at the limit counted from the touch")
            b.crashes.none()
        }
    }

    /** Attack: a leave at the reveal no longer covers the kit or leaves it held. */
    @Test
    fun atTheRevealALeaveStillCoversTheKitAndWipesTheHold() {
        val roads: List<Triple<String, String, () -> AgainBed>> = listOf(
            Triple(WENT_AWAY, IphoneKitRows.ENTRY) { AgainBed(FakeScene.KIT_REVEAL) },
            Triple(BACKGROUNDED, IphoneKitRows.ENTRY) { AgainBed(FakeScene.KIT_REVEAL) },
            Triple(WENT_AWAY, IphoneKitRows.VAULT) { AgainBed(FakeScene.VAULTS).also { it.vaultReveal() } },
        )
        for ((leave, p, make) in roads) {
            val b = make()
            val what = "$p, $leave"
            assertTrue(p + "groups" in b.ids(), "$what: the bed: the kit drawn")
            assertNotNull(b.m.kitHold.group(0), "$what: the bed: held")
            b.leaveAndReturn(leave)
            assertTrue(b.m.kitCovered.value, "$what: covered")
            assertEquals(listOf(p + "covered", p + "showAgain"), b.ids(), "$what: the cover's line and its press")
            assertEquals(null, b.m.kitHold.group(0), "$what: the hold wiped")
            b.crashes.none()
        }
    }

    /** Attack: with the vault open, a trip to the background at the check no longer locks. */
    @Test
    fun withTheVaultOpenATripToTheBackgroundAtTheCheckLocks() {
        val b = AgainBed(FakeScene.VAULTS)
        b.vaultConfirm()
        b.m.backgrounded()
        b.seen()
        assertEquals(AppPhase.LOCKED, b.api.snapshot.phase, "locked at the trip")
        b.m.returnedToForeground()
        b.seen()
        assertEquals(AppPhase.LOCKED, b.api.snapshot.phase, "still locked at the return")
        assertTrue(b.ids().none { it.startsWith(IphoneKitRows.VAULT) }, "no kit drawn: ${b.ids()}")
        b.crashes.none()
    }

    /** Attack: while the engine is busy the main press asks again, or a tap on any press of the step asks anything. */
    @Test
    fun whileTheEngineIsBusyTheConfirmIsOffAndNoTapAsks() {
        val b = AgainBed(FakeScene.KIT_CONFIRM)
        val p = IphoneKitRows.ENTRY
        val f = b.fields(p)
        val texts = f.mapIndexed { i, id -> id to asTyped[i] }.toMap()
        b.faulty.fake.script.holdNext()
        b.press(p + "confirm").tap.press(texts)
        assertTrue(b.api.snapshot.busy, "the bed: awaited")
        b.seen()
        val presses = b.presses()
        assertEquals(listOf(p + "confirm"), presses.map { it.id }, "the only press")
        assertFalse(presses.single().enabled, "off while busy")
        for (press in presses) press.tap.press(texts)
        b.faulty.fake.script.releaseHold()
        b.seen()
        assertTrue(b.api.shownAgain.isEmpty(), "a tap while busy shows nothing again")
        assertEquals(1, b.api.confirmed.size, "only the confirm of the bed")
        b.crashes.none()
    }

    @Test
    fun aTapOnTheConfirmHandsTheGroupsInTheOrderOfTheFields() {
        val b = AgainBed(FakeScene.KIT_CONFIRM)
        val p = IphoneKitRows.ENTRY
        val kit = assertNotNull(b.kit)
        val f = b.fields(p)
        assertEquals(asTyped.size, f.size, "the bed: one typed group per field")
        val confirm = b.press(p + "confirm")
        assertEquals(f, confirm.sends, "it sends every field, in order")
        confirm.tap.press(f.reversed().associateWith { asTyped[f.indexOf(it)] })
        b.seen()
        val one = b.api.confirmed.single()
        assertSame(kit, one.first, "the kit of the tap")
        assertEquals(asTyped, one.second, "the groups in the order of the fields")
        assertTrue(b.api.shownAgain.isEmpty(), "no show again asked")
        b.crashes.none()
    }
}
