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
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CompletableDeferred
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** Settings' card Recovery: the one field with Turn off and Make a new kit, what they ask, and what they never reach. */
class IphoneRecoveryChangeTest {
    /** The engine's recovery, counting every call, able to hold, force or fail the two changes. */
    private class Counted(val fake: FakeAppApi, val inner: RecoveryApi) : RecoveryApi by inner {
        val turnOffScreens = ArrayList<RecoveryScreen>()
        val turnOffWords = ArrayList<String>()
        val standingAtTurnOff = ArrayList<Boolean>()
        val kitWords = ArrayList<String>()
        var cancels = 0
        var forbidden = 0
        var gate: CompletableDeferred<Unit>? = null
        var answer: RecoveryChangeResult? = null
        var fault = false

        override suspend fun turnOffOperatorRecovery(screen: RecoveryScreen, password: String): RecoveryChangeResult {
            turnOffScreens += screen
            turnOffWords += password
            standingAtTurnOff += fake.snapshot.account?.recovery === screen
            gate?.await()
            if (fault) throw IllegalStateException("fault-$password")
            return answer ?: inner.turnOffOperatorRecovery(screen, password)
        }

        override suspend fun makeKit(password: String): RecoveryChangeResult {
            kitWords += password
            gate?.await()
            if (fault) throw IllegalStateException("fault-$password")
            return answer ?: inner.makeKit(password)
        }

        override suspend fun cancelRecoveryRequest(request: RecoveryRequestRow): PlainResult {
            cancels++
            return inner.cancelRecoveryRequest(request)
        }

        override fun reviewOperatorRecovery(screen: RecoveryScreen) {
            forbidden++
            inner.reviewOperatorRecovery(screen)
        }

        override suspend fun turnOnOperatorRecovery(warning: OperatorRecoveryWarning, understood: Boolean, password: String): RecoveryChangeResult {
            forbidden++
            return inner.turnOnOperatorRecovery(warning, understood, password)
        }

        override fun keepRecoveryPrivate(warning: OperatorRecoveryWarning) {
            forbidden++
            inner.keepRecoveryPrivate(warning)
        }

        fun asked(): Int = turnOffWords.size + kitWords.size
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
        fun input(): IphoneRow.Input = assertIs<IphoneRow.Input>(row(FIELD), FIELD)

