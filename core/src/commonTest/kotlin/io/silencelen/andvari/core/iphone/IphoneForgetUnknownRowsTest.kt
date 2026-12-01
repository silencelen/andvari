package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.ForgetUnknownDeletion
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The engine's fake, keeping every forgetting asked of it; its check is [standIn] where set, its answer [answer] where
 * set (the fake is then not asked).
 */
private class UnknownRecorder(val inner: FaultyEngine) : AppApi by inner {
    val forgets = ArrayList<ForgetUnknownDeletion>()
    var answer: PlainResult? = null
    var standIn: ForgetUnknownDeletion? = null

    override fun forgetAfterUnknownDeletionCheck(): ForgetUnknownDeletion? = standIn ?: inner.forgetAfterUnknownDeletionCheck()

    override suspend fun forgetAfterUnknownDeletion(check: ForgetUnknownDeletion): PlainResult {
        forgets += check
        return answer ?: inner.forgetAfterUnknownDeletion(check)
    }
}

/** The iPhone's model over an open vault whose deletion got no answer, on a clock the case sets. */
private class UnknownBed {
    val crashes = Crashes()
    val faulty = FaultyEngine(fake(FakeScene.LOCKED))
    val api = UnknownRecorder(faulty)
    var t = 5_000L
    val m = model(api, crashes, clock = { t })
    val screens = IphoneScreens(m, crashes.scope, {})
    val actions: IphoneActions get() = screens.actions

    /** The snapshot a hand-built list reads; null reads the engine's. */
    var set: AppSnapshot? = null
    val now: () -> AppSnapshot = { set ?: api.snapshot }
    val form = IphoneForm(m, null, {}, {})

    /** Every answer handed to a yes of the case, null where nothing was asked. */
    val answers = ArrayList<PlainResult?>()

    init {
        m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        seen()
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: the vault open")
        faulty.fake.script.deletionOutcomeUnknown = true
    }

    fun seen() = m.onSnapshot(api.snapshot)

    /** The person's own lock: the lock screen carries the engine's flag. */
    fun lockScreen() {
        api.lock()
        seen()
        assertTrue(assertNotNull(api.snapshot.locked, "the bed: locked").deletionOutcomeUnknown, "the bed: the flag")
    }

    /** The server ends the session, and the person signs in again: the first screen with the engine's notice. */
    fun firstScreen() {
        faulty.fake.script.sessionEndedByServer()
        seen()
        faulty.fake.signInAgain(assertNotNull(api.snapshot.locked, "the bed: locked"))
        seen()
        assertNotNull(assertIs<EntryScreen.FirstRun>(api.snapshot.entry).deletionOutcomeUnknown, "the bed: the engine's notice")
    }

    fun lockList(): IphoneRowList = IphoneLockRows.locked(form, m, "case", now, actions)

    fun firstList(): IphoneRowList = IphoneEntryRows.firstRun(form, "case", now, actions)

    fun all(list: IphoneRowList): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }

    fun ids(list: IphoneRowList): List<String> = all(list).map { it.id }.filter { !it.startsWith("frame.") }

    inline fun <reified T : IphoneRow> row(id: String, list: IphoneRowList): T = assertIs<T>(all(list).single { it.id == id }, id)

    fun question(list: IphoneRowList, at: String): IphoneRow.Ask? = all(list).filterIsInstance<IphoneRow.Ask>().singleOrNull { it.id == at }

    fun yes(ask: ForgetUnknownAsk) = actions.forgetUnknownDeletion(ask) { answers += it }

    fun asked(): Int = api.forgets.size

    /** The check of the engine as a new object with the same values, or with [unsent] and [restored]. */
    fun anew(unsent: Int? = null, restored: Boolean = false): ForgetUnknownDeletion {
        val c = assertNotNull(faulty.fake.forgetAfterUnknownDeletionCheck(), "the bed: the engine's check")
        return ForgetUnknownDeletion(c.email, c.instance, c.origin, c.userId, unsent ?: c.unsentChanges, restored || c.restoredStop)
    }

    /** The snapshot on show again, drawn busy. */
    fun busy() {
        val s = api.snapshot
        set = AppSnapshot(s.phase, s.entry, s.locked, null, s.instance, s.oldData, true)
    }

    companion object {
        const val LOCK = "lock.deletionForget"
        const val LOCK_OFFER = "lock.deletionForget.offer"
        const val LOCK_YES = "lock.deletionForget.yes"
        const val LOCK_CANCEL = "lock.deletionForget.cancel"
        const val FIRST = "firstRun.deletionForget"
        const val FIRST_OFFER = "firstRun.deletionForget.offer"
        const val HOLD = IphoneTrustModel.SIGN_OUT_SECOND_YES_HOLD_MS
    }
}

