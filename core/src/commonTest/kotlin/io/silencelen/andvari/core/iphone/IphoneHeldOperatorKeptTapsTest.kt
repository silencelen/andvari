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
 * An account held as its server's operator is removed from the phone only by a tap read from a list that showed that
 * account's own lines: the notice's line, and in the question the line of what is lost. The two presses that lead to a
 * removal carry a mark of those lines in their ids, so a tap kept from a list that showed another account's lines finds
 * no row of its id in the fresh list and does nothing, in any order.
 */
class IphoneHeldOperatorKeptTapsTest {
    private val held = "firstRun.heldOperator"
    private val ask = "firstRun.heldOperator.ask"
    private val actionPrefix = "firstRun.heldOperator.remove."
    private val yesPrefix = "firstRun.heldOperator.ask.remove."
    private val removal = "removeHeldOperatorAccount"

    private fun heldNow(b: RowsBed): HeldOperatorAccount? = (b.api.snapshot.entry as? EntryScreen.FirstRun)?.heldAsOperator

    private fun removals(b: RowsBed): Int = b.api.asked.count { it == removal }

    private fun bed(email: String = "held@example.com", unsent: Int = 0): RowsBed {
        val b = RowsBed(FakeScene.FIRST_RUN)
        b.api.fake.script.heldAsOperator = FakeScript.HeldOperator(email, "Held", "https://held.example.com", unsent)
        b.api.fake.entryFlow.reset(null, null, null, false)
        b.api.fake.publish()
        b.m.onSnapshot(b.api.snapshot)
        assertNotNull(heldNow(b), "the bed: an operator account held")
        return b
    }

    /** Another account comes to be held: another address, another count of unsent changes. */
    private fun change(b: RowsBed, email: String = "other@example.com", unsent: Int = 5): HeldOperatorAccount {
        val before = assertNotNull(heldNow(b))
        b.api.fake.script.heldAsOperator = FakeScript.HeldOperator(email, "Held", "https://held.example.com", unsent)
        b.api.fake.entry.startOver()
        b.m.onSnapshot(b.api.snapshot)
        val now = assertNotNull(heldNow(b), "the bed: an account held")
        assertNotEquals<Any?>(before, now, "the bed: the held account changed")
        return now
    }

    private fun action(l: IphoneRowList, b: RowsBed): IphoneRow.Press = assertNotNull(b.row<IphoneRow.Notice>(l, held).action, "the notice's action")

    private class Kept(val action: IphoneTap, val yes: IphoneTap, val no: IphoneTap)

    /** One list read with the question open, and the three taps kept from it. */
    private fun openedAndKept(b: RowsBed): Kept {
        action(b.screens.rows, b).tap.press(emptyMap())
        assertTrue(b.screens.actions.removeHeldAsked, "the bed: the question is open")
        val list = b.screens.rows
        val q = b.row<IphoneRow.Ask>(list, ask)
        return Kept(action(list, b).tap, q.yes.tap, q.no.tap)
    }

    /** A press with no list read between: the tap goes to the form and the model gets the snapshot after it. */
    private fun pressNoRead(b: RowsBed, tap: IphoneTap) {
        tap.press(emptyMap())
        b.m.onSnapshot(b.api.snapshot)
    }

    /** Every order of one, two and three of the letters A (action), Y (danger answer), N (cancel): 39 in all. */
    private fun orders(): List<String> {
        val out = ArrayList<String>()
        var level = listOf("")
        for (len in 1..3) {
            level = level.flatMap { o -> listOf("A", "Y", "N").map { o + it } }
            out += level
        }
        return out
    }

    private fun play(b: RowsBed, k: Kept, order: String) {
        for (c in order) pressNoRead(b, if (c == 'A') k.action else if (c == 'Y') k.yes else k.no)
    }

    /** Attack: taps kept for one held account, pressed in any order after another account came to be held. */
    @Test
    fun keptTapsOfAnotherAccountsListRemoveNothingInAnyOrder() {
        val all = orders()
        assertEquals(39, all.size, "the bed: 39 orders")
        for (order in all) {
            val b = bed()
            val k = openedAndKept(b)
            val now = change(b)
            play(b, k, order)
            assertEquals(0, removals(b), "order $order removes nothing")
            assertEquals(now, heldNow(b), "order $order: the new account still held")
            b.crashes.none()
        }
    }

