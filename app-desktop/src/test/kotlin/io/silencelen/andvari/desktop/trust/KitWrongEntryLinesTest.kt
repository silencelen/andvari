package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.KitScreen
import io.silencelen.andvari.core.app.KitStep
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
 * What the kit's check says after groups that did not match: its own line, under the tries used and above the fields,
 * in place of the generic refusal panel; after the third wrong entry no such line on the password step; a wrong master
 * password on that step has its own line, under the field, with no panel; a server that did not answer still gets the
 * generic line.
 */
class KitWrongEntryLinesTest {
    private fun src() = File("src/main/kotlin/io/silencelen/andvari/desktop/trust/KitScreens.kt").readText()
    private fun body(head: String) = src().substringAfter(head).substringBefore("\n}\n")

    private fun kitOf(api: io.silencelen.andvari.core.app.DesktopAppApi): KitScreen = assertIs<EntryScreen.Kit>(api.snapshot.entry).kit
    private val atKit = TrustModel.Place(AppPhase.ENTRY, EntryScreen.Kit::class.java)

    private fun saidFor(r: KitConfirmResult): TrustModel.Said? =
        UiText.forResult(r, 0)?.let { TrustModel.Said(atKit, r, it) }

    @Test
    fun oneWrongEntrySaysItsOwnLineWithTheTriesLineAboveTheFieldsAndNoGenericPanel() {
        val api = FakeScenes.desktopAt(FakeScene.KIT_CONFIRM)
        val at = kitOf(api)
        val r = runBlocking { api.kit.confirmKit(at, at.groupsToType.map { "Zz1q$it" }) }
        assertEquals(KitConfirmResult.MISMATCH, r)
        val said = assertNotNull(saidFor(r))
        val text = assertIs<UiText.Ph>(said.text)
        assertEquals(Placeholder.KIT_WRONG_ENTRY, text.placeholder)
        assertEquals("Those groups don't match. Check them against the copy you saved, then try again.", text.shown())
        val after = kitOf(api)
        assertEquals(KitStep.CONFIRM, after.step)
        assertEquals(1, after.failedTries)
        assertEquals(text.shown(), assertNotNull(kitWrongEntryLine(said, after)).shown())
        assertFalse(drawnBySaidHere(said), "not the panel with Close")

        val confirm = body("private fun KitConfirm(")
        val tries = confirm.indexOf("Placeholder.KIT_FAILED_TRIES")
        val line = confirm.indexOf("kitWrongEntryLine(")
        val fields = confirm.indexOf("KitGroupField(")
        assertTrue(tries in 0 until line && line < fields, "under the tries line, above the fields: $confirm")
        val drawn = confirm.lines().first { "kitWrongEntryLine(" in it }
        assertTrue("colorScheme.error" in drawn && "ErrorBar" !in drawn, drawn)
        // The mark the error panel carried: an assertive live region.
        assertTrue("liveRegion = LiveRegionMode.Assertive" in drawn, drawn)
    }

    @Test
    fun aWrongMasterPasswordOnTheNewKitStepIsARedLineUnderTheFieldWithNoPanel() {
        val api = FakeScenes.desktopAt(FakeScene.KIT_CONFIRM)
        for (round in 1..3) {
            val at = kitOf(api)
            if (at.step != KitStep.CONFIRM) break
            runBlocking { api.kit.confirmKit(at, at.groupsToType.map { "Zz${round}q$it" }) }
        }
        val r = runBlocking { api.kit.retryKit(kitOf(api), "pw-no") }
        assertEquals(KitConfirmResult.WRONG_PASSWORD, r)
        val void = kitOf(api)
        assertEquals(KitStep.NOT_MADE, void.step)
        val said = assertNotNull(saidFor(r))
        assertFalse(drawnBySaidHere(said), "not the panel with Close")
        // Any other answer there keeps the panel.
        assertTrue(drawnBySaidHere(assertNotNull(saidFor(KitConfirmResult.UNREACHABLE))))

        val step = body("private fun KitNotMade(")
        val field = step.indexOf("SecretField(")
        val line = step.indexOf("kitWrongPasswordLine(")
        val main = step.indexOf("Main(UiText.ph(Placeholder.KIT_RETRY)")
        assertTrue(field in 0 until line && line < main, "under the field, above the button: $step")
        val drawn = step.lines().first { "kitWrongPasswordLine(" in it }
        assertTrue("colorScheme.error" in drawn && "ErrorBar" !in drawn, drawn)
        assertTrue("liveRegion = LiveRegionMode.Assertive" in drawn, drawn)
    }

    @Test
    fun afterTheThirdWrongEntryThePasswordStepHasNoSuchLine() {
        val api = FakeScenes.desktopAt(FakeScene.KIT_CONFIRM)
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
            assertFalse(drawnBySaidHere(said), "no failure panel on the password step")
        }
    }

    @Test
    fun aWrongMasterPasswordOnTheNewKitStepHasItsOwnLine() {
        val api = FakeScenes.desktopAt(FakeScene.KIT_CONFIRM)
        for (round in 1..3) {
            val at = kitOf(api)
            if (at.step != KitStep.CONFIRM) break
            runBlocking { api.kit.confirmKit(at, at.groupsToType.map { "Zz${round}q$it" }) }
        }
        val void = kitOf(api)
        val r = runBlocking { api.kit.retryKit(void, "pw-no") }
        assertEquals(KitConfirmResult.WRONG_PASSWORD, r)
        val text = assertIs<UiText.Ph>(UiText.forResult(r, 0))
        assertEquals(Placeholder.KIT_NEW_WRONG_PASSWORD, text.placeholder)
        assertEquals("That master password isn't right, so no kit was made. Try again.", text.shown())
    }

    @Test
    fun aServerThatDidNotAnswerAtTheCheckStillGetsTheGenericLine() {
        val said = assertNotNull(saidFor(KitConfirmResult.UNREACHABLE))
        assertEquals(Placeholder.TROUBLE_UNREACHABLE, assertIs<UiText.Ph>(said.text).placeholder)
        assertTrue(drawnBySaidHere(said))
    }

    @Test
    fun theNewKitNoticeHasAHairlineBorderSoItReadsAsAPanelInTheDark() {
        val panel = body("internal fun KitNotice(")
        assertTrue("BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)" in panel, panel)
    }
}
