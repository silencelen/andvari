package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.InstanceLabel
import io.silencelen.andvari.core.app.OperatorHelpStage
import io.silencelen.andvari.core.app.OperatorRecoveryWarning
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.RecoveryApi
import io.silencelen.andvari.core.app.RecoveryChangeResult
import io.silencelen.andvari.core.app.RecoveryQuestion
import io.silencelen.andvari.core.app.RecoveryRequestRow
import io.silencelen.andvari.core.app.RecoveryScreen
import io.silencelen.andvari.core.app.ServerKind
import io.silencelen.andvari.core.app.WhoCanRecover
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeHelpRequest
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

/** Settings' card Recovery in its first form: where it stands, what it draws, what its presses ask, and what they never reach. */
class IphoneRecoveryCardTest {
    /** The engine's recovery, counting every call, able to hold an open or a cancel. */
    private class Counted(val fake: FakeAppApi, val inner: RecoveryApi) : RecoveryApi by inner {
        var opens = 0
        var closes = 0
        var changes = 0
        val cancels = ArrayList<RecoveryRequestRow>()
        val standingAtCancel = ArrayList<Boolean>()
        var openAnswer: PlainResult? = null
        var gate: CompletableDeferred<Unit>? = null

        override suspend fun openRecovery(): PlainResult {
            opens++
            gate?.await()
            return openAnswer ?: inner.openRecovery()
        }

        override fun closeRecovery() {
            closes++
            inner.closeRecovery()
        }

        override suspend fun cancelRecoveryRequest(request: RecoveryRequestRow): PlainResult {
            cancels += request
            standingAtCancel += fake.snapshot.account?.recovery?.requests?.any { it === request } == true
            gate?.await()
            return inner.cancelRecoveryRequest(request)
        }

        override fun reviewOperatorRecovery(screen: RecoveryScreen) {
            changes++
            inner.reviewOperatorRecovery(screen)
        }

        override suspend fun turnOnOperatorRecovery(warning: OperatorRecoveryWarning, understood: Boolean, password: String): RecoveryChangeResult {
            changes++
            return inner.turnOnOperatorRecovery(warning, understood, password)
        }

        override fun keepRecoveryPrivate(warning: OperatorRecoveryWarning) {
            changes++
            inner.keepRecoveryPrivate(warning)
        }

        override suspend fun turnOffOperatorRecovery(screen: RecoveryScreen, password: String): RecoveryChangeResult {
            changes++
            return inner.turnOffOperatorRecovery(screen, password)
        }

        override suspend fun makeKit(password: String): RecoveryChangeResult {
            changes++
            return inner.makeKit(password)
        }
    }

    /** The fake, whose snapshot can say busy. */
    private class Api(val fake: FakeAppApi) : AppApi by fake {
        var busy = false
        val counted = Counted(fake, fake.recovery)

        override val recovery: RecoveryApi get() = counted

        override val snapshot: AppSnapshot
            get() {
                val s = fake.snapshot
                return if (busy) AppSnapshot(s.phase, s.entry, s.locked, s.account, s.instance, s.oldData, true) else s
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
        fun row(id: String): IphoneRow = all().single { it.id == id }
        fun press(id: String): IphoneRow.Press = assertIs<IphoneRow.Press>(row(id), id)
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
            if (!m.settingsOnShow()) open()
            if (OPEN in card()) tap(OPEN)
            assertTrue(TITLE in card(), "the bed: the card is open: ${card()}")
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

        fun over() {
            m.run({ contacts.openContacts() })
            seen()
            assertNotNull(api.snapshot.account?.contacts, "the bed: contacts over Settings")
        }

        fun gone() {
            api.contacts.closeContacts()
            seen()
        }

        fun fakeContent(): FakeVaultContent = assertNotNull(api.fake.fakeContent, "the bed: the vault is open")

        fun asked(platform: AppPlatform = AppPlatform.ANDROID): FakeHelpRequest {
            val r = assertNotNull(api.fake.script.someoneAsksOperator(platform), "the bed: a request")
            seen()
            return r
        }

        fun listed(): MutableList<FakeHelpRequest> = assertNotNull(api.fake.session, "the bed: a session").account.helpRequests

        fun publish() {
            api.fake.publish()
            seen()
        }

        fun standing(r: FakeHelpRequest): RecoveryRequestRow? = api.snapshot.account?.recovery?.requests?.singleOrNull { it.requestId == r.requestId }

        fun cancelOf(r: FakeHelpRequest): String = "$CANCEL.${screens.actions.recoveryRequestNumber(assertNotNull(standing(r), "the bed: listed"))}"

        fun screen(): RecoveryScreen? = api.snapshot.account?.recovery
    }

