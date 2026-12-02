package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.DeviceLinkHost
import io.silencelen.andvari.core.app.DeviceLinkHostEnd
import io.silencelen.andvari.core.app.DevicesApi
import io.silencelen.andvari.core.app.DigitsResult
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.ProofResult
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeHostLink
import io.silencelen.andvari.core.app.fake.FakeHostStep
import io.silencelen.andvari.core.app.fake.FakeScene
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

/** The page of a device link on its step of the new device's six digits: the field, Verify, and the engine's answers. */
class IphoneDeviceLinkDigitsTest {
    /** The engine's devices, counting every ask and able to hold, answer or fault the digits. */
    private class Counted(val inner: DevicesApi, val fake: FakeAppApi) : DevicesApi by inner {
        var starts = 0
        var cancels = 0
        var approvals = 0
        val digitsScreens = ArrayList<DeviceLinkHost.TypeDigits>()
        val digitsTyped = ArrayList<String>()
        var digitsGate: CompletableDeferred<DigitsResult>? = null
        var digitsAnswer: DigitsResult? = null
        var digitsFault = false

        val digitsAsked: Int get() = digitsTyped.size

        override suspend fun startDeviceLink(): PlainResult {
            starts++
            return inner.startDeviceLink()
        }

        override suspend fun submitDeviceDigits(screen: DeviceLinkHost.TypeDigits, digits: String): DigitsResult {
            digitsScreens += screen
            digitsTyped += digits
            digitsGate?.let { return it.await() }
            if (digitsFault) throw IllegalStateException("engine fault")
            digitsAnswer?.let { return it }
            return inner.submitDeviceDigits(screen, digits)
        }

        override suspend fun approveWithPassword(screen: DeviceLinkHost.Approvable, password: String): ProofResult {
            approvals++
            return inner.approveWithPassword(screen, password)
        }

        override suspend fun approveWithBiometrics(screen: DeviceLinkHost.Approvable, reason: String?): ProofResult {
            approvals++
            return inner.approveWithBiometrics(screen, reason)
        }

        override suspend fun cancelDeviceLink(): PlainResult {
            cancels++
            return inner.cancelDeviceLink()
        }
    }

    /** The fake, whose snapshot can say busy. */
    private class Api(val fake: FakeAppApi) : AppApi by fake {
        var busy = false
        val counted = Counted(fake.devices, fake)
        override val devices: DevicesApi get() = counted
        override val snapshot: AppSnapshot
            get() {
                val s = fake.snapshot
                return if (busy) AppSnapshot(s.phase, s.entry, s.locked, s.account, s.instance, s.oldData, true) else s
            }
    }

    private class Bed {
        val crashes = Crashes()
        val api = Api(fake(FakeScene.VAULTS))
        var clock = 1_000L
        val m = model(api, crashes, { clock })
        val screens = IphoneScreens(m, crashes.scope, {})
        val asks: Counted get() = api.counted
        val drawings = ArrayList<List<IphoneRow>>()

        init {
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun all(list: IphoneRowList = screens.rows): List<IphoneRow> =
            ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }.also { drawings += it }
        fun ids(list: IphoneRowList = screens.rows): List<String> = all(list).map { it.id }.filter { !it.startsWith("frame.") }
        fun page(list: IphoneRowList = screens.rows): List<String> = ids(list).filter { it.startsWith(PAGE) }
        fun press(id: String, list: IphoneRowList = screens.rows): IphoneRow.Press = assertIs<IphoneRow.Press>(all(list).single { it.id == id }, id)
        fun line(id: String): IphoneRow.Line = assertIs<IphoneRow.Line>(all().single { it.id == id }, id)
        fun field(list: IphoneRowList = screens.rows): IphoneRow.Input = assertIs<IphoneRow.Input>(all(list).single { it.id == DIGITS }, DIGITS)
        fun tap(id: String) {
            press(id).tap.press(emptyMap())
            seen()
        }

        fun verify(): String = VERIFY + number()

        /** Verify on the page on show, with [typed] in the field. */
        fun type(typed: String, list: IphoneRowList = screens.rows) {
            press(VERIFY + number(), list).tap.press(mapOf(DIGITS to typed))
            seen()
        }

        fun publish() {
            api.fake.publish()
            seen()
        }

