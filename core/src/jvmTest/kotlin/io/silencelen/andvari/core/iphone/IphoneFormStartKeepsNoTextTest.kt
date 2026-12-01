package io.silencelen.andvari.core.iphone

import java.util.IdentityHashMap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * After an input's start was asked, neither its row nor the form holds the text it answered. The readers here make the
 * text at the call from a literal of their own code and capture nothing, so that a hit can only be a copy kept.
 */
class IphoneFormStartKeepsNoTextTest {
    private val word = "held-start-5"

    /**
     * Where [root] reaches [word], walked by reflection with bounds: the model is not walked (it holds no row and no
     * reader), the form is.
     */
    private fun keeps(root: Any?, word: String): String? {
        val seen = IdentityHashMap<Any, Boolean>()
        fun walk(o: Any?, depth: Int, path: String): String? {
            if (o == null || depth > 10 || seen.size > 5_000) return null
            if (o is String) return if (o == word) "$path (the text)" else null
            if (o is IphoneTrustModel || o is Number || o is Boolean || o is Enum<*>) return null
            if (seen.put(o, true) != null) return null
            if (o is Map<*, *>) {
                for ((k, v) in o) {
                    walk(k, depth + 1, "$path[k]")?.let { return it }
                    walk(v, depth + 1, "$path[v]")?.let { return it }
                }
                return null
            }
            if (o is Collection<*>) {
                for (e in o) walk(e, depth + 1, "$path[e]")?.let { return it }
                return null
            }
            if (o.javaClass.name.startsWith("java.")) return null
            var c: Class<*>? = o.javaClass
            while (c != null && c != Any::class.java) {
                for (fl in c.declaredFields) {
                    if (java.lang.reflect.Modifier.isStatic(fl.modifiers) || !fl.trySetAccessible()) continue
                    walk(fl.get(o), depth + 1, "$path.${fl.name}")?.let { return it }
                }
                c = c.superclass
            }
            return null
        }
        return walk(root, 0, "root")
    }

    /** Attack: the form or the row keeping the answer of a start (for a plain input or a secret one) after the ask. */
    @Test
    fun afterTheAskTheRowAndTheFormHoldNoText() {
        val b = RowsBed()
        val form = IphoneForm(b.m, null, {}, {})
        val list = form.list("start:held", false, false, false) {
            listOf(
                form.input("name", IphoneText.Plain("name"), IphoneInputKind.PLAIN, false, false, false, true, null) { "held-start-5" },
                form.input("pw", IphoneText.Plain("pw"), IphoneInputKind.PASSWORD, false, true, false, false, null) { "held-start-5" },
            )
        }
        val rows = list.rows.filterIsInstance<IphoneRow.Input>()
        assertEquals(2, rows.size, "the bed: two inputs")
        for (r in rows) assertEquals(word, assertNotNull(r.start, "${r.id}: a start").start(), "${r.id}: the bed: the start answers")
        for (r in rows) assertNull(keeps(r, word), "${r.id}: the row holds no text")
        assertNull(keeps(form, word), "the form holds no text")
        assertNull(keeps(list, word), "the list holds no text")
        b.crashes.none()
    }

    /** The walker's own bed: through a row it finds a text the form keeps, and one a reader the form keeps holds. */
    @Test
    fun theWalkerFindsATextHeldThroughTheRow() {
        val b = RowsBed()
        val form = IphoneForm(b.m, null, {}, {})
        val held = listOf("held-start-6")
        val list = form.list("start:walker", false, false, false) {
            listOf(
                form.input("e", IphoneText.Plain("e"), IphoneInputKind.PLAIN, false, false, false, true, null) { held.size.toString() },
            )
        }
        val row = list.rows.filterIsInstance<IphoneRow.Input>().single()
        assertNotNull(keeps(row, "held-start-6"), "a text a kept reader captures")
        form.typed("e", "held-start-7")
        assertNotNull(keeps(row, "held-start-7"), "an echoed text the form keeps")
    }
}