    private companion object {
        const val ROOT = "vault.settings.recovery."
        const val SETTINGS = "vault.settings"
        const val BACK = "vault.settings.back"
        const val PASS_CHANGE_OPEN = "vault.settings.passChange.open"
        const val DELETION_OPEN = "vault.settings.deletion.open"
        const val OPEN = "vault.settings.recovery.open"
        const val SAID = "vault.settings.recovery.said"
        const val TITLE = "vault.settings.recovery.title"
        const val CANCEL = "vault.settings.recovery.cancel"
        const val NOT_DRAWN = "vault.settings.recovery.notDrawn"
        const val DAY_MS = 86_400_000L

        fun label(kind: ServerKind = ServerKind.PRIVATE_SERVER): InstanceLabel = InstanceLabel("Home", "https://home.example", kind, false)

        fun request(id: String, stage: OperatorHelpStage, flags: Boolean): RecoveryRequestRow =
            RecoveryRequestRow(id, stage, 1_800_000_000_000L, 1_800_000_000_000L, 1_800_000_000_000L + 7 * DAY_MS, AppPlatform.WINDOWS, flags, flags, flags)

        /** The kind of a row of the card: its id with the card's root and every number dropped. */
        fun kind(id: String): String = id.removePrefix(ROOT).split('.').filter { part -> part.toLongOrNull() == null }.joinToString(".")

        fun textOf(r: IphoneRow): IphoneText? = when (r) {
            is IphoneRow.Line -> r.text
            is IphoneRow.Title -> r.text
            is IphoneRow.Press -> r.label
            else -> null
        }
    }

    private fun built(b: Bed, screen: RecoveryScreen): List<IphoneRow> =
        IphoneRecoveryRows.card(IphoneForm(b.m, null, {}, {}), screen, false, false, false, null, b.screens.actions)

    private fun shown(r: IphoneRow): String = assertNotNull(textOf(r), r.id).shown()