/**
 * The offer to forget an account whose deletion got no answer, on the lock screen and the first screen: the offer, the
 * question with the engine's lines, and a yes that forgets only after its hold, only for the check on show.
 */
class IphoneForgetUnknownRowsTest {
    private fun placeholderOf(t: IphoneText, what: String): IphonePlaceholder = assertIs<IphoneText.Ph>(t, what).placeholder

    /** Attack: the quiet line kept in the offer's place, an id twice, or an opening that forgets. */
    @Test
    fun theLockScreenOffersItUnderTheDeletionLineAndOpeningForgetsNothing() {
        val b = UnknownBed()
        b.lockScreen()
        val l = b.lockList()
        val ids = b.ids(l)
        assertEquals(ids.distinct(), ids, "no id twice: $ids")
        val deletion = ids.indexOf("lock.deletion")
        assertTrue(deletion >= 0, "the deletion's line: $ids")
        assertEquals(UnknownBed.LOCK_OFFER, ids[deletion + 1], "the offer under it: $ids")
        assertTrue(ids.none { it.startsWith("lock.deletion") && it.endsWith(".notDrawn") }, "no quiet line in its place: $ids")
        val offer = b.row<IphoneRow.Press>(UnknownBed.LOCK_OFFER, l)
        val check = assertNotNull(b.api.forgetAfterUnknownDeletionCheck())
        assertEquals(IphoneText.of(check.offerLine).shown(), offer.label.shown(), "the engine's offer line")
        assertEquals(IphonePressStyle.SECOND, offer.style, "a second-style press")
        assertTrue(offer.enabled, "enabled")
        offer.tap.press(emptyMap())
        assertSame(check, assertNotNull(b.actions.forgetUnknownAsked, "the question open").check, "for the check on show")
        assertEquals(0, b.asked(), "opening forgets nothing")
        b.crashes.none()
    }

    /** Attack: the lines out of the engine's order, a yes that is not the danger one, or a cancel that asks or comes back the same. */
    @Test
    fun theQuestionShowsTheEnginesLinesAndCancelClosesIt() {
        val b = UnknownBed()
        b.lockScreen()
        val c = b.anew(unsent = 2, restored = true)
        b.api.standIn = c
        b.row<IphoneRow.Press>(UnknownBed.LOCK_OFFER, b.lockList()).tap.press(emptyMap())
        val l = b.lockList()
        val ask = assertNotNull(b.question(l, UnknownBed.LOCK), "the question in the offer's place")
        assertTrue(b.ids(l).none { it == UnknownBed.LOCK_OFFER }, "no offer beside it")
        val expected = listOf(IphoneText.of(assertNotNull(c.restoredLine)), IphoneText.of(c.confirmLine), IphoneText.of(c.unsentLine)).map { it.shown() }
        assertEquals(expected, ask.body.map { assertIs<IphoneRow.Line>(it).text.shown() }, "the engine's lines in its order")
        assertEquals(List(3) { "${UnknownBed.LOCK}.line.$it" }, ask.body.map { it.id })
        assertEquals(UnknownBed.LOCK_YES, ask.yes.id)
        assertEquals(IphonePressStyle.DANGER, ask.yes.style, "the yes in the danger style")
        assertSame(IphonePlaceholder.FORGET_UNKNOWN_DELETION_CONFIRM, placeholderOf(ask.yes.label, "the yes"))
        assertEquals(UnknownBed.LOCK_CANCEL, ask.no.id)
        assertEquals(IphoneText.of(CopyKey.CANCEL).shown(), ask.no.label.shown(), "the engine's cancel word")
        val first = assertNotNull(b.actions.forgetUnknownAsked)
        ask.no.tap.press(emptyMap())
        assertNull(b.actions.forgetUnknownAsked, "cancel closes")
        assertEquals(0, b.asked(), "cancel asks nothing")
        b.row<IphoneRow.Press>(UnknownBed.LOCK_OFFER, b.lockList()).tap.press(emptyMap())
        assertNotSame(first, assertNotNull(b.actions.forgetUnknownAsked), "opened again: a new state")
        b.crashes.none()
    }

