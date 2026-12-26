package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.KitReason
import io.silencelen.andvari.core.app.KitScreen
import io.silencelen.andvari.core.app.KitStep
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The iPhone's model and screens over a kit, in the journey or with a vault open. */
private class CheckBed(scene: FakeScene) {
    val crashes = Crashes()
    val api: FakeAppApi = fake(scene)
    val m = model(api, crashes)
    val screens = IphoneScreens(m, crashes.scope, {})

    fun seen() = m.onSnapshot(api.snapshot)

    val kit: KitScreen? get() = (api.snapshot.entry as? EntryScreen.Kit)?.kit ?: api.snapshot.account?.kit

    /** The prefix of the ids of the kit on show: the journey's or the open vault's. */
    val p: String get() = if (api.snapshot.entry is EntryScreen.Kit) IphoneKitRows.ENTRY else IphoneKitRows.VAULT

    /** Every row of the page on show, the frame's included. */
    fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }

    /** The ids of the page on show, the frame's left out. */
    fun ids(): List<String> = all().map { it.id }.filter { !it.startsWith("frame.") }

    /** Sign in with the vault open and make a kit in Settings: it stands on its reveal. */
    fun settingsKit() {
        m.run({ recovery.makeKit(FakeScenes.PASSWORD) })
        seen()
        assertNotNull(api.snapshot.account?.kit, "the bed: a kit with the vault open")
    }

    /** The kit on show taken by the engine from its reveal to its check; its groups, read before. */
    fun toCheck(): List<String> {
        val k = assertNotNull(kit, "the bed: a kit")
        assertEquals(KitStep.REVEAL, k.step, "the bed: the reveal")
        val groups = assertNotNull(api.kit.kitDocument(k), "the bed: a document").groups
        api.kit.proceedToConfirm(k)
        seen()
        assertEquals(KitStep.CONFIRM, assertNotNull(kit).step, "the bed: the check")
        return groups
    }

    /** The ids of the check's fields, one per group to type. */
    fun fields(): List<String> = List(assertNotNull(kit).groupsToType.size) { p + "group" + it }

    /** Type [texts] into the check's fields in their order and tap its press. */
    fun enter(texts: List<String>) {
        val f = fields()
        screens.rows
        f.forEachIndexed { i, id -> screens.typed(id, texts[i]) }
        val press = all().single { it.id == p + "confirm" } as IphoneRow.Press
        press.tap.press(f.mapIndexed { i, id -> id to texts[i] }.toMap())
        seen()
    }

    /** A wrong entry, its groups marked by [round]. */
    fun wrong(round: Int): List<String> {
        val marks = fields().indices.map { "Wc" + round + "k" + it + "q" }
        enter(marks)
        return marks
    }
}

/** Every text a row carries, and its id. */
private fun wordsOfRow(r: IphoneRow): List<String> = when (r) {
    is IphoneRow.Title -> listOf(r.text.shown())
    is IphoneRow.Line -> listOf(r.text.shown())
    is IphoneRow.Notice -> listOf(r.text.shown())
    is IphoneRow.Moment -> listOf(r.label.shown())
    is IphoneRow.Press -> listOf(r.label.shown())
    is IphoneRow.Code -> listOf(r.label.shown()) + r.groups
    is IphoneRow.Waiting -> listOf(r.text.shown())
    is IphoneRow.Input -> listOfNotNull(r.label.shown(), r.described?.shown())
    is IphoneRow.Picture -> listOfNotNull(r.label?.shown())
    is IphoneRow.Naming -> listOfNotNull(r.account, r.origin, r.spokenAccount?.shown(), r.spokenServer.shown())
    else -> emptyList()
} + r.id

/** The sentence a wrong entry at the check is answered with. */
private fun wrongEntry(): String = assertNotNull(IphoneText.forResult(KitConfirmResult.MISMATCH, 0), "the sentence of a wrong entry").shown()

