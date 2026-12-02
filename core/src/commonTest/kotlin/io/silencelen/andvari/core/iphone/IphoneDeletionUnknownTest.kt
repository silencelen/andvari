package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountSettingsApi
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.DeletionResult
import io.silencelen.andvari.core.app.DeletionScreen
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.ForgetUnknownDeletion
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.content.ContentState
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

/** Settings' card Delete account after a deletion whose answer never came: the check press and the offer to forget. */
class IphoneDeletionUnknownTest {
    /** The engine's account settings: every check and deletion asked is kept; a check can hold, answer or fail. */
    private class Counted(val inner: AccountSettingsApi) : AccountSettingsApi by inner {
        val checks = ArrayList<DeletionScreen>()
        var deletes = 0
        var closes = 0
        var gate: CompletableDeferred<PlainResult>? = null
        var answer: PlainResult? = null
        var fault = false

        override fun closeDeletion() {
            closes++
            inner.closeDeletion()
        }

        override suspend fun deleteAccount(screen: DeletionScreen, typedEmail: String, password: String, code: String?): DeletionResult {
            deletes++
            return inner.deleteAccount(screen, typedEmail, password, code)
        }

        override suspend fun checkDeletion(screen: DeletionScreen): PlainResult {
            checks += screen
            if (fault) throw IllegalStateException("fault-a")
            gate?.let { return it.await() }
            return answer ?: inner.checkDeletion(screen)
        }
    }

    /** The fake, whose snapshot and content can say busy, and whose forgetting can be held. */
    private class Api(val fake: FakeAppApi) : AppApi by fake {
        var busy = false
        var stateBusy = false
        val counted = Counted(fake.settings)
        var forgetGate: CompletableDeferred<PlainResult>? = null
        var forgets = 0
        private var wrapped: Wrapped? = null

        inner class Wrapped(val inner: VaultContent) : VaultContent by inner {
            override val state: ContentState get() = if (stateBusy) busyContentState(inner.state) else inner.state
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
                val w = wrapped
                return if (w != null && w.inner === c) w else Wrapped(c).also { wrapped = it }
            }

        override suspend fun forgetAfterUnknownDeletion(check: ForgetUnknownDeletion): PlainResult {
            forgets++
            forgetGate?.let { return it.await() }
            return fake.forgetAfterUnknownDeletion(check)
        }
    }

    private class Bed {
        val crashes = Crashes()
        val api = Api(fake(FakeScene.VAULTS))
        var t = 5_000L
        val m = model(api, crashes, clock = { t })
        val screens = IphoneScreens(m, crashes.scope, {})
        val asks: Counted get() = api.counted

        init {
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun all(list: IphoneRowList = screens.rows): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }
        fun ids(list: IphoneRowList = screens.rows): List<String> = all(list).map { it.id }.filter { !it.startsWith("frame.") }
        fun card(list: IphoneRowList = screens.rows): List<String> = ids(list).filter { it.startsWith(ROOT) }
        fun press(id: String, list: IphoneRowList = screens.rows): IphoneRow.Press = assertIs<IphoneRow.Press>(all(list).single { it.id == id }, id)
        fun back(): IphoneRow.Back = assertIs<IphoneRow.Back>(all().single { it.id == BACK }, BACK)
        fun tap(id: String) {
            press(id).tap.press(emptyMap())
            seen()
        }

        fun screen(): DeletionScreen = assertNotNull(assertNotNull(api.snapshot.account).deletion, "the bed: the card is open")
        fun session() = assertNotNull(api.fake.session, "the bed: a session")

        fun publish() {
            api.fake.publish()
            seen()
        }

        /** The deletion's outcome unknown, on the screen and to the engine's offer. */
        fun unknown(on: Boolean) {
            session().deletionUnknown = on
            api.fake.script.deletionOutcomeUnknown = on
            publish()
        }

        /** Settings on show and the card open with a plan that can proceed, then its outcome unknown. */
        fun openUnknown() {
            screens.actions.openSettings()
            seen()
            assertTrue(m.settingsOnShow(), "the bed: the page")
            for (v in session().account.vaults) v.purgeAtMs = 1L
            session().account.isOperator = false
            tap(OPEN)
            assertTrue(assertNotNull(screen().plan, "the bed: the plan").canProceed, "the bed: no blocker")
            known = screen().email
            unknown(true)
            assertTrue(screen().outcomeUnknown, "the bed: the outcome unknown")
            assertNotNull(m.forgetUnknownCheck(), "the bed: the engine's offer")
        }