        /** A link started by the card's press, moved on to its step of the digits. */
        fun start(step: FakeHostStep = FakeHostStep.TYPE_DIGITS) {
            if (!m.settingsOnShow()) tap(SETTINGS)
            if (api.snapshot.account?.devices == null) tap(OPEN)
            tap(ADD)
            assertIs<DeviceLinkHost.Shown>(host(), "the bed: a link stands")
            to(step)
        }

        fun host(): DeviceLinkHost? = api.snapshot.account?.deviceLink
        fun hostLink(): FakeHostLink = assertNotNull(api.fake.session?.hostLink, "the bed: the engine's link")
        fun step(change: (FakeHostLink) -> Unit) {
            change(hostLink())
            publish()
        }

        fun to(step: FakeHostStep) = step { it.step = step }
        fun number(): Long = assertNotNull(m.deviceLinkNumberNow, "the bed: the link's number")
        fun code(): String = hostLink().code

        fun busyPage(): IphoneRowList {
            api.busy = true
            val s = api.snapshot
            api.busy = false
            return IphoneDeviceLinkRows.page(IphoneForm(m, null, {}, {}), m, "case", { s }, screens.actions) { it }
        }

        /** A direct call of the actions; the answer it gave. */
        fun direct(number: Long, typed: String): DigitsResult? {
            val answers = ArrayList<DigitsResult?>()
            screens.actions.submitDeviceDigits(number, typed) { answers += it }
            seen()
            assertTrue(answers.size <= 1, "answered once")
            return answers.firstOrNull()
        }

        /** No drawing this bed read holds [held] in an id or a text, from the drawing [from] on. */
        fun nothingHolds(held: String, from: Int = 0) {
            assertTrue(drawings.size < 100_000, "bounded")
            for (rows in drawings.drop(from)) for (r in rows) {
                assertFalse(held in r.id, "${r.id} holds it")
                val shown = textOf(r)?.shown() ?: continue
                assertFalse(held in shown, "${r.id} draws it")
            }
        }
    }

    private companion object {
        const val PAGE = "vault.deviceLink."
        const val SETTINGS = "vault.settings"
        const val OPEN = "vault.settings.devices.open"
        const val ADD = "vault.settings.devices.add"
        const val BACK = "vault.deviceLink.back"
        const val TITLE = "vault.deviceLink.title"
        const val TIME = "vault.deviceLink.timeLeft"
        const val LINE = "vault.deviceLink.line"
        const val STEP = "vault.deviceLink.step.notDrawn"
        const val DONE = "vault.deviceLink.done"
        const val ENDED = "vault.deviceLink.ended."
        const val DISMISS = "vault.deviceLink.dismiss"
        const val SAID = "vault.deviceLink.said"
        const val CANCEL = "vault.deviceLink.cancel"
        const val DIGITS = "vault.deviceLink.digits"
        const val VERIFY = "vault.deviceLink.verify."

        /** Texts Verify never sends. */
        val NOT_READY = listOf("", "12345", "1234567", "12a456", "      ", "12345" + Char(0x0A) + "6", "12-456", "١٢٣٤٥٦")

        /** A wrong six that is still ready, and the same six with spaces between, as Android takes them. */
        const val WRONG_SIX = "907153"
        const val SPACED_SIX = " 90 71 53 "

        fun textOf(r: IphoneRow): IphoneText? = when (r) {
            is IphoneRow.Line -> r.text
            is IphoneRow.Title -> r.text
            is IphoneRow.Press -> r.label
            is IphoneRow.Input -> r.label
            is IphoneRow.Back -> r.label
            else -> null
        }
    }