/** A wrong entry at the check of a recovery kit is said under the check's title with its tries line, above its fields. */
class IphoneKitCheckSaidPlaceTest {
    /** The journey's kit on its check, and the open vault's kit on its check. */
    private fun beds(): List<CheckBed> {
        val journey = CheckBed(FakeScene.KIT_REVEAL)
        journey.toCheck()
        val vault = CheckBed(FakeScene.VAULTS)
        vault.settingsKit()
        vault.toCheck()
        return listOf(journey, vault)
    }

    @Test
    fun aWrongEntryStandsUnderTheTitleAndTheTriesLineAboveTheFieldsOnBothHomes() {
        for (b in beds()) {
            val p = b.p
            b.wrong(1)
            assertEquals(1, assertNotNull(b.kit).failedTries, "$p: the bed: one wrong entry")
            val ids = b.ids()
            val title = ids.indexOf(p + "title")
            assertTrue(title >= 0, "$p: the title stands")
            assertEquals(listOf(p + "title", p + "tries", p + "checkSaid", p + "group0"), ids.subList(title, title + 4), p)
            val line = b.all().single { it.id == p + "checkSaid" } as IphoneRow.Line
            assertEquals(IphoneLineLook.ERROR, line.look, p)
            assertEquals(wrongEntry(), line.text.shown(), p)
            b.crashes.none()
        }
    }

    @Test
    fun theFrameSaysNothingOfAWrongEntryAtTheCheck() {
        for (b in beds()) {
            val p = b.p
            b.wrong(1)
            val frame = b.all().filter { it.id.startsWith("frame.") }
            assertTrue(frame.none { r -> wordsOfRow(r).any { it.contains(wrongEntry()) } }, "$p: no row of the frame holds the sentence")
            assertNull(IphoneFrameRows.saidResult(b.m, b.api.snapshot), "$p: the frame draws no answer")
            b.crashes.none()
        }
    }

    @Test
    fun beforeAnyEntryTheCheckHasNoWrongEntryLineAndNoTriesLine() {
        for (b in beds()) {
            val p = b.p
            assertEquals(0, assertNotNull(b.kit).failedTries, "$p: the bed: no tries used")
            val ids = b.ids()
            assertTrue(p + "checkSaid" !in ids, "$p: no wrong-entry line")
            assertTrue(p + "tries" !in ids, "$p: no tries line")
            assertTrue(b.all().none { r -> wordsOfRow(r).any { it.contains(wrongEntry()) } }, "$p: nothing holds the sentence")
            b.crashes.none()
        }
    }

    @Test
    fun theMasterPasswordStepAfterTheThirdWrongEntryHoldsOnlyItsOwnSentence() {
        for (b in beds()) {
            val p = b.p
            for (round in 1..3) {
                b.wrong(round)
                if (assertNotNull(b.kit).step != KitStep.CONFIRM) break
            }
            val void = assertNotNull(b.kit)
            assertTrue(void.step == KitStep.NOT_MADE && void.checkFailed, "$p: the bed: the third wrong entry voids the kit")
            val rows = b.all()
            assertTrue(rows.none { r -> wordsOfRow(r).any { it.contains(wrongEntry()) } }, "$p: no row holds the wrong entry's sentence")
            assertTrue(rows.none { it.id.endsWith("checkSaid") }, "$p: no wrong-entry line")
            val own = rows.single { it.id == p + "notMade" } as IphoneRow.Line
            assertEquals(IphoneSentences.key(CopyKey.KIT_THREE_WRONG_ENTER_PASSWORD).shown(), own.text.shown(), p)
            assertEquals(IphoneLineLook.PLAIN, own.look, p)
            b.crashes.none()
        }
    }

    @Test
    fun aRightEntryAfterAWrongOneLeavesNothingOfTheWrongEntryLine() {
        for (home in listOf("journey", "vault")) {
            val b = if (home == "journey") CheckBed(FakeScene.KIT_REVEAL) else CheckBed(FakeScene.VAULTS).also { it.settingsKit() }
            val groups = b.toCheck()
            b.wrong(1)
            assertTrue(b.ids().any { it.endsWith("checkSaid") }, "$home: the bed: the wrong-entry line stands")
            b.enter(assertNotNull(b.kit).groupsToType.map { groups[it - 1] })
            assertTrue(b.kit == null || assertNotNull(b.kit).step != KitStep.CONFIRM, "$home: the bed: the kit is saved")
            val rows = b.all()
            assertTrue(rows.none { it.id.endsWith("checkSaid") }, "$home: no wrong-entry line")
            assertTrue(rows.none { r -> wordsOfRow(r).any { it.contains(wrongEntry()) } }, "$home: no row holds the sentence")
            b.crashes.none()
        }
    }