    /** Attack: the card in another place or offered where the two-step card is not, an open asked twice, or an ask where the card does not offer it. */
    @Test
    fun theClosedCardStandsInPlaceAndItsPressAsksTheOpenOnce() {
        val b = Bed()
        b.open()
        val ids = b.ids()
        assertEquals(listOf(OPEN), b.card(), "closed: the press alone")
        assertEquals(ids.indexOf(PASS_CHANGE_OPEN) + 1, ids.indexOf(OPEN), "directly after the change of the master password: $ids")
        assertEquals(ids.indexOf(OPEN) + 1, ids.indexOf(IphoneVaultRows.SETTINGS_PRIVACY), "directly before the privacy press: $ids")
        assertEquals(ids.indexOf(IphoneVaultRows.SETTINGS_PRIVACY) + 1, ids.indexOf(DELETION_OPEN), "the privacy press directly before the deletion card: $ids")
        val closed = b.press(OPEN)
        assertEquals(IphonePressStyle.QUIET, closed.style)
        assertEquals(IphonePlaceholder.RECOVERY_SETTINGS, assertIs<IphoneText.Ph>(closed.label).placeholder)
        assertTrue(closed.enabled)

        val gate = CompletableDeferred<Unit>()
        b.asks.gate = gate
        val held = b.press(OPEN)
        held.tap.press(emptyMap())
        b.seen()
        assertEquals(1, b.asks.opens)
        assertTrue(b.m.recoveryAwaited, "awaited")
        assertFalse(b.press(OPEN).enabled, "drawn off while awaited")
        b.press(OPEN).tap.press(emptyMap())
        held.tap.press(emptyMap())
        b.screens.actions.openRecovery {}
        b.seen()
        assertEquals(1, b.asks.opens, "nothing more while awaited")
        gate.complete(Unit)
        b.seen()
        assertFalse(b.m.recoveryAwaited, "answered")
        assertTrue(TITLE in b.card(), "open")
        b.screens.actions.openRecovery {}
        b.seen()
        assertEquals(1, b.asks.opens, "a screen standing already")

        // A direct call where the card does not offer the press.
        val c = Bed()
        c.screens.actions.openRecovery {}
        c.seen()
        assertEquals(0, c.asks.opens, "Settings not drawn")
        c.open()
        c.api.busy = true
        c.seen()
        c.screens.actions.openRecovery {}
        c.api.busy = false
        c.seen()
        assertEquals(0, c.asks.opens, "the engine busy")
        c.over()
        c.screens.actions.openRecovery {}
        c.seen()
        assertEquals(0, c.asks.opens, "an engine screen over Settings")
        c.gone()
        c.screens.actions.openExport(ExportKind.CSV) {}
        c.seen()
        assertNotNull(c.fakeContent().state.exporting, "the bed: an export over the page")
        c.screens.actions.openRecovery {}
        c.seen()
        assertEquals(0, c.asks.opens, "a page over Settings")

        // An answer that is not done is said in the card.
        val d = Bed()
        d.open()
        d.asks.openAnswer = PlainResult.UNREACHABLE
        d.tap(OPEN)
        assertEquals(1, d.asks.opens)
        assertEquals(listOf(OPEN, SAID), d.card(), "closed, with the answer under the press")
        assertEquals(SaidSection.RECOVERY, d.m.saidIn(d.api.snapshot, SaidSection.RECOVERY)?.section)
        assertEquals(IphoneLineLook.ERROR, assertIs<IphoneRow.Line>(d.row(SAID)).look)

        // A copy stopped at a jump of the server's counter: the two-step card's condition.
        val e = Bed()
        e.fakeContent().stopAtJump()
        e.seen()
        e.open()
        assertEquals(emptyList(), e.card(), "not offered on a stopped copy")
        e.screens.actions.openRecovery {}
        e.seen()
        assertEquals(0, e.asks.opens, "a direct open on a stopped copy")
        for (x in listOf(b, c, d, e)) {
            assertEquals(0, x.asks.changes)
            x.crashes.none()
        }
    }

    /** Attack: the recovery screen hiding Settings behind the list of screens not drawn, or another engine screen no longer hiding it. */
    @Test
    fun theDispatcherDrawsSettingsWithTheOpenCardWhileTheScreenStands() {
        val b = Bed()
        b.openCard()
        val snap = b.api.snapshot
        assertNotNull(snap.account?.recovery, "the bed: the screen stands")
        assertTrue(IphoneVaultRows.shows(b.m.placeOf(snap), snap))
        val drawn = b.ids(IphoneScreenRows.of(b.screens.form, b.m, b.m.placeOf(snap), snap, b.screens.actions) { snap })
        assertTrue(TITLE in drawn && IphoneRecoveryRows.BACK in drawn, "the open card: $drawn")
        assertFalse(DELETION_OPEN in drawn, "the rest of Settings not drawn on the card's page: $drawn")

        b.over()
        val over = b.api.snapshot
        assertFalse(IphoneVaultRows.shows(b.m.placeOf(over), over), "contacts over it still hide the list")
        b.gone()
        b.back(IphoneRecoveryRows.BACK)
        b.over()
        val alone = b.api.snapshot
        assertFalse(IphoneVaultRows.shows(b.m.placeOf(alone), alone), "contacts alone still hide the list")
        b.crashes.none()
    }

