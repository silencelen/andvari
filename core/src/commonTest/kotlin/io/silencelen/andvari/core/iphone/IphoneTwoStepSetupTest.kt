package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountSettingsApi
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppSnapshot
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

/** Settings' card Two-step sign-in while a set-up is under way: the key as text, the code, Verify, the expired line and the beat. */
class IphoneTwoStepSetupTest {
    /** The engine's account settings, counting every call of the card, able to hold, fail or expire Verify and to drop the key. */
    private class Counted(val inner: AccountSettingsApi) : AccountSettingsApi by inner {
        var opens = 0
        var keys = 0
        var confirms = 0
        var forbidden = 0
        var confirmedWith: TwoStepEnrolment? = null
        var confirmedCode: String? = null
        var gate: CompletableDeferred<TwoStepResult>? = null
        var fault = false
        var dropped = false
        var expired = false

        /** While set, an enrolment that no longer stands still gets the key it last got, as a careless engine would give it. */
        var lenient = false
        var keyFault = false
        private val given = HashMap<TwoStepEnrolment, TwoStepKey>()

        override suspend fun openTwoStep(): PlainResult {
            opens++
            return inner.openTwoStep()
        }

        override fun twoStepKey(enrolment: TwoStepEnrolment): TwoStepKey? {
            keys++
            if (keyFault) throw IllegalStateException("the engine call failed")
            if (dropped) return null
            val key = inner.twoStepKey(enrolment)
            if (key != null) given[enrolment] = key
            return key ?: if (lenient) given[enrolment] else null
        }

        override suspend fun confirmTwoStep(enrolment: TwoStepEnrolment, code: String): TwoStepResult {
            confirms++
            confirmedWith = enrolment
            confirmedCode = code
            if (fault) throw IllegalStateException("fault-c")
            gate?.let { return it.await() }
            if (expired) return TwoStepResult.NOT_PENDING
            return inner.confirmTwoStep(enrolment, code)
        }

        override suspend fun startTwoStep(screen: TwoStepScreen, password: String): TwoStepResult {
            forbidden++
            return inner.startTwoStep(screen, password)
        }

        override suspend fun replaceTwoStepKey(screen: TwoStepScreen, code: String, password: String): TwoStepResult {
            forbidden++
            return inner.replaceTwoStepKey(screen, code, password)
        }

        override suspend fun turnOffTwoStepWithPassword(screen: TwoStepScreen, code: String, password: String): TwoStepResult {
            forbidden++
            return inner.turnOffTwoStepWithPassword(screen, code, password)
        }

        override suspend fun turnOffTwoStep(screen: TwoStepScreen, code: String): TwoStepResult {
            forbidden++
            return inner.turnOffTwoStep(screen, code)
        }
    }

    /** The fake, whose snapshot can say busy and whose content can be handed as a new instance. */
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
        var now = 1_000_000L
        val m = model(api, crashes, { now })
        val screens = IphoneScreens(m, crashes.scope, {})
        val asks: Counted get() = api.counted
        val code: String get() = api.fake.script.authenticatorCode

        /** Every drawing of the page this bed read. */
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
        fun picture(): IphoneRow.Picture = assertIs<IphoneRow.Picture>(all().single { it.id == QR }, QR)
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

        /** Settings drawn, the card open and a set-up under way, brought about past the counted settings. */
        fun enrol(): TwoStepEnrolment {
            if (!m.settingsOnShow()) open()
            openCard()
            val screen = assertNotNull(twoStep())
            if (screen.enrolment == null) {
                m.run({ api.fake.settings.startTwoStep(screen, FakeScenes.PASSWORD) })
                seen()
            }
            return assertNotNull(twoStep()?.enrolment, "the bed: an enrolment")
        }

        /** The key the fake holds for [enrolment], read past the counted settings. */
        fun fakeKey(enrolment: TwoStepEnrolment): TwoStepKey = assertNotNull(api.fake.settings.twoStepKey(enrolment), "the bed: a key")