    /** Attack: rows out of Android's order, the quiet line left on the step, a field on another step, or a hostile name in an id. */
    @Test
    fun typeDigitsDrawsTheLineTheFieldVerifyAndCancelInAndroidsOrder() {
        val b = Bed()
        b.start()
        val host = assertIs<DeviceLinkHost.TypeDigits>(b.host())
        val verify = b.verify()
        assertEquals(listOf(BACK, TITLE, TIME, LINE, DIGITS, verify, CANCEL), b.page())
        assertFalse(STEP in b.page(), "no quiet line on this step")
        assertEquals(IphoneSentences.line(host.line).shown(), b.line(LINE).text.shown(), "the engine's own line")
        assertEquals(IphoneLineLook.PLAIN, b.line(LINE).look)
        val field = b.field()
        assertEquals(IphonePlaceholder.CODE_FIELD, assertIs<IphoneText.Ph>(field.label).placeholder)
        assertEquals(verify, field.returnKey, "the return key is Verify's own press")
        assertTrue(field.kind.secret, "never echoed")
        val press = b.press(verify)
        assertEquals(IphonePlaceholder.VERIFY_CODE, assertIs<IphoneText.Ph>(press.label).placeholder)
        assertEquals(IphonePressStyle.MAIN, press.style)
        assertEquals(listOf(DIGITS), press.sends, "it sends the field")
        assertTrue(press.enabled, "free: enabled")
        assertFalse(b.press(verify, b.busyPage()).enabled, "busy: not enabled")

        // A hostile name and platform: text in the engine's line, never in an id.
        val calm = b.page()
        val hostile = listOf("name-x" + Char(0x0A) + "second line", "name-y" + Char(0x202E) + "turned", CANCEL, verify, "long-" + "x".repeat(5_000))
        for (name in hostile) {
            b.step { it.name = name; it.platform = AppPlatform.WEB }
            assertEquals(calm, b.page(), "the ids do not move")
            val now = assertIs<DeviceLinkHost.TypeDigits>(b.host())
            assertEquals(IphoneSentences.line(now.line).shown(), b.line(LINE).text.shown())
            for (id in b.ids()) assertFalse(id.contains("name-") || id.contains("long-") || id.contains("turned"), "$id holds a value")
        }

        // Approvable and Approved keep their quiet line and draw no field and no Verify.
        for (step in listOf(FakeHostStep.APPROVABLE, FakeHostStep.APPROVED)) {
            b.to(step)
            assertTrue(STEP in b.page(), "$step: the quiet line")
            assertTrue(b.all().none { it is IphoneRow.Input }, "$step: no field")
            assertTrue(b.page().none { it.startsWith(VERIFY) }, "$step: no Verify")
        }
        assertEquals(0, b.asks.digitsAsked)
        assertEquals(0, b.asks.approvals)
        b.crashes.none()
    }

    /** Attack: another object or a changed text sent, asked twice, or the field kept after an end. */
    @Test
    fun verifyAsksOnceWithTheStandingObjectAndTheTextAsTypedAndEmptiesTheFieldOnEveryEnd() {
        // Done: the standing object, the text as typed, once; Approvable next.
        val b = Bed()
        b.start()
        val standing = assertIs<DeviceLinkHost.TypeDigits>(b.host())
        val reset = b.field().reset
        val code = b.code()
        b.type(code)
        assertEquals(1, b.asks.digitsAsked, "once")
        assertSame(standing, b.asks.digitsScreens.single(), "the standing object")
        assertEquals(code, b.asks.digitsTyped.single(), "exactly as typed")
        assertIs<DeviceLinkHost.Approvable>(b.host(), "approve next")
        b.to(FakeHostStep.TYPE_DIGITS)
        assertTrue(b.field().reset > reset, "emptied after a done")

        // Spaces between, as typed: sent with them, untouched.
        val c = Bed()
        c.start()
        c.asks.digitsAnswer = DigitsResult.UNREACHABLE
        c.type(SPACED_SIX)
        assertEquals(listOf(SPACED_SIX), c.asks.digitsTyped, "with its spaces")

        // A stale answer and a fault: emptied each time, the link left as the engine says.
        for (how in listOf("stale", "fault")) {
            val d = Bed()
            d.start()
            val before = d.field().reset
            if (how == "stale") d.asks.digitsAnswer = DigitsResult.STALE else d.asks.digitsFault = true
            d.type(WRONG_SIX)
            assertEquals(1, d.asks.digitsAsked, "$how: once")
            assertIs<DeviceLinkHost.TypeDigits>(d.host(), "$how: the bed: still on the step")
            assertTrue(d.field().reset > before, "$how: emptied")
            if (how == "fault") assertTrue(d.m.wentWrong.value != null || d.m.saidIn(d.api.snapshot, SaidSection.DEVICE_LINK) != null, "a fault is said")
            d.crashes.none()
        }
        b.crashes.none()
        c.crashes.none()
    }

