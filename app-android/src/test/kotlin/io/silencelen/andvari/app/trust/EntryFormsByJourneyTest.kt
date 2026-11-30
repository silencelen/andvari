package io.silencelen.andvari.app.trust

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * What a person typed on a signed-out screen stays with the journey it was typed in ([io.silencelen.andvari.core.app.EntryScreen.journey]).
 * One composable is drawn per screen class, and its fields are held in `remember`; a screen of the same class for
 * another server (a register link tapped over an open sign-up form, or Back from it) would show the other server's
 * text, and one press would send it there. The router keys the whole `when` by the journey, so every field below it is
 * dropped when the journey changes and kept while it stays. This module draws no composable in its tests, so the rule
 * is pinned on the source.
 */
class EntryFormsByJourneyTest {
    private val dir = File("src/main/kotlin/io/silencelen/andvari/app/trust")
    private val router = File(dir, "EntryScreens.kt").readText()

    /** The router's body, without blank lines and line comments. */
    private fun routerBody(): List<String> {
        val head = "internal fun EntryScreens(model: TrustModel, s: AppSnapshot, screen: EntryScreen) {"
        val a = router.indexOf(head)
        assertTrue(a > -1, "the router is where it was")
        val b = router.indexOf("\n}\n", a)
        assertTrue(b > a)
        return router.substring(a + head.length, b).lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("//") }
    }

    @Test fun theRoutersWholeWhenStandsInsideAKeyOfTheJourney() {
        val body = routerBody()
        assertEquals("key(screen.journey) {", body.first(), "the router opens with the journey's key")
        assertEquals("when (screen) {", body[1], "and the whole when stands inside it")
        assertEquals(listOf("}", "}"), body.takeLast(2), "the when ends, then the key, and nothing follows")
        assertEquals(1, body.count { it.startsWith("when (screen)") })
        assertTrue(router.contains("import androidx.compose.runtime.key\n"))
    }

    /** The files that hold a composable the router draws. */
    private fun entryFiles(): List<File> {
        val drawn = Regex("""-> (\w+)\(""").findAll(routerBody().joinToString("\n")).map { it.groupValues[1] }.toSet()
        assertTrue(drawn.size > 25, "$drawn")
        val files = dir.listFiles()!!.filter { it.name.endsWith(".kt") }.filter { f ->
            val text = f.readText()
            drawn.any { Regex("""fun $it\(""").containsMatchIn(text) }
        }
        val found = files.flatMap { f -> drawn.filter { Regex("""fun $it\(""").containsMatchIn(f.readText()) } }.toSet()
        assertEquals(drawn, found, "every composable the router draws is found in this folder")
        return files
    }

    @Test fun noEntryComposableKeepsTypedTextOutsideTheRouter() {
        val files = entryFiles()
        assertTrue(files.any { it.name == "AccountEntryScreens.kt" })
        for (f in files) {
            val text = f.readText()
            assertFalse(Regex("""rememberSaveable\s*[({<]""").containsMatchIn(text) || text.contains("import androidx.compose.runtime.saveable"),
                "${f.name}: typed text never enters saved state, which outlives the router's key")
            for (line in text.lines().filter { it.contains("mutableStateOf(\"\")") }) {
                assertTrue(line.contains("by remember"), "${f.name}: a typed field is the composable's own: $line")
            }
        }
        // The model holds no typed field of an entry screen: one held there would outlive a change of journey.
        val model = File(dir, "TrustModel.kt").readText()
        for (held in listOf("MutableStateFlow(\"\")", "MutableStateFlow<String>", "MutableStateFlow<String?>", "mutableStateOf(\"\")", "mutableStateOf<String")) {
            assertFalse(model.contains(held), "the model holds no text a person types: $held")
        }
    }
}
