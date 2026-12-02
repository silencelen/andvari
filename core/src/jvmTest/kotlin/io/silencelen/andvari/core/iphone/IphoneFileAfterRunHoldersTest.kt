package io.silencelen.andvari.core.iphone

import java.util.IdentityHashMap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** What holds the file a run ended with: the form's one waiting file until the take, and nothing after it. */
class IphoneFileAfterRunHoldersTest {
    /**
     * Every path from [root] that reaches [file] or its bytes, walked by reflection with bounds; the model is not walked
     * (it holds no file of a run).
     */
    private fun holders(root: Any, file: IphoneFile): List<String> {
        val hits = ArrayList<String>()
        val seen = IdentityHashMap<Any, Boolean>()
        fun walk(o: Any?, depth: Int, path: String) {
            if (o == null || depth > 10 || seen.size > 20_000 || hits.size > 50) return
            if (o === file) hits += path
            if (o === file.bytes) {
                hits += "$path (the bytes)"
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
    fun theFormHoldsTheFileOnceUntilTheTakeAndNothingAfter() {
        val b = RowsBed()
        val form = IphoneForm(b.m, null, {}, {})
        var kept: IphoneRun? = null
        fun list() = form.list("holders", false, false, false) {
            listOf(form.press("p", IphoneText.Plain("p"), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, r -> kept = r })
        }
        val tap = b.row<IphoneRow.Press>(list(), "p").tap
        tap.press(emptyMap())
        val file = IphoneFile(byteArrayOf(9, 8, 7), "held.bin")
        val run = assertNotNull(kept)
        run.doneWithFile(file)
        kept = null
        assertEquals(emptyList(), holders(run, file).filter { "waitingFile" !in it }, "the run reaches it only through its form")
        assertEquals(emptyList(), holders(tap, file).filter { "waitingFile" !in it }, "the tap reaches it only through its form")
        val l = list()
        val fromForm = holders(form, file)
        assertEquals(1, fromForm.count { !it.endsWith("(the bytes)") }, "one holder of the file: $fromForm")
        assertTrue(fromForm.all { it.startsWith("root.waitingFile") }, "only the form's waiting file: $fromForm")
        assertTrue(holders(l, file).isNotEmpty(), "the walker reaches it from the list")
        assertTrue(holders(l, file).all { "waitingFile" in it }, "the list reaches it only through the form: ${holders(l, file)}")
        assertSame(file, l.takeFile())
        assertEquals(emptyList(), holders(form, file), "the form holds nothing after the take")
        assertEquals(emptyList(), holders(l, file), "the list holds nothing after the take")
        assertEquals(emptyList(), holders(run, file), "the run holds nothing after the take")
        assertEquals(emptyList(), holders(tap, file), "the tap holds nothing after the take")
        b.crashes.none()
    }
}
