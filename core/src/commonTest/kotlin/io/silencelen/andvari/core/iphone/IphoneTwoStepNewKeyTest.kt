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
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** Settings' card Two-step sign-in while it is on: the press for a new key, what it asks, what it draws, says and forgets. */
class IphoneTwoStepNewKeyTest {
    /** The engine's account settings, counting every call of the card, able to hold or fail the new key. */
    private class Counted(val inner: AccountSettingsApi) : AccountSettingsApi by inner {
        var opens = 0
        var replaces = 0
        var offs = 0
        var starts = 0
        var confirms = 0
        var others = 0
        var closes = 0
        var keyReads = 0
        var replaceScreen: TwoStepScreen? = null
        var replaceCode: String? = null
        var replaceWord: String? = null
        var confirmed: TwoStepEnrolment? = null
        var gate: CompletableDeferred<TwoStepResult>? = null
        var fault = false

        override suspend fun openTwoStep(): PlainResult {
            opens++
            return inner.openTwoStep()
        }

        override suspend fun replaceTwoStepKey(screen: TwoStepScreen, code: String, password: String): TwoStepResult {
            replaces++
            replaceScreen = screen
            replaceCode = code
            replaceWord = password
            if (fault) throw IllegalStateException("fault-n")
            gate?.let { return it.await() }
            return inner.replaceTwoStepKey(screen, code, password)
        }

        override suspend fun turnOffTwoStepWithPassword(screen: TwoStepScreen, code: String, password: String): TwoStepResult {
            offs++
            return inner.turnOffTwoStepWithPassword(screen, code, password)
        }

        override suspend fun startTwoStep(screen: TwoStepScreen, password: String): TwoStepResult {
            starts++
            return inner.startTwoStep(screen, password)
        }

        override fun closeTwoStep() {
            closes++
            inner.closeTwoStep()
        }

        override fun twoStepKey(enrolment: TwoStepEnrolment): TwoStepKey? {
            keyReads++
            return inner.twoStepKey(enrolment)
        }

        override suspend fun confirmTwoStep(enrolment: TwoStepEnrolment, code: String): TwoStepResult {
            confirms++
            confirmed = enrolment
            return inner.confirmTwoStep(enrolment, code)
        }

        override suspend fun turnOffTwoStep(screen: TwoStepScreen, code: String): TwoStepResult {
            offs++
            return inner.turnOffTwoStep(screen, code)
        }

        override suspend fun openDeletion(): PlainResult {
            others++
            return inner.openDeletion()
        }

        override suspend fun deleteAccount(screen: DeletionScreen, typedEmail: String, password: String, code: String?): DeletionResult {
            others++
            return inner.deleteAccount(screen, typedEmail, password, code)
        }
    }

    /** The fake, whose snapshot can say busy, whose content can be handed as a new instance, and whose wait can be set. */
    private class Api(val fake: FakeAppApi) : AppApi by fake {
        var busy = false
        var other = false
        var wait: Int? = null
        val counted = Counted(fake.settings)
        private var wrapped: Wrapped? = null

        inner class Wrapped(val inner: VaultContent) : VaultContent by inner {
            override val state: ContentState get() = inner.state
        }

        override val settings: AccountSettingsApi get() = counted

        override fun retryAfterSeconds(): Int = wait ?: fake.retryAfterSeconds()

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
        val code: String get() = api.fake.script.authenticatorCode

        /** Every drawing of the page this bed read, so that a case can look for a typed text in each. */
        val drawings = ArrayList<List<IphoneRow>>()

        init {
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun all(list: IphoneRowList = screens.rows): List<IphoneRow> =
            ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }.also { drawings += it }
        fun ids(list: IphoneRowList = screens.rows): List<String> = all(list).map { it.id }.filter { !it.startsWith("frame.") }
        fun card(): List<String> = ids().filter { it.startsWith(ROOT) }
        fun press(id: String, list: IphoneRowList = screens.rows): IphoneRow.Press = assertIs<IphoneRow.Press>(all(list).single { it.id == id }, id)
        fun input(id: String): IphoneRow.Input = assertIs<IphoneRow.Input>(all().single { it.id == id }, id)
        fun line(id: String): IphoneRow.Line = assertIs<IphoneRow.Line>(all().single { it.id == id }, id)
        fun tap(id: String) {
            press(id).tap.press(emptyMap())
            seen()
        }

