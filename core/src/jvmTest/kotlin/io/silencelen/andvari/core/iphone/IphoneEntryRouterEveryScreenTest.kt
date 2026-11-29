package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.EntryScreen
import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The iPhone app's entry router (`app-ios/Andvari/Views/Entry/EntryRouter.swift`) against the shared code's entry
 * screens: every screen has a case of its own that draws the view of the screen's name, every such view has its file
 * (`<Name>EntryView.swift`, with `struct <Name>EntryView: View` over `let screen: EntryScreen.<Name>`), and the router
 * names no screen the shared code does not have. Swift cannot be compiled here, so this is what keeps the router whole
 * when a screen is added.
 */
class IphoneEntryRouterEveryScreenTest {
    /**
     * The subclasses of [EntryScreen]. Its constructor is private, so every subclass is a class nested in it: the nested
     * classes whose superclass is [EntryScreen] are all of them (this module has no Kotlin reflection, which
     * `sealedSubclasses` would need).
     */
    private val screens: Set<String> = EntryScreen::class.java.declaredClasses
        .filter { it.superclass == EntryScreen::class.java }
        .map { it.simpleName }
        .toSet()

    private val entryFolder: File = run {
        var dir: File? = File("").absoluteFile
        while (dir != null) {
            val folder = File(dir, "app-ios/Andvari/Views/Entry")
            if (folder.isDirectory) return@run folder
            dir = dir.parentFile
        }
        fail("no app-ios/Andvari/Views/Entry above ${File("").absolutePath}")
    }

    /** The Swift source with its comments taken out, so that a case written in a comment counts for nothing. */
    private fun code(file: File): String =
        file.readText()
            .replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), " ")
            .replace(Regex("""//[^\n]*"""), " ")

    private val router: String by lazy { code(File(entryFolder, "EntryRouter.swift")) }

    /** Every case of the router that matches an entry screen: the bound name, the screen, the view it draws, its argument. */
    private val drawnCases = Regex("""\bcase\s+let\s+(\w+)\s+as\s+EntryScreen\.(\w+)\s*:\s*(\w+)EntryView\(\s*screen:\s*(\w+)\s*,""")

    @Test
    fun theShapeIsKnown() {
        assertTrue(screens.size >= 2, "found only $screens as entry screens")
        assertTrue("FirstRun" in screens, "the first screen is not among $screens")
    }

    @Test
    fun everyScreenHasItsOwnCase() {
        val cased = drawnCases.findAll(router)
            .filter { it.groupValues[2] == it.groupValues[3] && it.groupValues[1] == it.groupValues[4] }
            .map { it.groupValues[2] }
            .toList()
        val missing = screens - cased.toSet()
        assertTrue(missing.isEmpty(), "entry screens with no case of their own in EntryRouter.swift: ${missing.sorted()}")
        val twice = cased.groupingBy { it }.eachCount().filterValues { it > 1 }.keys
        assertTrue(twice.isEmpty(), "entry screens with more than one case: ${twice.sorted()}")
    }

    @Test
    fun everyCaseOfTheRouterDrawsTheViewOfItsScreen() {
        val cases = Regex("""\bcase\b[^:\n]*\bEntryScreen\.\w+""").findAll(router).count()
        val drawn = drawnCases.findAll(router)
            .count { it.groupValues[2] == it.groupValues[3] && it.groupValues[1] == it.groupValues[4] }
        assertTrue(cases == drawn, "$cases cases name an entry screen, but only $drawn draw the view of their own screen")
    }

    @Test
    fun theRouterNamesNoScreenThatDoesNotExist() {
        val named = Regex("""\bEntryScreen\.(\w+)""").findAll(router).map { it.groupValues[1] }.toSet()
        val unknown = named - screens
        assertTrue(unknown.isEmpty(), "EntryRouter.swift names entry screens the shared code does not have: ${unknown.sorted()}")
    }

    @Test
    fun everyScreenHasItsViewFile() {
        val wrong = screens.sorted().mapNotNull { name ->
            val file = File(entryFolder, "${name}EntryView.swift")
            if (!file.isFile) return@mapNotNull "$name: no ${file.name}"
            val source = code(file)
            when {
                !Regex("""\bstruct\s+${name}EntryView\s*:\s*View\b""").containsMatchIn(source) ->
                    "$name: ${file.name} declares no struct ${name}EntryView: View"
                !Regex("""\blet\s+screen\s*:\s*EntryScreen\.$name\b(?!\.)""").containsMatchIn(source) ->
                    "$name: ${file.name} takes no screen: EntryScreen.$name"
                !Regex("""@ObservedObject\s+var\s+model\s*:\s*IphoneModel\b""").containsMatchIn(source) ->
                    "$name: ${file.name} takes no model: IphoneModel"
                else -> null
            }
        }
        assertTrue(wrong.isEmpty(), "entry screens whose view file breaks the names: $wrong")
    }
}