        fun tap(id: String, typed: Map<String, String> = emptyMap()) {
            press(id).tap.press(typed)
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

        /** The account can be recovered by the operator too, and the card is open. */
        fun operator() {
            assertNotNull(api.fake.session).account.whoCanRecover = WhoCanRecover.ME_OR_OPERATOR
            publish()
            openCard()
            assertEquals(WhoCanRecover.ME_OR_OPERATOR, screen()?.whoCanRecover, "the bed: you or the operator")
        }

        fun onlyYou() {
            assertNotNull(api.fake.session).account.whoCanRecover = WhoCanRecover.ONLY_ME
            publish()
            assertEquals(WhoCanRecover.ONLY_ME, screen()?.whoCanRecover, "the bed: only you")
        }

        fun warning() {
            val server = assertNotNull(api.fake.sessionServer)
            server.kind = ServerKind.PRIVATE_SERVER
            server.recoveryKey = true
            publish()
            api.fake.recovery.reviewOperatorRecovery(assertNotNull(screen()))
            seen()
            assertNotNull(screen()?.warning, "the bed: a warning")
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

        fun publish() {
            api.fake.publish()
            seen()
        }

        fun screen(): RecoveryScreen? = api.snapshot.account?.recovery

        fun turnOffDirect(word: String) {
            screens.actions.turnOffOperatorRecovery(word) {}
            seen()
        }

        /** Every text drawn now, ids included. */
        fun texts(): List<String> = all().flatMap { r -> listOfNotNull(r.id, textOf(r)?.shown()) }
    }

    private companion object {
        const val ROOT = "vault.settings.recovery."
        const val SETTINGS = "vault.settings"
        const val BACK = "vault.settings.back"
        const val OPEN = "vault.settings.recovery.open"
        const val SAID = "vault.settings.recovery.said"
        const val TITLE = "vault.settings.recovery.title"
        const val CANCEL = "vault.settings.recovery.cancel"
        const val CLOSE = "vault.settings.recovery.close"
        const val NOT_DRAWN = "vault.settings.recovery.notDrawn"
        const val NOTE = "vault.settings.recovery.turnOffNote"
        const val FIELD = "vault.settings.recovery.password"
        const val TURN_OFF = "vault.settings.recovery.turnOff"
        val GONE_IDS = listOf("makeKit", "kitVoids")
        const val SAMPLE_WORD = FakeScenes.PASSWORD
        const val WRONG_WORD = " not the word 7 "
        const val DAY_MS = 86_400_000L

        fun label(kind: ServerKind = ServerKind.PRIVATE_SERVER): InstanceLabel = InstanceLabel("Home", "https://home.example", kind, false)

        fun request(id: String): RecoveryRequestRow =
            RecoveryRequestRow(id, OperatorHelpStage.HOLDING, 1_800_000_000_000L, 1_800_000_000_000L, 1_800_000_000_000L + 7 * DAY_MS, AppPlatform.WINDOWS)

        /** The kind of a row of the card: its id with the card's root and every number dropped. */
        fun kind(id: String): String = id.removePrefix(ROOT).split('.').filter { part -> part.toLongOrNull() == null }.joinToString(".")

        fun textOf(r: IphoneRow): IphoneText? = when (r) {
            is IphoneRow.Line -> r.text
            is IphoneRow.Title -> r.text
            is IphoneRow.Press -> r.label
            is IphoneRow.Input -> r.label
            else -> null
        }

        fun typed(word: String): Map<String, String> = mapOf(FIELD to word)
    }

    private fun built(b: Bed, screen: RecoveryScreen, awaited: Boolean = false, appBusy: Boolean = false): List<IphoneRow> =
        IphoneRecoveryRows.card(IphoneForm(b.m, null, {}, {}), screen, appBusy, false, awaited, null, b.screens.actions)

    /** Attack: a row out of Android's order, the not-drawn line where Android draws what is built, Turn off for only you, or a field under a warning. */
    @Test
    fun theCardDrawsAndroidsRowsForEachOffer() {
        val b = Bed()
        val l = label()
        val req = request("r-1")
        val withField = listOf("notDrawn", "close")
        val withTurnOff = listOf("turnOffNote", "password", "turnOff", "notDrawn", "close")
        val cases = listOf(
            Triple("only you", RecoveryScreen(WhoCanRecover.ONLY_ME, null, null, emptyList()), listOf("title", "who") + withField),
            Triple("you or the operator", RecoveryScreen(WhoCanRecover.ME_OR_OPERATOR, null, null, emptyList()), listOf("title", "who") + withTurnOff),
            Triple("you or the operator, with a question", RecoveryScreen(WhoCanRecover.ME_OR_OPERATOR, RecoveryQuestion(l, false), null, emptyList()), listOf("title", "who") + withTurnOff),
            Triple("a choice", RecoveryScreen(WhoCanRecover.ONLY_ME, RecoveryQuestion(l, false), null, emptyList()), listOf("title", "who", "choice") + withField),
            Triple(
                "a choice under a takeover",
                RecoveryScreen(WhoCanRecover.ONLY_ME, RecoveryQuestion(l, true), null, emptyList()),
                listOf("title", "takeover.title", "takeover.body", "who", "choice") + withField,
            ),
            Triple("a warning", RecoveryScreen(WhoCanRecover.ONLY_ME, RecoveryQuestion(l, true), OperatorRecoveryWarning(l, true), emptyList()), listOf("title", "who", "warning.takeover", "warning.takeoverBody", "warning.title", "warning.p", "warning.tick", "warning.password", "warning.turnOn", "warning.keepPrivate", "close")),
            Triple("a warning for you or the operator", RecoveryScreen(WhoCanRecover.ME_OR_OPERATOR, RecoveryQuestion(l, false), OperatorRecoveryWarning(l, false), emptyList()), listOf("title", "who", "warning.title", "warning.p", "warning.tick", "warning.password", "warning.turnOn", "warning.keepPrivate", "close")),
            Triple("you or the operator, with a request", RecoveryScreen(WhoCanRecover.ME_OR_OPERATOR, null, null, listOf(req)), listOf("title", "who", "alert", "request", "cancel") + withTurnOff),
        )
        for ((name, screen, kinds) in cases) {
            val rows = built(b, screen)
            assertEquals(kinds, rows.map { kind(it.id) }, name)
            for (r in rows) assertTrue(r.id.startsWith(ROOT), "$name: ${r.id}")
            for (r in rows) for (gone in GONE_IDS) assertFalse(r.id.contains(gone), "$name: ${r.id}")
            assertEquals(if (screen.warning == null) 1 else 0, rows.count { it.id == NOT_DRAWN }, "$name: the not-drawn line stands once, none under a warning")
            rows.singleOrNull { it.id == NOT_DRAWN }?.let { line ->
                val notDrawn = assertIs<IphoneRow.Line>(line)
                assertEquals(IphoneLineLook.QUIET, notDrawn.look, name)
                assertEquals(IphonePlaceholder.SCREEN_NOT_DRAWN, assertIs<IphoneText.Ph>(notDrawn.text).placeholder, name)
            }
            rows.singleOrNull { it.id == NOTE }?.let { line ->
                val note = assertIs<IphoneRow.Line>(line)
                assertEquals(IphoneLineLook.QUIET, note.look, name)
                assertEquals(IphoneSentences.key(CopyKey.RECOVERY_TURN_OFF_NOTE).shown(), note.text.shown(), name)
            }
            val offered = screen.warning == null && screen.whoCanRecover == WhoCanRecover.ME_OR_OPERATOR
            assertEquals(offered, rows.any { it.id == FIELD }, "$name: the field stands only with Turn off")
            assertEquals(offered, rows.any { it.id == TURN_OFF }, name)
            if (!offered) continue
            val field = assertIs<IphoneRow.Input>(rows.single { it.id == FIELD }, name)
            assertEquals(IphoneInputKind.PASSWORD, field.kind, name)
            assertFalse(field.echo, "$name: never echoed")
            assertEquals(IphonePlaceholder.PASSWORD_FIELD, assertIs<IphoneText.Ph>(field.label).placeholder, name)
            assertNull(field.returnKey, "$name: no return key")
            val off = assertIs<IphoneRow.Press>(rows.single { it.id == TURN_OFF }, name)
            assertEquals(IphonePressStyle.SECOND, off.style, name)
            assertEquals(IphonePlaceholder.TURN_OFF, assertIs<IphoneText.Ph>(off.label).placeholder, name)
            assertEquals(listOf(FIELD), off.sends, name)
            assertTrue(off.enabled, name)
            for (flag in listOf(true to false, false to true)) {
                val drawn = built(b, screen, awaited = flag.first, appBusy = flag.second)
                assertFalse(assertIs<IphoneRow.Press>(drawn.single { it.id == TURN_OFF }).enabled, "$name: off while awaited or busy")
            }
        }
        assertEquals(0, b.asks.asked() + b.asks.forbidden)
        b.crashes.none()
    }

    /** Attack: Turn off sending another screen, a changed word, asking twice, or a field that keeps the word after any end. */
    @Test
    fun turnOffAsksOnceWithTheStandingScreenAndTheWordAsTyped() {
        val roads = listOf<Pair<String, (Bed) -> Unit>>(
            "done" to { _ -> },
            "a wrong word" to { x -> x.asks.answer = RecoveryChangeResult.WRONG_PASSWORD },
            "a fault" to { x -> x.asks.fault = true },
            "a stale answer" to { x -> x.asks.answer = RecoveryChangeResult.STALE },
        )
        for ((road, setUp) in roads) {
            val x = Bed()
            x.operator()
            setUp(x)
            val standing = assertNotNull(x.screen())
            val word = if (road == "done") SAMPLE_WORD else WRONG_WORD
            val before = x.input().reset
            x.tap(TURN_OFF, typed(word))
            assertEquals(listOf(word), x.asks.turnOffWords, "$road: once, as typed")
            assertSame(standing, x.asks.turnOffScreens.single(), "$road: the standing screen")
            assertEquals(listOf(true), x.asks.standingAtTurnOff, road)
            assertEquals(0, x.asks.kitWords.size, road)
            assertFalse(x.m.recoveryAwaited, "$road: answered")
            if (road == "done") {
                assertEquals(WhoCanRecover.ONLY_ME, x.screen()?.whoCanRecover, "the bed: turned off")
                assertFalse(TURN_OFF in x.card(), "only you: no Turn off")
                assertFalse(FIELD in x.card(), "only you: no field")
            } else {
                assertTrue(x.input().reset > before, "$road: the field is emptied")
            }
            for (t in x.texts()) assertFalse(t.contains(word), "$road: the word in $t")
            x.crashes.none()
        }
    }

    /** Attack: a typed word and a return in the field, or any press of the card, that reaches the engine's new kit. */
    @Test
    fun theFieldHasNoReturnKeyAndNothingFromTheCardMakesAKit() {
        val flavours = listOf<Pair<String, (Bed) -> Unit>>(
            "only you" to { x -> x.openCard() },
            "you or the operator" to { x -> x.operator() },
            "a choice" to { x ->
                val server = assertNotNull(x.api.fake.sessionServer)
                server.kind = ServerKind.PRIVATE_SERVER
                server.recoveryKey = true
                x.publish()
                x.openCard()
            },
            "a warning" to { x ->
                x.openCard()
                x.warning()
            },
        )
        for ((name, setUp) in flavours) {
            val x = Bed()
            setUp(x)
            for (id in x.card()) for (gone in GONE_IDS) assertFalse(id.contains(gone), "$name: $id")
            val inputs = x.all().filterIsInstance<IphoneRow.Input>().filter { it.id == FIELD }
            for (input in inputs.take(2)) assertNull(input.returnKey, "$name: no return key")
            x.asks.answer = RecoveryChangeResult.WRONG_PASSWORD
            for (p in x.all().filterIsInstance<IphoneRow.Press>().filter { it.id.startsWith(ROOT) && it.id != CLOSE }.take(10)) {
                p.tap.press(typed(WRONG_WORD))
                x.seen()
            }
            x.turnOffDirect(WRONG_WORD)
            assertEquals(0, x.asks.kitWords.size, "$name: no kit asked")
            assertNull(x.api.snapshot.account?.kit, "$name: no kit made")
            x.crashes.none()
        }
    }

    /** Attack: an empty word that asks, a second ask while one is awaited, or a mark that outlives an answer, a fault or a lock. */
    @Test
    fun anEmptyWordOrAnAwaitedAskAsksNothing() {
        val b = Bed()
        b.operator()
        b.tap(TURN_OFF, typed(""))
        b.turnOffDirect("")
        assertEquals(0, b.asks.asked(), "an empty word")
        b.crashes.none()

        for (first in listOf(TURN_OFF)) {
            val x = Bed()
            x.api.fake.script.someoneAsksOperator(AppPlatform.ANDROID)
            x.seen()
            x.operator()
            val cancel = assertNotNull(x.card().firstOrNull { kind(it) == "cancel" && it.startsWith(CANCEL) }, "the bed: a request")
            val keptOff = x.press(TURN_OFF)
            val gate = CompletableDeferred<Unit>()
            x.asks.gate = gate
            x.asks.answer = RecoveryChangeResult.WRONG_PASSWORD
            x.tap(first, typed(WRONG_WORD))
            assertEquals(1, x.asks.asked(), first)
            assertTrue(x.m.recoveryAwaited, "$first: awaited")
            assertFalse(x.press(TURN_OFF).enabled, "$first: drawn off")
            x.tap(TURN_OFF, typed(WRONG_WORD))
            keptOff.tap.press(typed(WRONG_WORD))
            x.tap(cancel)
            x.turnOffDirect(WRONG_WORD)
            x.screens.actions.cancelRecoveryRequest(1L) {}
            x.seen()
            assertEquals(1, x.asks.asked(), "$first: nothing more while awaited")
            assertEquals(0, x.asks.cancels, "$first: no cancel while awaited")
            gate.complete(Unit)
            x.seen()
            assertFalse(x.m.recoveryAwaited, "$first: answered")
            x.asks.gate = null

            // After an answer.
            x.tap(first, typed(WRONG_WORD))
            assertEquals(2, x.asks.asked(), "$first: again after an answer")

            // After a fault.
            x.asks.fault = true
            x.tap(first, typed(WRONG_WORD))
            x.asks.fault = false
            assertFalse(x.m.recoveryAwaited, "$first: a fault")
            x.tap(first, typed(WRONG_WORD))
            assertEquals(4, x.asks.asked(), "$first: again after a fault")

            // After a lock while awaited.
            val held = CompletableDeferred<Unit>()
            x.asks.gate = held
            x.tap(first, typed(WRONG_WORD))
            assertTrue(x.m.recoveryAwaited, "$first: awaited again")
            x.lock()
            assertFalse(x.m.recoveryAwaited, "$first: a lock lets the mark go")
            keptOff.tap.press(typed(WRONG_WORD))
            x.turnOffDirect(WRONG_WORD)
            assertEquals(5, x.asks.asked(), "$first: nothing while locked")
            held.complete(Unit)
            x.asks.gate = null
            x.seen()
            x.unlock()
            x.openCard()
            x.tap(first, typed(WRONG_WORD))
            assertEquals(6, x.asks.asked(), "$first: again after a lock")
            x.crashes.none()
        }
    }

    /** Attack: a direct call that asks where the press is not offered, or a kept Turn off that asks after the screen says only you. */
    @Test
    fun aDirectCallAsksNothingWhereThePressIsNotOffered() {
        val roads = listOf<Pair<String, (Bed) -> Unit>>(
            "the card closed" to { x ->
                x.tap(CLOSE)
                assertNull(x.screen(), "the bed: closed")
            },
            "not offered" to { x ->
                x.fakeContent().stopAtJump()
                x.seen()
                assertEquals(emptyList(), x.card(), "the bed: not offered")
            },
            "Settings not drawn" to { x ->
                x.back()
                assertFalse(x.m.settingsOnShow(), "the bed: Settings left")
            },
            "an engine screen over the vault's pages" to { x -> x.over() },
            "a page over Settings" to { x ->
                x.screens.actions.openExport(ExportKind.CSV) {}
                x.seen()
                assertNotNull(x.fakeContent().state.exporting, "the bed: an export over the page")
            },
            "the engine busy" to { x ->
                x.api.busy = true
                x.seen()
            },
            "a warning" to { x ->
                x.onlyYou()
                x.warning()
            },
            "only you" to { x -> x.onlyYou() },
        )
        for ((road, change) in roads) {
            val x = Bed()
            x.operator()
            change(x)
            x.turnOffDirect(SAMPLE_WORD)
            assertEquals(0, x.asks.asked(), road)
            x.crashes.none()
        }

        // A Turn off kept from a drawing, tapped after the screen says only you; and the same press drawn now asks.
        val k = Bed()
        k.operator()
        val kept = k.press(TURN_OFF)
        k.onlyYou()
        assertFalse(TURN_OFF in k.card(), "only you: no Turn off drawn")
        kept.tap.press(typed(SAMPLE_WORD))
        k.seen()
        assertEquals(0, k.asks.asked(), "a kept Turn off")
        k.operator()
        k.asks.answer = RecoveryChangeResult.WRONG_PASSWORD
        k.turnOffDirect(WRONG_WORD)
        assertEquals(1, k.asks.asked(), "the bed: a direct call asks where the press is offered")
        k.crashes.none()
    }

    /** Attack: a result said by its words, outside the card, or the typed word in a said line or a fault's text. */
    @Test
    fun eachResultIsSaidInTheCardByItsKey() {
        for (press in listOf(TURN_OFF)) {
            val b = Bed()
            b.operator()
            for (r in RecoveryChangeResult.entries.filter { !it.done }) {
                b.asks.answer = r
                b.tap(press, typed(WRONG_WORD))
                val said = assertNotNull(b.m.saidIn(b.api.snapshot, SaidSection.RECOVERY), "$press $r: said in the card")
                assertEquals(r, said.result, "$press $r")
                val line = assertIs<IphoneRow.Line>(b.row(SAID), "$press $r")
                assertEquals(assertNotNull(IphoneSentences.said(said)).shown(), line.text.shown(), "$press $r")
                for (t in b.texts()) assertFalse(t.contains(WRONG_WORD), "$press $r: the word in $t")
            }
            b.asks.answer = null
            b.asks.fault = true
            b.tap(press, typed(WRONG_WORD))
            b.asks.fault = false
            assertNotNull(b.m.saidIn(b.api.snapshot, SaidSection.RECOVERY), "$press: a fault said in the card")
            for (t in b.texts()) assertFalse(t.contains(WRONG_WORD), "$press: the word in a fault's text $t")
            for (id in b.ids()) assertFalse(id.contains(WRONG_WORD.trim()), "$press: the word in $id")
            b.crashes.none()
        }
    }

    /** Attack: a road to another change of the recovery, a new id outside the card or twice, or a new call with no fault row. */
    @Test
    fun noRoadReachesAnotherChangeAndEveryIdIsTheCardsOnce() {
        val flavours = listOf<Pair<String, (Bed) -> Unit>>(
            "only you" to { x -> x.openCard() },
            "you or the operator" to { x -> x.operator() },
            "a question" to { x ->
                val server = assertNotNull(x.api.fake.sessionServer)
                server.kind = ServerKind.PRIVATE_SERVER
                server.recoveryKey = true
                x.publish()
                x.openCard()
                assertNotNull(x.screen()?.question, "the bed: a question")
            },
            "a warning" to { x ->
                x.openCard()
                x.warning()
            },
        )
        for ((name, setUp) in flavours) {
            val x = Bed()
            setUp(x)
            x.asks.answer = RecoveryChangeResult.WRONG_PASSWORD
            val presses = x.all().filterIsInstance<IphoneRow.Press>().filter { it.id.startsWith(ROOT) && it.id != CLOSE && !it.id.startsWith(ROOT + "choice") && !it.id.startsWith(ROOT + "warning.") }
            for (p in presses) {
                p.tap.press(typed(WRONG_WORD))
                x.seen()
            }
            x.turnOffDirect(WRONG_WORD)
            assertEquals(0, x.asks.forbidden, name)
            assertEquals(0, x.asks.kitWords.size, name)
            x.crashes.none()
        }

        val b = Bed()
        b.open()
        repeat(50) { b.api.fake.script.someoneAsksOperator(AppPlatform.ANDROID) }
        b.seen()
        b.operator()
        val page = b.ids()
        assertEquals(page.size, page.toSet().size, "distinct with fifty requests")
        for (id in listOf(NOTE, FIELD, TURN_OFF, NOT_DRAWN)) assertEquals(1, page.count { it == id }, id)
        for (id in page) for (gone in GONE_IDS) assertFalse(id.contains(gone), id)
        for (id in b.card()) assertTrue(id.startsWith(ROOT), id)
        val table = faultRows.map { it.name }.toSet()
        for (call in listOf("actions.turnOffOperatorRecovery")) assertTrue(call in table, call)
        assertFalse("actions.makeRecoveryKit" in table, "no row for a call that is gone")
        b.crashes.none()
    }
}