        fun open() {
            press(SETTINGS).tap.press(emptyMap())
            seen()
            assertTrue(m.settingsOnShow(), "the bed: the page")
        }

        fun openCard() {
            if (twoStep() == null) tap(OPEN)
            assertNotNull(twoStep(), "the bed: the card is open")
        }

        /** Settings drawn, the card open, two-step sign-in on and no enrolment, set up past the counted settings. */
        fun on() {
            open()
            openCard()
            val screen = assertNotNull(twoStep())
            m.run({ api.fake.settings.startTwoStep(screen, FakeScenes.PASSWORD) })
            seen()
            val enrolment = assertNotNull(twoStep()?.enrolment, "the bed: an enrolment")
            m.run({ api.fake.settings.confirmTwoStep(enrolment, api.fake.script.authenticatorCode) })
            seen()
            val now = assertNotNull(twoStep(), "the bed: open")
            assertTrue(now.enabled, "the bed: on")
            assertNull(now.enrolment, "the bed: no enrolment")
        }

        fun typed(word: String = FakeScenes.PASSWORD, typedCode: String = code): Map<String, String> = mapOf(MASTER to word, CODE to typedCode)

        fun pressNew(typed: Map<String, String> = typed()) {
            press(NEW_KEY).tap.press(typed)
            seen()
        }

        fun direct(word: String = FakeScenes.PASSWORD, typedCode: String = code) {
            screens.actions.replaceTwoStepKey(typedCode, word) {}
            seen()
        }

        fun back(id: String = BACK) {
            assertIs<IphoneRow.Back>(all().single { it.id == id }, id).tap.press(emptyMap())
            seen()
        }

        fun lock() {
            screens.actions.lock()
            seen()
        }

        fun unlock() {
            m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
            seen()
        }

        /** The engine's contacts screen brought up over Settings, which stays the model's own page. */
        fun over() {
            m.run({ contacts.openContacts() })
            seen()
            assertNotNull(api.snapshot.account?.contacts, "the bed: contacts over Settings")
            assertTrue(m.settingsOnShow(), "the bed: the model's own page is still Settings")
            assertTrue(card().isEmpty(), "the bed: the card is not drawn: ${card()}")
        }

        /** The engine's contacts screen gone, so that Settings is drawn again. */
        fun gone() {
            api.contacts.closeContacts()
            seen()
            assertNull(api.snapshot.account?.contacts, "the bed: contacts gone")
            assertTrue(card().isNotEmpty(), "the bed: the card is drawn again")
        }

        fun fakeContent(): FakeVaultContent =assertNotNull(api.fake.fakeContent, "the bed: the vault is open")

        fun twoStep(): TwoStepScreen? = assertNotNull(api.snapshot.account).twoStep

        fun built(screen: TwoStepScreen?, said: IphoneText? = null, appBusy: Boolean = false, awaited: Boolean = false): List<IphoneRow> =
            IphoneTwoStepRows.card(IphoneForm(m, null, {}, {}), screen, appBusy, false, awaited, said, screens.actions)

        /** The one Verify press of the card drawn now, by its id's prefix. */
        fun verify(): IphoneRow.Press {
            val found = all().filter { it.id.startsWith(VERIFY_AT) }
            assertEquals(1, found.size, "one Verify: ${found.map { it.id }}")
            return assertIs<IphoneRow.Press>(found.single())
        }

        /** No drawing this bed read holds [typed] in an id or a text. */
        fun nothingHolds(vararg typed: String) {
            assertTrue(drawings.size < 100_000, "bounded")
            for (rows in drawings) for (r in rows) {
                val shown = textOf(r)?.shown()
                for (t in typed) {
                    assertFalse(t in r.id, "${r.id} holds a typed text")
                    if (shown != null) assertFalse(t in shown, "${r.id} draws a typed text")
                }
            }
        }

        /** Nothing of the settings but the open, the new key and the bed's own engine calls was asked by the card. */
        fun noOtherAsked() {
            assertEquals(0, asks.others, "nothing of another card")
        }
    }