        var known = ""

        fun directCheck() {
            screens.actions.checkDeletion {}
            seen()
        }

        fun directDelete() {
            screens.actions.deleteAccount(known, WORD_SAMPLE, null) {}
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

        fun built(screen: DeletionScreen?, said: IphoneText? = null, appBusy: Boolean = false, underWay: Boolean = false): List<IphoneRow> =
            IphoneDeletionRows.card(IphoneForm(m, null, {}, {}), screen, appBusy, false, false, said, screens.actions, underWay)

        fun saidText(): IphoneText? = m.saidIn(api.snapshot, SaidSection.DELETION)?.let { IphoneSentences.said(it) }

        /** The question open on the card goes by [road]: the way back of Settings, or Close of the card. */
        fun leave(road: String) {
            when (road) {
                BACK -> {
                    back().tap.press(emptyMap())
                    seen()
                    assertFalse(m.settingsOnShow(), "the bed: the list")
                }
                CLOSE -> {
                    tap(CLOSE)
                    assertNull(api.snapshot.account?.deletion, "the bed: the card closed")
                }
                else -> error(road)
            }
        }

        /** Settings on show again, its card open on the unknown outcome. */
        fun reopen() {
            if (!m.settingsOnShow()) {
                screens.actions.openSettings()
                seen()
            }
            assertTrue(m.settingsOnShow(), "the bed: the page again")
            if (api.snapshot.account?.deletion == null) tap(OPEN)
            unknown(true)
            assertTrue(screen().outcomeUnknown, "the bed: the outcome unknown again")
        }
    }

    /** Attack: the question left standing undrawn by [road], drawn open again on return with its hold spent. */
    private fun theQuestionGoesBy(road: String) {
        val b = Bed()
        b.openUnknown()
        b.tap(OFFER)
        val yes = b.press(YES)
        b.leave(road)
        assertNull(b.screens.actions.forgetUnknownAsked, "gone with the card")
        b.t += HOLD
        b.reopen()
        assertFalse(b.all().any { it is IphoneRow.Ask }, "the question not drawn")
        assertTrue(OFFER in b.card(), "the offer drawn")
        assertTrue(b.press(OFFER).enabled)
        yes.tap.press(emptyMap())
        b.seen()
        b.m.forgetUnknownDeletion()
        b.seen()
        assertEquals(0, b.api.forgets, "a kept yes forgets nothing")
        assertEquals(0, b.asks.deletes)
        b.crashes.none()
    }

    @Test
    fun theWayBackOfSettingsClosesTheForgetQuestionAndAKeptYesForgetsNothing() = theQuestionGoesBy(BACK)

    @Test
    fun closeOfTheCardClosesTheForgetQuestionAndAKeptYesForgetsNothing() = theQuestionGoesBy(CLOSE)

    /** Attack: a question opened anew after it went with the card forgetting within its hold, or never after it. */
    @Test
    fun aQuestionOpenedAnewAfterItWentStartsItsHoldAnew() {
        for (road in listOf(BACK, CLOSE)) {
            val b = Bed()
            b.openUnknown()
            b.tap(OFFER)
            b.t += HOLD
            b.leave(road)
            b.t += HOLD
            b.reopen()
            b.tap(OFFER)
            assertTrue(b.all().any { it is IphoneRow.Ask && it.id == FORGET }, road)
            b.tap(YES)
            assertEquals(0, b.api.forgets, "within the new hold: $road")
            b.t += HOLD
            b.tap(YES)
            assertEquals(1, b.api.forgets, "after the new hold: $road")
            assertEquals(0, b.asks.deletes)
            b.crashes.none()
        }
    }