    /** Attack: with an account that did not change, the kept taps remove nothing or remove more than once. */
    @Test
    fun keptTapsOfTheSameAccountRemoveWhereTheAnswerIsPressedOpenOnce() {
        for (order in orders()) {
            val b = bed()
            val k = openedAndKept(b)
            var open = true
            var expected = 0
            for (c in order) {
                when (c) {
                    'A' -> if (expected == 0) open = true
                    'N' -> open = false
                    else -> if (open && expected == 0) {
                        expected = 1
                        open = false
                    }
                }
            }
            play(b, k, order)
            assertEquals(expected, removals(b), "order $order")
            if (expected == 1) assertNull(heldNow(b), "order $order: removed") else assertNotNull(heldNow(b), "order $order: still held")
            b.crashes.none()
        }
    }

    private fun marks(b: RowsBed): Pair<String, String> {
        val list = b.screens.rows
        val a = action(list, b).id
        assertTrue(a.startsWith(actionPrefix), "the action's id: $a")
        if (!b.screens.actions.removeHeldAsked) action(list, b).tap.press(emptyMap())
        val y = b.row<IphoneRow.Ask>(b.screens.rows, ask).yes.id
        assertTrue(y.startsWith(yesPrefix), "the danger answer's id: $y")
        return a.removePrefix(actionPrefix) to y.removePrefix(yesPrefix)
    }

    /** Attack: the mark is empty, not the same in both ids, not stable, or blind to the address or the count. */
    @Test
    fun theMarkStandsForTheLinesShown() {
        val b = bed()
        val (a1, y1) = marks(b)
        assertTrue(a1.isNotEmpty() && a1.all { it in '0'..'9' || it in 'a'..'z' }, "a mark of digits and small letters: $a1")
        assertEquals(a1, y1, "the same mark in both ids")
        val (a2, y2) = marks(b)
        assertEquals(a1 to y1, a2 to y2, "the same for a second read")
        assertEquals(a1, marks(bed()).first, "the same in another world with the same account")

        val byAddress = bed()
        change(byAddress, "other@example.com", 0)
        assertNotEquals(a1, marks(byAddress).first, "another address, another mark")

        val byCount = bed()
        change(byCount, "held@example.com", 5)
        assertNotEquals(a1, marks(byCount).first, "another count of unsent changes, another mark")
        b.crashes.none()
    }

    /** Attack: after the change and a fresh read, the fresh taps open the old line, or remove nothing or twice. */
    @Test
    fun freshTapsAfterTheChangeRemoveTheNewAccountOnce() {
        val b = bed()
        openedAndKept(b)
        val now = change(b)
        action(b.screens.rows, b).tap.press(emptyMap())
        assertTrue(b.screens.actions.removeHeldAsked, "the question is open")
        val q = b.row<IphoneRow.Ask>(b.screens.rows, ask)
        val shown = q.body.map { (it as IphoneRow.Line).text.shown() }
        assertEquals(listOf(IphoneText.of(now.removeLine).shown()), shown, "the new account's line of what is lost")
        assertEquals(0, removals(b), "opening removes nothing")
        pressNoRead(b, q.yes.tap)
        assertEquals(1, removals(b), "removed once")
        assertNull(heldNow(b), "the new account removed")
        pressNoRead(b, q.yes.tap)
        assertEquals(1, removals(b), "not again")
        b.crashes.none()
    }

    /** Attack: two rows of the first screen share an id, with the question open or closed. */
    @Test
    fun noIdTwiceOnTheFirstScreen() {
        val b = bed()
        val closed = b.all(b.screens.rows).map { it.id }
        assertEquals(closed.size, closed.toSet().size, "closed: $closed")
        action(b.screens.rows, b).tap.press(emptyMap())
        assertTrue(b.screens.actions.removeHeldAsked, "the bed: the question is open")
        val open = b.all(b.screens.rows).map { it.id }
        assertTrue(ask in open, "the bed: the question drawn")
        assertEquals(open.size, open.toSet().size, "open: $open")
        b.crashes.none()
    }
}