    /** Attack: a text Android refuses sent by any road, the field emptied for it, or the link ended by it. */
    @Test
    fun aTextThatIsNotReadyAsksNothingAndTheFieldKeepsIt() {
        val b = Bed()
        b.start()
        assertTrue(NOT_READY.size < 20, "bounded")
        for (typed in NOT_READY) {
            val reset = b.field().reset
            b.type(typed)
            val field = b.field()
            assertTrue(field.returnKey != null, "the bed: a return key")
            b.press(assertNotNull(field.returnKey)).tap.press(mapOf(DIGITS to typed))
            b.seen()
            assertNull(b.direct(b.number(), typed), "a direct call: nothing asked")
            assertEquals(0, b.asks.digitsAsked, "nothing asked: ${typed.length}")
            assertEquals(reset, b.field().reset, "the field keeps it")
            assertIs<DeviceLinkHost.TypeDigits>(b.host(), "the link stands")
        }

        // The edge of the rule: six digits with spaces between are sent.
        b.asks.digitsAnswer = DigitsResult.UNREACHABLE
        b.type(SPACED_SIX)
        assertEquals(1, b.asks.digitsAsked, "sent")
        assertNotNull(b.direct(b.number(), "1 2 3 4 5 6"), "a direct call with spaces between asks")
        assertEquals(2, b.asks.digitsAsked)
        b.crashes.none()
    }

    /** Attack: a second ask while one is awaited, by the press, its return key, a kept tap or a direct call; or no ask after it. */
    @Test
    fun anAwaitedAskRefusesEverySecondAskUntilItsAnswer() {
        val b = Bed()
        b.start()
        val gate = CompletableDeferred<DigitsResult>()
        b.asks.digitsGate = gate
        val list = b.screens.rows
        val kept = b.press(b.verify(), list)
        kept.tap.press(mapOf(DIGITS to WRONG_SIX))
        b.seen()
        assertEquals(1, b.asks.digitsAsked, "asked")
        kept.tap.press(mapOf(DIGITS to WRONG_SIX))
        b.type(WRONG_SIX)
        b.press(assertNotNull(b.field().returnKey)).tap.press(mapOf(DIGITS to WRONG_SIX))
        b.seen()
        assertNull(b.direct(b.number(), WRONG_SIX), "a direct call: nothing asked")
        assertEquals(1, b.asks.digitsAsked, "nothing more while awaited")

        // After the answer, the next asks again.
        gate.complete(DigitsResult.UNREACHABLE)
        b.seen()
        b.asks.digitsGate = null
        b.asks.digitsAnswer = DigitsResult.UNREACHABLE
        b.type(WRONG_SIX)
        assertEquals(2, b.asks.digitsAsked, "after an answer")

        // After a fault, the next asks again.
        b.asks.digitsFault = true
        b.type(WRONG_SIX)
        assertEquals(3, b.asks.digitsAsked, "the fault's ask")
        b.asks.digitsFault = false
        b.type(WRONG_SIX)
        assertEquals(4, b.asks.digitsAsked, "after a fault")

        // A new link: its Verify asks, though an ask of the earlier one is still awaited.
        val c = Bed()
        c.start()
        val held = CompletableDeferred<DigitsResult>()
        c.asks.digitsGate = held
        c.type(WRONG_SIX)
        assertEquals(1, c.asks.digitsAsked)
        val first = c.number()
        c.step { it.end(DeviceLinkHostEnd.CANCELLED) }
        c.tap(DISMISS)
        assertNull(c.host(), "the bed: closed")
        c.asks.digitsGate = null
        c.start()
        assertNotEquals(first, c.number(), "the bed: a new link")
        c.asks.digitsAnswer = DigitsResult.UNREACHABLE
        c.type(WRONG_SIX)
        assertEquals(2, c.asks.digitsAsked, "a new link asks again")
        held.complete(DigitsResult.STALE)
        c.seen()
        b.crashes.none()
        c.crashes.none()
    }

