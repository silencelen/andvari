package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.HeldOperatorAccount
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScript
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The question "remove this account from this phone" stands for the one held account whose line of what is lost it
 * showed. When the held account changes under the open question, the question closes and nothing is removed; the
 * notice then shows the new account's line, and only a question opened again from it can remove the new account.
 */
class IphoneHeldOperatorChangedTest {
    private val held = "firstRun.heldOperator"
    private val ask = "firstRun.heldOperator.ask"
    private val removal = "removeHeldOperatorAccount"

    private fun heldNow(b: RowsBed): HeldOperatorAccount? = (b.api.snapshot.entry as? EntryScreen.FirstRun)?.heldAsOperator

    private fun removals(b: RowsBed): Int = b.api.asked.count { it == removal }

    private fun ids(b: RowsBed): List<String> = b.all(b.screens.rows).map { it.id }

    private fun bed(): RowsBed {
        val b = RowsBed(FakeScene.FIRST_RUN)
        b.api.fake.script.heldAsOperator = FakeScript.HeldOperator("held@example.com", "Held", "https://held.example.com", 0)
        b.api.fake.entryFlow.reset(null, null, null, false)
        b.api.fake.publish()
        b.m.onSnapshot(b.api.snapshot)
        assertNotNull(heldNow(b), "the bed: an operator account held")
        return b
    }

    private fun opened(b: RowsBed): IphoneRow.Ask {
        assertNotNull(b.row<IphoneRow.Notice>(b.screens.rows, held).action, "the bed: the action").tap.press(emptyMap())
        assertTrue(b.screens.actions.removeHeldAsked, "the bed: the question is open")
        return b.row(b.screens.rows, ask)
    }

    /** Another account comes to be held while the question is open: another address, another count of unsent changes. */
    private fun changeHeld(b: RowsBed): HeldOperatorAccount {
        val before = assertNotNull(heldNow(b))
        b.api.fake.script.heldAsOperator = FakeScript.HeldOperator("other@example.com", "Other", "https://other.example.com", 5)
        b.api.fake.entry.startOver()
        b.m.onSnapshot(b.api.snapshot)
        val now = assertNotNull(heldNow(b), "the bed: another account held")
        assertEquals("other@example.com", now.email, "the bed: the new address")
        assertNotEquals<Any?>(before, now, "the bed: the held account changed")
        return now
    }

    private fun shows(q: IphoneRow.Ask, line: IphoneText): Boolean =
        q.body.any { it is IphoneRow.Line && it.text.shown() == line.shown() }

    /**
     * The question closed when the model was given the changed snapshot: the list read after it holds no question, so
     * no answer is ever drawn with the new account's line for a question asked of the old one.
     */
    private fun closedAtTheChange(b: RowsBed) {
        assertFalse(b.screens.actions.removeHeldAsked, "the question closed at the change")
        assertTrue(ask !in ids(b), "no question row after the change: ${ids(b)}")
        assertEquals(0, removals(b), "nothing removed")
    }

    /** Attack: a danger answer read for one account, pressed again and again after another account came to be held. */
    @Test
    fun aChangedAccountClosesTheQuestionAndTheKeptAnswerRemovesNothing() {
        val b = bed()
        val yes = opened(b).yes
        val now = changeHeld(b)
        closedAtTheChange(b)

        yes.tap.press(emptyMap())
        b.m.onSnapshot(b.api.snapshot)
        assertEquals(0, removals(b), "the first press removes nothing")
        assertFalse(b.screens.actions.removeHeldAsked, "the question is closed")
        assertTrue(ask !in ids(b), "no question row: ${ids(b)}")

        yes.tap.press(emptyMap())
        b.m.onSnapshot(b.api.snapshot)
        yes.tap.press(emptyMap())
        b.m.onSnapshot(b.api.snapshot)
        assertEquals(0, removals(b), "the second and third presses remove nothing")
        assertFalse(b.screens.actions.removeHeldAsked, "still not asked")
        assertEquals(now, heldNow(b), "the new account still held")
        val notice = b.row<IphoneRow.Notice>(b.screens.rows, held)
        assertEquals(IphoneText.of(now.line).shown(), notice.text.shown(), "the notice shows the new account's line")
        b.crashes.none()
    }

