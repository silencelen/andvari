package io.silencelen.andvari.app.trust

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.KitConfirmResult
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
 * What the kit's check says after groups that did not match: its own line, with the tries line above Confirm, not
 * under it; after the third wrong entry no such line on the password step; a wrong master password on that step has
 * its own line.
 */
class KitWrongEntryLinesTest {
    private fun src() = File("src/main/kotlin/io/silencelen/andvari/app/trust/KitScreens.kt").readText()
    private fun body(head: String) = src().substringAfter(head).substringBefore("\n}\n")

    private fun kitOf(api: FakeAppApi): KitScreen = assertIs<EntryScreen.Kit>(api.snapshot.entry).kit
    private val atKit = TrustModel.Place(AppPhase.ENTRY, EntryScreen.Kit::class.java)

    private fun saidFor(r: KitConfirmResult): TrustModel.Said? =
        UiText.forResult(r, 0)?.let { TrustModel.Said(atKit, r, it) }

    @Test
    fun oneWrongEntrySaysItsLineWithTheTriesLineAboveConfirm() {
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.KIT_CONFIRM)
        val at = kitOf(api)
        val r = runBlocking { api.kit.confirmKit(at, at.groupsToType.map { "Zz1q$it" }) }
        assertEquals(KitConfirmResult.MISMATCH, r)
        val said = assertNotNull(saidFor(r))
        assertEquals("Those groups don't match. Check them against the copy you saved, then try again.", said.text.shown())
        val after = kitOf(api)
        assertEquals(1, after.failedTries)
        assertEquals(said.text.shown(), assertNotNull(kitWrongEntryLine(said, after)).shown())
        assertFalse(drawnBySaidHere(said), "not again under Confirm")

        val confirm = body("private fun KitConfirm(")
        val tries = confirm.indexOf("Placeholder.KIT_FAILED_TRIES")
        val line = confirm.indexOf("kitWrongEntryLine(")
        val main = confirm.indexOf("Main(UiText.ph(Placeholder.KIT_CONFIRM)")
        assertTrue(tries in 0 until line && line < main, "with the tries line, above Confirm: $confirm")
        assertTrue("colorScheme.error" in confirm.lines().first { "kitWrongEntryLine(" in it })
    }

    @Test
    fun afterTheThirdWrongEntryThePasswordStepHasNoSuchLine() {
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.KIT_CONFIRM)
        var last: KitConfirmResult? = null
        for (round in 1..3) {
            val at = kitOf(api)
            if (at.step != KitStep.CONFIRM) break
            last = runBlocking { api.kit.confirmKit(at, at.groupsToType.map { "Zz${round}q$it" }) }
        }
        val void = kitOf(api)
        assertEquals(KitStep.NOT_MADE, void.step)
        val said = saidFor(assertNotNull(last))
        if (said != null) {
            assertNull(kitWrongEntryLine(said, void))
            assertFalse(drawnBySaidHere(said), "no line on the password step")
        }
    }

    @Test
    fun aWrongMasterPasswordOnTheNewKitStepHasItsOwnLine() {
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.KIT_CONFIRM)
        for (round in 1..3) {
            val at = kitOf(api)
            if (at.step != KitStep.CONFIRM) break
            runBlocking { api.kit.confirmKit(at, at.groupsToType.map { "Zz${round}q$it" }) }
        }
        val r = runBlocking { api.kit.retryKit(kitOf(api), "pw-no") }
        assertEquals(KitConfirmResult.WRONG_PASSWORD, r)
        assertEquals("That master password isn't right, so no kit was made. Try again.", assertNotNull(UiText.forResult(r, 0)).shown())
    }

    @Test
    fun theNewKitNoticeHasAHairlineBorderSoItReadsAsAPanelInTheDark() {
        val panel = body("internal fun KitNotice(")
        assertTrue("BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)" in panel, panel)
    }

    @Test
    fun theWrongEntryLineIsAPoliteLiveRegionSoAScreenReaderSaysIt() {
        val drawn = body("private fun KitConfirm(").lines().first { "kitWrongEntryLine(" in it }
        assertTrue("liveRegion = LiveRegionMode.Polite" in drawn, drawn)
    }
}
