package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.OpenedInvite
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.SignOutCheck
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The plain sign-out's confirmation drawn as one question row ([IphoneAskRows.signOutAsk]), tapped as Swift taps it: a
 * list of the test's own is read around the row with a form, and kept taps are pressed as the phone would press them.
 */
class IphoneSignOutAskRowsTest {
    /** The fake, its own copy one that cannot be opened while the vault is open: one check for good, and a try that fails. */
    private class Unopenable(val ends: Ends) : AppApi by ends {
        var hold: CompletableDeferred<Unit>? = null
        var tries = 0
        val confirmedWith = ArrayList<SignOutCheck>()

        val unopenable: SignOutCheck by lazy {
            val c = assertNotNull(ends.fake.signOutCheck(), "the bed: the fake's check")
            SignOutCheck(1, false, c.origin, c.userId, unopenableCopy = true)
        }

        override fun signOutCheck(): SignOutCheck = unopenable

        override suspend fun signOutConfirmed(check: SignOutCheck): PlainResult {
            confirmedWith += check
            return ends.signOutConfirmed(check)
        }

        override suspend fun tryOpeningAgain(check: SignOutCheck): PlainResult {
            tries++
            hold?.await()
            return PlainResult.FAILED
        }

        fun release() {
            val h = hold
            hold = null
            h?.complete(Unit)
        }
    }

    /** The fake with changes waiting and no send offered (as offline): one check for good, and the confirmed ends kept. */
    private class Offline(val ends: Ends) : AppApi by ends {
        val confirmedWith = ArrayList<SignOutCheck>()

        val check: SignOutCheck by lazy {
            val c = assertNotNull(ends.fake.signOutCheck(), "the bed: the fake's check")
            SignOutCheck(3, false, c.origin, c.userId)
        }

        override fun signOutCheck(): SignOutCheck = check

        override suspend fun signOutConfirmed(check: SignOutCheck): PlainResult {
            confirmedWith += check
            return ends.signOutConfirmed(check)
        }
    }

    /**
     * One screen's list around the row, over the fake on [scene]; [wrap] puts a stand-in between the fake and the model.
     * The model's clock reads [now], which only the test moves.
     */
    private class Bed(scene: FakeScene = FakeScene.VAULTS, wrap: (Ends) -> AppApi = { it }) {
        val crashes = Crashes()
        val ends = Ends(fake(scene))
        val api: AppApi = wrap(ends)
        var now = 0L
        val m = model(api, crashes, { now })
        val actions = IphoneActions(m)
        val form = IphoneForm(m, null, {}, {})
        var enabled = true
        val label: IphoneText = IphoneText.Plain("q")
        var warning: IphoneText? = IphoneText.Plain("w")
        val seen = ArrayList<SignOutAskState>()

        init {
            crashes.scope.launch { m.signOutAskShown.collect { seen += it } }
        }

        fun read(): IphoneRowList = form.list("signOut", false, false, false) {
            listOfNotNull(IphoneAskRows.signOutAsk(form, ID, label, warning, enabled, actions))
        }

        val state: SignOutAskState get() = actions.signOutAskShown
    }

    private fun askOf(l: IphoneRowList): IphoneRow.Ask = assertIs<IphoneRow.Ask>(l.rows.single(), "one question row")