    /** Attack: a yes before the hold that forgets, a double tap that forgets twice, an opening that keeps the old second, or a clock set back. */
    @Test
    fun theYesWaitsOneSecondFromEachOpeningAndAClockThatWentBackDoesNotOpenIt() {
        val b = UnknownBed()
        b.lockScreen()
        b.actions.askToForgetUnknownDeletion()
        val ask = assertNotNull(b.actions.forgetUnknownAsked)
        repeat(5) { b.yes(ask) }
        b.t += UnknownBed.HOLD - 1
        b.yes(ask)
        assertEquals(0, b.asked(), "nothing before the hold")
        assertEquals(List<PlainResult?>(6) { null }, b.answers, "each yes answered once, with nothing")
        assertSame(ask, b.actions.forgetUnknownAsked, "the question stays")

        b.t += 1
        b.actions.keepUnknownDeletion()
        b.actions.askToForgetUnknownDeletion()
        val again = assertNotNull(b.actions.forgetUnknownAsked)
        assertNotSame(ask, again, "a new state")
        b.yes(again)
        assertEquals(0, b.asked(), "opened again: a new second")
        b.t -= 10_000
        b.yes(again)
        b.t += UnknownBed.HOLD - 1
        b.yes(again)
        assertEquals(0, b.asked(), "a clock that went back opens nothing early")

        b.t += 1
        val yes = assertNotNull(b.question(b.lockList(), UnknownBed.LOCK)).yes
        yes.tap.press(emptyMap())
        yes.tap.press(emptyMap())
        assertEquals(1, b.asked(), "asked once on a double tap")
        assertSame(again.check, b.api.forgets.single(), "with the check on show")
        b.crashes.none()
    }

    /** Attack: no offer under the engine's notice, no forgetting after the hold, or an offer without the notice. */
    @Test
    fun theFirstScreenOffersItUnderTheEnginesNoticeAndOnlyThere() {
        val b = UnknownBed()
        b.firstScreen()
        val l = b.firstList()
        val top = l.rows.map { it.id }
        val notice = top.indexOf("firstRun.deletionUnknown")
        assertTrue(notice >= 0, "the engine's notice: $top")
        assertEquals(UnknownBed.FIRST_OFFER, top[notice + 1], "the offer directly under it: $top")
        assertEquals(b.ids(l).distinct(), b.ids(l), "no id twice")
        b.row<IphoneRow.Press>(UnknownBed.FIRST_OFFER, l).tap.press(emptyMap())
        val yes = assertNotNull(b.question(b.firstList(), UnknownBed.FIRST), "the question open").yes
        yes.tap.press(emptyMap())
        assertEquals(0, b.asked(), "nothing before the hold")
        b.t += UnknownBed.HOLD
        assertNotNull(b.question(b.firstList(), UnknownBed.FIRST)).yes.tap.press(emptyMap())
        assertEquals(1, b.asked(), "forgotten after the hold")
        b.seen()
        assertTrue(b.screens.rows.rows.isNotEmpty(), "the list builds")
        b.crashes.none()

        val c = UnknownBed()
        c.firstScreen()
        c.actions.dismissNotice(assertIs<EntryScreen.FirstRun>(c.api.snapshot.entry))
        c.seen()
        assertNull(assertIs<EntryScreen.FirstRun>(c.api.snapshot.entry).deletionOutcomeUnknown, "the bed: no notice")
        assertNotNull(c.api.forgetAfterUnknownDeletionCheck(), "the bed: the engine's check stands")
        assertTrue(c.ids(c.firstList()).none { it.startsWith(UnknownBed.FIRST) }, "no offer without the notice")
        c.crashes.none()
    }