    /** Attack: the check closing the open question by itself, or a lock leaving it standing. */
    @Test
    fun theCheckLeavesTheOpenQuestionAndALockClosesIt() {
        val b = Bed()
        b.openUnknown()
        b.tap(OFFER)
        b.asks.answer = PlainResult.UNREACHABLE
        assertTrue(b.press(CHECK).enabled)
        b.tap(CHECK)
        assertEquals(1, b.asks.checks.size, "the check asked")
        assertNotNull(b.screens.actions.forgetUnknownAsked, "the question stays")
        assertTrue(b.all().any { it is IphoneRow.Ask && it.id == FORGET }, "drawn")
        val yes = b.press(YES)
        b.lock()
        assertNull(b.screens.actions.forgetUnknownAsked, "a lock closes it")
        b.t += HOLD
        yes.tap.press(emptyMap())
        b.seen()
        assertEquals(0, b.api.forgets)
        assertEquals(0, b.asks.deletes)
        b.crashes.none()
    }

    /** Attack: a forget answered done from an open vault leaving a page, a mark, a question or a vault row behind. */
    @Test
    fun aForgetFromAnOpenVaultLandsOnTheFirstScreenWithNothingLeft() {
        val b = Bed()
        b.openUnknown()
        b.tap(OFFER)
        b.t += HOLD
        b.tap(YES)
        assertEquals(1, b.api.forgets, "forgotten")
        val s = b.api.snapshot
        assertEquals(AppPhase.ENTRY, s.phase, "the first screen")
        assertNull(b.m.content.value, "no open content")
        assertFalse(b.m.settingsOnShow(), "no Settings")
        assertFalse(b.m.deletionUnderWay, "no mark")
        assertFalse(b.m.endUnderWay, "no end")
        assertNull(b.screens.actions.forgetUnknownAsked, "the question gone")
        assertNull(b.m.forgetUnknownCheck(), "no offer")
        assertNull(b.m.saidIn(s, SaidSection.DELETION), "nothing in the section")
        assertFalse(b.all().any { it.id.startsWith("vault.") }, "no vault row left")
        assertEquals(0, b.asks.deletes)
        b.crashes.none()
    }

    /** Attack: the check pressable, or asked by a direct call, while the content is busy. */
    @Test
    fun theContentBusyDrawsCheckOffAndAsksNothing() {
        val b = Bed()
        b.openUnknown()
        b.api.stateBusy = true
        b.seen()
        assertFalse(b.press(CHECK).enabled, "drawn off")
        b.directCheck()
        assertEquals(0, b.asks.checks.size, "a direct call asks nothing")
        b.crashes.none()
    }

    private companion object {
        const val ROOT = "vault.settings.deletion."
        const val BACK = "vault.settings.back"
        const val OPEN = "vault.settings.deletion.open"
        const val SAID = "vault.settings.deletion.said"
        const val TITLE = "vault.settings.deletion.title"
        const val UNKNOWN = "vault.settings.deletion.unknown"
        const val UNKNOWN_MORE = "vault.settings.deletion.unknown.more.notDrawn"
        const val CHECK = "vault.settings.deletion.check"
        const val FORGET = "vault.settings.deletion.forget"
        const val OFFER = "vault.settings.deletion.forget.offer"
        const val YES = "vault.settings.deletion.forget.yes"
        const val CANCEL = "vault.settings.deletion.forget.cancel"
        const val TYPE_EMAIL = "vault.settings.deletion.typeEmail"
        const val ADDRESS = "vault.settings.deletion.email"
        const val MASTER = "vault.settings.deletion.password"
        const val CODE = "vault.settings.deletion.code"
        const val DELETE = "vault.settings.deletion.delete"
        const val CLOSE = "vault.settings.deletion.close"
        const val WORD_SAMPLE = "word-sample-a"
        const val HOLD = IphoneTrustModel.SIGN_OUT_SECOND_YES_HOLD_MS
    }

    private fun entryOf(text: IphoneText?, what: String): IphonePlaceholder = assertIs<IphoneText.Ph>(assertNotNull(text, what), what).placeholder

    private fun pressEntry(rows: List<IphoneRow>, id: String): IphonePlaceholder =
        entryOf(assertIs<IphoneRow.Press>(rows.single { it.id == id }, id).label, id)