    /** Attack: rows out of Android's order, a line in the wrong look, takeover lines under a warning, an alert with no request, or any field, tick or other press. */
    @Test
    fun theOpenCardDrawsAndroidsRowsInOrder() {
        val b = Bed()
        val l = label()
        val holding = request("r-1", OperatorHelpStage.HOLDING, true)
        val awaiting = request("r-2", OperatorHelpStage.AWAITING_OPERATOR, false)
        val cases = listOf(
            RecoveryScreen(WhoCanRecover.ONLY_ME, null, null, emptyList()) to listOf("back", "title", "who", "password", "kitVoids", "makeKit"),
            RecoveryScreen(WhoCanRecover.ME_OR_OPERATOR, RecoveryQuestion(l, false), null, emptyList()) to listOf("back", "title", "who", "turnOffNote", "password", "turnOff", "kitVoids", "makeKit"),
            RecoveryScreen(WhoCanRecover.ME_OR_OPERATOR, null, null, emptyList()) to listOf("back", "title", "who", "turnOffNote", "password", "turnOff", "kitVoids", "makeKit"),
            RecoveryScreen(WhoCanRecover.ONLY_ME, RecoveryQuestion(l, true), null, emptyList()) to listOf("back", "title", "takeover.title", "takeover.body", "who", "choice", "password", "kitVoids", "makeKit"),
            RecoveryScreen(WhoCanRecover.ONLY_ME, RecoveryQuestion(l, true), OperatorRecoveryWarning(l, true), emptyList()) to listOf("back", "title", "who", "warning.takeover", "warning.takeoverBody", "warning.title", "warning.p", "warning.tick", "warning.password", "warning.turnOn", "warning.keepPrivate"),
            RecoveryScreen(WhoCanRecover.ONLY_ME, null, null, listOf(holding, awaiting)) to
                listOf("back", "title", "who", "alert", "request", "flag", "flag", "flag", "cancel", "request", "cancel", "password", "kitVoids", "makeKit"),
            RecoveryScreen(WhoCanRecover.ONLY_ME, null, null, emptyList(), unreadableRequests = 3) to listOf("back", "title", "who", "unreadable", "password", "kitVoids", "makeKit"),
            RecoveryScreen(WhoCanRecover.ONLY_ME, null, null, emptyList(), requestsNotRead = true) to listOf("back", "title", "who", "notRead", "password", "kitVoids", "makeKit"),
            RecoveryScreen(WhoCanRecover.ONLY_ME, null, null, listOf(awaiting), unreadableRequests = 2, requestsNotRead = true) to
                listOf("back", "title", "who", "alert", "request", "cancel", "unreadable", "notRead", "password", "kitVoids", "makeKit"),
        )
        for ((n, case) in cases.withIndex()) {
            val (screen, kinds) = case
            val rows = built(b, screen)
            assertEquals(kinds, rows.map { kind(it.id) }, "case $n")
            for (r in rows) {
                assertTrue(r.id.startsWith(ROOT), r.id)
                assertTrue(r is IphoneRow.Line || r is IphoneRow.Title || r is IphoneRow.Press || r is IphoneRow.Back || kind(r.id) in setOf("password", "warning.password", "warning.tick"), "case $n: ${r.id} is no other field or tick")
                if (r is IphoneRow.Press) assertTrue(kind(r.id) in setOf("cancel", "turnOff", "makeKit", "choice", "warning.turnOn", "warning.keepPrivate"), "case $n: ${r.id}")
            }
            assertEquals(IphonePlaceholder.RECOVERY_SETTINGS, assertIs<IphoneText.Ph>(textOf(rows[1])).placeholder)
            assertFalse(assertIs<IphoneRow.Title>(rows[1]).small, "case $n: the page's title")
            rows.singleOrNull { it.id == NOT_DRAWN }?.let { line ->
                val notDrawn = assertIs<IphoneRow.Line>(line)
                assertEquals(IphoneLineLook.QUIET, notDrawn.look)
                assertEquals(IphonePlaceholder.SCREEN_NOT_DRAWN, assertIs<IphoneText.Ph>(notDrawn.text).placeholder)
            }
            assertEquals(IphonePlaceholder.ITEM_BACK, assertIs<IphoneText.Ph>(assertIs<IphoneRow.Back>(rows.first()).label).placeholder, "case $n: the page's Back")
            for (r in rows.filter { kind(it.id) in setOf("takeover.title", "takeover.body", "alert", "flag", "unreadable", "notRead") }) {
                assertEquals(IphoneLineLook.ERROR, assertIs<IphoneRow.Line>(r).look, "case $n: ${r.id}")
            }
        }

        // Who can recover, in the engine's words or the entry where the engine has none.
        val who = { screen: RecoveryScreen -> built(b, screen).single { kind(it.id) == "who" } }
        assertEquals(IphoneSentences.key(CopyKey.RECOVERY_ONLY_ME).shown(), shown(who(cases[0].first)))
        val question = RecoveryQuestion(l, false)
        assertEquals(IphoneSentences.line(question.meOrOperator).shown(), shown(who(RecoveryScreen(WhoCanRecover.ME_OR_OPERATOR, question, null, emptyList()))))
        assertEquals(IphonePlaceholder.RECOVERY_ME_OR_OPERATOR, assertIs<IphoneText.Ph>(textOf(who(cases[2].first))).placeholder)

        // The takeover lines.
        val takeover = RecoveryQuestion(l, true)
        val tRows = built(b, RecoveryScreen(WhoCanRecover.ONLY_ME, takeover, null, emptyList())).filter { kind(it.id).startsWith("takeover") }
        assertEquals(listOf(IphoneSentences.line(assertNotNull(takeover.takeoverTitle)).shown(), IphoneSentences.key(CopyKey.RECOVERY_KEY_CHANGED_BODY).shown()), tRows.map { shown(it) })

        // The requests: the alert, each line with its stage, times and platform, its flags in Android's order, and Cancel.
        val rows = built(b, cases[5].first)
        assertEquals(IphoneSentences.key(CopyKey.RECOVERY_REQUEST_ALERT).shown(), shown(rows.single { kind(it.id) == "alert" }))
        val lines = rows.filter { kind(it.id) == "request" }.map { assertIs<IphoneRow.Line>(it) }
        for ((r, line) in listOf(holding, awaiting).zip(lines)) {
            assertEquals(IphoneLineLook.QUIET, line.look)
            val ph = assertIs<IphoneText.Ph>(line.text)
            assertEquals(IphonePlaceholder.RECOVERY_REQUEST_ROW, ph.placeholder)
            val stage = if (r.stage == OperatorHelpStage.HOLDING) IphonePlaceholder.RECOVERY_ROW_STAGE_HOLDING else IphonePlaceholder.RECOVERY_ROW_STAGE_AWAITING_OPERATOR
            assertEquals(listOf(IphoneText.ph(stage).shown(), dayTimeSlot(r.askedAtMs), dayTimeSlot(r.holdEndsAtMs), r.reportedPlatform.wireName), ph.args)
        }
        val flags = rows.filter { kind(it.id) == "flag" }.map { shown(it) }
        assertEquals(listOf(CopyKey.RECOVERY_REQUEST_ANSWERED, CopyKey.RECOVERY_REQUEST_HOLD_CUT_SHORT, CopyKey.RECOVERY_REQUEST_CANCEL_NOT_TAKEN).map { IphoneSentences.key(it).shown() }, flags)
        val cancels = rows.filter { kind(it.id) == "cancel" }.map { assertIs<IphoneRow.Press>(it) }
        for (c in cancels) {
            assertEquals(IphonePressStyle.QUIET, c.style)
            assertEquals(IphoneSentences.key(CopyKey.CANCEL).shown(), c.label.shown())
        }
        val under = built(b, cases[8].first).filter { kind(it.id) in setOf("unreadable", "notRead") }.map { shown(it) }
        val both = cases[8].first
        assertEquals(listOf(IphoneSentences.line(assertNotNull(both.unreadableLine)).shown(), IphoneSentences.key(assertNotNull(both.notReadLine)).shown()), under)
        assertEquals(0, b.asks.changes + b.asks.cancels.size + b.asks.closes)
        b.crashes.none()
    }