    private companion object {
        const val ROOT = "vault.settings.twoStep."
        const val SETTINGS = "vault.settings"
        const val BACK = "vault.settings.back"
        const val TITLE = "vault.settings.twoStep.title"
        const val OPEN = "vault.settings.twoStep.open"
        const val SAID = "vault.settings.twoStep.said"
        const val STATE = "vault.settings.twoStep.state"
        const val MASTER = "vault.settings.twoStep.password"
        const val CODE = "vault.settings.twoStep.code"
        const val TURN_OFF = "vault.settings.twoStep.turnOff"
        const val NEW_KEY = "vault.settings.twoStep.newKey"
        const val SCAN = "vault.settings.twoStep.scan"
        const val QR = "vault.settings.twoStep.qr"
        const val TYPE_KEY = "vault.settings.twoStep.typeKey"
        const val KEY = "vault.settings.twoStep.key"
        const val VERIFY_FIELD = "vault.settings.twoStep.verifyCode"
        const val VERIFY_AT = "vault.settings.twoStep.verify."
        const val WRONG_WORD = "quartz-lantern-73"
        const val WRONG_CODE = "246802"

        fun textOf(r: IphoneRow): IphoneText? = when (r) {
            is IphoneRow.Line -> r.text
            is IphoneRow.Title -> r.text
            is IphoneRow.Press -> r.label
            is IphoneRow.Input -> r.label
            else -> null
        }
    }

    private fun ph(text: IphoneText, what: String): IphoneText.Ph = assertIs<IphoneText.Ph>(text, what)

    private fun entry(rows: List<IphoneRow>, id: String): IphonePlaceholder = ph(assertNotNull(textOf(rows.single { it.id == id }), id), id).placeholder

    /** The card's ids with the Verify press's number taken off, so that a list can be compared in order. */
    private fun plain(ids: List<String>): List<String> = ids.map { if (it.startsWith(VERIFY_AT)) VERIFY_AT else it }

    /** Attack: the press out of order, in another look, sending other fields, enabled while busy or awaited, or the quiet line kept. */
    @Test
    fun theOnCardDrawsGetANewKeyQuieterAfterTurnOff() {
        val b = Bed()
        val on = b.built(TwoStepScreen(true, null), IphoneText.Plain("said-n"))
        assertEquals(listOf(IphoneTwoStepRows.BACK, TITLE, STATE, MASTER, CODE, TURN_OFF, NEW_KEY, SAID), on.map { it.id })
        assertEquals(listOf(IphoneTwoStepRows.BACK, TITLE, STATE, MASTER, CODE, TURN_OFF, NEW_KEY), b.built(TwoStepScreen(true, null)).map { it.id })
        assertFalse(on.any { it.id.endsWith(".notDrawn") && it.id.contains("newKey") }, "no line in its place")
        val press = assertIs<IphoneRow.Press>(on.single { it.id == NEW_KEY })
        assertEquals(IphonePlaceholder.TWO_STEP_NEW_KEY, entry(on, NEW_KEY))
        assertEquals(IphonePressStyle.QUIET, press.style)
        assertEquals(listOf(MASTER, CODE), press.sends, "it sends both fields and is drawn off while either is empty")
        assertTrue(press.enabled)
        val off = assertIs<IphoneRow.Press>(on.single { it.id == TURN_OFF })
        assertNotEquals(off.style, press.style, "quieter than Turn off")

        assertFalse(assertIs<IphoneRow.Press>(b.built(TwoStepScreen(true, null), appBusy = true).single { it.id == NEW_KEY }).enabled, "busy")
        assertFalse(assertIs<IphoneRow.Press>(b.built(TwoStepScreen(true, null), awaited = true).single { it.id == NEW_KEY }).enabled, "awaited")
        assertFalse(NEW_KEY in b.built(TwoStepScreen(false, null)).map { it.id }, "off")

        b.on()
        assertEquals(listOf(IphoneTwoStepRows.BACK, TITLE, STATE, MASTER, CODE, TURN_OFF, NEW_KEY), b.card())
        assertTrue(b.press(NEW_KEY).enabled)
        assertEquals(0, b.asks.replaces)
        b.noOtherAsked()
        b.crashes.none()
    }