    /** Attack: the ask made on another step, for another number, off the page, or while busy; or a kept Verify acting in a newer link. */
    @Test
    fun aDirectCallAsksNothingWhereAnyLookFails() {
        val b = Bed()
        b.start(FakeHostStep.SHOWN)
        val code = b.code()
        for (step in listOf(FakeHostStep.SHOWN, FakeHostStep.CLAIMED, FakeHostStep.APPROVABLE, FakeHostStep.APPROVED)) {
            b.to(step)
            assertNull(b.direct(b.number(), code), "$step")
        }
        b.step { it.end(DeviceLinkHostEnd.EXPIRED) }
        assertNull(b.direct(b.number(), code), "ended")
        assertEquals(0, b.asks.digitsAsked, "no step but the digits'")

        // Numbers that are not the standing link's.
        val c = Bed()
        c.start()
        val number = c.number()
        for (n in listOf(number + 100, 0L, -1L, -number, Long.MIN_VALUE)) assertNull(c.direct(n, c.code()), "number $n")
        assertEquals(0, c.asks.digitsAsked, "no other number")

        // The page not drawn: another engine screen beside the link, then a lock.
        val session = assertNotNull(c.api.fake.session)
        session.contactsOpen = true
        c.publish()
        assertNull(c.direct(number, c.code()), "beside the contacts")
        session.contactsOpen = false
        c.publish()
        c.api.busy = true
        assertNull(c.direct(number, c.code()), "the engine busy")
        c.api.busy = false
        c.seen()
        assertEquals(0, c.asks.digitsAsked, "not drawn, or busy")
        val kept = c.press(c.verify())
        c.screens.actions.lock()
        c.seen()
        assertNull(c.direct(number, c.code()), "locked")
        kept.tap.press(mapOf(DIGITS to WRONG_SIX))
        c.seen()
        assertEquals(0, c.asks.digitsAsked, "nothing at a lock")

        // A Verify kept from an earlier link asks nothing in a newer link's step of the digits.
        val d = Bed()
        d.start()
        val first = d.number()
        val keptVerify = d.press(d.verify())
        assertIs<IphoneRow.Back>(d.all().single { it.id == BACK }).tap.press(emptyMap())
        d.seen()
        assertNull(d.host(), "the bed: the earlier link went")
        d.start()
        assertNotEquals(first, d.number(), "the bed: a new link")
        keptVerify.tap.press(mapOf(DIGITS to d.code()))
        d.seen()
        assertNull(d.direct(first, d.code()), "an earlier link's number")
        assertEquals(0, d.asks.digitsAsked, "nothing kept acts")
        assertIs<DeviceLinkHost.TypeDigits>(d.host(), "the newer link stands")
        assertEquals(0, b.asks.approvals + c.asks.approvals + d.asks.approvals)
        b.crashes.none()
        c.crashes.none()
        d.crashes.none()
    }

    /** Attack: an answer said in other words or elsewhere, a difference left unended, or any road to an approval. */
    @Test
    fun eachResultIsSaidOnThePageAndNoRoadReachesAnApproval() {
        val scripted = listOf(
            DigitsResult.STALE, DigitsResult.UNREACHABLE, DigitsResult.RATE_LIMITED,
            DigitsResult.UPDATE_REQUIRED, DigitsResult.FAILED, DigitsResult.SERVER_STOPPED,
        )
        assertEquals(DigitsResult.entries.toSet(), (scripted + DigitsResult.DONE + DigitsResult.MISMATCH).toSet(), "every result")
        for (r in scripted) {
            val b = Bed()
            b.start()
            b.asks.digitsAnswer = r
            b.type(WRONG_SIX)
            val said = assertNotNull(b.m.saidIn(b.api.snapshot, SaidSection.DEVICE_LINK), "$r: said under the link")
            assertEquals(r, said.result)
            val want = assertNotNull(IphoneText.forResult(r, said.retryAfterSeconds), "$r: words")
            assertEquals(want.shown(), b.line(SAID).text.shown(), "$r: the result's own words")
            assertEquals(IphoneLineLook.ERROR, b.line(SAID).look)
            val page = b.page()
            assertEquals(listOf(BACK, TITLE, TIME, LINE, DIGITS, SAID, b.verify(), CANCEL), page, "$r: between the field and Verify")
            b.crashes.none()
        }

        // Done: nothing said, Approvable keeps its quiet line.
        val d = Bed()
        d.start()
        d.type(d.code())
        assertIs<DeviceLinkHost.Approvable>(d.host())
        assertFalse(SAID in d.page(), "done: nothing said")
        assertTrue(STEP in d.page(), "the quiet line")
        assertTrue(d.all().none { it is IphoneRow.Input }, "no field")

        // Digits that differ: the link ended, its lines drawn, no field and no Verify.
        val e = Bed()
        e.start()
        e.type(WRONG_SIX)
        val ended = assertIs<DeviceLinkHost.Ended>(e.host())
        assertEquals(DeviceLinkHostEnd.CODE_MISMATCH, ended.outcome)
        val lines = IphoneDeviceLinkRows.endedLines(ended, e.api.retryAfterSeconds())
        assertEquals(listOf(BACK, TITLE) + lines.indices.map { "$ENDED$it" } + DISMISS, e.page())
        lines.forEachIndexed { i, t -> assertEquals(t.shown(), e.line("$ENDED$i").text.shown(), "line $i") }
        assertTrue(e.all().none { it is IphoneRow.Input }, "no field")

        // No road of this piece reaches an approval, on any step, kept or fresh.
        val f = Bed()
        f.start()
        val kept = f.press(f.verify())
        for (step in listOf(FakeHostStep.APPROVABLE, FakeHostStep.APPROVED)) {
            f.to(step)
            kept.tap.press(mapOf(DIGITS to f.code()))
            for (p in f.all().filterIsInstance<IphoneRow.Press>()) if (p.id.startsWith(PAGE) && p.id != CANCEL && p.id != DONE) p.tap.press(mapOf(DIGITS to f.code()))
            assertNull(f.direct(f.number(), f.code()), "$step: nothing asked")
            f.seen()
        }
        assertEquals(0, d.asks.approvals + e.asks.approvals + f.asks.approvals, "no approval")
        assertEquals(0, f.asks.digitsAsked)
        d.crashes.none()
        e.crashes.none()
        f.crashes.none()
    }