    /** Attack: the check or the offer drawn out of Android's order, a field or a delete press drawn, or either on a known plan. */
    @Test
    fun anUnknownOutcomeDrawsTheLineWhatWasSaidCheckTheOfferAndCloseInOrder() {
        val b = Bed()
        b.openUnknown()
        assertEquals(listOf(TITLE, UNKNOWN, CHECK, OFFER, CLOSE), b.card())
        assertEquals(IphonePlaceholder.DELETION_CHECK, pressEntry(b.all(), CHECK))
        assertEquals(IphonePressStyle.SECOND, b.press(CHECK).style)
        assertTrue(b.press(CHECK).enabled)
        assertTrue(b.press(OFFER).enabled)

        b.asks.answer = PlainResult.UNREACHABLE
        b.tap(CHECK)
        assertEquals(listOf(TITLE, UNKNOWN, SAID, CHECK, OFFER, CLOSE), b.card())
        for (id in listOf(UNKNOWN_MORE, TYPE_EMAIL, ADDRESS, MASTER, CODE, DELETE)) assertFalse(id in b.card(), id)

        val said = IphoneText.Plain("said-a")
        for (p in listOf(null, b.screen().plan)) {
            val ids = b.built(DeletionScreen(b.known, p, false, true), said).map { it.id }
            assertEquals(listOf(TITLE, UNKNOWN, SAID, CHECK, OFFER, CLOSE), ids)
        }

        // A known plan, the engine's offer still standing: no check and no offer, the card as before.
        b.session().deletionUnknown = false
        b.publish()
        val known = b.card()
        assertFalse(CHECK in known, "$known")
        assertFalse(known.any { it.startsWith(FORGET) }, "$known")
        assertTrue(TYPE_EMAIL in known && DELETE in known, "$known")
        assertEquals(0, b.asks.deletes)
        b.crashes.none()
    }

    /** Attack: a check asked with another screen, more than once, or in a state where the press must ask nothing. */
    @Test
    fun theCheckAsksOnceWithTheStandingScreenAndNothingInAnyOtherState() {
        val b = Bed()
        b.openUnknown()
        val standing = b.screen()
        b.asks.answer = PlainResult.UNREACHABLE
        b.tap(CHECK)
        assertEquals(1, b.asks.checks.size)
        assertTrue(b.asks.checks.single() === standing, "the standing screen")

        val kept = b.press(CHECK)
        fun none(what: String) {
            kept.tap.press(emptyMap())
            b.seen()
            if (CHECK in b.card()) b.tap(CHECK)
            b.directCheck()
            assertEquals(1, b.asks.checks.size, what)
        }

        b.session().deletionUnknown = false
        b.publish()
        none("a known plan")
        b.session().deletionUnknown = true
        b.publish()

        b.api.busy = true
        b.seen()
        none("the engine busy")
        b.api.busy = false
        b.seen()

        // An end under way: the forgetting held at the engine.
        val forgetting = CompletableDeferred<PlainResult>()
        b.api.forgetGate = forgetting
        b.tap(OFFER)
        b.t += HOLD
        b.tap(YES)
        assertEquals(1, b.api.forgets, "the bed: the forgetting asked")
        assertTrue(b.m.endUnderWay, "the bed: an end under way")
        none("an end under way")
        forgetting.complete(PlainResult.STALE)
        b.seen()
        assertFalse(b.m.endUnderWay)
        b.api.forgetGate = null

        b.tap(CLOSE)
        assertNull(b.api.snapshot.account?.deletion, "the bed: closed")
        none("closed")
        b.tap(OPEN)
        b.back().tap.press(emptyMap())
        b.seen()
        assertFalse(b.m.settingsOnShow(), "the bed: the list")
        none("the list")
        b.screens.actions.openSettings()
        b.seen()
        b.screens.actions.openExport(ExportKind.BACKUP) {}
        b.seen()
        assertNotNull(assertNotNull(b.m.content.value).state.exporting, "the bed: a page over Settings")
        none("a page over Settings")
        assertEquals(0, b.asks.deletes, "never the deletion")
        b.crashes.none()
    }

