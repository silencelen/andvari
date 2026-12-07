package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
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

    fun fields(p: String): List<String> = List(assertNotNull(kit).groupsToType.size.coerceAtMost(11)) { p + "group" + it }

    /** Sign in with the vault open, make a kit in Settings and take it from its reveal to its confirm. */
    fun vaultConfirm() {
        m.run({ recovery.makeKit(FakeScenes.PASSWORD) })
        seen()
        val k = assertNotNull(api.snapshot.account?.kit, "the bed: a kit with the vault open")
        faulty.kit.proceedToConfirm(k)
        seen()
        assertEquals(KitStep.CONFIRM, assertNotNull(kit).step, "the bed: the confirm")
    }
}

/** The step that asks for groups of the kit: the press back to the kit stands under the title, above the fields. */
class IphoneKitVerifyShowAgainTest {
    private val asTyped = listOf(" aB-1", "Cd 2 ", "eF3")

    private fun homes(): List<Pair<String, AgainBed>> = listOf(
        IphoneKitRows.ENTRY to AgainBed(FakeScene.KIT_CONFIRM),
        IphoneKitRows.VAULT to AgainBed(FakeScene.VAULTS).also { it.vaultConfirm() },
    )

    @Test
    fun withNoWrongEntryThePressBackStandsUnderTheTitleAndTheConfirmLast() {
        for ((p, b) in homes()) {
            val kit = assertNotNull(b.kit)
            assertEquals(0, kit.failedTries, "$p: the bed: no wrong entry")
            val expected = listOf(p + "title", p + "again") + b.fields(p) + listOf(p + "confirm")
            assertEquals(expected, b.ids(), p)
            assertEquals(p + "confirm", b.ids().last(), p)
            b.crashes.none()
        }
    }

    @Test
    fun afterAWrongEntryTheTriesLineStandsBetweenTheTitleAndThePressBack() {
        val b = AgainBed(FakeScene.KIT_CONFIRM)
        val p = IphoneKitRows.ENTRY
        b.press(p + "confirm").tap.press(b.fields(p).associateWith { "x" })
        b.seen()
        assertEquals(1, assertNotNull(b.kit).failedTries, "the bed: one wrong entry")
        val expected = listOf(p + "title", p + "tries", p + "again") + b.fields(p) + listOf(p + "confirm")
        assertEquals(expected, b.ids())
        b.crashes.none()
    }

    @Test
    fun thePressBackIsTheSecondPressAndTheConfirmTheMainOneAndNoOtherPressStands() {
        for ((p, b) in homes()) {
            val presses = b.all().filterIsInstance<IphoneRow.Press>().filter { !it.id.startsWith("frame.") }
            assertEquals(listOf(p + "again", p + "confirm"), presses.map { it.id }, p)
            val again = b.press(p + "again")
            assertEquals(IphonePressStyle.SECOND, again.style, p)
            assertEquals(IphoneText.ph(IphonePlaceholder.KIT_SHOW_AGAIN).shown(), again.label.shown(), p)
            assertTrue(again.enabled, p)
            assertEquals(IphonePressStyle.MAIN, b.press(p + "confirm").style, p)
            b.crashes.none()
        }
    }

    @Test
    fun aTapOnThePressBackLetsEveryFieldGoAndAsksOnceForTheKitOfTheTap() {
        val b = AgainBed(FakeScene.KIT_CONFIRM)
        val p = IphoneKitRows.ENTRY
        val kit = assertNotNull(b.kit)
        val f = b.fields(p)
        b.screens.rows
        f.forEachIndexed { i, id -> b.screens.typed(id, asTyped[i]) }
        val resets = f.map { b.screens.form.resetOf(it) }
        b.press(p + "again").tap.press(emptyMap())
        b.seen()
        assertEquals(resets.map { it + 1 }, f.map { b.screens.form.resetOf(it) }, "every field is let go")
        assertSame(kit, b.api.shownAgain.single(), "once, the kit of the tap")
        assertTrue(b.api.confirmed.isEmpty(), "no confirm asked")
        b.crashes.none()
    }

    @Test
    fun whileTheEngineIsBusyThePressBackIsOffAndATapAsksNothing() {
        val b = AgainBed(FakeScene.KIT_CONFIRM)
        val p = IphoneKitRows.ENTRY
        val f = b.fields(p)
        b.faulty.fake.script.holdNext()
        b.press(p + "confirm").tap.press(f.mapIndexed { i, id -> id to asTyped[i] }.toMap())
        assertTrue(b.api.snapshot.busy, "the bed: awaited")
        b.seen()
        val again = b.press(p + "again")
        assertFalse(again.enabled, "off while busy")
        again.tap.press(emptyMap())
        b.faulty.fake.script.releaseHold()
        b.seen()
        assertTrue(b.api.shownAgain.isEmpty(), "a tap while busy asks nothing")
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
