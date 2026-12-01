package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AssistKeyChange
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EntryApi
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The engine's fake, keeping every screen each of the check's three calls was asked for. */
private class CheckAccountRecorder(val fake: FakeAppApi) : AppApi by fake {
    val accepted = ArrayList<EntryScreen.CheckAccount>()
    val rejected = ArrayList<EntryScreen.CheckAccount>()
    val notNow = ArrayList<EntryScreen.CheckAccount>()

    override val entry: EntryApi = object : EntryApi by fake.entry {
        override fun acceptRecoveredAccount(screen: EntryScreen.CheckAccount) {
            accepted += screen
            fake.entry.acceptRecoveredAccount(screen)
        }

        override fun rejectRecoveredAccount(screen: EntryScreen.CheckAccount) {
            rejected += screen
            fake.entry.rejectRecoveredAccount(screen)
        }

        override fun recoveredAccountNotNow(screen: EntryScreen.CheckAccount) {
            notNow += screen
            fake.entry.recoveredAccountNotNow(screen)
        }
    }

    fun asked(): Int = accepted.size + rejected.size + notNow.size
}

/** The iPhone's model and screens over the check of a recovered account; the model's clock reads [now]. */
private class CheckAccountBed(confirmStep: Boolean = true) {
    val crashes = Crashes()
    val fake: FakeAppApi = fake(FakeScene.OPERATOR_HELP_CHECK_ACCOUNT)
    val api = CheckAccountRecorder(fake)
    var now = 5_000L
    val m: IphoneTrustModel
    val screens: IphoneScreens

    init {
        fake.script.checkAccountConfirmStep = confirmStep
        m = model(api, crashes, { now })
        screens = IphoneScreens(m, crashes.scope, {})
        assertFalse(shown().confirming, "the bed: the check at its first step")
    }

    fun seen() = m.onSnapshot(api.snapshot)

    fun shown(): EntryScreen.CheckAccount = assertIs(api.snapshot.entry, "the bed: the check is on show")

    fun all(list: IphoneRowList = screens.rows): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }

    fun ids(list: IphoneRowList = screens.rows): List<String> = all(list).map { it.id }.filter { !it.startsWith("frame.") }

    inline fun <reified T : IphoneRow> row(id: String, list: IphoneRowList = screens.rows): T = assertIs<T>(all(list).single { it.id == id }, id)

    fun press(id: String, list: IphoneRowList = screens.rows): IphoneRow.Press = row(id, list)

    fun tap(p: IphoneRow.Press) {
        p.tap.press(emptyMap())
        seen()
    }

    /** A new check object put on show by the fake itself, with no press of the person; the model sees it at [now]. */
    fun put(confirming: Boolean, keyChange: AssistKeyChange? = shown().keyChange): EntryScreen.CheckAccount {
        val on = shown()
        val next = EntryScreen.CheckAccount(assertNotNull(on.flow, "the bed: a journey"), on.instance, on.email, on.accountId, confirming, keyChange)
        fake.entryScreen = next
        fake.publish()
        seen()
        assertSame(next, api.snapshot.entry, "the bed: the new check is on show")
        return next
    }

    fun holdBusy() {
        fake.script.holdNext()
        crashes.scope.launch { fake.openAppLink("andvari://held") }
        seen()
        assertTrue(api.snapshot.busy, "the bed: the engine is busy")
    }

    companion object {
        const val INSTANCE = "checkAccount.instance"
        const val ORIGIN = "checkAccount.origin"
        const val SELF_NAMED = "checkAccount.selfNamed"
        const val TITLE = "checkAccount.title"
        const val ID = "checkAccount.id"
        const val COMPARE = "checkAccount.compare"
        const val CONFIRM = "checkAccount.confirm"
        const val KEY_CHANGE = "checkAccount.keyChange"
        const val GAP = "checkAccount.gap"
        const val SAME = "checkAccount.same"
        const val DIFFERENT = "checkAccount.different"
        const val NOT_NOW = "checkAccount.notNow"
    }
}

private const val HOLD_MS = IphoneTrustModel.SIGN_OUT_SECOND_YES_HOLD_MS

/**
 * The check of a recovered account drawn as rows: the server, the title, the account ID in groups, what to compare it
 * with, the second step's line, a signed key change's line, and the three presses; the second "it is the same" held for
 * one second from the first sight of that confirming object; a press kept from another list acts on nothing.
 */