    /** Attack: a wait's end written as a day only, so two waits ending hours apart on one day read alike. */
    @Test
    fun requestsWhoseWaitsEndHoursApartOnOneDayAreDrawnWithDifferentLines() {
        val b = Bed()
        val base = 1_800_000_000_000L
        for (offset in listOf(0L, DAY_MS)) {
            val early = RecoveryRequestRow("r-1", OperatorHelpStage.HOLDING, base, base, base + offset, AppPlatform.WINDOWS)
            val late = RecoveryRequestRow("r-2", OperatorHelpStage.HOLDING, base, base, base + offset + 3 * 3_600_000L, AppPlatform.WINDOWS)
            val rows = built(b, RecoveryScreen(WhoCanRecover.ONLY_ME, null, null, listOf(early, late)))
            val lines = rows.filter { kind(it.id) == "request" }.map { shown(it) }
            assertEquals(2, lines.size, "offset $offset")
            assertNotEquals(lines[0], lines[1], "offset $offset")
        }
        b.crashes.none()
    }

    /** Attack: a flag drawn for another flag's request, none for a lone flag, or flags out of Android's order. */
    @Test
    fun eachFlagAloneDrawsOnlyItsOwnLineAndAllThreeDrawInAndroidsOrder() {
        val b = Bed()
        val base = 1_800_000_000_000L
        val singles = listOf(
            RecoveryRequestRow("r-1", OperatorHelpStage.AWAITING_OPERATOR, base, base, base + 7 * DAY_MS, AppPlatform.WINDOWS, answered = true) to CopyKey.RECOVERY_REQUEST_ANSWERED,
            RecoveryRequestRow("r-2", OperatorHelpStage.HOLDING, base, base, base + 7 * DAY_MS, AppPlatform.WINDOWS, holdCutShort = true) to CopyKey.RECOVERY_REQUEST_HOLD_CUT_SHORT,
            RecoveryRequestRow("r-3", OperatorHelpStage.HOLDING, base, base, base + 7 * DAY_MS, AppPlatform.WINDOWS, cancelNotTaken = true) to CopyKey.RECOVERY_REQUEST_CANCEL_NOT_TAKEN,
        )
        for ((r, key) in singles) {
            val flags = built(b, RecoveryScreen(WhoCanRecover.ONLY_ME, null, null, listOf(r))).filter { kind(it.id) == "flag" }
            assertEquals(listOf(IphoneSentences.key(key).shown()), flags.map { shown(it) }, r.requestId)
        }
        val all = RecoveryRequestRow("r-4", OperatorHelpStage.AWAITING_OPERATOR, base, base, base + 7 * DAY_MS, AppPlatform.WINDOWS, answered = true, holdCutShort = true, cancelNotTaken = true)
        val flags = built(b, RecoveryScreen(WhoCanRecover.ONLY_ME, null, null, listOf(all))).filter { kind(it.id) == "flag" }
        val order = listOf(CopyKey.RECOVERY_REQUEST_ANSWERED, CopyKey.RECOVERY_REQUEST_HOLD_CUT_SHORT, CopyKey.RECOVERY_REQUEST_CANCEL_NOT_TAKEN)
        assertEquals(order.map { IphoneSentences.key(it).shown() }, flags.map { shown(it) })
        b.crashes.none()
    }

