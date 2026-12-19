package io.silencelen.andvari.app.autofill

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Security review 2026-10 (root cause E): card values are planned for ONE frame — the frame of the
 * field the user is filling — so a third-party iframe that declares its own cc-number field beside
 * the merchant's form receives nothing. The rule itself is core's (CardFillTest); this pins the
 * Android wiring that feeds it, by source text (neither `AutofillId` nor `AssistStructure` can be
 * built in this module's JVM suite — the AutofillAuthBindingTest idiom). Each pin fails if the
 * focused frame stops reaching `CardFill.plan`.
 */
class CardFillFrameWiringTest {
    private fun code(name: String): String = File("src/main/kotlin/io/silencelen/andvari/app/autofill/$name").readText()
        .replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "")
        .lines().joinToString("\n") { it.substringBefore("//") }

    @Test
    fun theServiceTakesTheFocusedViewFromTheSystemFillContext() {
        val svc = code("AndvariAutofillService.kt")
        assertTrue(svc.contains("StructureParser.parse(structure, fillContext.focusedId)"), "the focused id is the FillContext's, not a structure flag")
    }

    @Test
    fun theFocusedViewSurvivesTheAuthenticationBinding() {
        // The locked path fills from the baked form; without the focused id there it would fill no card.
        val fb = code("FillBinding.kt")
        assertTrue(fb.contains("putParcelable(K_FOCUSED, it)"), "bake carries the focused id")
        assertTrue(fb.contains("b.autofillId(K_FOCUSED)"), "resolve reads it back")
    }

    @Test
    fun everyCardPlanIsScopedToTheFocusedFrame() {
        // A card's values are planned in FillPlan, the one place CardFill.plan is called: cardResult, which the card
        // confirm and the value gate's pick (cardPick) both use. The card rows plan nothing: they cover the focused
        // frame's card fields, and only a frame that holds a card-number field.
        val plan = code("FillPlan.kt")
        val calls = Regex("CardFill\\.plan\\(([^)]*)\\)").findAll(plan).map { it.groupValues[1] }.toList()
        assertTrue(calls.size == 1, "one plan, cardResult's, for the confirm and the value gate: $calls")
        for (args in calls) assertTrue(args.endsWith("frame.domain"), "CardFill.plan($args) must pass the focused frame")
        assertTrue(plan.contains("cardResult(picked, form)?.filter { it.first in row.fieldIds }"), "the value gate's pick plans through cardResult, within the row's fields")
        assertTrue(code("DatasetBuilder.kt").contains("val values = FillPlan.cardPick(row, picked, form)"), "the value gate's card branch fills only cardPick's values, within the row's fields")
        assertTrue(plan.contains("form.ccFields.filter { it.webDomain == frame.domain }"), "a card row covers only the focused frame's card fields")
        assertTrue(plan.contains("ccFields.any { it.frameDomain == frame.domain && it.kind == FieldKind.CC_NUMBER }"), "a card row is offered only over a frame that holds a card-number field")
        assertTrue(Regex("val frame = form\\.cardFillFrame \\?: return\\b").findAll(plan).count() >= 2, "unknown focus fails closed in both")
        for (name in listOf("DatasetBuilder.kt", "FillPlan.kt")) {
            assertFalse(code(name).contains("groupBy { it.frameDomain }"), "no frame clustering may be re-derived app-side ($name)")
        }
        assertFalse(code("DatasetBuilder.kt").contains("CardFill.plan("), "the builder plans no card itself")
    }
}