    private fun all(l: IphoneRowList): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(l.rows) { out += it } }

    private fun pressOf(l: IphoneRowList, id: String): IphoneRow.Press = assertIs<IphoneRow.Press>(all(l).single { it.id == id }, id)

    private fun has(l: IphoneRowList, id: String): Boolean = all(l).any { it.id == id }

    private fun text(r: IphoneRow): IphoneText = when (r) {
        is IphoneRow.Ask -> r.question
        is IphoneRow.Line -> r.text
        is IphoneRow.Press -> r.label
        else -> error("${r.id}: no text expected here")
    }

    /**
     * The row as the state on show draws it: drawn in place, ids under [ID], in order and none twice, and every text one
     * of the words', the check's or the caller's.
     */
    private fun assertDrawn(b: Bed, l: IphoneRowList): IphoneRow.Ask {
        val ask = askOf(l)
        assertFalse(ask.over, "drawn in place")
        val rows = all(l)
        val ids = rows.map { it.id }
        assertEquals(ids.distinct(), ids, "no id twice")
        assertTrue(ids.all { it == ID || it.startsWith("$ID.") }, "every id under the caller's: $ids")
        val s = b.state
        val words = assertNotNull(IphoneSentences.signOutAsk(s), "the bed: words on show")
        val allowed = listOfNotNull(words.title, words.confirm, words.tryAgain, b.label, b.warning, IphoneText.of(CopyKey.CANCEL)) +
            words.lines + listOfNotNull(s.check?.sendFirstLabel?.let { IphoneText.of(it) })
        val shown = allowed.map { it.shown() }
        for (r in rows) assertTrue(text(r).shown() in shown, "${r.id}: its text is the words', the check's or the caller's")
        // The body: the warning, the lines in order, the send press, the try press; then the two answers.
        val bodyIds = ask.body.map { it.id }
        val lineIds = words.lines.indices.map { "$ID.line.$it" }
        assertEquals(lineIds, bodyIds.filter { it.startsWith("$ID.line.") }, "the words' lines, in order")
        words.lines.forEachIndexed { i, line -> assertEquals(line.shown(), text(ask.body.single { it.id == "$ID.line.$i" }).shown()) }
        val order = listOf("$ID.warning") + lineIds + listOf("$ID.sendFirst", "$ID.tryAgain")
        assertEquals(order.filter { it in bodyIds }, bodyIds, "the body's order")
        assertEquals(words.confirm?.shown(), ask.yes.label.shown(), "the yes says the words' confirmation")
        assertEquals(IphonePressStyle.DANGER, ask.yes.style)
        assertEquals("$ID.cancel", ask.no.id)
        assertEquals(IphoneText.of(CopyKey.CANCEL).shown(), ask.no.label.shown())
        assertEquals(IphonePressStyle.SECOND, ask.no.style)
        assertTrue(ask.no.enabled, "the no is always enabled")
        return ask
    }

    private fun unopenableBed(): Pair<Bed, Unopenable> {
        var u: Unopenable? = null
        val b = Bed { e -> Unopenable(e).also { u = it } }
        return b to assertNotNull(u)
    }

    /** Changes waiting, no send offered and no warning from the caller: the two steps' bodies drawn alike. */
    private fun offlineBed(): Pair<Bed, Offline> {
        var o: Offline? = null
        val b = Bed { e -> Offline(e).also { o = it } }
        b.ends.fake.offlineSave("Bank")
        b.warning = null
        return b to assertNotNull(o)
    }

    /** The open ask's first yes, tapped on a list read now: the second step is shown. */
    private fun toTheSecondStep(b: Bed) {
        askOf(b.read()).yes.tap.press(emptyMap())
        assertEquals(SignOutStep.SECOND, b.state.step, "the bed: the second step")
    }

    // ---- 1 ----

    @Test
    fun theRowForEachState() {
        // Closed: no row.
        val closed = Bed()
        assertTrue(closed.read().rows.isEmpty(), "closed: no row")

        // A switch's ask: no row.
        val sw = Bed(FakeScene.OPENED_OTHER_INSTANCE)
        val opened = assertIs<OpenedInvite.OtherInstance>(sw.api.snapshot.account?.opened)
        sw.m.switchAsk(opened).open()
        assertTrue(sw.state.switching, "the bed: the switch's ask is open")
        assertTrue(sw.read().rows.isEmpty(), "a switch's ask: no row")

        // The first step, nothing waiting.
        val plain = Bed()
        plain.actions.openSignOutAsk()
        assertEquals(SignOutStep.FIRST, plain.state.step, "the bed: the first step")
        assertNull(plain.state.check?.sendFirstLabel, "the bed: nothing to send")
        val p = assertDrawn(plain, plain.read())
        assertSame(plain.label, p.question, "no title: the caller's question")
        val pw = assertIs<IphoneRow.Line>(p.body.first())
        assertEquals("$ID.warning", pw.id)
        assertSame(plain.warning, pw.text)
        assertEquals(IphoneLineLook.ERROR, pw.look)
        assertEquals("$ID.yes.first", p.yes.id)
        assertTrue(p.yes.enabled)
        assertFalse(p.body.any { it.id == "$ID.sendFirst" || it.id == "$ID.tryAgain" })

        // The first step, changes waiting: the send press exactly where the check offers it.
        val waiting = Bed()
        waiting.ends.fake.offlineSave("Bank")
        waiting.actions.openSignOutAsk()
        val label = assertNotNull(waiting.state.check?.sendFirstLabel, "the bed: sending first is offered")
        val wl = waiting.read()
        val w = assertDrawn(waiting, wl)
        assertTrue(w.body.isNotEmpty() && w.body.first().id == "$ID.warning")
        assertTrue(w.body.any { it.id.startsWith("$ID.line.") }, "the words' line of what is lost")
        val send = pressOf(wl, "$ID.sendFirst")
        assertEquals(IphoneText.of(label).shown(), send.label.shown())
        assertEquals(IphonePressStyle.SECOND, send.style)
        assertTrue(send.enabled)
        assertEquals("$ID.sendFirst", w.body.last().id, "the send press closes the body")
        assertEquals("$ID.yes.first", w.yes.id)
        assertTrue(w.yes.enabled)

        // A send under way: no send press, the yes not enabled.
        waiting.ends.hold = CompletableDeferred()
        waiting.actions.sendFirstBeforeSignOut()
        assertTrue(waiting.state.sending, "the bed: a send under way")
        val sl = waiting.read()
        val s = assertDrawn(waiting, sl)
        assertFalse(has(sl, "$ID.sendFirst"), "no send press while one is under way")
        assertFalse(s.yes.enabled, "the yes not enabled while a send is under way")
        waiting.ends.release()

        // The copy that cannot be opened: the try press, the delete label, no warning.
        val (ub, _) = unopenableBed()
        ub.actions.openSignOutAsk()
        assertTrue(ub.state.check?.unopenableCopy == true, "the bed: the copy cannot be opened")
        val ul = ub.read()
        val u = assertDrawn(ub, ul)
        assertFalse(has(ul, "$ID.warning"), "no warning over a copy that cannot be opened")
        val tryPress = pressOf(ul, "$ID.tryAgain")
        assertEquals(IphoneText.of(assertNotNull(ub.state.check?.tryAgainLabel)).shown(), tryPress.label.shown())
        assertEquals(IphonePressStyle.SECOND, tryPress.style)
        assertTrue(tryPress.enabled)
        assertEquals("$ID.yes.delete", u.yes.id)
        assertEquals(IphoneText.of(assertNotNull(ub.state.check?.deleteCopyLabel)).shown(), u.yes.label.shown())
        assertTrue(u.yes.enabled)

        // The second step: its title, its label.
        val second = Bed()
        second.ends.fake.offlineSave("Bank")
        second.actions.openSignOutAsk()
        second.actions.confirmSignOutAsk()
        assertEquals(SignOutStep.SECOND, second.state.step, "the bed: the second step")
        val tl = second.read()
        val t = assertDrawn(second, tl)
        val words = assertNotNull(IphoneSentences.signOutAsk(second.state))
        assertEquals(assertNotNull(words.title).shown(), t.question.shown(), "the second step's own title")
        assertEquals("$ID.yes.second", t.yes.id)
        assertTrue(t.yes.enabled)
        assertFalse(has(tl, "$ID.warning") || has(tl, "$ID.sendFirst") || has(tl, "$ID.tryAgain"))
        assertEquals(0, second.ends.count("signOut"))
    }

    // ---- 2 ----

    @Test
    fun aDoubleTapNeverSignsOutWithLoss() {
        for (readBetween in listOf(false, true)) {
            val label = if (readBetween) "the list read between" else "the same kept tap"
            val b = Bed()
            b.ends.fake.offlineSave("Bank")
            b.actions.openSignOutAsk()
            // The ids themselves are pinned by the case of each state; this one holds the taps to what they do.
            val firstYes = askOf(b.read()).yes
            firstYes.tap.press(emptyMap())
            assertEquals(SignOutStep.SECOND, b.state.step, "$label: the first tap moves to the second step")
            if (readBetween) b.read()
            firstYes.tap.press(emptyMap())
            assertEquals(SignOutStep.SECOND, b.state.step, "$label: still the second step")
            assertEquals(0, b.ends.count("signOut"), "$label: no sign-out asked")

            val secondYes = askOf(b.read()).yes
            firstYes.tap.press(emptyMap())
            assertEquals(0, b.ends.count("signOut"), "$label: the first step's yes, kept across the read: nothing")
            b.now += HOLD_MS
            secondYes.tap.press(emptyMap())
            assertEquals(1, b.ends.count("signOut"), "$label: the second step's own yes signs out")
            secondYes.tap.press(emptyMap())
            firstYes.tap.press(emptyMap())
            assertEquals(1, b.ends.count("signOut"), "$label: once")
            b.crashes.none()
        }
    }

    // ---- 3 ----

    @Test
    fun cancelOnEveryStepClosesAndAsksNoEnd() {
        val steps: List<Pair<String, () -> Pair<Bed, Unopenable?>>> = listOf(
            "the first step, nothing waiting" to { Bed().also { it.actions.openSignOutAsk() } to null },
            "the first step, changes waiting" to {
                Bed().also {
                    it.ends.fake.offlineSave("Bank")
                    it.actions.openSignOutAsk()
                } to null
            },
            "the second step" to {
                Bed().also {
                    it.ends.fake.offlineSave("Bank")
                    it.actions.openSignOutAsk()
                    it.actions.confirmSignOutAsk()
                    assertEquals(SignOutStep.SECOND, it.state.step)
                } to null
            },
            "the copy that cannot be opened" to {
                val (b, u) = unopenableBed()
                b.actions.openSignOutAsk()
                b to u
            },
        )
        for ((name, make) in steps) {
            val (b, u) = make()
            val l = b.read()
            val ask = askOf(l)
            val kept = all(l).filterIsInstance<IphoneRow.Press>()
            ask.no.tap.press(emptyMap())
            assertEquals(SignOutStep.CLOSED, b.state.step, "$name: closed")
            assertTrue(b.read().rows.isEmpty(), "$name: the row is gone")
            for (p in kept) p.tap.press(emptyMap())
            ask.yes.tap.press(emptyMap())
            assertEquals(SignOutStep.CLOSED, b.state.step, "$name: still closed")
            assertNull(b.m.signOutAskOpenNow, "$name: none open")
            assertEquals(0, b.ends.count("signOut"), "$name: no end")
            assertEquals(0, b.ends.count("sendFirst"), "$name: no send")
            assertEquals(0, u?.tries ?: 0, "$name: no try")
            assertTrue(u?.confirmedWith?.isEmpty() ?: true, "$name: no deletion")
            b.crashes.none()
        }
    }

    // ---- 4 ----

    @Test
    fun sendFirstAsksTheSendOnceAndNeverASignOut() {
        val b = Bed()
        b.ends.fake.offlineSave("Bank")
        b.actions.openSignOutAsk()
        val l = b.read()
        val send = pressOf(l, "$ID.sendFirst")
        val yes = askOf(l).yes
        b.ends.hold = CompletableDeferred()
        send.tap.press(emptyMap())
        assertEquals(1, b.ends.count("sendFirst"), "the send asked")
        assertTrue(b.state.sending, "the bed: under way")

        val during = b.read()
        val d = assertDrawn(b, during)
        assertFalse(d.yes.enabled, "the yes is not enabled while the send is under way")
        assertFalse(has(during, "$ID.sendFirst"), "no send press while the send is under way")
        yes.tap.press(emptyMap())
        d.yes.tap.press(emptyMap())
        send.tap.press(emptyMap())
        assertEquals(1, b.ends.count("sendFirst"), "no second send")
        assertEquals(0, b.ends.count("signOut"), "no sign-out while the send is under way")
        assertEquals(SignOutStep.FIRST, b.state.step)

        b.ends.release()
        assertFalse(b.state.sending, "the bed: the send answered")
        assertNotNull(b.state.sendAnswer, "the bed: the send's answer")
        val after = b.read()
        val a = assertDrawn(b, after)
        assertNotNull(b.state.check, "the bed: a fresh check on show")
        assertEquals(b.state.check?.sendFirstLabel != null, has(after, "$ID.sendFirst"), "the send press as the fresh check offers it")
        val lines = assertNotNull(IphoneSentences.signOutAsk(b.state)).lines
        assertEquals(lines.size, a.body.count { it.id.startsWith("$ID.line.") }, "the fresh words' lines, with the answer")
        assertEquals("$ID.yes.first", a.yes.id)
        assertTrue(a.yes.enabled)
        assertEquals(1, b.ends.count("sendFirst"))
        assertEquals(0, b.ends.count("signOut"))
        b.crashes.none()
    }

    // ---- 5 ----

    @Test
    fun theCopyThatCannotBeOpened() {
        val (b, u) = unopenableBed()
        b.actions.openSignOutAsk()
        val l = b.read()
        val tryPress = pressOf(l, "$ID.tryAgain")
        val yes = askOf(l).yes
        u.hold = CompletableDeferred()
        tryPress.tap.press(emptyMap())
        assertEquals(1, u.tries, "the try asked")
        assertTrue(b.state.trying, "the bed: a try under way")
        val during = b.read()
        val d = assertDrawn(b, during)
        assertFalse(d.yes.enabled, "the yes is not enabled while the try is under way")
        assertFalse(pressOf(during, "$ID.tryAgain").enabled, "the try press is not enabled while one is under way")
        tryPress.tap.press(emptyMap())
        yes.tap.press(emptyMap())
        assertEquals(1, u.tries, "one try")
        assertEquals(0, b.ends.count("signOut"), "no sign-out")
        u.release()
        assertFalse(b.state.trying, "the bed: the try answered")
        assertEquals(1, u.tries)
        assertEquals(0, b.ends.count("signOut"))

        val now = askOf(b.read()).yes
        assertEquals("$ID.yes.delete", now.id)
        now.tap.press(emptyMap())
        assertEquals(1, b.ends.count("signOut"), "the yes signs out at once")
        assertEquals(1, u.confirmedWith.size)
        assertSame(u.unopenable, u.confirmedWith.single(), "with the check on show")
        assertTrue(b.seen.none { it.step == SignOutStep.SECOND }, "never a second step")
        assertEquals(1, u.tries)
        b.crashes.none()
    }

    // ---- 6 ----

    @Test
    fun closedFromOutsideTheRowIsGoneAndKeptTapsAskNothing() {
        val roads: List<Pair<String, (Bed) -> Unit>> = listOf(
            ANOTHER_ASK to { b ->
                b.m.askRemoveHeldOperator()
                assertTrue(b.m.removeHeldAsked.value, "the bed: the removal is asked")
            },
            "the phase leaves" to { b -> b.ends.fake.lock() },
            "the subject is gone" to { b ->
                b.ends.fake.script.sessionEndedByServer()
                b.m.onSnapshot(b.api.snapshot)
            },
        )
        for ((road, close) in roads) {
            // The account made the operator here cannot be brought to the second step by this fake: its first step only.
            for (second in if (road == ANOTHER_ASK) listOf(false) else listOf(false, true)) {
                val name = "$road, second step $second"
                val b = Bed()
                b.ends.fake.offlineSave("Bank")
                if (road == ANOTHER_ASK) {
                    b.ends.fake.script.handoverMadeThisAccountTheOperator()
                    b.m.onSnapshot(b.api.snapshot)
                }
                b.actions.openSignOutAsk()
                if (second) b.actions.confirmSignOutAsk()
                assertEquals(if (second) SignOutStep.SECOND else SignOutStep.FIRST, b.state.step, "$name: the bed")
                val l = b.read()
                val kept = all(l).filterIsInstance<IphoneRow.Press>()
                assertTrue(kept.isNotEmpty())
                close(b)
                assertEquals(SignOutStep.CLOSED, b.state.step, "$name: closed")
                assertTrue(b.read().rows.isEmpty(), "$name: the row is gone")
                for (p in kept) p.tap.press(emptyMap())
                assertNull(b.m.signOutAskOpenNow, "$name: none open")
                assertEquals(SignOutStep.CLOSED, b.state.step, "$name: still closed")
                assertEquals(0, b.ends.count("signOut"), "$name: no end")
                assertEquals(0, b.ends.count("sendFirst"), "$name: no send")
                b.crashes.none()
            }
        }

        // A switch's ask opened over the row: no row, and the plain ask's kept taps never reach the switch.
        val b = Bed(FakeScene.OPENED_OTHER_INSTANCE)
        val opened = assertIs<OpenedInvite.OtherInstance>(b.api.snapshot.account?.opened)
        // The page opened the switch's question on show, which keeps the action from opening another: the plain one is
        // opened through the model.
        b.m.signOutAsk().open()
        val l = b.read()
        val kept = all(l).filterIsInstance<IphoneRow.Press>()
        assertEquals("$ID.yes.first", askOf(l).yes.id, "the bed: the plain ask's row")
        val sw = b.m.switchAsk(opened).also { it.open() }
        assertSame(sw, b.m.signOutAskOpenNow, "the bed: the switch's ask is the one open")
        assertTrue(b.read().rows.isEmpty(), "a switch's ask: no row")
        for (p in kept) p.tap.press(emptyMap())
        assertEquals(0, b.ends.count("switch"), "no switch asked")
        assertEquals(0, b.ends.count("signOut"), "no sign-out asked")
        assertSame(sw, b.m.signOutAskOpenNow, "the switch's ask stays open")
        assertEquals(SignOutStep.FIRST, sw.step)
        b.crashes.none()
    }

    // ---- 7 ----

    @Test
    fun aBusyAppAsksNothingButCancelStillCloses() {
        // The first step: the yes and the send press ask nothing, also kept from a list read while not busy.
        val b = Bed()
        b.ends.fake.offlineSave("Bank")
        b.actions.openSignOutAsk()
        val idle = b.read()
        val keptYes = askOf(idle).yes
        val keptSend = pressOf(idle, "$ID.sendFirst")
        b.enabled = false
        val l = b.read()
        val ask = assertDrawn(b, l)
        assertFalse(ask.yes.enabled, "busy: the yes not enabled")
        assertFalse(pressOf(l, "$ID.sendFirst").enabled, "busy: the send press not enabled")
        ask.yes.tap.press(emptyMap())
        pressOf(l, "$ID.sendFirst").tap.press(emptyMap())
        keptYes.tap.press(emptyMap())
        keptSend.tap.press(emptyMap())
        assertEquals(SignOutStep.FIRST, b.state.step, "busy: no step taken")
        assertEquals(0, b.ends.count("sendFirst"), "busy: no send")
        assertEquals(0, b.ends.count("signOut"), "busy: no end")
        ask.no.tap.press(emptyMap())
        assertEquals(SignOutStep.CLOSED, b.state.step, "busy: cancel still closes")

        // The second step: the yes asks nothing.
        val s = Bed()
        s.ends.fake.offlineSave("Bank")
        s.actions.openSignOutAsk()
        s.actions.confirmSignOutAsk()
        s.enabled = false
        // The hold over, so that only the busy app holds the yes.
        s.now += HOLD_MS
        val sl = s.read()
        assertEquals("$ID.yes.second", askOf(sl).yes.id)
        askOf(sl).yes.tap.press(emptyMap())
        assertEquals(0, s.ends.count("signOut"), "busy: no end on the second step")
        assertEquals(SignOutStep.SECOND, s.state.step)
        askOf(sl).no.tap.press(emptyMap())
        assertEquals(SignOutStep.CLOSED, s.state.step, "busy: cancel closes the second step")

        // The copy that cannot be opened: the try press and the yes ask nothing.
        val (ub, u) = unopenableBed()
        ub.actions.openSignOutAsk()
        ub.enabled = false
        val ul = ub.read()
        assertFalse(pressOf(ul, "$ID.tryAgain").enabled, "busy: the try press not enabled")
        pressOf(ul, "$ID.tryAgain").tap.press(emptyMap())
        askOf(ul).yes.tap.press(emptyMap())
        assertEquals(0, u.tries, "busy: no try")
        assertTrue(u.confirmedWith.isEmpty(), "busy: no deletion")
        askOf(ul).no.tap.press(emptyMap())
        assertEquals(SignOutStep.CLOSED, ub.state.step, "busy: cancel closes")
        b.crashes.none()
        s.crashes.none()
        ub.crashes.none()
    }

    // ---- 8 ----

    @Test
    fun aDoubleTapOverAlikeBodiesWaitsOutTheHold() {
        val (b, o) = offlineBed()
        b.actions.openSignOutAsk()
        val l1 = b.read()
        assertFalse(has(l1, "$ID.warning") || has(l1, "$ID.sendFirst"), "the bed: no warning, no send offered")
        askOf(l1).yes.tap.press(emptyMap())
        assertEquals(SignOutStep.SECOND, b.state.step, "the bed: the first tap moves to the second step")
        // Swift reads the list again within a frame of the first tap: the double tap's second touch is a new tap on it.
        val l2 = b.read()
        assertEquals(askOf(l1).body.map { it.id }, askOf(l2).body.map { it.id }, "the bed: the two steps' bodies alike")
        val secondYes = askOf(l2).yes
        assertEquals("$ID.yes.second", secondYes.id)
        for (at in listOf(0L, 999L)) {
            b.now = at
            secondYes.tap.press(emptyMap())
            assertEquals(SignOutStep.SECOND, b.state.step, "at $at ms: still the second step")
            assertEquals("$ID.yes.second", askOf(b.read()).yes.id, "at $at ms: the row still there")
            assertEquals(0, b.ends.count("signOut"), "at $at ms: no sign-out")
            assertTrue(o.confirmedWith.isEmpty(), "at $at ms: nothing confirmed")
        }
        b.now = 1000L
        secondYes.tap.press(emptyMap())
        assertEquals(1, b.ends.count("signOut"), "at 1000 ms: one sign-out")
        assertEquals(listOf(o.check), o.confirmedWith, "confirmed with the check on show")
        b.crashes.none()
    }

    // ---- 9 ----

    @Test
    fun theHoldCountsFromTheSecondStepShownNotFromTheOpening() {
        val (b, _) = offlineBed()
        b.actions.openSignOutAsk()
        b.now = 60_000L
        assertEquals("$ID.yes.first", askOf(b.read()).yes.id, "the bed: a minute on the first step")
        toTheSecondStep(b)
        askOf(b.read()).yes.tap.press(emptyMap())
        assertEquals(SignOutStep.SECOND, b.state.step, "the second yes at once: still the second step")
        assertEquals(0, b.ends.count("signOut"), "the second yes at once: no sign-out")
        b.now = 60_999L
        askOf(b.read()).yes.tap.press(emptyMap())
        assertEquals(0, b.ends.count("signOut"), "999 ms after the second step: no sign-out")
        b.now = 61_000L
        askOf(b.read()).yes.tap.press(emptyMap())
        assertEquals(1, b.ends.count("signOut"), "a second after the second step: one sign-out")
        b.crashes.none()
    }

    // ---- 10 ----

    @Test
    fun aSecondVisitHoldsAfresh() {
        val roads: List<Pair<String, (Bed) -> Unit>> = listOf(
            "cancelled and opened again" to { b ->
                askOf(b.read()).no.tap.press(emptyMap())
                assertEquals(SignOutStep.CLOSED, b.state.step, "the bed: closed")
                b.actions.openSignOutAsk()
            },
            "back to the first step" to { b -> assertNotNull(b.m.signOutAskOpenNow).back() },
        )
        for ((road, leave) in roads) {
            val (b, _) = offlineBed()
            b.actions.openSignOutAsk()
            toTheSecondStep(b)
            b.now = 1000L
            assertTrue(b.m.signOutSecondYesHoldOver(), "$road: the bed: the first visit's hold is over")
            leave(b)
            assertEquals(SignOutStep.FIRST, b.state.step, "$road: the bed: the first step again")
            assertFalse(b.m.signOutSecondYesHoldOver(), "$road: no hold over off the second step")
            toTheSecondStep(b)
            askOf(b.read()).yes.tap.press(emptyMap())
            assertEquals(SignOutStep.SECOND, b.state.step, "$road: the second yes at once: still the second step")
            assertEquals(0, b.ends.count("signOut"), "$road: the first visit's reading does not count")
            b.now = 2000L
            askOf(b.read()).yes.tap.press(emptyMap())
            assertEquals(1, b.ends.count("signOut"), "$road: a second after the second visit: one sign-out")
            b.crashes.none()
        }
    }

    // ---- 11 ----

    @Test
    fun aClockThatReadsLowerHoldsFromTheLowerReading() {
        val (b, _) = offlineBed()
        b.now = 5000L
        b.actions.openSignOutAsk()
        toTheSecondStep(b)
        b.now = 2000L
        askOf(b.read()).yes.tap.press(emptyMap())
        assertEquals(SignOutStep.SECOND, b.state.step, "a lower reading: still the second step")
        assertEquals(0, b.ends.count("signOut"), "a lower reading: no sign-out")
        b.now = 2999L
        askOf(b.read()).yes.tap.press(emptyMap())
        assertEquals(0, b.ends.count("signOut"), "999 ms after the lower reading: no sign-out")
        b.now = 3000L
        askOf(b.read()).yes.tap.press(emptyMap())
        assertEquals(1, b.ends.count("signOut"), "a second after the lower reading: one sign-out")
        b.crashes.none()
    }

    // ---- 12 ----

    @Test
    fun theStepsWithoutAHoldActAtOnce() {
        // The first step's yes with nothing waiting signs out at once.
        val plain = Bed()
        plain.actions.openSignOutAsk()
        assertEquals("$ID.yes.first", askOf(plain.read()).yes.id, "the bed: nothing waiting")
        askOf(plain.read()).yes.tap.press(emptyMap())
        assertEquals(1, plain.ends.count("signOut"), "nothing waiting: signed out at once")
        plain.crashes.none()

        // The copy that cannot be opened: its one yes deletes it at once.
        val (ub, u) = unopenableBed()
        ub.actions.openSignOutAsk()
        assertEquals("$ID.yes.delete", askOf(ub.read()).yes.id, "the bed: the copy cannot be opened")
        askOf(ub.read()).yes.tap.press(emptyMap())
        assertEquals(listOf(u.unopenable), u.confirmedWith, "the copy deleted at once")
        ub.crashes.none()

        // Cancel closes at once on either step.
        for (second in listOf(false, true)) {
            val (b, _) = offlineBed()
            b.actions.openSignOutAsk()
            if (second) toTheSecondStep(b)
            askOf(b.read()).no.tap.press(emptyMap())
            assertEquals(SignOutStep.CLOSED, b.state.step, "second step $second: closed at once")
            assertNull(b.m.signOutAskOpenNow, "second step $second: none open")
            assertEquals(0, b.ends.count("signOut"), "second step $second: no end")
            b.crashes.none()
        }
    }

    // ---- 13 ----

    @Test
    fun theAsksOwnConfirmIsNotHeld() {
        val (b, o) = offlineBed()
        b.actions.openSignOutAsk()
        toTheSecondStep(b)
        assertFalse(b.m.signOutSecondYesHoldOver(), "the bed: the hold is not over")
        assertNotNull(b.m.signOutAskOpenNow).confirm()
        assertEquals(1, b.ends.count("signOut"), "the ask's own confirmation signs out at once")
        assertEquals(listOf(o.check), o.confirmedWith)
        b.crashes.none()
    }

    private companion object {
        const val ID = "settings.signOut"
        const val ANOTHER_ASK = "another ask opens"
        const val HOLD_MS = IphoneTrustModel.SIGN_OUT_SECOND_YES_HOLD_MS
    }
}