    /** Attack: a kept press asks after the state moved on; a second ask, a way back or a Close while one is awaited. */
    @Test
    fun aKeptCheckAfterTheStateMovedOnAndEveryAskWhileAwaitedAskNothing() {
        val b = Bed()
        b.openUnknown()
        val kept = b.press(CHECK)
        b.session().deletionUnknown = false
        b.publish()
        kept.tap.press(emptyMap())
        b.seen()
        b.directCheck()
        assertEquals(0, b.asks.checks.size, "the screen says something else")
        b.session().deletionUnknown = true
        b.publish()

        val gate = CompletableDeferred<PlainResult>()
        b.asks.gate = gate
        val held = b.press(CHECK)
        b.tap(CHECK)
        assertEquals(1, b.asks.checks.size)
        assertTrue(b.m.deletionUnderWay, "awaited")
        b.tap(CHECK)
        held.tap.press(emptyMap())
        b.seen()
        b.directCheck()
        b.directDelete()
        assertEquals(1, b.asks.checks.size, "once while awaited")
        assertFalse(b.press(CHECK).enabled)
        assertFalse(b.press(OFFER).enabled)
        assertFalse(b.back().enabled, "the way back held")
        assertFalse(b.press(CLOSE).enabled, "Close held")
        b.screens.actions.closeSettings()
        b.seen()
        assertTrue(b.m.settingsOnShow(), "closeSettings does nothing")
        b.screens.actions.closeDeletion()
        b.seen()
        assertEquals(0, b.asks.closes, "Close asks nothing")

        gate.complete(PlainResult.UNREACHABLE)
        b.seen()
        assertFalse(b.m.deletionUnderWay, "answered")
        assertTrue(b.back().enabled)
        assertTrue(b.press(CLOSE).enabled)
        b.asks.gate = null
        b.asks.answer = PlainResult.UNREACHABLE
        b.tap(CHECK)
        assertEquals(2, b.asks.checks.size, "after an answer")

        b.asks.fault = true
        b.tap(CHECK)
        b.asks.fault = false
        assertEquals(3, b.asks.checks.size)
        assertFalse(b.m.deletionUnderWay, "a fault lets go")
        b.tap(CHECK)
        assertEquals(4, b.asks.checks.size, "after a fault")

        val second = CompletableDeferred<PlainResult>()
        b.asks.gate = second
        b.tap(CHECK)
        assertEquals(5, b.asks.checks.size)
        b.lock()
        second.complete(PlainResult.UNREACHABLE)
        b.seen()
        assertFalse(b.m.deletionUnderWay, "a lock")
        b.asks.gate = null
        // The unlock hands a new content.
        b.unlock()
        b.screens.actions.openSettings()
        b.seen()
        if (b.api.snapshot.account?.deletion == null) b.tap(OPEN)
        b.unknown(true)
        b.tap(CHECK)
        assertEquals(6, b.asks.checks.size, "after a lock and a new content")
        assertEquals(0, b.asks.deletes, "never the deletion")
        b.crashes.none()
    }

    /** Attack: an answer said with another entry, done said as deleted, the end of the session said, or done not redrawn. */
    @Test
    fun eachCheckAnswerSaysItsEntryAndDoneDrawsWhatTheScreenThenSays() {
        val b = Bed()
        b.openUnknown()
        val others = listOf(PlainResult.UNREACHABLE, PlainResult.RATE_LIMITED, PlainResult.UPDATE_REQUIRED, PlainResult.FAILED, PlainResult.SERVER_STOPPED)
        for (r in others) {
            b.asks.answer = r
            b.tap(CHECK)
            val said = assertNotNull(b.m.saidIn(b.api.snapshot, SaidSection.DELETION), "$r")
            assertEquals(r, said.result)
            val expected = b.m.wordsFor(r)
            assertEquals(expected?.own, said.words.own, "$r")
            assertEquals(expected?.key, said.words.key, "$r")
            assertEquals(expected?.line, said.words.line, "$r")
            assertNull(said.words.placeholder, "$r")
            assertTrue(SAID in b.card(), "$r")
        }
        assertEquals(others.size, b.asks.checks.size)

        b.asks.answer = PlainResult.STALE
        b.tap(CHECK)
        assertNull(b.saidText(), "STALE says nothing there")
        assertFalse(SAID in b.card())

        b.asks.answer = null
        b.tap(CHECK)
        assertEquals(others.size + 2, b.asks.checks.size)
        val said = assertNotNull(b.m.saidIn(b.api.snapshot, SaidSection.DELETION), "done")
        assertEquals(PlainResult.DONE, said.result)
        assertEquals(IphonePlaceholder.DELETION_CHECKED_STILL_THERE, said.words.placeholder)
        assertEquals(IphonePlaceholder.DELETION_CHECKED_STILL_THERE, entryOf(b.saidText(), "done"))
        assertFalse(b.screen().outcomeUnknown, "the engine's screen moved on")
        val card = b.card()
        for (id in listOf(UNKNOWN, CHECK, OFFER)) assertFalse(id in card, "$id in $card")
        assertTrue(TYPE_EMAIL in card && DELETE in card && SAID in card, "$card")
        assertEquals(0, b.asks.deletes)
        b.crashes.none()
    }

