package io.silencelen.andvari.desktop.trust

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
 * to the kit, and Escape (the computer's Back) does not leave it.
 */
class KitCheckNoWayBackTest {
    private fun src() = File("src/main/kotlin/io/silencelen/andvari/desktop/trust/KitScreens.kt").readText()

    @Test
    fun theCheckStepOffersNoPressThatLeadsBackToTheKit() {
        val src = src()
        val confirm = src.substringAfter("private fun KitConfirm(").substringBefore("\n}\n")
        assertFalse("showKitAgain" in confirm, confirm)
        assertFalse("Placeholder.KIT_SHOW_AGAIN" in confirm, confirm)
        assertFalse("showKitAgain" in src, "no screen of the kit calls the way from the check back to the kit")
        assertTrue(Placeholder.entries.none { it.name == "KIT_SHOW_AGAIN" }, "the press's line is gone with it")
        // What the step still offers: the fields and Confirm, last.
        assertTrue(confirm.trimEnd().endsWith("Main(UiText.ph(Placeholder.KIT_CONFIRM), enabled = ready, busy = s.busy) { submit() }"), confirm)
    }

    @Test
    fun escapeOnTheCheckStepStaysOnTheCheckStepAndShowsNothingOfTheKit() {
        val api = FakeScenes.desktopAt(FakeScene.KIT_CONFIRM)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }).also { it.onSnapshot(api.snapshot) }
        val before = assertIs<EntryScreen.Kit>(api.snapshot.entry).kit
        assertEquals(KitStep.CONFIRM, before.step)
        // Escape on a signed-out screen asks the shared code's back(), which has no way back from a kit.
        assertFalse(api.entry.back())
        m.onSnapshot(api.snapshot)
        val after = assertIs<EntryScreen.Kit>(api.snapshot.entry).kit
        assertEquals(KitStep.CONFIRM, after.step)
        assertEquals(before.groupsToType, after.groupsToType)
        assertNull(api.kit.kitDocument(after), "nothing of the kit is readable from the check step")
        val app = File("src/main/kotlin/io/silencelen/andvari/desktop/trust/TrustApp.kt").readText()
        val escape = app.substringAfter("private fun Modifier.escapeGoesBack(").substringBefore("\n}\n")
        assertTrue("model.api.entry.back()" in escape, escape)
    }
}