    /** Attack: a screen kept from before, other texts, a second ask while awaited, or a road to another ask of the card. */
    @Test
    fun thePressAsksOnceWithTheStandingScreenAndNothingMoreWhileAwaited() {
        val b = Bed()
        b.on()
        val screen = assertNotNull(b.twoStep())
        val opens = b.asks.opens
        val gate = CompletableDeferred<TwoStepResult>()
        b.asks.gate = gate
        val held = b.press(NEW_KEY)
        held.tap.press(b.typed())
        b.seen()
        assertEquals(1, b.asks.replaces)
        assertSame(screen, b.asks.replaceScreen, "the standing screen")
        assertEquals(b.code, b.asks.replaceCode)
        assertEquals(FakeScenes.PASSWORD, b.asks.replaceWord)
        assertTrue(b.m.twoStepOpenAwaited, "awaited")
        assertFalse(b.press(NEW_KEY).enabled && !b.press(NEW_KEY).busy, "not free while awaited")
        b.press(NEW_KEY).tap.press(b.typed())
        held.tap.press(b.typed())
        b.press(TURN_OFF).tap.press(b.typed())
        b.screens.actions.turnOffTwoStepWithPassword(b.code, FakeScenes.PASSWORD) {}
        b.screens.actions.openTwoStep {}
        b.direct()
        assertEquals(1, b.asks.replaces, "nothing more while awaited")
        assertEquals(0, b.asks.offs, "no Turn off while awaited")
        assertEquals(opens, b.asks.opens, "no open while awaited")

        // An answer lets the mark go.
        gate.complete(TwoStepResult.WRONG_CODE)
        b.seen()
        assertFalse(b.m.twoStepOpenAwaited, "an answer")
        b.asks.gate = null
        b.pressNew(b.typed(typedCode = WRONG_CODE))
        assertEquals(2, b.asks.replaces, "again after an answer")

        // A fault lets it go.
        b.asks.fault = true
        b.pressNew()
        assertEquals(3, b.asks.replaces)
        assertFalse(b.m.twoStepOpenAwaited, "a fault")
        b.asks.fault = false
        b.pressNew(b.typed(typedCode = WRONG_CODE))
        assertEquals(4, b.asks.replaces, "again after a fault")

        // A lock lets it go.
        val second = CompletableDeferred<TwoStepResult>()
        b.asks.gate = second
        b.pressNew()
        assertEquals(5, b.asks.replaces)
        b.lock()
        assertFalse(b.m.twoStepOpenAwaited, "a lock")
        b.unlock()
        if (!b.m.settingsOnShow()) b.open()
        b.openCard()
        b.pressNew(b.typed(typedCode = WRONG_CODE))
        assertEquals(6, b.asks.replaces, "again after a lock")

        // A new content lets it go.
        assertTrue(b.m.twoStepOpenAwaited)
        b.api.other = true
        b.seen()
        assertFalse(b.m.twoStepOpenAwaited, "a new content")
        if (!b.m.settingsOnShow()) b.open()
        b.openCard()
        b.direct(typedCode = WRONG_CODE)
        assertEquals(7, b.asks.replaces, "again after a new content")
        b.m.close()
        second.complete(TwoStepResult.WRONG_CODE)

        assertEquals(0, b.asks.starts, "never a start")
        assertEquals(0, b.asks.confirms, "never a confirm")
        assertEquals(0, b.asks.offs, "never a turn off")
        b.noOtherAsked()
        b.crashes.none()
    }

