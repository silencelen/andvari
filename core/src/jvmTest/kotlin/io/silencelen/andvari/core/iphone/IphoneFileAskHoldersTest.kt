package io.silencelen.andvari.core.iphone

import java.util.IdentityHashMap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** What holds the bytes of a file the phone read for a press that asks one: nothing of the form once its action returned. */
class IphoneFileAskHoldersTest {
    /** Every path from [root] that reaches [bytes], walked by reflection with bounds; the model is not walked. */
    private fun holders(root: Any, bytes: ByteArray): List<String> {
        val hits = ArrayList<String>()
        val seen = IdentityHashMap<Any, Boolean>()
        fun walk(o: Any?, depth: Int, path: String) {
            if (o == null || depth > 10 || seen.size > 20_000 || hits.size > 50) return
            if (o === bytes) {
                hits += path
                return
            }
            if (o is IphoneTrustModel || o is String || o is Number || o is Boolean || o is Enum<*> || o is ByteArray) return
            if (seen.put(o, true) != null) return
            if (o is Map<*, *>) {
                for ((k, v) in o) {
                    walk(k, depth + 1, "$path[k]")
                    walk(v, depth + 1, "$path[v]")
                }
                return
            }
            if (o is Collection<*>) {
                for (e in o) walk(e, depth + 1, "$path[e]")
                return
            }
            if (o is Array<*>) {
                for (e in o) walk(e, depth + 1, "$path[e]")
                return
            }
            if (o.javaClass.name.startsWith("java.")) return
            var c: Class<*>? = o.javaClass
            while (c != null && c != Any::class.java) {
                for (fl in c.declaredFields) {
                    if (java.lang.reflect.Modifier.isStatic(fl.modifiers) || !fl.trySetAccessible()) continue
                    walk(fl.get(o), depth + 1, "$path.${fl.name}")
                }
                c = c.superclass
            }
        }
        walk(root, 0, "root")
        return hits
    }

    @Test
    fun nothingHoldsTheBytesAfterTheActionReturned() {
        val b = RowsBed()
        val form = IphoneForm(b.m, null, {}, {})
        val lengths = ArrayList<Int>()
        var kept: IphoneRun? = null
        fun list() = form.list("asked", false, false, false) {
            listOf(
                form.fileAskPress("a", IphoneText.Plain("a"), null, IphonePressStyle.MAIN, true, { 64L }) { asked, r ->
                    lengths += (asked as IphoneAsked.Read).bytes.size
                    kept = r
                },
            )
        }
        val l = list()
        val tap = b.row<IphoneRow.Press>(l, "a").tap
        val bytes = ByteArray(8) { 3 }
        tap.fileChosen("held.bin", bytes)
        assertEquals(listOf(8), lengths, "the action ran once with the bytes")
        val run = assertNotNull(kept)
        assertTrue(holders(listOf(bytes), bytes).isNotEmpty(), "the walker reaches an array it is shown")
        assertEquals(emptyList(), holders(form, bytes), "the form holds nothing")
        assertEquals(emptyList(), holders(tap, bytes), "the tap holds nothing")
        assertEquals(emptyList(), holders(l, bytes), "the list holds nothing")
        assertEquals(emptyList(), holders(run, bytes), "the run holds nothing")
        run.done()
        val after = list()
        assertEquals(emptyList(), holders(form, bytes), "nor after the end")
        assertEquals(emptyList(), holders(after, bytes), "nor the list read after the end")
        b.crashes.none()
    }
}
