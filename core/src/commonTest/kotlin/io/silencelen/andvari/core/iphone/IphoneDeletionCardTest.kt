package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountSettingsApi
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.DeletionBlockerKind
import io.silencelen.andvari.core.app.DeletionBlockerRow
import io.silencelen.andvari.core.app.DeletionPlan
import io.silencelen.andvari.core.app.DeletionResult
import io.silencelen.andvari.core.app.DeletionScreen
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.ItemText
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

/** Settings' card Delete account in its first form: the press, the plan it opens, its Close, and every road that ends an open. */
class IphoneDeletionCardTest {
    /** The engine's account settings, counting every call and able to hold or fail the open. */
    private class Counted(val inner: AccountSettingsApi) : AccountSettingsApi by inner {
        var opens = 0
        var closes = 0
        var deletes = 0
        var checks = 0
        val codes = ArrayList<String?>()
        var gate: CompletableDeferred<PlainResult>? = null
        var answer: PlainResult? = null
        var fault = false

        override suspend fun openDeletion(): PlainResult {
            opens++
            if (fault) throw IllegalStateException("fault-a")
            gate?.let { return it.await() }
            return answer ?: inner.openDeletion()
        }

        override fun closeDeletion() {
            closes++
            inner.closeDeletion()
        }

        override suspend fun deleteAccount(screen: DeletionScreen, typedEmail: String, password: String, code: String?): DeletionResult {
            deletes++
            codes += code
            return inner.deleteAccount(screen, typedEmail, password, code)
        }