    /** Attack: an ask in a state where the card does not offer the press. */
    @Test
    fun aDirectCallAsksNothingWhereTheCardDoesNotOfferThePress() {
        // Off.
        val f = Bed()
        f.open()
        f.openCard()
        assertEquals(false, f.twoStep()?.enabled, "the bed: off")
        f.direct()
        assertEquals(0, f.asks.replaces, "off")

        // In a set-up started from off.
        val started = assertNotNull(f.twoStep())
        f.m.run({ f.api.fake.settings.startTwoStep(started, FakeScenes.PASSWORD) })
        f.seen()
        assertNotNull(f.twoStep()?.enrolment, "the bed: a set-up")
        f.direct()
        assertEquals(0, f.asks.replaces, "a set-up from off")

        // In a set-up while on.
        val e = Bed()
        e.on()
        val now = assertNotNull(e.twoStep())
        e.m.run({ e.api.fake.settings.replaceTwoStepKey(now, e.code, FakeScenes.PASSWORD) })
        e.seen()
        assertTrue(e.twoStep()?.enabled == true && e.twoStep()?.enrolment != null, "the bed: on with a set-up")
        val before = e.asks.replaces
        e.direct()
        assertEquals(before, e.asks.replaces, "a set-up while on")
        assertFalse(NEW_KEY in e.card(), "${e.card()}")

        // Busy.
        val c = Bed()
        c.on()
        c.api.busy = true
        c.seen()
        c.direct()
        c.api.busy = false
        c.seen()
        assertEquals(0, c.asks.replaces, "busy")

        // The card closed.
        c.back(IphoneTwoStepRows.BACK)
        assertNull(c.twoStep(), "the bed: closed")
        c.direct()
        assertEquals(0, c.asks.replaces, "closed")

        // Settings not drawn.
        c.openCard()
        // The card's page draws no way out of Settings but its Back, which closes the card: the model's own call
        // leaves Settings while the card stays open.
        c.m.closeSettings()
        c.seen()
        assertFalse(c.m.settingsOnShow())
        c.direct()
        assertEquals(0, c.asks.replaces, "the list stands")

        // A page over Settings.
        c.open()
        c.screens.actions.openExport(ExportKind.CSV) {}
        c.seen()
        assertNotNull(c.fakeContent().state.exporting, "the bed: an export over the page")
        c.direct()
        assertEquals(0, c.asks.replaces, "an export over the page")
        c.screens.actions.closeExport()
        c.seen()

        // A blank code or an empty password.
        c.direct(typedCode = " ")
        c.direct(word = "")
        c.direct(typedCode = "")
        assertEquals(0, c.asks.replaces, "blank code or empty password")
        c.direct()
        assertEquals(1, c.asks.replaces, "the bed: it asks where all holds")

        for (x in listOf(f, e, c)) {
            assertEquals(0, x.asks.offs)
            x.noOtherAsked()
            x.crashes.none()
        }
    }

    /** Attack: a field keeps its text after the work ended, or a drawing holds what was typed. */
    @Test
    fun bothFieldsAreEmptiedOnEveryRoadOfTheNewKey() {
        val b = Bed()
        b.on()
        fun resets(): Pair<Int, Int> = b.input(MASTER).reset to b.input(CODE).reset

        // An answer.
        var before = resets()
        b.pressNew(b.typed(WRONG_WORD, WRONG_CODE))
        var after = resets()
        assertEquals(1, b.asks.replaces)
        assertTrue(after.first > before.first && after.second > before.second, "an answer: $before $after")

        // A fault.
        before = after
        b.asks.fault = true
        b.pressNew(b.typed(WRONG_WORD, WRONG_CODE))
        b.asks.fault = false
        after = resets()
        assertEquals(2, b.asks.replaces)
        assertTrue(after.first > before.first && after.second > before.second, "a fault: $before $after")

        // A refusal at the press: the engine busy at the tap.
        val list = b.screens.rows
        before = resets()
        b.api.busy = true
        b.press(NEW_KEY, list).tap.press(b.typed(WRONG_WORD, WRONG_CODE))
        b.api.busy = false
        b.seen()
        assertEquals(2, b.asks.replaces, "the bed: nothing asked while busy")
        after = resets()
        assertTrue(after.first > before.first && after.second > before.second, "a refusal: $before $after")

        // A lock while it is awaited.
        val gate = CompletableDeferred<TwoStepResult>()
        b.asks.gate = gate
        b.pressNew(b.typed(WRONG_WORD, WRONG_CODE))
        assertTrue(b.press(NEW_KEY).busy || b.m.twoStepOpenAwaited, "the bed: awaited")
        before = resets()
        b.lock()
        gate.complete(TwoStepResult.STALE)
        b.seen()
        b.unlock()
        if (!b.m.settingsOnShow()) b.open()
        b.openCard()
        after = resets()
        assertFalse(b.press(NEW_KEY).busy, "the run ended")
        assertTrue(after.first != before.first && after.second != before.second, "a lock: both fields new: $before $after")
        assertNull(b.input(MASTER).start, "a lock: the password field starts empty")
        assertNull(b.input(CODE).start, "a lock: the code field starts empty")

        b.nothingHolds(WRONG_WORD, WRONG_CODE, FakeScenes.PASSWORD, b.code)
        b.noOtherAsked()
        b.crashes.none()
    }