    /** Attack: a cancel of another request than the press was drawn for, a second ask while one is awaited, or a number that reaches a request it was never given to. */
    @Test
    fun cancelAsksOnceForTheStandingRequestItWasDrawnFor() {
        val b = Bed()
        val first = b.asked()
        val second = b.asked(AppPlatform.IOS)
        b.openCard()
        val gate = CompletableDeferred<Unit>()
        b.asks.gate = gate
        val held = b.press(b.cancelOf(second))
        val other = b.cancelOf(first)
        held.tap.press(emptyMap())
        b.seen()
        assertEquals(1, b.asks.cancels.size)
        assertEquals(second.requestId, b.asks.cancels.single().requestId, "the request it was drawn for")
        assertEquals(listOf(true), b.asks.standingAtCancel, "the standing row itself")
        assertTrue(b.m.recoveryAwaited)
        b.press(other).tap.press(emptyMap())
        held.tap.press(emptyMap())
        b.screens.actions.cancelRecoveryRequest(b.screens.actions.recoveryRequestNumber(assertNotNull(b.standing(first)))) {}
        b.screens.actions.closeRecovery()
        b.backRow(IphoneRecoveryRows.BACK).tap.press(emptyMap())
        b.seen()
        assertEquals(1, b.asks.cancels.size, "nothing more while awaited")
        assertEquals(0, b.asks.closes, "no close while awaited")
        gate.complete(Unit)
        b.seen()
        assertFalse(b.m.recoveryAwaited)
        b.crashes.none()

        // A press kept from one drawing, tapped after the list changed.
        val roads = listOf<Pair<String, (Bed, FakeHelpRequest, FakeHelpRequest) -> Unit>>(
            "another order" to { x, a, k ->
                x.listed().remove(k)
                x.listed().add(0, k)
                x.publish()
                assertEquals(k.requestId, x.screen()?.requests?.first()?.requestId, "the bed: reordered")
                assertNotNull(a)
            },
            "the request above went" to { x, a, _ ->
                x.listed().remove(a)
                x.publish()
            },
            "a new request first" to { x, _, _ ->
                val n = x.asked(AppPlatform.MACOS)
                x.listed().remove(n)
                x.listed().add(0, n)
                x.publish()
            },
        )
        for ((road, change) in roads) {
            val x = Bed()
            val a = x.asked()
            val k = x.asked(AppPlatform.IOS)
            x.openCard()
            val kept = x.press(x.cancelOf(k))
            change(x, a, k)
            kept.tap.press(emptyMap())
            x.seen()
            assertEquals(listOf(k.requestId), x.asks.cancels.map { it.requestId }, road)
            assertEquals(listOf(true), x.asks.standingAtCancel, "$road: the standing row")
            x.crashes.none()
        }

        // The request gone and back.
        val g = Bed()
        val r = g.asked()
        g.openCard()
        val kept = g.press(g.cancelOf(r))
        g.listed().remove(r)
        g.publish()
        kept.tap.press(emptyMap())
        g.seen()
        assertEquals(0, g.asks.cancels.size, "gone: nothing")
        g.listed().add(r)
        g.publish()
        kept.tap.press(emptyMap())
        g.seen()
        assertEquals(listOf(r.requestId), g.asks.cancels.map { it.requestId }, "back: the request it was drawn for")
        assertEquals(listOf(true), g.asks.standingAtCancel)

        // Numbers.
        val n = Bed()
        val one = n.asked()
        val two = n.asked()
        n.openCard()
        val numbers = listOf(one, two).map { n.screens.actions.recoveryRequestNumber(assertNotNull(n.standing(it))) }
        assertEquals(2, numbers.toSet().size, "a number each")
        val three = n.asked()
        n.listed().remove(one)
        n.publish()
        val third = n.screens.actions.recoveryRequestNumber(assertNotNull(n.standing(three)))
        assertFalse(third in numbers, "never given to a second request")
        assertEquals(numbers[1], n.screens.actions.recoveryRequestNumber(assertNotNull(n.standing(two))), "kept while it stands")
        for (never in listOf(0L, -1L, Long.MIN_VALUE, numbers[0], third + 1000)) {
            n.screens.actions.cancelRecoveryRequest(never) {}
            n.seen()
        }
        assertEquals(0, n.asks.cancels.size, "a number never given, zero, negative, or of a request gone")
        n.crashes.none()
    }