    /** Attack: an answer that leaves the question wrong, says what it should not, leaves a press busy, or asks twice. */
    @Test
    fun eachAnswerClosesOrKeepsTheQuestionAsItShould() {
        val done = UnknownBed()
        done.lockScreen()
        done.actions.askToForgetUnknownDeletion()
        val d = assertNotNull(done.actions.forgetUnknownAsked)
        done.t += UnknownBed.HOLD
        done.yes(d)
        done.yes(d)
        assertEquals(1, done.asked(), "asked once")
        assertEquals(listOf(PlainResult.DONE, null), done.answers, "each yes answered once")
        assertNull(done.actions.forgetUnknownAsked, "done closes the question")
        done.seen()
        assertTrue(done.screens.rows.rows.isNotEmpty(), "the list builds")
        done.crashes.none()

        val stale = UnknownBed()
        stale.lockScreen()
        stale.actions.askToForgetUnknownDeletion()
        val s = assertNotNull(stale.actions.forgetUnknownAsked)
        stale.t += UnknownBed.HOLD
        stale.api.answer = PlainResult.STALE
        val before = stale.actions.said
        stale.yes(s)
        assertEquals(listOf<PlainResult?>(PlainResult.STALE), stale.answers)
        assertNull(stale.actions.forgetUnknownAsked, "stale closes the question")
        assertSame(before, stale.actions.said, "and says nothing")
        stale.crashes.none()

        val failed = UnknownBed()
        failed.lockScreen()
        failed.actions.askToForgetUnknownDeletion()
        val f = assertNotNull(failed.actions.forgetUnknownAsked)
        failed.t += UnknownBed.HOLD
        failed.api.answer = PlainResult.UNREACHABLE
        val quiet = failed.actions.said
        failed.yes(f)
        val said = assertNotNull(failed.actions.said, "a failure is said")
        assertNotSame(quiet, said, "said now")
        assertSame(f, failed.actions.forgetUnknownAsked, "the question stays open")
        failed.yes(f)
        assertEquals(2, failed.asked(), "a later yes asks again")
        assertEquals(listOf<PlainResult?>(PlainResult.UNREACHABLE, PlainResult.UNREACHABLE), failed.answers)
        failed.crashes.none()
    }