    /** Attack: a done answer that leaves the on state drawn, says off, or a Verify that confirms another enrolment. */
    @Test
    fun aDoneAnswerDrawsTheSetUpWhileStillOnAndVerifyConfirmsTheNewEnrolment() {
        val b = Bed()
        b.on()
        b.pressNew()
        assertEquals(1, b.asks.replaces)
        val screen = assertNotNull(b.twoStep())
        assertTrue(screen.enabled, "still on")
        val enrolment = assertNotNull(screen.enrolment, "a set-up")
        assertEquals(listOf(IphoneTwoStepRows.BACK, TITLE, STATE, SCAN, QR, TYPE_KEY, KEY, VERIFY_FIELD, VERIFY_AT), plain(b.card().filter { it != SAID }))
        assertEquals(IphonePlaceholder.TWO_STEP_ON, ph(b.line(STATE).text, "on").placeholder)
        assertIs<IphoneText.Plain>(b.line(KEY).text, "the key as text")
        b.verify().tap.press(mapOf(VERIFY_FIELD to b.code))
        b.seen()
        assertEquals(1, b.asks.confirms, "once")
        assertSame(enrolment, b.asks.confirmed, "the new enrolment")

        // Each other answer is said by its entry, and the on state stays.
        val o = Bed()
        o.on()
        for ((typed, result) in listOf(o.typed(word = WRONG_WORD) to TwoStepResult.WRONG_PASSWORD, o.typed(typedCode = WRONG_CODE) to TwoStepResult.WRONG_CODE)) {
            o.pressNew(typed)
            val said = assertNotNull(o.m.saidIn(o.api.snapshot, SaidSection.TWO_STEP))
            assertEquals(result, said.result)
            assertEquals(assertNotNull(IphoneSentences.said(said)).shown(), o.line(SAID).text.shown(), "$result")
            assertEquals(listOf(IphoneTwoStepRows.BACK, TITLE, STATE, MASTER, CODE, TURN_OFF, NEW_KEY, SAID), o.card(), "$result")
            assertNull(o.twoStep()?.enrolment)
        }
        o.api.fake.script.twoStepTriesLocked = true
        o.api.wait = 7
        o.pressNew()
        assertEquals(TwoStepResult.TOO_MANY_TRIES, o.m.saidIn(o.api.snapshot, SaidSection.TWO_STEP)?.result)
        val many = ph(o.line(SAID).text, "wait")
        assertEquals(IphonePlaceholder.TWO_STEP_WAIT, many.placeholder)
        assertEquals(listOf("7"), many.args)
        assertEquals(IphonePlaceholder.TWO_STEP_ON, ph(o.line(STATE).text, "on").placeholder)
        assertEquals(0, o.asks.confirms + o.asks.starts + o.asks.offs)
        for (x in listOf(b, o)) {
            x.noOtherAsked()
            x.crashes.none()
        }
    }

    /** Attack: a Verify press kept from one set-up acts for a newer one standing at the same id. */
    @Test
    fun aVerifyPressKeptFromOneSetUpNeverActsForANewerOne() {
        // A new key asked again while a set-up stands.
        val b = Bed()
        b.on()
        b.pressNew()
        val first = assertNotNull(b.twoStep()?.enrolment)
        val kept = b.verify()
        val keptId = kept.id
        val screen = assertNotNull(b.twoStep())
        b.m.run({ b.api.fake.settings.replaceTwoStepKey(screen, b.code, FakeScenes.PASSWORD) })
        b.seen()
        val second = assertNotNull(b.twoStep()?.enrolment)
        assertTrue(first !== second, "the bed: a newer set-up")
        val newer = b.verify()
        assertNotEquals(keptId, newer.id, "a new number")
        assertFalse(keptId in b.card(), "${b.card()}")
        kept.tap.press(mapOf(VERIFY_FIELD to b.code))
        b.seen()
        assertEquals(0, b.asks.confirms, "the kept press asks nothing")
        b.verify().tap.press(mapOf(VERIFY_FIELD to b.code))
        b.seen()
        assertEquals(1, b.asks.confirms, "the newer press asks once")
        assertSame(second, b.asks.confirmed)

        // The first dropped and a new one started.
        val d = Bed()
        d.open()
        d.openCard()
        val off = assertNotNull(d.twoStep())
        d.m.run({ d.api.fake.settings.startTwoStep(off, FakeScenes.PASSWORD) })
        d.seen()
        val dropped = d.verify()
        d.back(IphoneTwoStepRows.BACK)
        d.openCard()
        val reopened = assertNotNull(d.twoStep())
        if (reopened.enrolment == null) {
            d.m.run({ d.api.fake.settings.startTwoStep(reopened, FakeScenes.PASSWORD) })
            d.seen()
        }
        assertNotNull(d.twoStep()?.enrolment, "the bed: a set-up again")
        val standing = d.verify()
        assertNotEquals(dropped.id, standing.id, "a new number after a drop")
        dropped.tap.press(mapOf(VERIFY_FIELD to d.code))
        d.seen()
        assertEquals(0, d.asks.confirms, "the dropped press asks nothing")
        standing.tap.press(mapOf(VERIFY_FIELD to d.code))
        d.seen()
        assertEquals(1, d.asks.confirms, "the standing press asks once")

        // The number is let go at a lock: the same set-up gets a new one after an unlock.
        val l = Bed()
        l.on()
        l.pressNew()
        val beforeLock = l.verify().id
        l.lock()
        l.unlock()
        if (!l.m.settingsOnShow()) l.open()
        l.openCard()
        assertNotNull(l.twoStep()?.enrolment, "the bed: the set-up stands")
        assertNotEquals(beforeLock, l.verify().id, "let go at a lock")

        val number = l.verify().id.removePrefix(VERIFY_AT)
        assertTrue(number.isNotEmpty() && number.all { it.isDigit() }, number)
        for (id in l.card()) {
            if (id.startsWith(VERIFY_AT)) continue
            assertFalse(id.endsWith(".$number"), "$id carries the number")
        }
        for (x in listOf(b, d, l)) {
            x.noOtherAsked()
            x.crashes.none()
        }
    }

