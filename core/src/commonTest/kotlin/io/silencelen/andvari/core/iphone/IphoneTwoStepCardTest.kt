package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountSettingsApi
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.DeletionResult
import io.silencelen.andvari.core.app.DeletionScreen
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.TwoStepEnrolment
import io.silencelen.andvari.core.app.TwoStepKey
import io.silencelen.andvari.core.app.TwoStepResult
import io.silencelen.andvari.core.app.TwoStepScreen
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CompletableDeferred
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Settings' card Two-step sign-in in its first form: the press, the open card, its Back, and every road that ends an open. */
class IphoneTwoStepCardTest {
    /** The engine's account settings, counting every call of the two-step screen and of the deletion, able to hold or fail the open. */
    private class Counted(val inner: AccountSettingsApi) : AccountSettingsApi by inner {
        var opens = 0
        var closes = 0
        var others = 0
        var gate: CompletableDeferred<PlainResult>? = null
        var answer: PlainResult? = null
        var fault = false

        override suspend fun openTwoStep(): PlainResult {
            opens++
            if (fault) throw IllegalStateException("fault-a")
            gate?.let { return it.await() }
            return answer ?: inner.openTwoStep()
        }

        override fun closeTwoStep() {
            closes++
            inner.closeTwoStep()
        }

        override suspend fun startTwoStep(screen: TwoStepScreen, password: String): TwoStepResult {
            others++
            return inner.startTwoStep(screen, password)
        }

        override fun twoStepKey(enrolment: TwoStepEnrolment): TwoStepKey? {
            return inner.twoStepKey(enrolment)
        }

        override suspend fun confirmTwoStep(enrolment: TwoStepEnrolment, code: String): TwoStepResult {
            others++
            return inner.confirmTwoStep(enrolment, code)
        }

        override suspend fun turnOffTwoStep(screen: TwoStepScreen, code: String): TwoStepResult {
            others++
            return inner.turnOffTwoStep(screen, code)
        }

        override suspend fun turnOffTwoStepWithPassword(screen: TwoStepScreen, code: String, password: String): TwoStepResult {
            others++
            return inner.turnOffTwoStepWithPassword(screen, code, password)
        }

        override suspend fun replaceTwoStepKey(screen: TwoStepScreen, code: String, password: String): TwoStepResult {
            others++
            return inner.replaceTwoStepKey(screen, code, password)
        }

        override suspend fun openDeletion(): PlainResult {
            others++
            return inner.openDeletion()
        }

        override fun closeDeletion() {
            others++
            inner.closeDeletion()
        }

        override suspend fun deleteAccount(screen: DeletionScreen, typedEmail: String, password: String, code: String?): DeletionResult {
            others++
            return inner.deleteAccount(screen, typedEmail, password, code)
        }

        override suspend fun checkDeletion(screen: DeletionScreen): PlainResult {
            others++
            return inner.checkDeletion(screen)
        }
    }

    /** The fake, whose snapshot can say busy and whose content can be handed as a new instance over the same vault. */
    private class Api(val fake: FakeAppApi) : AppApi by fake {
        var busy = false
        var other = false
        val counted = Counted(fake.settings)
        private var wrapped: Wrapped? = null

        inner class Wrapped(val inner: VaultContent) : VaultContent by inner {
            override val state: ContentState get() = inner.state
        }

        override val settings: AccountSettingsApi get() = counted

        override val snapshot: AppSnapshot
            get() {
                val s = fake.snapshot
                return if (busy) AppSnapshot(s.phase, s.entry, s.locked, s.account, s.instance, s.oldData, true) else s
            }

        override val content: VaultContent?
            get() {
                val c = fake.content ?: return null
                if (!other) return c
                val w = wrapped
                return if (w != null && w.inner === c) w else Wrapped(c).also { wrapped = it }
            }
    }