    /** Attack: the question asked again from the notice shows the old line, or its answer removes nothing or twice. */
    @Test
    fun askedAgainFromTheNoticeTheQuestionShowsTheNewLineAndRemovesTheNewAccountOnce() {
        val b = bed()
        val yes = opened(b).yes
        val now = changeHeld(b)
        closedAtTheChange(b)
        yes.tap.press(emptyMap())
        b.m.onSnapshot(b.api.snapshot)
        assertEquals(0, removals(b), "the kept answer removes nothing")
        assertFalse(b.screens.actions.removeHeldAsked, "the bed: the question closed")

        val q = opened(b)
        assertTrue(shows(q, IphoneText.of(now.removeLine)), "the body is the new account's line of what is lost")
        assertEquals(0, removals(b), "opening it removes nothing")
        q.yes.tap.press(emptyMap())
        b.m.onSnapshot(b.api.snapshot)
        assertEquals(1, removals(b), "the engine's removal asked once")
        assertNull(heldNow(b), "the new account removed")
        q.yes.tap.press(emptyMap())
        b.m.onSnapshot(b.api.snapshot)
        assertEquals(1, removals(b), "once")
        b.crashes.none()
    }

    private fun heldOn(api: Ends) = (api.snapshot.entry as? EntryScreen.FirstRun)?.heldAsOperator

    private fun heldOnFirstScreen(): Pair<Ends, IphoneTrustModel> {
        val api = Ends(fake(FakeScene.VAULTS))
        val m = model(api)
        api.fake.script.handoverMadeThisAccountTheOperator()
        m.onSnapshot(api.snapshot)
        assertNotNull(heldOn(api), "the bed: the first screen holds the operator's account")
        return api to m
    }

    /** Attack: the model's removal call, given a changed account, starts a job or leaves the question standing. */
    @Test
    fun atTheModelAChangedAccountGivesNoJobAndClosesTheQuestion() {
        val (api, m) = heldOnFirstScreen()
        m.askRemoveHeldOperator()
        assertTrue(m.removeHeldAsked.value, "the bed: asked")
        val before = assertNotNull(heldOn(api))
        val h = assertNotNull(api.fake.script.heldAsOperator)
        api.fake.script.heldAsOperator = FakeScript.HeldOperator("other@example.com", h.serverName, h.origin, unsentChanges = 3)
        api.fake.entry.startOver()
        assertNotEquals<Any?>(before, heldOn(api), "the bed: the held account changed")

        assertNull(m.removeHeldOperatorAnswering {}, "no job")
        assertFalse(m.removeHeldAsked.value, "the question closed")
        assertNull(m.removeHeldOperatorAnswering {}, "the call after it: no job")
        assertEquals(0, api.count("removeHeld"), "nothing asked of the engine")
        assertNotNull(heldOn(api), "the new account still held")
    }

    /** Attack: an account that did not change is not removed, or removed twice. */
    @Test
    fun anUnchangedAccountIsRemovedOnce() {
        val b = bed()
        val q = opened(b)
        q.yes.tap.press(emptyMap())
        b.m.onSnapshot(b.api.snapshot)
        assertEquals(1, removals(b), "removed once")
        assertNull(heldNow(b), "none held")
        assertFalse(b.screens.actions.removeHeldAsked, "the question closed")
        q.yes.tap.press(emptyMap())
        b.m.onSnapshot(b.api.snapshot)
        assertEquals(1, removals(b), "not again")
        b.crashes.none()

        val (api, m) = heldOnFirstScreen()
        m.askRemoveHeldOperator()
        assertNotNull(m.removeHeldOperatorAnswering {}, "the model: a job for the account asked about")
        assertEquals(1, api.count("removeHeld"), "the model: removed once")
        assertNull(m.removeHeldOperatorAnswering {}, "the model: no second job")
        assertEquals(1, api.count("removeHeld"), "the model: once")
    }

    /** Attack: an answer for a held account that is gone asks the engine, or leaves the question open. */
    @Test
    fun aHeldAccountGoneUnderTheQuestionAsksNothingAndClosesIt() {
        val (api, m) = heldOnFirstScreen()
        m.askRemoveHeldOperator()
        assertTrue(m.removeHeldAsked.value, "the bed: asked")
        api.fake.script.heldAsOperator = null
        api.fake.entry.startOver()
        assertNull(heldOn(api), "the bed: none held")

        assertNull(m.removeHeldOperatorAnswering {}, "no job")
        assertFalse(m.removeHeldAsked.value, "the question closed")
        assertNull(m.removeHeldOperatorAnswering {}, "no job after it")
        assertEquals(0, api.count("removeHeld"), "nothing asked of the engine")
    }
}