    /** The code field of a set-up: its return key names the confirm press drawn for that set-up, and that press is drawn. */
    private fun returnsToVerify(b: Bed, what: String): String {
        val key = assertNotNull(b.input(VERIFY_FIELD).returnKey, "$what: a return key")
        assertTrue(key in b.ids(), "$what: the return key names a drawn row: $key in ${b.card()}")
        assertEquals(b.verify().id, b.press(key).id, "$what: the return key stands for the confirm press")
        return key
    }

    /** Attack: the code field's return key naming no row, another press, or the confirm press of an older set-up. */
    @Test
    fun theCodeFieldsReturnKeyNamesTheDrawnPressItStandsFor() {
        // A set-up started from the off state.
        val f = Bed()
        f.open()
        f.openCard()
        val off = assertNotNull(f.twoStep())
        assertFalse(off.enabled, "the bed: off")
        f.m.run({ f.api.fake.settings.startTwoStep(off, FakeScenes.PASSWORD) })
        f.seen()
        assertNotNull(f.twoStep()?.enrolment, "the bed: a set-up from the start")
        returnsToVerify(f, "the start")

        // The on state: the code field's return key names the off press.
        val b = Bed()
        b.on()
        assertEquals(TURN_OFF, b.input(CODE).returnKey)
        assertEquals(TURN_OFF, b.press(TURN_OFF).id)

        // A set-up started by the new key press, then a newer one.
        b.pressNew()
        assertNotNull(b.twoStep()?.enrolment, "the bed: a set-up from the new key")
        val older = returnsToVerify(b, "the new key")
        val screen = assertNotNull(b.twoStep())
        b.m.run({ b.api.fake.settings.replaceTwoStepKey(screen, b.code, FakeScenes.PASSWORD) })
        b.seen()
        val newer = returnsToVerify(b, "a newer set-up")
        assertNotEquals(older, newer, "the newer set-up's own press")
        for (x in listOf(f, b)) {
            x.noOtherAsked()
            x.crashes.none()
        }
    }

