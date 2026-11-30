package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.HeldOperatorAccount
import io.silencelen.andvari.core.app.InviteResult
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScript
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The question "remove this account from this phone" follows the held account it was opened for: once the first screen
 * holds another account, or none, the question closes at that snapshot, so the list read after it never draws the
 * question with another account's line of what is lost. The notice then shows the new account, and only a question
 * asked again from it removes. A snapshot that leaves the held account as it was leaves the question open.
 */
class IphoneHeldOperatorQuestionFollowsTest {
    private val held = "firstRun.heldOperator"
    private val ask = "firstRun.heldOperator.ask"
    private val removal = "removeHeldOperatorAccount"
    private val other = FakeScript.HeldOperator("other@example.com", "Other", "https://other.example.com", 5)

    private fun heldNow(b: RowsBed): HeldOperatorAccount? = (b.api.snapshot.entry as? EntryScreen.FirstRun)?.heldAsOperator

    private fun removals(b: RowsBed): Int = b.api.asked.count { it == removal }

    private fun ids(b: RowsBed): List<String> = b.all(b.screens.rows).map { it.id }

    private fun asked(b: RowsBed): Boolean = b.m.removeHeldAsked.value && b.screens.actions.removeHeldAsked

    private fun notAsked(b: RowsBed): Boolean = !b.m.removeHeldAsked.value && !b.screens.actions.removeHeldAsked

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
        assertTrue(asked(b), "the bed: the question is open")
        return b.row(b.screens.rows, ask)
    }

    /** The first screen drawn anew with [w] held, and the model given that snapshot. */
    private fun follow(b: RowsBed, w: FakeScript.HeldOperator?) {
        b.api.fake.script.heldAsOperator = w
        b.api.fake.entry.startOver()
        b.m.onSnapshot(b.api.snapshot)
    }

    private fun shows(q: IphoneRow.Ask, line: IphoneText): Boolean =
        q.body.any { it is IphoneRow.Line && it.text.shown() == line.shown() }

    /** Attack: the question left open after another account came to be held, drawn with that account's line. */
    @Test
    fun anotherHeldAccountClosesTheQuestionAtTheChange() {
        val b = bed()
        opened(b)
        val before = assertNotNull(heldNow(b))
        val calls = b.calls
        follow(b, other)
        val now = assertNotNull(heldNow(b), "the bed: another account held")
        assertNotSame(before, now, "the bed: the held account changed")
        assertEquals("other@example.com", now.email, "the bed: the new address")

        assertTrue(b.calls > calls, "the rows were told of the change")
        assertTrue(notAsked(b), "the question closed at the change")
        assertTrue(ask !in ids(b), "no question row: ${ids(b)}")
        assertEquals(IphoneText.of(now.line).shown(), b.row<IphoneRow.Notice>(b.screens.rows, held).text.shown(), "the notice shows the new account's line")
        assertEquals(0, removals(b), "nothing removed")
        assertSame(now, heldNow(b), "the new account still held")
        b.crashes.none()
    }

    /** Attack: the question asked again shows the old line, or its answer removes nothing, the old account, or twice. */
    @Test
    fun askedAgainFromTheNoticeTheQuestionRemovesTheNewAccountOnce() {
        val b = bed()
        val before = assertNotNull(heldNow(b))
        opened(b)
        follow(b, other)
        val now = assertNotNull(heldNow(b))
        assertTrue(notAsked(b), "the bed: the question closed at the change")

        val q = opened(b)
        assertTrue(shows(q, IphoneText.of(now.removeLine)), "the body is the new account's line of what is lost")
        assertFalse(shows(q, IphoneText.of(before.removeLine)), "not the old account's line")
        assertTrue(q.yes.enabled, "the danger answer enabled")
        assertEquals(0, removals(b), "opening it removes nothing")
        q.yes.tap.press(emptyMap())
        b.m.onSnapshot(b.api.snapshot)
        assertEquals(1, removals(b), "the engine's removal asked once")
        assertNull(heldNow(b), "the new account removed")
        assertTrue(notAsked(b), "the question closed")
        q.yes.tap.press(emptyMap())
        b.m.onSnapshot(b.api.snapshot)
        assertEquals(1, removals(b), "once")
        b.crashes.none()
    }

    /** Attack: a snapshot that leaves the held account as it was closes the question, or its answer then removes nothing. */
    @Test
    fun aSnapshotThatLeavesTheHeldAccountAsItWasLeavesTheQuestionOpen() {
        val b = bed()
        opened(b)
        val before = assertNotNull(heldNow(b))

        follow(b, b.api.fake.script.heldAsOperator)
        assertSame(before, heldNow(b), "the bed: the first screen drawn anew holds the same account")
        assertTrue(asked(b), "still asked after the first screen was drawn anew")

        b.api.fake.script.forceNext(InviteResult.STALE)
        b.api.fake.script.holdNext()
        b.crashes.scope.launch { b.api.fake.openAppLink("andvari://held") }
        assertTrue(b.api.snapshot.busy, "the bed: the engine is busy")
        b.m.onSnapshot(b.api.snapshot)
        assertTrue(asked(b), "still asked while the engine is busy")
        b.api.fake.script.releaseHold()
        assertFalse(b.api.snapshot.busy, "the bed: the engine is free again")
        b.m.onSnapshot(b.api.snapshot)
        assertSame(before, heldNow(b), "the bed: the same account")
        assertTrue(asked(b), "still asked once the engine is free")

        val q = b.row<IphoneRow.Ask>(b.screens.rows, ask)
        assertTrue(shows(q, IphoneText.of(before.removeLine)), "the body is the account's line of what is lost")
        assertTrue(q.yes.enabled, "the danger answer enabled")
        q.yes.tap.press(emptyMap())
        b.m.onSnapshot(b.api.snapshot)
        assertEquals(1, removals(b), "the account removed once")
        assertNull(heldNow(b), "none held")
        q.yes.tap.press(emptyMap())
        b.m.onSnapshot(b.api.snapshot)
        assertEquals(1, removals(b), "not again")
        b.crashes.none()
    }

    /** Attack: the question left open when the held account is gone. */
    @Test
    fun aHeldAccountGoneUnderTheQuestionClosesIt() {
        val b = bed()
        val yes = opened(b).yes
        follow(b, null)
        assertNull(heldNow(b), "the bed: none held")
        assertTrue(notAsked(b), "the question closed")
        assertTrue(ask !in ids(b) && held !in ids(b), "neither the question nor the notice: ${ids(b)}")
        yes.tap.press(emptyMap())
        b.m.onSnapshot(b.api.snapshot)
        assertEquals(0, removals(b), "nothing removed")
        b.crashes.none()
    }
}