    @Test
    fun aNewKitMadeAfterThreeWrongEntriesStartsItsCheckWithNoWrongEntryLine() {
        val b = CheckBed(FakeScene.KIT_REVEAL)
        b.toCheck()
        for (round in 1..3) {
            b.wrong(round)
            if (assertNotNull(b.kit).step != KitStep.CONFIRM) break
        }
        val void = assertNotNull(b.kit)
        assertTrue(void.step == KitStep.NOT_MADE && void.checkFailed, "the bed: the third wrong entry voids the kit")
        b.screens.actions.retryKit(void, FakeScenes.PASSWORD) {}
        b.seen()
        b.toCheck()
        val p = b.p
        assertEquals(0, assertNotNull(b.kit).failedTries, "the bed: the new kit's tries are its own")
        val ids = b.ids()
        assertTrue(p + "checkSaid" !in ids, "no wrong-entry line on the new kit's check")
        assertTrue(p + "tries" !in ids, "no tries line on the new kit's check")
        assertTrue(b.all().none { r -> wordsOfRow(r).any { it.contains(wrongEntry()) } }, "nothing holds the sentence")
        b.crashes.none()
    }

    @Test
    fun aGroupTypedStandsInNoRowNoIdAndNoSaidLineAfterAWrongEntry() {
        for (b in beds()) {
            val p = b.p
            val marks = b.wrong(1)
            assertTrue(b.ids().contains(p + "checkSaid"), "$p: the bed: the wrong-entry line stands")
            assertTrue(b.all().none { r -> wordsOfRow(r).any { t -> marks.any { t.contains(it) } } }, "$p: in no row and no id")
            val said = b.m.said.value
            val saidText = said?.let { IphoneSentences.said(it)?.shown() }.orEmpty() + said?.toString().orEmpty()
            assertTrue(marks.none { saidText.contains(it) }, "$p: in no said line")
            b.crashes.none()
        }
    }

    @Test
    fun aKitThatLeavesItsCheckAfterOneWrongEntryCarriesNoWrongEntryLineToTheNextStep() {
        val b = CheckBed(FakeScene.KIT_REVEAL)
        b.toCheck()
        b.wrong(1)
        val p = b.p
        assertTrue(p + "checkSaid" in b.ids(), "the bed: the wrong-entry line stands on the check")
        val stood = assertNotNull(b.api.snapshot.entry as? EntryScreen.Kit, "the bed: the journey's kit")
        val was = stood.kit
        val k = KitScreen(KitReason.REPLACED_ELSEWHERE, KitStep.NOT_MADE, was.email, was.instance, emptyList(), 0)
        val s = b.api.snapshot
        val snap = AppSnapshot(AppPhase.ENTRY, EntryScreen.Kit(assertNotNull(stood.flow), k), null, null, s.instance, s.oldData, false)
        val list = IphoneKitRows.entry(b.screens.form, b.m, b.screens.rows.screenKey, { snap }, b.screens.actions)
        val rows = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }
        assertTrue(rows.none { it.id.endsWith("checkSaid") }, "no wrong-entry line on the step that follows")
        assertTrue(rows.none { r -> wordsOfRow(r).any { it.contains(wrongEntry()) } }, "no row holds the wrong entry's sentence")
        assertNull(IphoneFrameRows.saidResult(b.m, snap), "the frame draws no answer")
        val own = rows.single { it.id == p + "notMade" } as IphoneRow.Line
        assertEquals(IphoneSentences.placeholder(IphonePlaceholder.KIT_REPLACED_ELSEWHERE).shown(), own.text.shown())
        assertEquals(IphoneLineLook.PLAIN, own.look)
        b.crashes.none()
    }
}