    /** Attack: any road of the card that reaches a change of the recovery, whatever the screen holds. */
    @Test
    fun noRoadOfTheCardReachesAChangeOfTheRecovery() {
        val flavours = listOf<Pair<String, (Bed) -> Unit>>(
            "only you" to { _ -> },
            "a question" to { x ->
                val server = assertNotNull(x.api.fake.sessionServer)
                server.kind = ServerKind.PRIVATE_SERVER
                server.recoveryKey = true
                x.publish()
            },
            "you or the operator" to { x ->
                assertNotNull(x.api.fake.session).account.whoCanRecover = WhoCanRecover.ME_OR_OPERATOR
                x.publish()
            },
            "a warning" to { x ->
                val server = assertNotNull(x.api.fake.sessionServer)
                server.kind = ServerKind.PRIVATE_SERVER
                server.recoveryKey = true
                x.publish()
            },
        )
        for ((name, setUp) in flavours) {
            val x = Bed()
            setUp(x)
            x.asked()
            x.openCard()
            if (name == "a warning") {
                x.api.fake.recovery.reviewOperatorRecovery(assertNotNull(x.screen()))
                x.seen()
                assertNotNull(x.screen()?.warning, "the bed: a warning")
            }
            if (name == "a question") assertNotNull(x.screen()?.question, "the bed: a question")
            val presses = x.all().filterIsInstance<IphoneRow.Press>().filter { it.id.startsWith(ROOT) && !it.id.startsWith(ROOT + "choice") && !it.id.startsWith(ROOT + "warning.") }
            val back = x.backRow(IphoneRecoveryRows.BACK)
            for (p in presses) p.tap.press(emptyMap())
            x.seen()
            x.screens.actions.openRecovery {}
            x.screens.actions.closeRecovery()
            x.seen()
            for (p in presses) p.tap.press(emptyMap())
            back.tap.press(emptyMap())
            x.seen()
            assertEquals(0, x.asks.changes, name)
            x.crashes.none()
        }
    }