    /** Attack: the offer absent, opened by the yes, a yes within the hold forgetting, or a press enabled while it must not be. */
    @Test
    fun theOfferStandsUnderCheckOpensItsQuestionAndHoldsItsYes() {
        val b = Bed()
        b.openUnknown()
        val card = b.card()
        assertEquals(card.indexOf(CHECK) + 1, card.indexOf(OFFER), "$card")
        assertEquals(IphonePressStyle.SECOND, b.press(OFFER).style)
        b.tap(OFFER)
        assertEquals(0, b.api.forgets, "opening forgets nothing")
        assertTrue(b.all().any { it is IphoneRow.Ask && it.id == FORGET }, "the question")
        assertFalse(OFFER in b.card())
        b.tap(YES)
        assertEquals(0, b.api.forgets, "within the hold")
        b.tap(CANCEL)
        assertFalse(b.all().any { it is IphoneRow.Ask }, "closed")
        assertTrue(OFFER in b.card())
        assertEquals(0, b.api.forgets)

        b.api.fake.script.deletionOutcomeUnknown = false
        b.publish()
        assertTrue(b.screen().outcomeUnknown, "the bed: the screen still unknown")
        assertFalse(b.card().any { it.startsWith(FORGET) }, "no check from the engine")
        b.api.fake.script.deletionOutcomeUnknown = true
        b.publish()

        val gate = CompletableDeferred<PlainResult>()
        b.asks.gate = gate
        b.tap(CHECK)
        assertFalse(b.press(OFFER).enabled, "awaited")
        b.screens.actions.askToForgetUnknownDeletion()
        b.seen()
        assertFalse(b.press(YES).enabled, "awaited")
        assertFalse(b.press(CANCEL).enabled, "awaited")
        gate.complete(PlainResult.UNREACHABLE)
        b.seen()
        assertTrue(b.press(YES).enabled)
        assertTrue(b.press(CANCEL).enabled)
        b.tap(CANCEL)

        val busy = b.built(b.screen(), appBusy = true)
        assertFalse(assertIs<IphoneRow.Press>(busy.single { it.id == OFFER }).enabled, "busy")
        assertFalse(assertIs<IphoneRow.Press>(busy.single { it.id == CHECK }).enabled, "busy")
        val awaited = b.built(b.screen(), underWay = true)
        assertFalse(assertIs<IphoneRow.Press>(awaited.single { it.id == OFFER }).enabled, "awaited")
        assertEquals(0, b.api.forgets)
        assertEquals(0, b.asks.deletes)
        b.crashes.none()
    }

    /** Attack: an id outside the card, or twice in one drawing, with the question closed or open. */
    @Test
    fun everyIdIsTheCardsOnceAlsoWithTheQuestionOpen() {
        val b = Bed()
        b.openUnknown()
        val said = IphoneText.Plain("said-a")
        val closed = b.built(b.screen(), said).map { it.id }
        b.tap(OFFER)
        val open = ArrayList<String>().also { out -> IphoneForm.walk(b.built(b.screen(), said)) { out += it.id } }
        assertTrue(FORGET in open && YES in open && CANCEL in open, "$open")
        for (ids in listOf(closed, open, b.ids().filter { it.startsWith("vault.settings.deletion") })) {
            for (id in ids) assertTrue(id.startsWith(ROOT), id)
            assertEquals(ids.size, ids.toSet().size, "$ids")
        }
        b.crashes.none()
    }
}