        fun pressVerify(typedCode: String = code) {
            verifyPress().tap.press(mapOf(FIELD to typedCode))
            seen()
        }

        /** The one Verify press drawn now, whatever the number its id carries. */
        fun verifyPress(): IphoneRow.Press = assertIs<IphoneRow.Press>(all().single { it.id.startsWith("$VERIFY.") }, VERIFY)

        fun direct(enrolment: TwoStepEnrolment, typedCode: String = code) {
            screens.actions.confirmTwoStep(enrolment, typedCode) {}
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

        fun fakeContent(): FakeVaultContent = assertNotNull(api.fake.fakeContent, "the bed: the vault is open")

        fun twoStep(): TwoStepScreen? = assertNotNull(api.snapshot.account).twoStep

        fun built(screen: TwoStepScreen?, key: TwoStepKey?, said: IphoneText? = null, appBusy: Boolean = false): List<IphoneRow> =
            IphoneTwoStepRows.card(IphoneForm(m, null, {}, {}), screen, appBusy, false, false, said, screens.actions, key)

        fun tickAfter(ms: Long) {
            now += ms
            m.tick()
        }

        /** Neither turning it on, a new key nor turning it off was ever asked of the engine. */
        fun noOtherAsked() {
            assertEquals(0, asks.forbidden, "only the open, the key and Verify")
        }

        /** No drawing this bed read holds [texts] in an id, and none draws them in a said line. */
        fun nothingHolds(vararg texts: String) {
            assertTrue(drawings.size < 100_000, "bounded")
            for (rows in drawings) for (r in rows) {
                for (t in texts) {
                    assertFalse(t in r.id, "${r.id} holds a text it must not")
                    if (r.id == SAID) assertFalse(t in assertNotNull(textOf(r)).shown(), "the said line holds a text it must not")
                }
            }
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
        const val MASTER = "vault.settings.twoStep.password"
        const val CODE = "vault.settings.twoStep.code"
        const val TURN_OFF = "vault.settings.twoStep.turnOff"
        const val NEW_KEY = "vault.settings.twoStep.newKey"
        const val SCAN = "vault.settings.twoStep.scan"
        const val QR = "vault.settings.twoStep.qr"
        const val TYPE_KEY = "vault.settings.twoStep.typeKey"
        const val KEY = "vault.settings.twoStep.key"
        const val FIELD = "vault.settings.twoStep.verifyCode"
        const val VERIFY = "vault.settings.twoStep.verify"
        const val KEY_GONE = "vault.settings.twoStep.keyGone"
        const val WRONG_CODE = "135797"
        const val SAMPLE_KEY = "ABCDEFGHIJKLMNOPQ"
        const val SAMPLE_URI = "otpauth://totp/sample?issuer=sample"

        fun textOf(r: IphoneRow): IphoneText? = when (r) {
            is IphoneRow.Line -> r.text
            is IphoneRow.Title -> r.text
            is IphoneRow.Press -> r.label
            is IphoneRow.Input -> r.label
            else -> null
        }

        fun fours(text: String): String = text.chunked(4).joinToString(" ")

        /** The ids with the Verify press's number taken off, so that a list can be compared in order. */
        fun plain(ids: List<String>): List<String> = ids.map { if (it.startsWith("$VERIFY.")) VERIFY else it }
    }

    private fun ph(text: IphoneText, what: String): IphoneText.Ph = assertIs<IphoneText.Ph>(text, what)

    private fun entry(rows: List<IphoneRow>, id: String): IphonePlaceholder = ph(assertNotNull(textOf(rows.single { it.id == id }), id), id).placeholder

    /** Attack: the key drawn out of order, in another look or not in fours; a field, a press or Turn off where they do not belong. */
    @Test
    fun theSetUpCardDrawsTheKeyTheCodeAndVerifyInAndroidsOrder() {
        val b = Bed()
        val sample = TwoStepKey(SAMPLE_KEY, SAMPLE_URI)
        for (enabled in listOf(false, true)) {
            val screen = TwoStepScreen(enabled, TwoStepEnrolment())
            val rows = b.built(screen, sample, IphoneText.Plain("said-c"))
            assertEquals(listOf(IphoneTwoStepRows.BACK, TITLE, STATE, SCAN, QR, TYPE_KEY, KEY, FIELD, VERIFY, SAID), plain(rows.map { it.id }), "with a key")
            assertEquals(listOf(IphoneTwoStepRows.BACK, TITLE, STATE, SCAN, QR, TYPE_KEY, KEY, FIELD, VERIFY), plain(b.built(screen, sample).map { it.id }))
            assertEquals(if (enabled) IphonePlaceholder.TWO_STEP_ON else IphonePlaceholder.TWO_STEP_OFF, entry(rows, STATE))
            assertEquals(IphonePlaceholder.TWO_STEP_SCAN, entry(rows, SCAN))
            assertEquals(IphoneLineLook.PLAIN, assertIs<IphoneRow.Line>(rows.single { it.id == SCAN }).look)
            assertNull(assertIs<IphoneRow.Picture>(rows.single { it.id == QR }).label, "the picture, not announced, as on Android")
            assertEquals(IphonePlaceholder.TWO_STEP_TYPE_KEY, entry(rows, TYPE_KEY))
            val key = assertIs<IphoneRow.Line>(rows.single { it.id == KEY })
            assertEquals(IphoneLineLook.MONO, key.look)
            assertEquals(fours(SAMPLE_KEY), key.text.shown())
            val field = assertIs<IphoneRow.Input>(rows.single { it.id == FIELD })
            assertEquals(IphoneInputKind.ONE_TIME_CODE, field.kind)
            assertEquals(IphonePlaceholder.TWO_STEP_CODE_FIELD, entry(rows, FIELD))
            val verify = assertIs<IphoneRow.Press>(rows.single { it.id.startsWith("$VERIFY.") })
            assertEquals(IphonePlaceholder.VERIFY_CODE, entry(rows, verify.id))
            assertEquals(IphonePressStyle.MAIN, verify.style)
            assertEquals(listOf(FIELD), verify.sends, "it sends the field and is drawn off while it is empty")
            assertTrue(verify.enabled)
            assertFalse(assertIs<IphoneRow.Press>(b.built(screen, sample, appBusy = true).single { it.id.startsWith("$VERIFY.") }).enabled, "busy")

            val gone = b.built(screen, null)
            assertEquals(listOf(IphoneTwoStepRows.BACK, TITLE, STATE, KEY_GONE), gone.map { it.id }, "with no key")
            assertEquals(IphonePlaceholder.TWO_STEP_KEY_GONE, entry(gone, KEY_GONE))
        }
        assertEquals(listOf(IphoneTwoStepRows.BACK, TITLE, STATE, TURN_ON_FIELD, TURN_ON), b.built(TwoStepScreen(false, null), sample).map { it.id }, "off: no key drawn")

        // On the page, from the engine's own state.
        val enrolment = b.enrol()
        val fakeKey = b.fakeKey(enrolment)
        assertEquals(listOf(IphoneTwoStepRows.BACK, TITLE, STATE, SCAN, QR, TYPE_KEY, KEY, FIELD, VERIFY), plain(b.card().filter { it != SAID }))
        assertEquals(fours(fakeKey.secret), b.line(KEY).text.shown())
        assertEquals(IphoneLineLook.MONO, b.line(KEY).look)
        val card = b.card()
        assertFalse(MASTER in card || CODE in card || TURN_OFF in card || TURN_ON_FIELD in card || TURN_ON in card || NEW_KEY in card, "$card")

        // The engine drops the key: the next drawing says it has expired.
        b.asks.dropped = true
        assertEquals(listOf(IphoneTwoStepRows.BACK, TITLE, STATE, KEY_GONE), b.card().filter { it != SAID })
        b.noOtherAsked()
        b.crashes.none()
    }

    /** Attack: Verify asks with another enrolment, twice, with a blank code, or in a state the card does not allow. */
    @Test
    fun verifyAsksOnceWithTheStandingEnrolmentAndOnlyWhereAllHolds() {
        val b = Bed()
        val enrolment = b.enrol()
        b.pressVerify(WRONG_CODE)
        assertEquals(1, b.asks.confirms)
        assertSame(enrolment, b.asks.confirmedWith, "the standing enrolment")
        assertEquals(WRONG_CODE, b.asks.confirmedCode)

        // A direct call with an enrolment that is not the standing one.
        b.direct(TwoStepEnrolment())
        assertEquals(1, b.asks.confirms, "another enrolment")

        // A blank code, pressed and called.
        b.pressVerify(" ")
        b.pressVerify("")
        b.direct(enrolment, " ")
        assertEquals(1, b.asks.confirms, "blank")

        // Busy.
        b.api.busy = true
        b.seen()
        b.direct(enrolment)
        b.api.busy = false
        b.seen()
        assertEquals(1, b.asks.confirms, "busy")

        // A page over Settings.
        b.screens.actions.openExport(ExportKind.CSV) {}
        b.seen()
        assertNotNull(b.fakeContent().state.exporting, "the bed: an export over the page")
        b.direct(enrolment)
        assertEquals(1, b.asks.confirms, "an export over the page")
        b.screens.actions.closeExport()
        b.seen()

        // Settings not drawn. The set-up's page draws no way out of Settings but its Back, which closes the card: the
        // model's own call leaves Settings while the set-up stands.
        b.m.closeSettings()
        b.seen()
        assertFalse(b.m.settingsOnShow())
        b.direct(enrolment)
        assertEquals(1, b.asks.confirms, "the list stands")
        b.open()

        // The card closed: the enrolment goes with it.
        if (b.twoStep() != null) b.back(IphoneTwoStepRows.BACK)
        assertNull(b.twoStep(), "the bed: closed")
        b.direct(enrolment)
        assertEquals(1, b.asks.confirms, "closed")

        // No enrolment: the card open and off.
        b.openCard()
        assertNull(b.twoStep()?.enrolment, "the bed: no enrolment")
        b.direct(enrolment)
        b.direct(TwoStepEnrolment())
        assertEquals(1, b.asks.confirms, "no enrolment")

        // Where all holds it asks again, with the new standing enrolment.
        val again = b.enrol()
        b.direct(again, WRONG_CODE)
        assertEquals(2, b.asks.confirms)
        assertSame(again, b.asks.confirmedWith)
        b.noOtherAsked()
        b.crashes.none()
    }

    /** Attack: the key read outside the build of the drawn card, or by the model on its own. */
    @Test
    fun theKeyIsReadOnlyByTheBuildOfTheDrawnCard() {
        val b = Bed()
        b.enrol()
        b.all()
        assertTrue(b.asks.keys > 0, "the drawn card reads the key")

        // The model outside a build: snapshots, ticks, a direct call that asks nothing.
        var keys = b.asks.keys
        b.seen()
        b.tickAfter(1000)
        b.tickAfter(1000)
        b.screens.actions.openTwoStep {}
        b.seen()
        assertEquals(keys, b.asks.keys, "nothing outside a build")

        // A page over Settings.
        b.screens.actions.openExport(ExportKind.CSV) {}
        b.seen()
        keys = b.asks.keys
        b.all()
        b.tickAfter(1000)
        assertEquals(keys, b.asks.keys, "an export over the page")
        b.screens.actions.closeExport()
        b.seen()

        // An item's page over Settings.
        val item = b.fakeContent().seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Bank", "rowan-k", "k9-unseen-word", "https://bank.example")
        b.seen()
        b.screens.actions.openItem(item)
        b.seen()
        keys = b.asks.keys
        b.all()
        b.tickAfter(1000)
        assertEquals(keys, b.asks.keys, "an item over the page")
        b.screens.actions.closeItem()
        b.seen()

        // The vault's list. The set-up's page draws no way out of Settings but its Back, which closes the card: the
        // model's own call leaves Settings while the set-up stands.
        b.m.closeSettings()
        b.seen()
        assertFalse(b.m.settingsOnShow())
        keys = b.asks.keys
        b.all()
        b.tickAfter(1000)
        assertEquals(keys, b.asks.keys, "the list")

        // The card closed.
        b.open()
        if (b.twoStep() != null) b.back(IphoneTwoStepRows.BACK)
        assertNull(b.twoStep(), "the bed: closed")
        keys = b.asks.keys
        b.all()
        b.tickAfter(1000)
        assertEquals(keys, b.asks.keys, "closed")
        b.noOtherAsked()
        b.crashes.none()
    }

    /** Attack: a kept Verify asks once its enrolment went; a second ask while awaited; a road that keeps the mark. */
    @Test
    fun aKeptVerifyAsksNothingAndTheMarkIsLetGoOnEveryRoad() {
        val k = Bed()
        val first = k.enrol()
        val kept = k.verifyPress()
        k.m.run({ k.api.fake.settings.confirmTwoStep(first, k.code) })
        k.seen()
        assertNull(k.twoStep()?.enrolment, "the bed: the enrolment went")
        kept.tap.press(mapOf(FIELD to k.code))
        k.seen()
        k.direct(first)
        assertEquals(0, k.asks.confirms, "a kept Verify or a direct call once the enrolment went")

        val b = Bed()
        val enrolment = b.enrol()
        val opens = b.asks.opens
        val gate = CompletableDeferred<TwoStepResult>()
        b.asks.gate = gate
        val held = b.verifyPress()
        held.tap.press(mapOf(FIELD to WRONG_CODE))
        b.seen()
        assertEquals(1, b.asks.confirms)
        assertTrue(b.m.twoStepOpenAwaited, "awaited")
        assertFalse(b.verifyPress().enabled && !b.verifyPress().busy, "not free while awaited")
        b.verifyPress().tap.press(mapOf(FIELD to WRONG_CODE))
        held.tap.press(mapOf(FIELD to WRONG_CODE))
        b.screens.actions.openTwoStep {}
        b.screens.actions.turnOffTwoStepWithPassword(b.code, FakeScenes.PASSWORD) {}
        b.direct(enrolment)
        assertEquals(1, b.asks.confirms, "nothing more while awaited")
        assertEquals(opens, b.asks.opens, "no open while awaited")

        // An answer lets the mark go.
        gate.complete(TwoStepResult.WRONG_CODE)
        b.seen()
        assertFalse(b.m.twoStepOpenAwaited, "an answer")
        b.asks.gate = null
        b.pressVerify(WRONG_CODE)
        assertEquals(2, b.asks.confirms, "again after an answer")

        // A fault lets it go.
        b.asks.fault = true
        b.pressVerify(WRONG_CODE)
        assertEquals(3, b.asks.confirms)
        assertFalse(b.m.twoStepOpenAwaited, "a fault")
        b.asks.fault = false
        b.pressVerify(WRONG_CODE)
        assertEquals(4, b.asks.confirms, "again after a fault")

        // A lock lets it go.
        val second = CompletableDeferred<TwoStepResult>()
        b.asks.gate = second
        b.pressVerify(WRONG_CODE)
        assertEquals(5, b.asks.confirms)
        b.lock()
        assertFalse(b.m.twoStepOpenAwaited, "a lock")
        b.unlock()
        b.enrol()
        b.pressVerify(WRONG_CODE)
        assertEquals(6, b.asks.confirms, "again after a lock")

        // A new content lets it go.
        assertTrue(b.m.twoStepOpenAwaited)
        b.api.other = true
        b.seen()
        assertFalse(b.m.twoStepOpenAwaited, "a new content")
        val last = b.enrol()
        b.direct(last, WRONG_CODE)
        assertEquals(7, b.asks.confirms, "again after a new content")
        b.m.close()
        second.complete(TwoStepResult.WRONG_CODE)
        k.noOtherAsked()
        b.noOtherAsked()
        k.crashes.none()
    }

    /** Attack: the key stays on the page after the engine dropped it, or a drawing or a said line holds the key or the code. */
    @Test
    fun theKeyLeavesAtTheNextBeatAndNothingHoldsItOrTheCode() {
        val b = Bed()
        val enrolment = b.enrol()
        val fakeKey = b.fakeKey(enrolment)
        val groups = fakeKey.secret.chunked(4).filter { it.length == 4 }
        assertEquals(fours(fakeKey.secret), b.line(KEY).text.shown())
        val beat = b.m.codeBeat.value
        b.asks.dropped = true
        b.tickAfter(1000)
        assertNotEquals(beat, b.m.codeBeat.value, "the beat moved")
        val after = b.all()
        val ids = after.map { it.id }
        assertTrue(KEY_GONE in ids && KEY !in ids && FIELD !in ids && ids.none { it.startsWith("$VERIFY.") }, "$ids")
        assertTrue(groups.size < 1000, "bounded")
        for (r in after) {
            val shown = textOf(r)?.shown()
            assertFalse(fakeKey.secret in r.id, r.id)
            if (shown != null) {
                assertFalse(fakeKey.secret in shown, r.id)
                for (g in groups) assertFalse(g in shown || g in r.id, "${r.id} holds a group of the key")
            }
        }
        b.asks.dropped = false

        // The field is emptied after an answer and after a fault.
        fun reset(): Int = b.input(FIELD).reset
        var before = reset()
        b.pressVerify(WRONG_CODE)
        var now = reset()
        assertTrue(now > before, "an answer: $before $now")
        before = now
        b.asks.fault = true
        b.pressVerify(WRONG_CODE)
        b.asks.fault = false
        now = reset()
        assertTrue(now > before, "a fault: $before $now")

        b.nothingHolds(fakeKey.secret, WRONG_CODE, b.code)
        for (g in groups) b.nothingHolds(g)
        b.noOtherAsked()
        b.crashes.none()
    }

    /** Attack: the beat moved where no set-up card is drawn, or still where one is. */
    @Test
    fun theBeatMovesOnlyWhileTheSetUpCardIsDrawn() {
        val b = Bed()
        b.open()
        b.openCard()
        val first = b.m.codeBeat.value
        b.tickAfter(1000)
        b.tickAfter(1000)
        assertEquals(first, b.m.codeBeat.value, "no enrolment")

        b.enrol()
        b.tickAfter(1000)
        val one = b.m.codeBeat.value
        assertEquals(b.now / 1000, one)
        b.tickAfter(1000)
        assertEquals(one + 1, b.m.codeBeat.value, "a second later")

        // A page over Settings.
        b.screens.actions.openExport(ExportKind.CSV) {}
        b.seen()
        assertNotNull(b.fakeContent().state.exporting, "the bed: an export over the page")
        val over = b.m.codeBeat.value
        b.tickAfter(1000)
        b.tickAfter(1000)
        assertEquals(over, b.m.codeBeat.value, "a page over Settings")
        b.screens.actions.closeExport()
        b.seen()

        // The card closed.
        b.back(IphoneTwoStepRows.BACK)
        assertNull(b.twoStep(), "the bed: closed")
        val closed = b.m.codeBeat.value
        b.tickAfter(1000)
        b.tickAfter(1000)
        assertEquals(closed, b.m.codeBeat.value, "closed")
        b.noOtherAsked()
        b.crashes.none()
    }

    /** Attack: a done answer says something false or leaves the key; a result said in words of another, or away from the card. */
    @Test
    fun eachAnswerIsSaidByItsEntryAtTheCardAndDoneDrawsTheOnCard() {
        val b = Bed()
        b.enrol()
        for (expired in listOf(false, true)) {
            b.asks.expired = expired
            b.pressVerify(WRONG_CODE)
            val said = assertNotNull(b.m.saidIn(b.api.snapshot, SaidSection.TWO_STEP))
            assertEquals(if (expired) TwoStepResult.NOT_PENDING else TwoStepResult.WRONG_CODE, said.result)
            val text = assertNotNull(IphoneSentences.said(said))
            val line = b.line(SAID).text
            if (text is IphoneText.Ph) assertEquals(text.placeholder, ph(line, "said").placeholder) else assertEquals(text.shown(), line.shown())
            val card = b.card()
            assertEquals(card.indexOfFirst { it.startsWith("$VERIFY.") } + 1, card.indexOf(SAID), "under the press: $card")
            val ids = b.ids()
            assertEquals(1, ids.count { it.endsWith(".said") }, "nowhere else: $ids")
            assertFalse(BACKUP_SAID in ids || DELETION_SAID in ids, "$ids")
        }
        b.asks.expired = false

        b.pressVerify()
        val screen = assertNotNull(b.twoStep())
        assertTrue(screen.enabled && screen.enrolment == null, "done: on")
        val done = b.m.saidIn(b.api.snapshot, SaidSection.TWO_STEP)
        if (done != null) {
            val text = IphoneSentences.said(done)
            if (text == null) assertFalse(SAID in b.card()) else assertEquals(text.shown(), b.line(SAID).text.shown())
        }
        assertEquals(IphonePlaceholder.TWO_STEP_ON, ph(b.line(STATE).text, "on").placeholder)
        assertEquals(listOf(IphoneTwoStepRows.BACK, TITLE, STATE, MASTER, CODE, TURN_OFF, NEW_KEY), b.card().filter { it != SAID })
        b.noOtherAsked()
        b.crashes.none()
    }

    /** Attack: an id outside the card, or one that stands twice in the set-up card or on the page. */
    @Test
    fun everyIdOfTheSetUpCardIsTheCardsAndStandsOnce() {
        val b = Bed()
        val sample = TwoStepKey(SAMPLE_KEY, SAMPLE_URI)
        val screen = TwoStepScreen(false, TwoStepEnrolment())
        for (rows in listOf(b.built(screen, sample, IphoneText.Plain("said-c")), b.built(screen, sample), b.built(screen, null, IphoneText.Plain("said-c")))) {
            val ids = rows.map { it.id }
            for (id in ids) assertTrue(id.startsWith(ROOT), id)
            assertEquals(ids.size, ids.toSet().size, "distinct: $ids")
        }
        b.enrol()
        b.pressVerify(WRONG_CODE)
        val ids = b.ids()
        assertTrue(SAID in ids && KEY in ids, "$ids")
        assertEquals(ids.size, ids.toSet().size, "distinct on the page: $ids")
        b.noOtherAsked()
        b.crashes.none()
    }

    /** Attack: the key read by a tap beyond its drawing, after a lock, or in the on state after a done Verify. */
    @Test
    fun theKeyIsReadOnlyByADrawingOfTheSetUpNotAfterALockOrOnceOn() {
        val b = Bed()
        b.enrol()
        var k = b.asks.keys
        val press = b.verifyPress()
        val perBuild = b.asks.keys - k
        assertTrue(perBuild >= 1, "the bed: a drawing reads the key")
        k = b.asks.keys
        press.tap.press(emptyMap())
        b.seen()
        assertTrue(b.asks.keys - k <= perBuild, "a tap with nothing typed: ${b.asks.keys - k}")
        assertEquals(0, b.asks.confirms, "nothing typed: nothing asked")

        // A lock with the set-up card drawn: nothing reads the key, by a drawing or a tick.
        b.lock()
        k = b.asks.keys
        b.all()
        b.tickAfter(1000)
        b.tickAfter(1000)
        assertEquals(0, b.asks.keys - k, "after a lock")
        b.unlock()

        // Done: the on state reads no key.
        b.enrol()
        b.pressVerify(b.code)
        assertEquals(true, b.twoStep()?.enabled, "the bed: on")
        assertNull(b.twoStep()?.enrolment, "the bed: done")
        k = b.asks.keys
        b.all()
        b.tickAfter(1000)
        b.all()
        assertEquals(0, b.asks.keys - k, "in the on state")
        b.noOtherAsked()
        b.crashes.none()
    }

    /** Attack: the picture out of its place, another text than the standing key's URI, or a picture with no key. */
    @Test
    fun theSetUpsPictureAnswersTheStandingKeysUriAndStandsOnlyWithAKey() {
        val b = Bed()
        val enrolment = b.enrol()
        val fakeKey = b.fakeKey(enrolment)
        val card = b.card()
        assertEquals(card.indexOf(TYPE_KEY) - 1, card.indexOf(QR), "just before the line to type the key: $card")
        assertTrue(card.none { it.endsWith(".notDrawn") }, "no not-drawn line: $card")
        val picture = b.picture()
        assertNull(picture.label, "not announced, as on Android")
        val keys = b.asks.keys
        val bytes = assertNotNull(picture.read(), "bytes to draw")
        assertTrue(bytes.contentEquals(fakeKey.uri.encodeToByteArray()), "exactly the key's URI")
        assertEquals(keys + 1, b.asks.keys, "asked of the engine at the read")

        // The key's time ran out: nothing to draw, and no picture at the next drawing.
        b.asks.dropped = true
        assertNull(picture.read(), "the key ran out")
        assertTrue(b.all().none { it is IphoneRow.Picture }, "no picture with no key")
        assertTrue(KEY_GONE in b.card(), "the expired line")
        b.noOtherAsked()
        b.crashes.none()
    }

    /** Attack: a picture kept from a set-up answers a key once that set-up no longer stands, the old key after a new one above all. */
    @Test
    fun aKeptPictureAnswersNothingOnceItsSetUpNoLongerStands() {
        val roads = listOf("verified", "ran out", "closed", "a new key", "a lock", "a fault")
        assertTrue(roads.size < 20, "bounded")
        for (road in roads) {
            val b = Bed()
            b.asks.lenient = true
            val first = b.enrol()
            val oldUri = b.fakeKey(first).uri.encodeToByteArray()
            val kept = b.picture()
            assertTrue(assertNotNull(kept.read(), "$road: the bed: bytes to draw").contentEquals(oldUri), "$road: the bed: the key's URI")
            when (road) {
                "verified" -> {
                    b.pressVerify()
                    assertNull(b.twoStep()?.enrolment, "the bed: done")
                }
                "ran out" -> b.asks.dropped = true
                "closed" -> {
                    b.back(IphoneTwoStepRows.BACK)
                    assertNull(b.twoStep(), "the bed: closed")
                }
                "a new key" -> {
                    b.pressVerify()
                    val on = assertNotNull(b.twoStep())
                    assertTrue(on.enabled && on.enrolment == null, "the bed: on")
                    b.m.run({ b.api.fake.settings.replaceTwoStepKey(on, b.code, FakeScenes.PASSWORD) })
                    b.seen()
                    val second = assertNotNull(b.twoStep()?.enrolment, "the bed: a new set-up")
                    assertTrue(second !== first, "the bed: another enrolment")
                    val fresh = assertNotNull(b.picture().read(), "the bed: the new key draws")
                    assertTrue(fresh.contentEquals(b.fakeKey(second).uri.encodeToByteArray()), "the bed: the new key's URI")
                }
                "a lock" -> b.lock()
                else -> b.asks.keyFault = true
            }
            val after = kept.read()
            assertNull(after, "$road: nothing to draw")
            if (road == "a fault") {
                b.asks.keyFault = false
                assertNotNull(kept.read(), "the bed: the set-up still stands once the engine answers")
            }
            if (road == "a lock") {
                b.unlock()
                assertNull(kept.read(), "after the unlock too")
            }
            b.noOtherAsked()
            b.crashes.none()
        }
    }

    /** Attack: the key or its URI spelled in the picture's id, its label or its text form. */
    @Test
    fun theSetUpsPictureCarriesNoTextOfTheKey() {
        val b = Bed()
        val fakeKey = b.fakeKey(b.enrol())
        val picture = b.picture()
        assertNotNull(picture.read(), "the bed: bytes to draw")
        for (held in listOf(fakeKey.uri, fakeKey.secret)) {
            assertFalse(held in picture.id, "the id")
            assertFalse(held in (picture.label?.shown() ?: ""), "the label")
            assertFalse(held in picture.toString(), "the text form")
        }
        b.crashes.none()
    }
}