        override suspend fun checkDeletion(screen: DeletionScreen): PlainResult {
            checks++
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

        fun back() {
            assertIs<IphoneRow.Back>(all().single { it.id == BACK }, BACK).tap.press(emptyMap())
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

        fun busyList(): IphoneRowList {
            api.busy = true
            val s = api.snapshot
            api.busy = false
            return IphoneVaultRows.open(IphoneForm(m, null, {}, {}), m, "case", { s }, screens.actions) { it }
        }

        fun fakeContent(): FakeVaultContent = assertNotNull(api.fake.fakeContent, "the bed: the vault is open")

        /** The card's rows for [screen], built straight from it. */
        fun built(screen: DeletionScreen?, said: IphoneText? = null): List<IphoneRow> =
            IphoneDeletionRows.card(IphoneForm(m, null, {}, {}), screen, false, false, false, said, screens.actions)

        fun noDeleteAsked() {
            assertEquals(0, asks.deletes, "never the deletion")
            assertEquals(0, asks.checks, "never the check")
        }

        /** The list stands: its own presses are drawn, and no screen is left undrawn. */
        fun listDrawn() {
            val ids = ids()
            assertTrue(IphoneVaultRows.SETTINGS in ids && IphoneVaultRows.LOCK in ids, "the list: $ids")
            assertFalse(ids.any { it.startsWith("notDrawn.") }, "$ids")
        }
    }

    private companion object {
        const val ROOT = "vault.settings.deletion."
        const val SETTINGS = "vault.settings"
        const val BACK = "vault.settings.back"
        const val LOCK = "vault.settings.lock"
        const val OPEN = "vault.settings.deletion.open"
        const val SAID = "vault.settings.deletion.said"
        const val TITLE = "vault.settings.deletion.title"
        const val UNKNOWN = "vault.settings.deletion.unknown"
        const val CHECK = "vault.settings.deletion.check"
        const val WORKING = "vault.settings.deletion.working"
        const val WHAT_GOES = "vault.settings.deletion.whatGoes"
        const val CANNOT_UNDO = "vault.settings.deletion.cannotUndo"
        const val CONFIRM = "vault.settings.deletion.confirm.notDrawn"
        const val CONFIRM_FIRST = "vault.settings.deletion.typeEmail"
        const val CLOSE = "vault.settings.deletion.close"
        const val ADDRESS = "bo@example.org"

        fun goes(n: Int) = "vault.settings.deletion.goes.$n"
        fun left(n: Int) = "vault.settings.deletion.left.$n"
        fun blockerLine(n: Int) = "vault.settings.deletion.blocker.$n.line"
        fun blockerDo(n: Int) = "vault.settings.deletion.blocker.$n.do"

        fun turned(): String = "left" + Char(0x202E) + "right"
        fun broken(): String = "first" + Char(0x0A) + "second"

        fun screen(plan: DeletionPlan?, unknown: Boolean = false) = DeletionScreen(ADDRESS, plan, false, unknown)
        fun plan(goes: List<String>, left: List<String>, blockers: List<DeletionBlockerRow>) = DeletionPlan(goes, left, blockers, false)
        fun shared(name: String?, others: Int) = DeletionBlockerRow(DeletionBlockerKind.SHARED_VAULT_WITH_OTHERS, name, others)
        fun operator() = DeletionBlockerRow(DeletionBlockerKind.OPERATOR_ACCOUNT, null, 0)
        fun notKnown() = DeletionBlockerRow(DeletionBlockerKind.NOT_KNOWN, null, 0)
    }

    private fun ph(text: IphoneText, what: String): IphoneText.Ph = assertIs<IphoneText.Ph>(text, what)

    private fun entry(rows: List<IphoneRow>, id: String): Pair<IphonePlaceholder, List<String>> {
        val r = rows.single { it.id == id }
        val text = when (r) {
            is IphoneRow.Line -> r.text
            is IphoneRow.Title -> r.text
            is IphoneRow.Press -> r.label
            else -> null
        }
        val p = ph(assertNotNull(text, id), id)
        return p.placeholder to p.args
    }

    private fun look(rows: List<IphoneRow>, id: String): IphoneLineLook = assertIs<IphoneRow.Line>(rows.single { it.id == id }, id).look

    /** Attack: the press out of place, drawn on a stopped copy, or enabled while the engine is busy. */
    @Test
    fun theClosedPressStandsAfterThePasswordCardAndBeforeTheLock() {
        val b = Bed()
        b.open()
        val ids = b.ids()
        assertEquals(1, ids.count { it == OPEN }, "once: $ids")
        assertEquals(ids.indexOf("vault.settings.recovery.open") + 1, ids.indexOf(IphoneVaultRows.SETTINGS_PRIVACY), "the privacy press directly after the recovery card: $ids")
        assertEquals(ids.indexOf(IphoneVaultRows.SETTINGS_PRIVACY) + 1, ids.indexOf(OPEN), "directly after the privacy press: $ids")
        assertTrue(ids.indexOf(IphonePassChangeRows.OPEN) in 0 until ids.indexOf(OPEN), "after the password's card: $ids")
        assertEquals(ids.indexOf(OPEN) + 1, ids.indexOf(LOCK), "directly before the lock: $ids")
        assertEquals(listOf(OPEN), b.card(), "closed: the press alone")
        val p = b.press(OPEN)
        assertEquals(IphonePlaceholder.DELETE_ACCOUNT, ph(p.label, "label").placeholder)
        assertEquals(IphonePressStyle.QUIET, p.style)
        assertTrue(p.enabled, "free: enabled")
        assertFalse(b.press(OPEN, b.busyList()).enabled, "busy: not enabled")

        val c = Bed()
        c.fakeContent().stopAtJump()
        c.seen()
        assertTrue(assertNotNull(c.api.snapshot.account).restoredStop.isNotEmpty(), "the bed: stopped")
        c.open()
        assertEquals(emptyList(), c.card(), "not offered on a stopped copy")
        b.noDeleteAsked()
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
        assertTrue(b.m.deletionOpenAwaited, "awaited")
        assertFalse(b.press(OPEN).enabled, "not enabled while awaited")
        b.press(OPEN).tap.press(emptyMap())
        kept.tap.press(emptyMap())
        b.screens.actions.openDeletion {}
        b.seen()
        assertEquals(1, b.asks.opens, "nothing more asked while awaited")

        // An answer lets the mark go.
        first.complete(PlainResult.UNREACHABLE)
        b.seen()
        assertFalse(b.m.deletionOpenAwaited, "an answer")
        b.asks.gate = null
        b.asks.answer = PlainResult.UNREACHABLE
        b.tap(OPEN)
        assertEquals(2, b.asks.opens, "asked again after an answer")

        // A fault lets it go.
        b.asks.fault = true
        b.tap(OPEN)
        assertEquals(3, b.asks.opens)
        assertFalse(b.m.deletionOpenAwaited, "a fault")
        b.asks.fault = false
        b.tap(OPEN)
        assertEquals(4, b.asks.opens, "asked again after a fault")

        // A lock lets it go.
        val second = CompletableDeferred<PlainResult>()
        b.asks.gate = second
        b.tap(OPEN)
        assertEquals(5, b.asks.opens)
        assertTrue(b.m.deletionOpenAwaited)
        b.lock()
        assertFalse(b.m.deletionOpenAwaited, "a lock")
        b.unlock()
        b.open()
        b.tap(OPEN)
        assertEquals(6, b.asks.opens, "asked again after a lock")

        // A new content lets it go.
        b.api.other = true
        b.seen()
        assertFalse(b.m.deletionOpenAwaited, "a new content")
        b.open()
        // The press drawn for this opening of the vault keeps its own run until that run ends; the model asks again.
        b.screens.actions.openDeletion {}
        b.seen()
        assertEquals(7, b.asks.opens, "asked again after a new content")

        // The model's close lets it go.
        assertTrue(b.m.deletionOpenAwaited)
        b.m.close()
        assertFalse(b.m.deletionOpenAwaited, "the model's close")
        second.complete(PlainResult.UNREACHABLE)
        b.noDeleteAsked()
    }

    /** Attack: the open card with no plan, or with an outcome nobody knows, draws a part of a plan or a press past Close. */
    @Test
    fun withNoPlanOrAnUnknownOutcomeOnlyTheTitleOneLineAndClose() {
        val b = Bed()
        val working = b.built(screen(null))
        assertEquals(listOf(TITLE, WORKING, CLOSE), working.map { it.id })
        assertEquals(IphonePlaceholder.DELETE_ACCOUNT, entry(working, TITLE).first)
        assertIs<IphoneRow.Title>(working.single { it.id == TITLE })
        assertEquals(IphonePlaceholder.WORKING, entry(working, WORKING).first)
        assertEquals(IphoneLineLook.QUIET, look(working, WORKING))
        assertEquals(IphonePlaceholder.CLOSE, entry(working, CLOSE).first)

        val full = plan(listOf("vault-a"), listOf("vault-b"), listOf(operator()))
        for (p in listOf(null, full)) {
            val unknown = b.built(screen(p, unknown = true), said = IphoneText.Plain("said-a"))
            assertEquals(listOf(TITLE, UNKNOWN, SAID, CHECK, CLOSE), unknown.map { it.id })
            assertEquals(IphonePlaceholder.DELETION_OUTCOME_UNKNOWN, entry(unknown, UNKNOWN).first)
            assertEquals(IphoneLineLook.ERROR, look(unknown, UNKNOWN))
        }
        b.noDeleteAsked()
        b.crashes.none()
    }

    /** Attack: a plan's rows out of Android's order, or a line with another entry or other values than Android's helpers choose. */
    @Test
    fun aPlanDrawsItsRowsInAndroidsOrderWithTheEntriesTheHelpersChoose() {
        val b = Bed()
        val goesNames = listOf("vault-a", "", "  ")
        val leftNames = listOf("vault-b", "")
        val blockers = listOf(shared("vault-c", 1), shared("vault-c", 3), shared(null, 1), shared("", 2), operator(), notKnown())
        val rows = b.built(screen(plan(goesNames, leftNames, blockers)), said = IphoneText.Plain("said-a"))
        val expected = listOf(TITLE, WHAT_GOES) + goesNames.indices.map { goes(it) } + leftNames.indices.map { left(it) } + CANNOT_UNDO +
            blockers.indices.flatMap { listOf(blockerLine(it), blockerDo(it)) } + listOf(SAID, CLOSE)
        assertEquals(expected, rows.map { it.id })

        assertEquals(IphonePlaceholder.DELETION_WHAT_GOES to emptyList<String>(), entry(rows, WHAT_GOES))
        assertEquals(IphonePlaceholder.DELETION_VAULT_GOES to listOf("vault-a"), entry(rows, goes(0)))
        assertEquals(IphonePlaceholder.DELETION_VAULT_GOES_UNREADABLE to emptyList<String>(), entry(rows, goes(1)))
        assertEquals(IphonePlaceholder.DELETION_VAULT_GOES_UNREADABLE to emptyList<String>(), entry(rows, goes(2)))
        assertEquals(IphonePlaceholder.DELETION_VAULT_LEFT to listOf("vault-b"), entry(rows, left(0)))
        assertEquals(IphonePlaceholder.DELETION_VAULT_LEFT_UNREADABLE to emptyList<String>(), entry(rows, left(1)))
        assertEquals(IphonePlaceholder.DELETION_CANNOT_UNDO, entry(rows, CANNOT_UNDO).first)
        assertEquals(IphoneLineLook.CAUTION, look(rows, CANNOT_UNDO))

        val lines = listOf(
            IphonePlaceholder.DELETION_BLOCKER_SHARED_ONE to listOf("vault-c"),
            IphonePlaceholder.DELETION_BLOCKER_SHARED to listOf("vault-c", "3"),
            IphonePlaceholder.DELETION_BLOCKER_SHARED_UNREADABLE_ONE to emptyList(),
            IphonePlaceholder.DELETION_BLOCKER_SHARED_UNREADABLE to listOf("2"),
            IphonePlaceholder.DELETION_BLOCKER_OPERATOR to emptyList(),
            IphonePlaceholder.DELETION_BLOCKER_UNKNOWN to emptyList(),
        )
        val dos = listOf(
            IphonePlaceholder.DELETION_BLOCKER_SHARED_DO, IphonePlaceholder.DELETION_BLOCKER_SHARED_DO, IphonePlaceholder.DELETION_BLOCKER_SHARED_DO,
            IphonePlaceholder.DELETION_BLOCKER_SHARED_DO, IphonePlaceholder.DELETION_BLOCKER_OPERATOR_DO, IphonePlaceholder.DELETION_BLOCKER_UNKNOWN_DO,
        )
        for (n in blockers.indices) {
            assertEquals(lines[n], entry(rows, blockerLine(n)), "blocker $n")
            assertEquals(IphoneLineLook.ERROR, look(rows, blockerLine(n)))
            assertEquals(dos[n] to emptyList<String>(), entry(rows, blockerDo(n)), "do $n")
            assertEquals(IphoneLineLook.QUIET, look(rows, blockerDo(n)))
        }
        assertEquals(IphoneLineLook.ERROR, look(rows, SAID))

        // No blocker: Android's confirmation stands where the not-drawn line stood.
        val free = b.built(screen(plan(listOf("vault-a"), emptyList(), emptyList())), said = IphoneText.Plain("said-a"))
        assertEquals(listOf(TITLE, WHAT_GOES, goes(0), CANNOT_UNDO, CONFIRM_FIRST), free.map { it.id }.take(5))
        assertFalse(CONFIRM in free.map { it.id })
        val blocked = b.built(screen(plan(emptyList(), emptyList(), listOf(notKnown()))))
        assertFalse(CONFIRM in blocked.map { it.id }, "a blocker: no such line")
        b.noDeleteAsked()
        b.crashes.none()
    }

    /** Attack: Close asks nothing, or a way off the page leaves the list hidden or asks the engine what Android does not. */
    @Test
    fun closeAndEveryWayOffDoAsAndroidAndTheListIsDrawnAfter() {
        val b = Bed()
        b.open()
        b.tap(OPEN)
        assertNotNull(assertNotNull(b.api.snapshot.account).deletion, "the bed: open")
        val card = b.card()
        assertEquals(TITLE, card.first())
        assertEquals(CLOSE, card.last())
        assertFalse(OPEN in card, "$card")
        assertTrue(b.press(CLOSE).enabled)

        b.tap(CLOSE)
        assertEquals(1, b.asks.closes)
        assertNull(assertNotNull(b.api.snapshot.account).deletion, "closed")
        assertEquals(listOf(OPEN), b.card())

        // The way back from Settings asks nothing, as on Android; the list stands, and the card stands open again in Settings.
        b.tap(OPEN)
        b.back()
        assertFalse(b.m.settingsOnShow())
        assertEquals(1, b.asks.closes, "the way back asks nothing")
        b.listDrawn()
        b.open()
        assertEquals(TITLE, b.card().first(), "still open")

        // A lock: the iPhone asks nothing; the list stands after the unlock.
        b.lock()
        b.unlock()
        assertEquals(1, b.asks.closes, "a lock asks nothing")
        b.listDrawn()

        // A new content: the page goes, the iPhone asks nothing, and the list stands.
        b.open()
        if (assertNotNull(b.api.snapshot.account).deletion == null) b.tap(OPEN)
        b.api.other = true
        b.seen()
        assertFalse(b.m.settingsOnShow())
        assertEquals(1, b.asks.closes, "a new content asks nothing")
        b.listDrawn()
        b.noDeleteAsked()
        b.crashes.none()
    }

    /** Attack: a name that turns the reading direction or breaks the row drawn raw, or a name or a twin in an id. */
    @Test
    fun aNameIsDrawnAsTheLabelMakesItAndNoIdHoldsOne() {
        val b = Bed()
        val names = listOf(turned(), broken(), "vault-a", "vault-a")
        val blockers = listOf(shared(turned(), 2), shared(broken(), 1), operator(), operator())
        val rows = b.built(screen(plan(names, names, blockers)))
        for (n in names.indices) {
            assertEquals(listOf(ItemText.label(names[n])), entry(rows, goes(n)).second, "goes $n")
            assertEquals(listOf(ItemText.label(names[n])), entry(rows, left(n)).second, "left $n")
        }
        assertEquals(listOf(ItemText.label(turned()), "2"), entry(rows, blockerLine(0)).second)
        assertEquals(listOf(ItemText.label(broken())), entry(rows, blockerLine(1)).second)
        val ids = rows.map { it.id }
        assertEquals(ids.size, ids.toSet().size, "distinct: $ids")
        for (id in ids) for (name in names) assertFalse(name in id, "$id holds a name")
        b.noDeleteAsked()
        b.crashes.none()
    }

    /** Attack: an id outside the card or twice; an answer of the open not done said elsewhere or not at all. */
    @Test
    fun everyIdIsTheCardsOnceAndAnAnswerNotDoneIsSaidUnderThePress() {
        val b = Bed()
        val all = b.built(screen(plan(listOf("vault-a", "vault-b"), listOf("vault-c"), listOf(shared("vault-d", 2), operator(), notKnown()))), said = IphoneText.Plain("said-a")) +
            b.built(screen(plan(listOf("vault-a"), emptyList(), emptyList()))) + b.built(screen(null)) + b.built(screen(null, unknown = true))
        for (id in all.map { it.id }) assertTrue(id.startsWith(ROOT), id)
        for (rows in listOf(b.built(null, said = IphoneText.Plain("said-a")))) {
            assertEquals(listOf(OPEN, SAID), rows.map { it.id })
        }

        b.open()
        b.asks.answer = PlainResult.UNREACHABLE
        b.tap(OPEN)
        val said = assertNotNull(b.m.saidIn(b.api.snapshot, SaidSection.DELETION), "said in the deletion's section")
        assertEquals(PlainResult.UNREACHABLE, said.result)
        assertEquals(listOf(OPEN, SAID), b.card())
        assertEquals(assertNotNull(IphoneSentences.said(said)).shown(), b.line(SAID).text.shown())
        assertEquals(IphoneLineLook.ERROR, b.line(SAID).look)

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
        val now = b.m.saidIn(b.api.snapshot, SaidSection.DELETION)
        if (now == null) assertFalse(SAID in b.card(), "${b.card()}") else assertEquals(assertNotNull(IphoneSentences.said(now)).shown(), b.line(SAID).text.shown())
        b.noDeleteAsked()
        b.crashes.none()
    }

    /** Attack: a code handed by a direct call while the card asks for no code goes to the engine. */
    @Test
    fun aCodeHandedWhileNoCodeFieldIsAskedIsNotSent() {
        val b = Bed()
        b.open()
        val session = assertNotNull(b.api.fake.session)
        for (v in session.account.vaults) v.purgeAtMs = 1L
        session.account.isOperator = false
        b.tap(OPEN)
        val screen = assertNotNull(assertNotNull(b.api.snapshot.account).deletion, "the bed: open")
        assertTrue(assertNotNull(screen.plan).canProceed, "the bed: nothing in the way")
        b.screens.actions.deleteAccount(" " + screen.email.uppercase(), "word-a", "999999") {}
        b.seen()
        assertEquals(1, b.asks.deletes, "the deletion asked once")
        assertEquals(listOf<String?>(null), b.asks.codes, "no code sent")
        b.crashes.none()
    }

    /** Attack: an empty word asks nothing, and a code handed with no code field drawn reaches the engine as null. */
    @Test
    fun anEmptyWordAsksNothingAndAHandedCodeWithNoCodeFieldGoesAsNull() {
        val b = Bed()
        b.open()
        val session = assertNotNull(b.api.fake.session)
        for (v in session.account.vaults) v.purgeAtMs = 1L
        session.account.isOperator = false
        b.tap(OPEN)
        val email = assertNotNull(assertNotNull(b.api.snapshot.account).deletion, "the bed: open").email
        assertFalse(b.m.deletionCodeAsked, "the bed: no code asked")
        b.screens.actions.deleteAccount(email, "", null) {}
        b.seen()
        assertEquals(0, b.asks.deletes, "an empty word asks nothing")
        var answered: DeletionResult? = null
        b.screens.actions.deleteAccount(email, "word-b", "999999") { answered = it }
        b.seen()
        assertEquals(1, b.asks.deletes, "asked once")
        assertEquals(listOf<String?>(null), b.asks.codes, "the code goes as null")
        assertNotNull(answered, "answered")
        b.crashes.none()
    }

    /** Attack: Close enabled while the engine is busy. */
    @Test
    fun closeIsNotEnabledWhileTheEngineIsBusy() {
        val crashes = Crashes()
        val m = model(fake(FakeScene.VAULTS), crashes)
        val screens = IphoneScreens(m, crashes.scope, {})
        val r = IphoneDeletionRows.card(IphoneForm(m, null, {}, {}), DeletionScreen(ADDRESS, null, false, false), true, false, false, null, screens.actions)
        val close = assertIs<IphoneRow.Press>(r.single { it.id == IphoneDeletionRows.CLOSE })
        assertFalse(close.enabled, "close while busy")
    }
}