    private class Bed {
        val crashes = Crashes()
        val api = Api(fake(FakeScene.VAULTS))
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})
        val asks: Counted get() = api.counted

        init {
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun all(list: IphoneRowList = screens.rows): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }
        fun ids(list: IphoneRowList = screens.rows): List<String> = all(list).map { it.id }.filter { !it.startsWith("frame.") }
        fun card(): List<String> = ids().filter { it.startsWith(ROOT) }
        fun press(id: String, list: IphoneRowList = screens.rows): IphoneRow.Press = assertIs<IphoneRow.Press>(all(list).single { it.id == id }, id)
        fun line(id: String): IphoneRow.Line = assertIs<IphoneRow.Line>(all().single { it.id == id }, id)
        fun tap(id: String) {
            press(id).tap.press(emptyMap())
            seen()
        }

        fun open() {
            tap(SETTINGS)
            assertTrue(m.settingsOnShow(), "the bed: the page")
        }

        fun back(id: String = BACK) {
            assertIs<IphoneRow.Back>(all().single { it.id == id }, id).tap.press(emptyMap())
            seen()
        }

        fun backRow(id: String, list: IphoneRowList = screens.rows): IphoneRow.Back = assertIs<IphoneRow.Back>(all(list).single { it.id == id }, id)

        fun lock() {
            screens.actions.lock()
            seen()
        }

        fun unlock() {
            m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
            seen()
        }

        fun busyList(): IphoneRowList {
            api.busy = true
            val s = api.snapshot
            api.busy = false
            return IphoneVaultRows.open(IphoneForm(m, null, {}, {}), m, "case", { s }, screens.actions) { it }
        }

        fun fakeContent(): FakeVaultContent = assertNotNull(api.fake.fakeContent, "the bed: the vault is open")

        fun twoStep(): TwoStepScreen? = assertNotNull(api.snapshot.account).twoStep

        /** The card's rows for [screen], built straight from it. */
        fun built(screen: TwoStepScreen?, said: IphoneText? = null): List<IphoneRow> =
            IphoneTwoStepRows.card(IphoneForm(m, null, {}, {}), screen, false, false, false, said, screens.actions)

        /** Nothing of the settings but the two-step screen's open and close was ever asked. */
        fun noOtherAsked() {
            assertEquals(0, asks.others, "only the open and the close")
        }

        /** The list stands: its own presses are drawn, and no screen is left undrawn. */
        fun listDrawn() {
            val ids = ids()
            assertTrue(IphoneVaultRows.SETTINGS in ids && IphoneVaultRows.LOCK in ids, "the list: $ids")
            assertFalse(ids.any { it.startsWith("notDrawn.") }, "$ids")
        }
    }

    private companion object {
        const val ROOT = "vault.settings.twoStep."
        const val SETTINGS = "vault.settings"
        const val BACK = "vault.settings.back"
        const val BACKUP_SAID = "vault.settings.backup.said"
        const val DELETION_SAID = "vault.settings.deletion.said"
        const val TITLE = "vault.settings.twoStep.title"
        const val OPEN = "vault.settings.twoStep.open"
        const val SAID = "vault.settings.twoStep.said"
        const val STATE = "vault.settings.twoStep.state"
        const val TURN_ON_FIELD = "vault.settings.twoStep.turnOnPassword"
        const val TURN_ON = "vault.settings.twoStep.turnOn"
    }

    private fun ph(text: IphoneText, what: String): IphoneText.Ph = assertIs<IphoneText.Ph>(text, what)

    private fun textOf(r: IphoneRow): IphoneText? = when (r) {
        is IphoneRow.Line -> r.text
        is IphoneRow.Title -> r.text
        is IphoneRow.Press -> r.label
        else -> null
    }

    private fun entry(rows: List<IphoneRow>, id: String): IphonePlaceholder = ph(assertNotNull(textOf(rows.single { it.id == id }), id), id).placeholder

    private fun look(rows: List<IphoneRow>, id: String): IphoneLineLook = assertIs<IphoneRow.Line>(rows.single { it.id == id }, id).look

    /** Attack: the card out of place, drawn on a stopped copy, or its press enabled while the engine is busy. */
    @Test
    fun theClosedCardStandsDirectlyBeforeTheDevicesCard() {
        val b = Bed()
        b.open()
        val ids = b.ids()
        assertEquals(1, ids.count { it == OPEN }, "once: $ids")
        assertEquals(ids.indexOf(IphoneVaultRows.SETTINGS_CARDS_GAP) + 1, ids.indexOf(OPEN), "the gap, then the press: $ids")
        assertEquals(ids.indexOf(OPEN) + 1, ids.indexOf(IphoneDevicesRows.OPEN), "directly before the card Your devices: $ids")
        assertEquals(ids.indexOf(OPEN) + 2, ids.indexOf(IphonePassChangeRows.OPEN), "then the password's card: $ids")
        assertEquals(listOf(OPEN), b.card(), "closed: the press alone")
        assertFalse(TITLE in ids, "no title in Settings: $ids")
        val p = b.press(OPEN)
        assertEquals(IphonePlaceholder.TWO_STEP_TITLE, ph(p.label, "label").placeholder)
        assertEquals(IphonePressStyle.QUIET, p.style)
        assertTrue(p.enabled, "free: enabled")
        assertFalse(b.press(OPEN, b.busyList()).enabled, "busy: not enabled")

        val c = Bed()
        c.fakeContent().stopAtJump()
        c.seen()
        assertTrue(assertNotNull(c.api.snapshot.account).restoredStop.isNotEmpty(), "the bed: stopped")
        c.open()
        assertEquals(emptyList(), c.card(), "not offered on a stopped copy")
        c.screens.actions.openTwoStep {}
        c.seen()
        assertEquals(0, c.asks.opens, "not asked on a stopped copy")
        b.noOtherAsked()
        c.noOtherAsked()
        b.crashes.none()
        c.crashes.none()
    }

    /** Attack: a second press, a kept tap or a direct call asks again while the open is awaited; a road keeps the mark. */
    @Test
    fun theOpenAsksOnceWhileAwaitedAndAgainAfterEveryEnd() {
        val b = Bed()
        b.open()
        val first = CompletableDeferred<PlainResult>()
        b.asks.gate = first
        val kept = b.press(OPEN)
        kept.tap.press(emptyMap())
        b.seen()
        assertEquals(1, b.asks.opens)
        assertTrue(b.m.twoStepOpenAwaited, "awaited")
        assertFalse(b.press(OPEN).enabled, "not enabled while awaited")
        b.press(OPEN).tap.press(emptyMap())
        kept.tap.press(emptyMap())
        b.screens.actions.openTwoStep {}
        b.seen()
        assertEquals(1, b.asks.opens, "nothing more asked while awaited")

        // An answer lets the mark go.
        first.complete(PlainResult.UNREACHABLE)
        b.seen()
        assertFalse(b.m.twoStepOpenAwaited, "an answer")
        b.asks.gate = null
        b.asks.answer = PlainResult.UNREACHABLE
        b.tap(OPEN)
        assertEquals(2, b.asks.opens, "asked again after an answer")

        // A fault lets it go.
        b.asks.fault = true
        b.tap(OPEN)
        assertEquals(3, b.asks.opens)
        assertFalse(b.m.twoStepOpenAwaited, "a fault")
        b.asks.fault = false
        b.tap(OPEN)
        assertEquals(4, b.asks.opens, "asked again after a fault")

        // A lock lets it go.
        val second = CompletableDeferred<PlainResult>()
        b.asks.gate = second
        b.tap(OPEN)
        assertEquals(5, b.asks.opens)
        assertTrue(b.m.twoStepOpenAwaited)
        b.lock()
        assertFalse(b.m.twoStepOpenAwaited, "a lock")
        b.unlock()
        b.open()
        b.tap(OPEN)
        assertEquals(6, b.asks.opens, "asked again after a lock")

        // A new content lets it go.
        b.api.other = true
        b.seen()
        assertFalse(b.m.twoStepOpenAwaited, "a new content")
        b.open()
        // The press drawn for this opening of the vault keeps its own run until that run ends; the model asks again.
        b.screens.actions.openTwoStep {}
        b.seen()
        assertEquals(7, b.asks.opens, "asked again after a new content")

        // The model's close lets it go.
        assertTrue(b.m.twoStepOpenAwaited)
        b.m.close()
        assertFalse(b.m.twoStepOpenAwaited, "the model's close")
        second.complete(PlainResult.UNREACHABLE)
        assertEquals(0, b.asks.closes, "never the close")
        b.noOtherAsked()
    }

    /** Attack: the open card draws a field, a row before its Back or a Close, a line of another entry, or anything of the key. */
    @Test
    fun theOpenCardIsBackTheTitleTheStateBothFieldsTurnOffAndTheNewKeyPress() {
        val b = Bed()
        val on = b.built(TwoStepScreen(true, null))
        assertEquals(listOf(IphoneTwoStepRows.BACK, TITLE, STATE, IphoneTwoStepRows.MASTER_FIELD, IphoneTwoStepRows.CODE_FIELD, IphoneTwoStepRows.TURN_OFF, IphoneTwoStepRows.NEW_KEY), on.map { it.id })
        assertFalse(assertIs<IphoneRow.Title>(on.single { it.id == TITLE }).small, "the page's title")
        assertEquals(IphonePlaceholder.TWO_STEP_TITLE, entry(on, TITLE))
        assertEquals(IphonePlaceholder.TWO_STEP_ON, entry(on, STATE))
        assertEquals(IphonePlaceholder.TWO_STEP_NEW_KEY, entry(on, IphoneTwoStepRows.NEW_KEY))
        assertEquals(IphonePressStyle.QUIET, assertIs<IphoneRow.Press>(on.single { it.id == IphoneTwoStepRows.NEW_KEY }).style)
        val back = assertIs<IphoneRow.Back>(on.single { it.id == IphoneTwoStepRows.BACK })
        assertEquals(IphonePlaceholder.ITEM_BACK, ph(back.label, "back").placeholder)

        val off = b.built(TwoStepScreen(false, null))
        assertEquals(listOf(IphoneTwoStepRows.BACK, TITLE, STATE, TURN_ON_FIELD, TURN_ON), off.map { it.id })
        assertEquals(IphonePlaceholder.TWO_STEP_OFF, entry(off, STATE))

        for (enabled in listOf(true, false)) {
            val enrolled = b.built(TwoStepScreen(enabled, TwoStepEnrolment()))
            assertEquals(listOf(IphoneTwoStepRows.BACK, TITLE, STATE, IphoneTwoStepRows.KEY_GONE), enrolled.map { it.id }, "with an enrolment and no key")
            assertEquals(if (enabled) IphonePlaceholder.TWO_STEP_ON else IphonePlaceholder.TWO_STEP_OFF, entry(enrolled, STATE))
        }

        // An enrolment the engine holds: the page draws its key only in groups, never whole, and nothing of its address.
        b.open()
        b.tap(OPEN)
        val screen = assertNotNull(b.twoStep(), "the bed: open")
        b.m.run({ b.api.fake.settings.startTwoStep(screen, FakeScenes.PASSWORD) })
        b.seen()
        val enrolment = assertNotNull(b.twoStep()?.enrolment, "the bed: an enrolment")
        val key = assertNotNull(b.api.fake.settings.twoStepKey(enrolment), "the bed: a key")
        assertEquals(listOf(IphoneTwoStepRows.BACK, TITLE, STATE, IphoneTwoStepRows.SCAN, IphoneTwoStepRows.QR,IphoneTwoStepRows.TYPE_KEY, IphoneTwoStepRows.KEY, IphoneTwoStepRows.VERIFY_FIELD, IphoneTwoStepRows.VERIFY), b.card().filter { it != SAID }.map { if (it.startsWith("${IphoneTwoStepRows.VERIFY}.")) IphoneTwoStepRows.VERIFY else it }, "${b.card()}")
        val drawn = b.all()
        val marks = listOf(key.secret, key.secret.take(8), key.uri)
        for (r in drawn) {
            val shown = textOf(r)?.shown()
            for (mark in marks) {
                assertFalse(mark in r.id, "${r.id} holds the key")
                if (shown != null) assertFalse(mark in shown, "${r.id} draws the key")
            }
        }
        assertEquals(0, b.asks.closes)
        b.noOtherAsked()
        b.crashes.none()
    }

    /** Attack: the card's Back asks nothing, or a way off the page leaves the list hidden or asks the engine what Android does not. */
    @Test
    fun closeAndEveryWayOffDoAsAndroidAndTheListIsDrawnAfter() {
        val b = Bed()
        b.open()
        b.tap(OPEN)
        assertNotNull(b.twoStep(), "the bed: open")
        val card = b.card()
        assertEquals(listOf(IphoneTwoStepRows.BACK, TITLE), card.take(2), "$card")
        assertFalse("${ROOT}close" in card, "no Close: $card")
        assertFalse(OPEN in card, "$card")
        assertTrue(b.backRow(IphoneTwoStepRows.BACK).enabled)
        assertFalse(b.backRow(IphoneTwoStepRows.BACK, b.busyList()).enabled, "busy: not enabled")

        b.back(IphoneTwoStepRows.BACK)
        assertEquals(1, b.asks.closes)
        assertNull(b.twoStep(), "closed")
        assertEquals(listOf(OPEN), b.card())

        // The way back from Settings asks nothing, as on Android; the list stands, and the card stands open again in Settings.
        b.tap(OPEN)
        assertNotNull(b.twoStep())
        // The card's page draws no way out of Settings but its Back, which closes the card: the model's own call
        // leaves Settings while the card stays open.
        b.m.closeSettings()
        b.seen()
        assertFalse(b.m.settingsOnShow())
        assertEquals(1, b.asks.closes, "the way back asks nothing")
        b.listDrawn()
        b.open()
        assertEquals(STATE, b.card()[2], "still open")

        // A lock: the iPhone asks nothing; the list stands after the unlock.
        b.lock()
        b.unlock()
        assertEquals(1, b.asks.closes, "a lock asks nothing")
        b.listDrawn()

        // A lock with an enrolment the engine keeps: Settings stands after the unlock, as on Android.
        b.open()
        if (b.twoStep() == null) b.tap(OPEN)
        val screen = assertNotNull(b.twoStep())
        b.m.run({ b.api.fake.settings.startTwoStep(screen, FakeScenes.PASSWORD) })
        b.seen()
        b.lock()
        b.unlock()
        assertEquals(1, b.asks.closes)
        assertTrue(b.m.settingsOnShow(), "inside a set-up")
        b.m.run({ b.api.fake.settings.confirmTwoStep(assertNotNull(b.twoStep()?.enrolment), b.api.fake.script.authenticatorCode) })
        b.seen()
        // The card's page draws no way out of Settings but its Back, which closes the card: the model's own call
        // leaves Settings while the card stays open.
        b.m.closeSettings()
        b.seen()
        b.listDrawn()

        // A new content: the page goes, the iPhone asks nothing, and the list stands.
        b.open()
        if (b.twoStep() == null) b.tap(OPEN)
        assertNotNull(b.twoStep())
        b.api.other = true
        b.seen()
        assertFalse(b.m.settingsOnShow())
        assertEquals(1, b.asks.closes, "a new content asks nothing")
        b.listDrawn()
        b.noOtherAsked()
        b.crashes.none()
    }

    /** Attack: an answer of the open not done said elsewhere on the page or not at all; a late one drawn past the shared road. */
    @Test
    fun anAnswerNotDoneIsSaidUnderThePressAndNowhereElse() {
        val b = Bed()
        val built = b.built(null, said = IphoneText.Plain("said-a"))
        assertEquals(listOf(OPEN, SAID), built.map { it.id })
        assertEquals(IphoneLineLook.ERROR, look(built, SAID))
        val open = b.built(TwoStepScreen(false, null), said = IphoneText.Plain("said-a"))
        assertEquals(listOf(IphoneTwoStepRows.BACK, TITLE, STATE, TURN_ON_FIELD, TURN_ON, SAID), open.map { it.id })

        b.open()
        b.asks.answer = PlainResult.UNREACHABLE
        b.tap(OPEN)
        val said = assertNotNull(b.m.saidIn(b.api.snapshot, SaidSection.TWO_STEP), "said in the two-step section")
        assertEquals(PlainResult.UNREACHABLE, said.result)
        assertEquals(listOf(OPEN, SAID), b.card())
        assertEquals(assertNotNull(IphoneSentences.said(said)).shown(), b.line(SAID).text.shown())
        val ids = b.ids()
        assertFalse(BACKUP_SAID in ids, "$ids")
        assertFalse(DELETION_SAID in ids, "$ids")

        // A late answer, after a lock: it goes by the shared road, and the card draws only what that road holds.
        val late = CompletableDeferred<PlainResult>()
        b.asks.answer = null
        b.asks.gate = late
        b.tap(OPEN)
        b.lock()
        late.complete(PlainResult.UNREACHABLE)
        b.seen()
        b.asks.gate = null
        b.unlock()
        b.open()
        val now = b.m.saidIn(b.api.snapshot, SaidSection.TWO_STEP)
        if (now == null) assertFalse(SAID in b.card(), "${b.card()}") else assertEquals(assertNotNull(IphoneSentences.said(now)).shown(), b.line(SAID).text.shown())
        b.noOtherAsked()
        b.crashes.none()
    }

    /** Attack: a direct call of the open or the close while Settings does not stand, or while another page stands over it. */
    @Test
    fun aDirectCallOffTheCardAsksNothing() {
        val b = Bed()
        b.screens.actions.openTwoStep {}
        b.seen()
        assertEquals(0, b.asks.opens, "the list stands: no open")

        // Open in the engine, the page left: the close asks nothing.
        b.open()
        b.tap(OPEN)
        assertNotNull(b.twoStep())
        // The card's page draws no way out of Settings but its Back, which closes the card: the model's own call
        // leaves Settings while the card stays open.
        b.m.closeSettings()
        b.seen()
        b.screens.actions.closeTwoStep()
        b.seen()
        assertEquals(0, b.asks.closes, "the list stands: no close")
        assertNotNull(b.twoStep())

        // An export stands over Settings: neither the close nor the open asks.
        b.open()
        b.screens.actions.openExport(ExportKind.CSV) {}
        b.seen()
        assertNotNull(b.fakeContent().state.exporting, "the bed: an export over the page")
        assertFalse(TITLE in b.ids(), "the export's page stands")
        b.screens.actions.closeTwoStep()
        b.seen()
        assertEquals(0, b.asks.closes, "an export over the page: no close")
        b.screens.actions.closeExport()
        b.seen()
        assertTrue(TITLE in b.ids(), "the page again")
        b.back(IphoneTwoStepRows.BACK)
        assertEquals(1, b.asks.closes)
        b.screens.actions.openExport(ExportKind.CSV) {}
        b.seen()
        assertNotNull(b.fakeContent().state.exporting, "the bed: an export over the page")
        val before = b.asks.opens
        b.screens.actions.openTwoStep {}
        b.seen()
        assertEquals(before, b.asks.opens, "an export over the page: no open")
        b.noOtherAsked()
        b.crashes.none()
    }

    /** Attack: an id outside the card, or one that stands twice in the card or beside the page's other rows. */
    @Test
    fun everyIdIsTheCardsAndStandsOnce() {
        val b = Bed()
        val said = IphoneText.Plain("said-a")
        val built = listOf(
            b.built(null, said),
            b.built(TwoStepScreen(true, null), said),
            b.built(TwoStepScreen(false, null), said),
            b.built(TwoStepScreen(true, TwoStepEnrolment()), said),
            b.built(TwoStepScreen(false, TwoStepEnrolment()), said),
        )
        for (rows in built) {
            val ids = rows.map { it.id }
            for (id in ids) assertTrue(id.startsWith(ROOT), id)
            assertEquals(ids.size, ids.toSet().size, "distinct: $ids")
        }

        b.open()
        b.asks.answer = PlainResult.UNREACHABLE
        b.tap(OPEN)
        val closed = b.ids()
        assertTrue(SAID in closed, "$closed")
        assertEquals(closed.size, closed.toSet().size, "distinct on the page: $closed")
        b.asks.answer = null
        b.tap(OPEN)
        assertNotNull(b.twoStep())
        val opened = b.ids()
        assertEquals(opened.size, opened.toSet().size, "distinct on the page: $opened")
        assertTrue(IphoneTwoStepRows.BACK in opened, "$opened")
        b.noOtherAsked()
        b.crashes.none()
    }

    /** The engine's account settings, counting only the open and the close of the two-step screen. */
    private class PlainCounted(val inner: AccountSettingsApi) : AccountSettingsApi by inner {
        var opens = 0
        var closes = 0

        override suspend fun openTwoStep(): PlainResult {
            opens++
            return inner.openTwoStep()
        }

        override fun closeTwoStep() {
            closes++
            inner.closeTwoStep()
        }
    }

    /** The fake, whose snapshot can say busy. */
    private class PlainApi(val fake: FakeAppApi) : AppApi by fake {
        var busy = false
        val counted = PlainCounted(fake.settings)
        override val settings: AccountSettingsApi get() = counted
        override val snapshot: AppSnapshot
            get() {
                val s = fake.snapshot
                return if (busy) AppSnapshot(s.phase, s.entry, s.locked, s.account, s.instance, s.oldData, true) else s
            }
    }

    private class PlainBed {
        val crashes = Crashes()
        val api = PlainApi(fake(FakeScene.VAULTS))
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})
        val a get() = screens.actions

        init {
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        fun ids() = all().map { it.id }
        fun press(id: String) = assertIs<IphoneRow.Press>(all().single { it.id == id }, id)
        fun tap(id: String) {
            press(id).tap.press(emptyMap())
            seen()
        }

        fun backRow(id: String) = assertIs<IphoneRow.Back>(all().single { it.id == id }, id)
        fun back(id: String) {
            backRow(id).tap.press(emptyMap())
            seen()
        }

        fun twoStepOpen() = api.snapshot.account?.twoStep != null
    }

    /** Attack: a direct open or close while the engine is busy, or an open while the card is open. */
    @Test
    fun directCallsWhileTheEngineIsBusyAskNothing() {
        val b = PlainBed()
        b.a.openSettings()
        b.seen()
        b.tap(OPEN)
        assertTrue(b.twoStepOpen(), "the bed: open")
        assertEquals(1, b.api.counted.opens)
        b.a.openTwoStep {}
        b.seen()
        assertEquals(1, b.api.counted.opens, "open while open")
        b.api.busy = true
        b.seen()
        b.a.closeTwoStep()
        b.seen()
        assertEquals(0, b.api.counted.closes, "close while busy")
        b.api.busy = false
        b.seen()
        b.back(IphoneTwoStepRows.BACK)
        assertEquals(1, b.api.counted.closes)
        b.api.busy = true
        b.seen()
        b.a.openTwoStep {}
        b.seen()
        assertEquals(1, b.api.counted.opens, "open while busy")
        b.crashes.none()
    }

    /** Attack: a direct call under an item's page over Settings, or the card's presses dead once that page goes. */
    @Test
    fun anItemOverSettingsTakesNoCallAndTheCardWorksAfter() {
        val b = PlainBed()
        b.a.openSettings()
        b.seen()
        b.tap(OPEN)
        assertTrue(b.twoStepOpen())
        val item = assertNotNull(b.api.fake.fakeContent).seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Bank", "rowan-k", "k9-unseen-word", "https://bank.example")
        b.seen()
        b.a.openItem(item)
        b.seen()
        assertFalse(TITLE in b.ids(), "an item over Settings: ${b.ids()}")
        b.a.closeTwoStep()
        b.seen()
        assertEquals(0, b.api.counted.closes, "close under an item's page")
        b.a.closeItem()
        b.seen()
        assertTrue(TITLE in b.ids(), "Settings again: ${b.ids()}")
        assertTrue(b.backRow(IphoneTwoStepRows.BACK).enabled)
        b.back(IphoneTwoStepRows.BACK)
        assertEquals(1, b.api.counted.closes, "the Back works after the item's page")
        assertFalse(b.twoStepOpen())
        b.a.openItem(item)
        b.seen()
        b.a.openTwoStep {}
        b.seen()
        assertEquals(1, b.api.counted.opens, "open under an item's page")
        b.a.closeItem()
        b.seen()
        b.tap(OPEN)
        assertEquals(2, b.api.counted.opens, "open works after the item's page")
        b.crashes.none()
    }

    /** Attack: a direct open under the Trash over Settings, or the card dead once the Trash goes. */
    @Test
    fun theTrashOverSettingsTakesNoOpenAndTheCardWorksAfter() {
        val b = PlainBed()
        b.a.openSettings()
        b.seen()
        b.a.openTrash {}
        b.seen()
        val trashUp = assertNotNull(b.m.content.value).state.trash != null
        if (trashUp) {
            b.a.openTwoStep {}
            b.seen()
            assertEquals(0, b.api.counted.opens, "open under the Trash")
            b.a.closeTrash()
            b.seen()
        }
        assertTrue(IphoneVaultRows.SETTINGS_CARDS_GAP in b.ids(), "Settings: ${b.ids()}")
        b.tap(OPEN)
        assertEquals(1, b.api.counted.opens, "open works after the Trash")
        assertNull(b.m.saidIn(b.api.snapshot, SaidSection.TWO_STEP))
        b.crashes.none()
    }
}