class IphoneCheckAccountRowsTest {
    private fun expected(b: CheckAccountBed, confirm: Boolean, keyChange: Boolean): List<String> {
        val label = b.shown().instance
        return listOfNotNull(
            CheckAccountBed.INSTANCE.takeIf { label.name.isNotEmpty() },
            CheckAccountBed.ORIGIN,
            CheckAccountBed.SELF_NAMED.takeIf { label.selfNamed },
            CheckAccountBed.TITLE,
            CheckAccountBed.ID,
            CheckAccountBed.COMPARE,
            CheckAccountBed.CONFIRM.takeIf { confirm },
            CheckAccountBed.KEY_CHANGE.takeIf { keyChange },
            CheckAccountBed.GAP,
            CheckAccountBed.SAME,
            CheckAccountBed.DIFFERENT,
            CheckAccountBed.NOT_NOW,
        )
    }

    @Test
    fun theFirstStepDrawsItsRowsInOrder() {
        val b = CheckAccountBed()
        val screen = b.shown()
        assertNull(screen.keyChange, "the bed: no key change")
        val ids = b.ids()
        assertEquals(expected(b, confirm = false, keyChange = false), ids, "the rows, in their order")
        assertEquals(ids.size, ids.toSet().size, "no id twice")
        assertEquals(IphoneApproved.RECOVERY_CHECK_ACCOUNT_TITLE, b.row<IphoneRow.Title>(CheckAccountBed.TITLE).text.shown())
        val id = b.row<IphoneRow.Code>(CheckAccountBed.ID)
        assertEquals(screen.accountId.chunked(4), id.groups, "the account ID in groups of four")
        assertTrue(id.groups.isNotEmpty(), "the bed: an account ID")
        assertEquals("", id.label.shown(), "the ID's row has no words of its own")
        assertFalse(id.numbered, "the groups are not numbered")
        assertEquals(IphoneSentences.key(screen.compareLine).shown(), b.row<IphoneRow.Line>(CheckAccountBed.COMPARE).text.shown())
        assertEquals(IphoneText.of(CopyKey.GATE_ITS_THE_SAME).shown(), b.press(CheckAccountBed.SAME).label.shown())
        assertEquals(IphonePressStyle.SECOND, b.press(CheckAccountBed.SAME).style)
        assertEquals(IphoneApproved.RECOVERY_CHECK_ACCOUNT_DIFFERENT, b.press(CheckAccountBed.DIFFERENT).label.shown())
        assertEquals(IphonePressStyle.SECOND, b.press(CheckAccountBed.DIFFERENT).style)
        assertEquals(IphoneApproved.RECOVERY_CHECK_ACCOUNT_NOT_NOW, b.press(CheckAccountBed.NOT_NOW).label.shown())
        assertEquals(IphonePressStyle.QUIET, b.press(CheckAccountBed.NOT_NOW).style)
        for (p in listOf(CheckAccountBed.SAME, CheckAccountBed.DIFFERENT, CheckAccountBed.NOT_NOW)) {
            assertTrue(b.press(p).enabled, "$p: enabled")
            assertFalse(b.press(p).busy, "$p: not drawn busy")
        }
        assertFalse(b.all().any { it is IphoneRow.Back }, "no back row")
        assertTrue(b.screens.rows.backRefused, "the system's back is refused")
        b.crashes.none()
    }

    @Test
    fun theSecondStepAddsItsLine() {
        val b = CheckAccountBed()
        b.put(confirming = true)
        val screen = b.shown()
        val ids = b.ids()
        assertEquals(expected(b, confirm = true, keyChange = false), ids, "the rows, in their order")
        assertEquals(ids.size, ids.toSet().size, "no id twice")
        assertEquals(IphoneSentences.key(assertNotNull(screen.confirmLine)).shown(), b.row<IphoneRow.Line>(CheckAccountBed.CONFIRM).text.shown())
        b.crashes.none()
    }

    @Test
    fun aSignedKeyChangeHasItsLineAndNoOtherDoes() {
        for (confirming in listOf(false, true)) {
            val b = CheckAccountBed()
            val signed = AssistKeyChange(b.shown().instance, true, 1_700_000_000_000L)
            assertNotNull(signed.line, "the bed: a signed change has a line")
            b.put(confirming, signed)
            assertEquals(expected(b, confirm = confirming, keyChange = true), b.ids(), "confirming $confirming: signed")
            assertEquals(
                assertNotNull(IphoneEntryRows.keyChangeLine(signed)).shown(),
                b.row<IphoneRow.Line>(CheckAccountBed.KEY_CHANGE).text.shown(),
                "confirming $confirming: the change's line",
            )
            val unsigned = AssistKeyChange(b.shown().instance, false, 0L)
            assertNull(unsigned.line, "the bed: an unsigned change has no line")
            b.put(confirming, unsigned)
            assertEquals(expected(b, confirm = confirming, keyChange = false), b.ids(), "confirming $confirming: unsigned")
            b.put(confirming, null)
            assertEquals(expected(b, confirm = confirming, keyChange = false), b.ids(), "confirming $confirming: none")
            b.crashes.none()
        }
    }