    /** The link ended by the digits' ask draws its ended lines and Dismiss, and no said line under them. */
    @Test
    fun anEndedLinkDrawsNoSaidLineAfterTheDigitsAskEndedIt() {
        val tooMany = Bed()
        tooMany.start()
        tooMany.api.fake.script.linkTooMany = true
        tooMany.type(WRONG_SIX)
        val endedA = assertIs<DeviceLinkHost.Ended>(tooMany.host())
        val noReach = Bed()
        noReach.start()
        noReach.asks.digitsAnswer = DigitsResult.UNREACHABLE
        noReach.type(WRONG_SIX)
        noReach.step { it.end(DeviceLinkHostEnd.DID_NOT_CHECK_OUT) }
        val endedB = assertIs<DeviceLinkHost.Ended>(noReach.host())
        for ((b, ended) in listOf(tooMany to endedA, noReach to endedB)) {
            val lines = IphoneDeviceLinkRows.endedLines(ended, b.api.retryAfterSeconds())
            assertTrue(lines.size < 10, "bounded")
            assertEquals(listOf(BACK, TITLE) + lines.indices.map { "$ENDED$it" } + DISMISS, b.page())
            assertFalse(SAID in b.ids(), "no said line")
            b.crashes.none()
        }
    }

    /** Attack: the typed text kept in an id, a said line or a fault, an id outside the page or twice, or a call without its row. */
    @Test
    fun theTypedTextStandsNowhereAndEveryNewIdIsThePagesOnce() {
        val typed = listOf("48 15 26", "481526")
        assertTrue(typed.size < 10, "bounded")
        for (answer in listOf(DigitsResult.UNREACHABLE, null)) {
            val b = Bed()
            b.start()
            val from = b.drawings.size
            if (answer == null) b.asks.digitsFault = true else b.asks.digitsAnswer = answer
            b.type(typed.first())
            b.all()
            for (t in typed) {
                b.nothingHolds(t, from)
                assertFalse(t in b.screens.rows.screenKey, "the key does not hold it")
                assertTrue(b.m.said.value?.let { t !in it.toString() && t !in it.words.toString() } ?: true, "no said line holds it")
                assertTrue(b.m.wentWrong.value?.let { t !in it.toString() && t !in it.line.toString() } ?: true, "no fault holds it")
            }
            b.crashes.none()
        }

        // Every new id is the page's, once in each list.
        val c = Bed()
        c.start()
        c.asks.digitsAnswer = DigitsResult.UNREACHABLE
        c.type(WRONG_SIX)
        val ids = c.ids()
        assertEquals(ids.size, ids.toSet().size, "once: $ids")
        assertTrue(DIGITS in ids && c.verify() in ids, "the bed: the new rows")
        for (id in listOf(DIGITS, c.verify())) assertTrue(id.startsWith(PAGE), id)
        c.crashes.none()
    }
}