    /** Attack: Close where no screen stands or Settings is not drawn, an open card after it, or a press kept across a lock that still asks. */
    @Test
    fun closeClosesTheScreenAndALockLetsTheCardGo() {
        val b = Bed()
        b.open()
        b.screens.actions.closeRecovery()
        b.seen()
        assertEquals(0, b.asks.closes, "no screen")
        b.openCard()
        b.back(IphoneRecoveryRows.BACK)
        assertEquals(1, b.asks.closes)
        assertNull(b.screen(), "closed")
        assertEquals(listOf(OPEN), b.card(), "the card closed")

        b.openCard()
        b.over()
        b.screens.actions.closeRecovery()
        b.seen()
        assertEquals(1, b.asks.closes, "an engine screen over Settings")
        b.gone()
        // The card's page draws no way out of Settings but its Back, which closes the card: the model's own call
        // leaves Settings while the card stays open.
        b.m.closeSettings()
        b.seen()
        assertFalse(b.m.settingsOnShow(), "the bed: Settings left")
        assertNotNull(b.screen(), "leaving Settings leaves the engine's screen")
        b.screens.actions.closeRecovery()
        b.seen()
        assertEquals(1, b.asks.closes, "Settings not drawn")
        b.crashes.none()

        // A lock: kept presses ask nothing, and the next opening's requests get new numbers.
        val k = Bed()
        val r = k.asked()
        k.openCard()
        val before = k.screens.actions.recoveryRequestNumber(assertNotNull(k.standing(r)))
        val keptCancel = k.press("$CANCEL.$before")
        val keptBack = k.backRow(IphoneRecoveryRows.BACK)
        k.lock()
        assertFalse(k.m.recoveryAwaited)
        keptCancel.tap.press(emptyMap())
        keptBack.tap.press(emptyMap())
        k.seen()
        k.unlock()
        k.openCard()
        keptCancel.tap.press(emptyMap())
        keptBack.tap.press(emptyMap())
        k.seen()
        assertEquals(0, k.asks.cancels.size, "a Cancel kept from before a lock")
        assertEquals(0, k.asks.closes, "a Back kept from before a lock")
        val after = k.screens.actions.recoveryRequestNumber(assertNotNull(k.standing(r)))
        assertTrue(after > before, "a new number after a lock")
        k.screens.actions.cancelRecoveryRequest(before) {}
        k.seen()
        assertEquals(0, k.asks.cancels.size, "the number from before a lock")
        k.tap("$CANCEL.$after")
        assertEquals(listOf(r.requestId), k.asks.cancels.map { it.requestId }, "the bed: the press drawn now asks")
        k.crashes.none()
    }

    /** Attack: an id outside the card, one that stands twice, a call with no row in the fault table, or Settings' other rows moved. */
    @Test
    fun everyIdIsTheCardsOnceAndEveryCallHasAFaultRow() {
        val b = Bed()
        b.open()
        repeat(50) { b.asked() }
        val closedPage = b.ids()
        b.openCard()
        val page = b.ids()
        assertEquals(page.size, page.toSet().size, "distinct with fifty requests")
        assertEquals(50, b.card().count { kind(it) == "cancel" })
        // The recovery request above the page draws only its alert's line while the open card lists its requests.
        fun others(ids: List<String>) = ids.filter { !it.startsWith(ROOT) && !it.startsWith(IphoneVaultRows.RECOVERY_PROMPT) }
        // The card's page draws none of Settings' own rows, which begin with its Done: only the rows above them stand beside the card.
        assertEquals(others(closedPage).takeWhile { it != BACK }, others(page), "the other rows: none of Settings' own")
        for (id in b.card()) assertTrue(id.startsWith(ROOT), id)
        val table = faultRows.map { it.name }.toSet()
        for (call in listOf("actions.openRecovery", "actions.closeRecovery", "actions.cancelRecoveryRequest", "actions.recoveryRequestNumber")) assertTrue(call in table, call)
        assertSame(b.screen(), b.api.snapshot.account?.recovery)
        b.crashes.none()
    }
}
