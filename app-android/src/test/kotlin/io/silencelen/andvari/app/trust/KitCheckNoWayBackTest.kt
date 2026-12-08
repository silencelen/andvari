package io.silencelen.andvari.app.trust

import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.KitStep
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Once the person has said the kit is saved and the step that asks for three of its groups is on show, nothing in the
 * app leads back to the kit: the person proves they can read the kit from where they saved it. The step offers no press
 * to the kit, Back does not leave it, and the cover (drawn over the kit when the app is left) is never drawn over this
 * step, which holds no kit. The kit step itself keeps its cover and the cover's one press.
 */
class KitCheckNoWayBackTest {
    private var now = 0L

    private fun main(name: String) = File("src/main/kotlin/io/silencelen/andvari/app/$name").readText()

    private fun at(scene: FakeScene): Pair<EngineLike, TrustModel> {
        val api = EngineLike(FakeScenes.onPlatform(AppPlatform.ANDROID, scene))
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { now })
        m.onSnapshot(api.snapshot)
        return api to m
    }

    @Test
    fun theCheckStepOffersNoPressThatLeadsBackToTheKit() {
        val src = main("trust/KitScreens.kt")
        val confirm = src.substringAfter("private fun KitConfirm(").substringBefore("\n}\n")
        assertFalse("showKitAgain" in confirm, confirm)
        assertFalse("Placeholder.KIT_SHOW_AGAIN" in confirm, confirm)
        assertFalse("ShowKitAgain(" in confirm, confirm)
        assertFalse("showKitAgain" in src, "no screen of the kit calls the way from the check back to the kit")
        assertFalse("private fun ShowKitAgain(" in src, "the press is gone, not only unused")
    }

    @Test
    fun backOnTheCheckStepStaysOnTheCheckStepAndShowsNothingOfTheKit() {
        val (api, m) = at(FakeScene.KIT_CONFIRM)
        val before = assertIs<EntryScreen.Kit>(api.snapshot.entry).kit
        assertEquals(KitStep.CONFIRM, before.step)
        // The app's Back on a signed-out screen goes through the shared code's back(), which has no way back from a kit.
        assertFalse(api.entry.back())
        m.onSnapshot(api.snapshot)
        val after = assertIs<EntryScreen.Kit>(api.snapshot.entry).kit
        assertEquals(KitStep.CONFIRM, after.step)
        assertEquals(before.groupsToType, after.groupsToType)
        assertNull(api.kit.kitDocument(after), "nothing of the kit is readable from the check step")
        assertTrue(entryBackLeaves(api.snapshot.entry!!), "Back is taken by the app's own handler, which asks back()")
    }

    @Test
    fun leavingTheAppOnTheCheckStepAndComingBackDrawsNoCover() {
        now = 0L
        val (api, m) = at(FakeScene.KIT_CONFIRM)
        val before = assertIs<EntryScreen.Kit>(api.snapshot.entry).kit
        m.backgrounded()
        assertFalse(m.kitCovered.value, "no cover over the check step at the stop")
        now += 60_000
        m.returnedToForeground()
        m.onSnapshot(api.snapshot)
        assertFalse(m.kitCovered.value, "none at the return either")
        val back = assertIs<EntryScreen.Kit>(api.snapshot.entry).kit
        assertEquals(KitStep.CONFIRM, back.step, "the same step")
        assertEquals(before.groupsToType, back.groupsToType, "the same groups asked for")
        assertEquals(0, api.locks)
        assertTrue(m.keepScreenOn.value, "the screen stays on while the check step is on show, as on the kit step")
    }

    @Test
    fun anExcursionFromTheCheckStepDrawsNoCoverEither() {
        val (api, m) = at(FakeScene.KIT_CONFIRM)
        m.wentAway()
        assertIs<EntryScreen.Kit>(api.snapshot.entry)
        assertFalse(m.kitCovered.value)
    }

    @Test
    fun theCoverIsDrawnOnlyOverTheKitStep() {
        val view = main("trust/KitScreens.kt").substringAfter("internal fun KitScreenView(").substringBefore("\n}\n")
        val cover = view.lines().first { "if (covered" in it }
        assertTrue("kit.step == KitStep.REVEAL" in cover, cover)
        assertFalse("KitStep.CONFIRM" in cover, cover)
    }

    @Test
    fun theKitStepKeepsItsCoverAndTheCoversOnePress() {
        val (api, m) = at(FakeScene.KIT_REVEAL)
        val kit = assertIs<EntryScreen.Kit>(api.snapshot.entry).kit
        val words = api.kit.kitDocument(kit)!!.groups
        m.backgrounded()
        assertTrue(m.kitCovered.value, "covered at the stop")
        m.returnedToForeground()
        m.onSnapshot(api.snapshot)
        assertTrue(m.kitCovered.value, "the cover comes first at the return")
        m.uncoverKit()
        assertFalse(m.kitCovered.value)
        val shown = assertIs<EntryScreen.Kit>(api.snapshot.entry).kit
        assertEquals(KitStep.REVEAL, shown.step)
        assertEquals(words, api.kit.kitDocument(shown)!!.groups, "the same kit behind the cover")
        val view = main("trust/KitScreens.kt").substringAfter("internal fun KitScreenView(").substringBefore("\n}\n")
        assertTrue("Main(UiText.ph(Placeholder.KIT_SHOW_AGAIN), enabled = true, busy = false) { model.uncoverKit() }" in view)
    }
}
