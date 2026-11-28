package io.silencelen.andvari.core.app.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** The readings helper the side-by-side tests compare the engine and the fake with: one reading per `+=`, compared as a list. */
class ReadingsTest {
    private fun readings(vararg each: Any?): Readings = Readings().also { r -> each.forEach { r += it } }

    @Test fun aListAddedWithPlusAssignIsOneReading() {
        val r = Readings()
        r += "a"
        r += listOf("b", "c")
        r += null
        assertEquals(3, r.size, "the member += adds the list as one reading, not its elements")
        assertEquals("a", r[0])
        assertEquals(listOf("b", "c"), r[1])
        assertEquals(null, r[2])
    }

    @Test fun twoReadingsOfTheSameContentAreEqualWithEqualHashCodes() {
        val one = readings("a", listOf(true, 2), null)
        val two = readings("a", listOf(true, 2), null)
        assertEquals(one, two)
        assertEquals(two, one)
        assertEquals(one.hashCode(), two.hashCode())
        assertEquals<List<Any?>>(one, two)
        assertNotEquals(one, readings("a", listOf(true, 2)), "a reading fewer")
        assertNotEquals(one, readings(listOf(true, 2), "a", null), "the same readings in another order")
        assertNotEquals(readings("a", listOf(true, 2)), one)
    }

    @Test fun readingsEqualAPlainListOfTheSameContentInBothDirections() {
        val r = readings("a", listOf("b", "c"), 3)
        val plain: List<Any?> = listOf("a", listOf("b", "c"), 3)
        assertTrue(r == plain, "readings equal a plain list")
        assertTrue(plain == r, "a plain list equals readings")
        assertEquals(plain, r)
        assertEquals<List<Any?>>(r, plain)
        assertEquals(plain.hashCode(), r.hashCode(), "the list hash code, so the two agree")
        assertTrue(r == r.toList() && r.toList() == r)
        assertTrue(Readings() == emptyList<Any?>() && emptyList<Any?>() == Readings())
        val flattened: List<Any?> = listOf("a", "b", "c", 3)
        assertFalse(r == flattened || flattened == r, "the list is one reading, not three")
        assertFalse(r.equals(setOf("a", listOf("b", "c"), 3)), "a set is no list")
    }

    @Test fun readingsPrintTheirContent() {
        assertEquals("[a, [b, c], null, 3]", readings("a", listOf("b", "c"), null, 3).toString())
        assertEquals("[]", Readings().toString())
        val r = readings(true)
        assertEquals("the readings: [true]", "the readings: $r")
    }
}