    @Test
    fun aDoubleTapAcceptsOnceAndTheSecondYesWaitsOneSecond() {
        val b = CheckAccountBed()
        val first = b.shown()
        b.tap(b.press(CheckAccountBed.SAME))
        assertEquals(listOf(first), b.api.accepted, "the first yes is asked once, at once")
        val confirming = b.shown()
        assertTrue(confirming.confirming, "the engine shows the second step")
        val second = b.press(CheckAccountBed.SAME)
        repeat(4) {
            b.tap(second)
            b.now += 200
        }
        b.now = 5_000L + HOLD_MS - 1
        b.tap(second)
        b.tap(b.press(CheckAccountBed.SAME))
        assertEquals(listOf(first), b.api.accepted, "within the second, the new list's yes asks nothing")
        assertEquals(0, b.api.rejected.size + b.api.notNow.size, "nothing else is asked")
        b.now = 5_000L + HOLD_MS
        b.tap(second)
        assertEquals(listOf(first, confirming), b.api.accepted, "after the second, the yes is asked once")
        assertFalse(b.api.snapshot.entry is EntryScreen.CheckAccount, "the check is left")
        b.tap(second)
        assertEquals(2, b.api.asked(), "nothing more")
        b.crashes.none()
    }

    @Test
    fun aConfirmationTheFakeShowsItselfStartsItsOwnSecond() {
        val b = CheckAccountBed()
        b.now = 7_000L
        val shown = b.put(confirming = true)
        b.now = 7_000L + HOLD_MS - 1
        b.tap(b.press(CheckAccountBed.SAME))
        assertEquals(0, b.api.asked(), "within its second: nothing")
        b.now = 7_000L + HOLD_MS
        b.tap(b.press(CheckAccountBed.SAME))
        assertEquals(listOf(shown), b.api.accepted, "after its second: asked once")
        b.crashes.none()
    }

    @Test
    fun theFirstSightCountsEvenWithoutAnyPress() {
        val b = CheckAccountBed()
        val shown = b.put(confirming = true)
        b.now = 5_000L + HOLD_MS
        b.tap(b.press(CheckAccountBed.SAME))
        assertEquals(listOf(shown), b.api.accepted, "the second counts from the first sight, not from a press")
        b.crashes.none()
    }

    @Test
    fun aSecondConfirmingObjectStartsItsOwnSecond() {
        val b = CheckAccountBed()
        b.put(confirming = true)
        b.now = 5_800L
        val later = b.put(confirming = true)
        b.now = 5_000L + HOLD_MS + 100
        b.tap(b.press(CheckAccountBed.SAME))
        b.now = 5_800L + HOLD_MS - 1
        b.tap(b.press(CheckAccountBed.SAME))
        assertEquals(0, b.api.asked(), "within the later object's second: nothing")
        b.now = 5_800L + HOLD_MS
        b.tap(b.press(CheckAccountBed.SAME))
        assertEquals(listOf(later), b.api.accepted, "after it: asked once")
        b.crashes.none()
    }

    @Test
    fun aClockThatWentBackDoesNotOpenTheHoldEarly() {
        val b = CheckAccountBed()
        b.put(confirming = true)
        b.now = 3_000L
        b.tap(b.press(CheckAccountBed.SAME))
        b.now = 3_000L + HOLD_MS - 1
        b.tap(b.press(CheckAccountBed.SAME))
        assertEquals(0, b.api.asked(), "the hold counts again from the lower reading")
        b.now = 3_000L + HOLD_MS
        b.tap(b.press(CheckAccountBed.SAME))
        assertEquals(1, b.api.accepted.size, "and opens after a second of it")
        b.crashes.none()
    }

    @Test
    fun differentAndNotNowAreAskedOnceAtOnceOnBothSteps() {
        for (confirming in listOf(false, true)) {
            for (id in listOf(CheckAccountBed.DIFFERENT, CheckAccountBed.NOT_NOW)) {
                val b = CheckAccountBed()
                val screen = if (confirming) b.put(confirming = true) else b.shown()
                b.tap(b.press(id))
                val got = if (id == CheckAccountBed.DIFFERENT) b.api.rejected else b.api.notNow
                assertEquals(listOf(screen), got, "$id, confirming $confirming: asked once, at once")
                assertEquals(1, b.api.asked(), "$id, confirming $confirming: nothing else")
                b.crashes.none()
            }
        }
    }