    /** Attack: an ask of the card reaching the engine, or a key read, while an engine screen stands over Settings. */
    @Test
    fun anEngineScreenOverSettingsLetsNoAskOfTheCardThrough() {
        // Closed card: the open.
        val o = Bed()
        o.open()
        assertNull(o.twoStep(), "the bed: closed")
        o.over()
        o.screens.actions.openTwoStep {}
        o.seen()
        assertEquals(0, o.asks.opens, "the open under contacts")
        assertNull(o.twoStep())
        o.gone()
        o.screens.actions.openTwoStep {}
        o.seen()
        assertEquals(1, o.asks.opens, "the open with Settings drawn")
        val off = assertNotNull(o.twoStep(), "the bed: the card is open")
        assertFalse(off.enabled, "the bed: off")

        // Off: the start, then the close.
        o.over()
        o.screens.actions.startTwoStep(FakeScenes.PASSWORD) {}
        o.seen()
        assertEquals(0, o.asks.starts, "the start under contacts")
        val closes = o.asks.closes
        o.screens.actions.closeTwoStep()
        o.seen()
        assertEquals(closes, o.asks.closes, "the close under contacts")
        assertNotNull(o.twoStep(), "still open")
        o.gone()
        o.screens.actions.startTwoStep(FakeScenes.PASSWORD) {}
        o.seen()
        assertEquals(1, o.asks.starts, "the start with Settings drawn")
        val enrolment = assertNotNull(o.twoStep()?.enrolment, "the bed: a set-up")

        // A set-up: the confirm, and no key read by a build.
        o.over()
        val reads = o.asks.keyReads
        o.all()
        o.screens.actions.confirmTwoStep(enrolment, o.code) {}
        o.seen()
        o.all()
        assertEquals(reads, o.asks.keyReads, "no key read under contacts")
        assertEquals(0, o.asks.confirms, "the confirm under contacts")
        o.gone()
        assertTrue(o.asks.keyReads > reads, "the key is read for Settings drawn again")
        o.screens.actions.confirmTwoStep(enrolment, o.code) {}
        o.seen()
        assertEquals(1, o.asks.confirms, "the confirm with Settings drawn")
        assertTrue(assertNotNull(o.twoStep()).enabled, "the bed: on")

        // On: the new key, the off press, then the close.
        o.over()
        o.screens.actions.replaceTwoStepKey(o.code, FakeScenes.PASSWORD) {}
        o.seen()
        o.screens.actions.turnOffTwoStepWithPassword(o.code, FakeScenes.PASSWORD) {}
        o.seen()
        assertEquals(0, o.asks.replaces, "the new key under contacts")
        assertEquals(0, o.asks.offs, "the off press under contacts")
        o.gone()
        o.screens.actions.turnOffTwoStepWithPassword(o.code, FakeScenes.PASSWORD) {}
        o.seen()
        assertEquals(1, o.asks.offs, "the off press with Settings drawn")
        val n = Bed()
        n.on()
        n.over()
        n.screens.actions.replaceTwoStepKey(n.code, FakeScenes.PASSWORD) {}
        n.seen()
        assertEquals(0, n.asks.replaces, "the new key under contacts")
        n.gone()
        n.screens.actions.replaceTwoStepKey(n.code, FakeScenes.PASSWORD) {}
        n.seen()
        assertEquals(1, n.asks.replaces, "the new key with Settings drawn")
        val before = o.asks.closes
        o.over()
        o.screens.actions.closeTwoStep()
        o.seen()
        assertEquals(before, o.asks.closes, "the close under contacts")
        o.gone()
        o.screens.actions.closeTwoStep()
        o.seen()
        assertEquals(before + 1, o.asks.closes, "the close with Settings drawn")
        assertNull(o.twoStep(), "closed")
        for (x in listOf(o, n)) {
            x.noOtherAsked()
            x.crashes.none()
        }
    }

    /** Attack: an id outside the card, one that stands twice, or a call of the actions with no row in the fault table. */
    @Test
    fun everyIdOfTheCardIsTheCardsAndStandsOnce() {
        val b = Bed()
        for (rows in listOf(b.built(TwoStepScreen(true, null), IphoneText.Plain("said-n")), b.built(TwoStepScreen(true, null)))) {
            val ids = rows.map { it.id }
            for (id in ids) assertTrue(id.startsWith(ROOT), id)
            assertEquals(ids.size, ids.toSet().size, "distinct: $ids")
        }
        b.on()
        b.pressNew(b.typed(typedCode = WRONG_CODE))
        val onIds = b.ids()
        assertTrue(NEW_KEY in onIds && SAID in onIds, "$onIds")
        assertEquals(onIds.size, onIds.toSet().size, "distinct in the on state: $onIds")
        b.pressNew()
        val setUp = b.card()
        for (id in setUp) assertTrue(id.startsWith(ROOT), id)
        assertEquals(setUp.size, setUp.toSet().size, "distinct in a set-up: $setUp")
        val page = b.ids()
        assertEquals(page.size, page.toSet().size, "distinct on the page: $page")

        val table = faultRows.map { it.name }.toSet()
        for (call in listOf("actions.replaceTwoStepKey", "actions.twoStepEnrolmentNumber")) assertTrue(call in table, call)
        b.noOtherAsked()
        b.crashes.none()
    }
}
