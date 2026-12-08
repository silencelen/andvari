package io.silencelen.andvari.app.trust

import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.KitScreen
import io.silencelen.andvari.core.app.KitStep
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Where the kit's check and the new kit after three wrong entries put the shared code's lines: back at the check after a
 * lock, the resumed line is the step's title, with the line naming the groups to type under it; the new kit made after
 * three wrong entries says so first, in a plain panel on the raised surface above the kit, not in the error tone.
 */
class KitBackAtCheckLooksTest {
    private fun src() = File("src/main/kotlin/io/silencelen/andvari/app/trust/KitScreens.kt").readText()
    private fun body(head: String) = src().substringAfter(head).substringBefore("\n}\n")

    private fun kitOf(api: FakeAppApi): KitScreen = assertIs<EntryScreen.Kit>(api.snapshot.entry).kit

    @Test
    fun theNewKitAfterThreeWrongEntriesSaysSoInAPlainPanelAboveTheKit() {
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.KIT_CONFIRM)
        for (round in 1..3) {
            val at = kitOf(api)
            if (at.step != KitStep.CONFIRM) break
            assertFalse(kitVoidIsNotice(at), "no notice on the check")
            runBlocking { api.kit.confirmKit(at, at.groupsToType.map { "Zz" + round + "q" + it }) }
        }
        val void = kitOf(api)
        assertEquals(KitStep.NOT_MADE, void.step)
        assertTrue(void.checkFailed)
        runBlocking { api.kit.retryKit(void, FakeScenes.PASSWORD) }
        val next = kitOf(api)
        assertEquals(KitStep.REVEAL, next.step)
        assertEquals(CopyKey.KIT_NEW_AFTER_THREE_WRONG, next.earlierKitVoidLine)
        assertTrue(kitVoidIsNotice(next), "the new kit's line is the notice")

        val view = body("internal fun KitScreenView(")
        val at = view.indexOf("kitVoidLine(kit)?.let {")
        val branch = view.substring(at).lineSequence().take(3).joinToString("\n")
        assertTrue("if (kitVoidIsNotice(kit)) KitNotice(it)" in branch, branch)
        assertTrue(at < view.indexOf("when (kit.step)"), "before the kit's step")
        val panel = body("internal fun KitNotice(")
        assertTrue("surfaceContainer" in panel && "fillMaxWidth()" in panel && "padding(16.dp)" in panel, panel)
        assertTrue("onSurface" in panel && "error" !in panel, "plain ink, not the error tone: $panel")
        assertTrue(panel.trimEnd().endsWith("Gap(16)"), "16 above the kit's title: $panel")
    }

    @Test
    fun theCheckBackAfterALockHasTheResumedLineAsItsTitleAndTheGroupsLineUnderIt() {
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.KIT_CONFIRM)
        val check = kitOf(api)
        assertEquals(KitStep.CONFIRM, check.step)
        assertNull(check.resumedLine)
        // A check that did not come back after a lock: its title names the groups to type, and nothing stands under it.
        assertEquals(UiText.of(assertNotNull(check.confirmLine)).shown(), assertNotNull(kitCheckTitle(check)).shown())
        assertNull(kitCheckUnderTitle(check))

        val confirm = body("private fun KitConfirm(")
        assertFalse("kit.resumedLine?.let { Say(" in confirm, "the resumed line is not an extra line above the title")
        val title = confirm.indexOf("kitCheckTitle(kit)?.let { Title(it) }")
        assertTrue(title >= 0, confirm)
        val under = confirm.indexOf("kitCheckUnderTitle(kit)?.let { Say(it) }")
        assertTrue(under > title && under < confirm.indexOf("KIT_FAILED_TRIES"), "under the title, above the tries line")
        val fns = src()
        assertTrue("internal fun kitCheckTitle(kit: KitScreen): UiText? = kit.resumedLine?.let { UiText.of(it) } ?: kit.confirmLine?.let { UiText.of(it) }" in fns)
        assertTrue("internal fun kitCheckUnderTitle(kit: KitScreen): UiText? = if (kit.resumedLine == null) null else kit.confirmLine?.let { UiText.of(it) }" in fns)
    }
}