    /** Attack: a kept yes that forgets for a newer check, after a lock, or for another question; two questions open at once. */
    @Test
    fun aKeptYesActsOnlyForTheQuestionOnShow() {
        val newer = UnknownBed()
        newer.lockScreen()
        newer.actions.askToForgetUnknownDeletion()
        val n = assertNotNull(newer.actions.forgetUnknownAsked)
        newer.t += UnknownBed.HOLD
        newer.api.standIn = newer.anew()
        newer.yes(n)
        assertEquals(0, newer.asked(), "a newer check: nothing")
        assertNull(newer.actions.forgetUnknownAsked, "the question closed")
        newer.seen()
        assertNull(newer.actions.forgetUnknownAsked, "and stays closed")
        newer.crashes.none()

        val locked = UnknownBed()
        locked.actions.askToForgetUnknownDeletion()
        val k = assertNotNull(locked.actions.forgetUnknownAsked, "the bed: open over the open vault")
        locked.t += UnknownBed.HOLD
        locked.lockScreen()
        locked.yes(k)
        assertEquals(0, locked.asked(), "after the lock: nothing")
        assertNull(locked.actions.forgetUnknownAsked, "the lock closed it")
        locked.crashes.none()

        val other = UnknownBed()
        other.lockScreen()
        other.actions.askToForgetUnknownDeletion()
        val o = assertNotNull(other.actions.forgetUnknownAsked)
        other.t += UnknownBed.HOLD
        other.actions.openSignOutAsk()
        assertTrue(other.actions.signOutAskShown.step != SignOutStep.CLOSED, "the bed: the sign-out question open")
        assertNull(other.actions.forgetUnknownAsked, "the sign-out question closes this one")
        other.yes(o)
        assertEquals(0, other.asked(), "a kept yes after another question: nothing")
        assertTrue(other.faulty.asked.none { it.startsWith("signOut") && it != "signOutCheck" }, "nor a sign-out: ${other.faulty.asked}")
        other.crashes.none()

        val back = UnknownBed()
        back.lockScreen()
        back.actions.openSignOutAsk()
        val signOutYes = assertNotNull(back.question(back.lockList(), "lock.signOutAsk"), "the bed: the sign-out question").yes
        back.row<IphoneRow.Press>(UnknownBed.LOCK_OFFER, back.lockList()).tap.press(emptyMap())
        assertNotNull(back.actions.forgetUnknownAsked, "this question open")
        assertEquals(SignOutStep.CLOSED, back.actions.signOutAskShown.step, "the sign-out question closed")
        back.t += UnknownBed.HOLD
        back.faulty.asked.clear()
        signOutYes.tap.press(emptyMap())
        assertTrue(back.faulty.asked.none { it.startsWith("signOut") && it != "signOutCheck" }, "its kept yes asks nothing: ${back.faulty.asked}")
        assertEquals(0, back.asked(), "nor forgets")
        back.crashes.none()
    }

    /** Attack: a scene that builds no list or other ids with the flag, or a press of the question enabled while busy. */
    @Test
    fun everySceneKeepsItsIdsAndBusyEnablesNoPressOfTheQuestion() {
        for (scene in FakeScene.entries) {
            val plain = fake(scene)
            val flagged = fake(scene).also { it.script.deletionOutcomeUnknown = true }
            val crashes = Crashes()
            val p = IphoneScreens(model(plain, crashes), crashes.scope, {}).rows
            val q = IphoneScreens(model(flagged, crashes), crashes.scope, {}).rows
            assertTrue(q.rows.isNotEmpty(), "$scene: a list")
            assertEquals(idsOf(p), idsOf(q), "$scene: the same ids")
            crashes.none()
        }

        for (open in listOf(false, true)) {
            val b = UnknownBed()
            b.lockScreen()
            if (open) b.actions.askToForgetUnknownDeletion()
            b.busy()
            val l = b.lockList()
            val mine = b.all(l).filterIsInstance<IphoneRow.Press>().filter { it.id.startsWith(UnknownBed.LOCK) }
            assertTrue(mine.isNotEmpty(), "the bed: its presses ($open)")
            assertTrue(mine.none { it.enabled }, "none enabled while busy ($open): ${mine.filter { it.enabled }.map { it.id }}")
            b.crashes.none()
        }
        val f = UnknownBed()
        f.firstScreen()
        f.actions.askToForgetUnknownDeletion()
        f.busy()
        val mine = f.all(f.firstList()).filterIsInstance<IphoneRow.Press>().filter { it.id.startsWith(UnknownBed.FIRST) }
        assertTrue(mine.isNotEmpty(), "the bed: its presses on the first screen")
        assertTrue(mine.none { it.enabled }, "none enabled while busy on the first screen")
        f.crashes.none()
    }

    private fun idsOf(list: IphoneRowList): List<String> = ArrayList<String>().also { out -> IphoneForm.walk(list.rows) { out += it.id } }
}