    @Test
    fun aPressKeptFromAnotherListAsksNothing() {
        val b = CheckAccountBed()
        val firstList = b.screens.rows
        val keptSame = b.press(CheckAccountBed.SAME, firstList)
        val keptDifferent = b.press(CheckAccountBed.DIFFERENT, firstList)
        val keptNotNow = b.press(CheckAccountBed.NOT_NOW, firstList)
        b.tap(keptSame)
        assertEquals(1, b.api.accepted.size, "the bed: the first yes")
        assertTrue(b.shown().confirming, "the bed: the second step")
        b.tap(keptSame)
        val confirmingList = b.screens.rows
        b.tap(keptSame)
        b.tap(keptDifferent)
        b.tap(keptNotNow)
        assertEquals(1, b.api.asked(), "before the second: the first list's presses ask nothing")
        b.now = 5_000L + HOLD_MS * 3
        b.tap(keptSame)
        b.tap(keptDifferent)
        b.tap(keptNotNow)
        assertEquals(1, b.api.asked(), "after the second: the first list's presses ask nothing")
        val keptSecond = b.press(CheckAccountBed.SAME, confirmingList)
        val keptSecondDifferent = b.press(CheckAccountBed.DIFFERENT, confirmingList)
        b.tap(keptSecond)
        assertEquals(2, b.api.accepted.size, "the bed: the second yes")
        assertFalse(b.api.snapshot.entry is EntryScreen.CheckAccount, "the bed: the check is left")
        b.screens.rows
        for (p in listOf(keptSame, keptDifferent, keptNotNow, keptSecond, keptSecondDifferent)) b.tap(p)
        assertEquals(2, b.api.asked(), "after the check was left: nothing")
        b.crashes.none()
    }

    @Test
    fun aPressKeptAfterNotNowAsksNothing() {
        val b = CheckAccountBed()
        val list = b.screens.rows
        b.tap(b.press(CheckAccountBed.NOT_NOW, list))
        assertEquals(1, b.api.asked(), "the bed: not now")
        assertFalse(b.api.snapshot.entry is EntryScreen.CheckAccount, "the bed: the check is left")
        b.screens.rows
        for (id in listOf(CheckAccountBed.SAME, CheckAccountBed.DIFFERENT, CheckAccountBed.NOT_NOW)) b.tap(b.press(id, list))
        assertEquals(1, b.api.asked(), "nothing more")
        b.crashes.none()
    }

    @Test
    fun whileBusyNoPressIsEnabledAndNothingIsAsked() {
        for (confirming in listOf(false, true)) {
            val b = CheckAccountBed()
            if (confirming) b.put(confirming = true)
            b.holdBusy()
            assertIs<EntryScreen.CheckAccount>(b.api.snapshot.entry, "the bed: the check stays on show")
            b.now += HOLD_MS * 2
            for (id in listOf(CheckAccountBed.SAME, CheckAccountBed.DIFFERENT, CheckAccountBed.NOT_NOW)) {
                val p = b.press(id)
                assertFalse(p.enabled, "confirming $confirming, $id: not enabled")
                b.tap(p)
            }
            assertEquals(0, b.api.asked(), "confirming $confirming: nothing asked")
            b.crashes.none()
        }
    }

    @Test
    fun everySceneStillBuildsAListAndEveryOtherScreenKeepsItsIds() {
        var checks = 0
        for (scene in FakeScene.entries) {
            val crashes = Crashes()
            val api = fake(scene)
            val m = model(api, crashes)
            val screens = IphoneScreens(m, crashes.scope, {})
            val l = screens.rows
            val s = api.snapshot
            val ids = ArrayList<String>().also { out -> IphoneForm.walk(l.rows) { out += it.id } }.filter { !it.startsWith("frame.") }
            val entry = s.entry
            if (s.phase == AppPhase.ENTRY && entry is EntryScreen.CheckAccount) {
                checks++
                assertTrue(ids.isNotEmpty() && ids.all { it.startsWith("checkAccount.") }, "$scene: the check's rows: $ids")
            } else if (s.phase == AppPhase.ENTRY && entry != null) {
                val notDrawn = ids == listOf("notDrawn." + entry::class.simpleName)
                drawnEntryPrefixes[entry::class]?.takeIf { !notDrawn }?.let { prefix ->
                    assertTrue(ids.all { it.startsWith(prefix) }, "$scene: its rows keep their ids: $ids")
                }
                assertFalse(ids.any { it.startsWith("checkAccount.") }, "$scene: none of the check's rows")
            }
            crashes.none()
        }
        assertTrue(checks > 0, "a scene shows the check")
    }
}
