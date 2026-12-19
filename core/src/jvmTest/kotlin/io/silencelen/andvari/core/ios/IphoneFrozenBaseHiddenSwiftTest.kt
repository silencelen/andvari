package io.silencelen.andvari.core.ios

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * While a sheet stands over the vault list, the frozen list under it leaves the accessibility tree with its whole bar.
 * The bar's presses and the search field in its drawer are drawn by UIKit, which SwiftUI's own hiding does not reach,
 * so RowListView hides the navigation stack it is drawn in through `RowHiddenStack`
 * (`app-ios/Andvari/Views/Rows/RowSheetViews.swift`), from its `frozen` alone. That controller sets the navigation
 * controller's view hidden from accessibility from that value each time it joins a parent, appears or is updated; no
 * other code sets that flag; and the one frozen list is the base that RowSheetHost draws under its one sheet, so the
 * hiding holds while a sheet stands and only then. Swift cannot be compiled here, so this reads the sources, with every
 * line that is wholly a comment left out.
 */
class IphoneFrozenBaseHiddenSwiftTest {
    private val root: File = run {
        var dir: File? = File("").absoluteFile
        var steps = 0
        while (dir != null && steps < 64) {
            if (File(dir, "app-ios/project.yml").isFile && File(dir, "core/src").isDirectory) return@run dir
            dir = dir.parentFile
            steps++
        }
        fail("no app-ios/project.yml with core/src above ${File("").absolutePath}")
    }

    private val listView: String by lazy { source(LIST_VIEW) }
    private val sheetViews: String by lazy { source(SHEET_VIEWS) }

    /** Attack: a frozen base whose bar and search field stay listed, or a list hidden by a constant. */
    @Test
    fun theListHidesItsStackFromFrozenExactly() {
        val uses = HIDDEN_STACK_CALL.findAll(listView).toList()
        assertTrue(uses.isNotEmpty(), "RowListView attaches no RowHiddenStack, so a sheet's frozen base keeps its bar's presses and its search field in the accessibility tree.")
        assertEquals(1, uses.size, "RowListView attaches RowHiddenStack ${uses.size} times, at lines ${uses.map { lineOf(listView, it.range.first) }}; it must attach it once, with hidden: frozen.")
        val use = uses.single()
        val at = lineOf(listView, use.range.first)
        val close = closing(listView, use.range.last)
        assertTrue(close > use.range.last, "The call of RowHiddenStack at line $at of RowListView.swift is never closed, so what it is passed cannot be read.")
        val passed = listView.substring(use.range.last + 1, close)
        assertEquals("hidden:frozen", passed.filterNot { it.isWhitespace() }, "RowListView passes RowHiddenStack \"${flat(passed)}\" at line $at; it must pass hidden: frozen, never a constant or another value.")
        assertTrue(AS_BACKGROUND.containsMatchIn(listView), "RowListView does not attach RowHiddenStack as .background { RowHiddenStack(hidden: frozen) } at line $at.")
        val stack = STACK_OPEN.find(listView) ?: fail("RowListView draws no NavigationStack, so RowHiddenStack has no navigation controller above it to hide.")
        val stackOpen = stack.range.last
        val stackClose = closing(listView, stackOpen)
        assertTrue(use.range.first in stackOpen..stackClose, "RowHiddenStack is attached outside RowListView's NavigationStack, at line $at, where no navigation controller stands above it.")
        assertEquals(2, depth(listView, stackOpen, use.range.first), "RowHiddenStack at line $at is not a background of the NavigationStack's root content: it stands inside the bar, a row or another view of the stack.")
        val list = body(listView, LIST_VIEW_HEAD) ?: fail("RowListView.swift declares no struct RowListView: View.")
        assertTrue(FROZEN_STARTS_FALSE.containsMatchIn(listView.substring(list)), "RowListView's frozen does not start false (var frozen = false), so a list drawn live could be hidden from accessibility.")
    }

    /** Attack: the hiding set on the wrong view, from a constant, or at only some of the moments the stack can change. */
    @Test
    fun theControllerSetsTheNavigationControllersViewHiddenFromHidden() {
        val stack = body(sheetViews, STACK_HEAD) ?: fail("RowSheetViews.swift declares no struct RowHiddenStack: UIViewControllerRepresentable, so nothing hides a frozen base's stack at the UIKit level, where its bar is drawn.")
        assertTrue(HIDDEN_LET.containsMatchIn(sheetViews.substring(stack)), "RowHiddenStack has no let hidden: Bool for the list's frozen to set.")
        val update = body(sheetViews, UPDATE_HEAD, stack.first, stack.last + 1) ?: fail("RowHiddenStack has no updateUIViewController, so a new hidden never reaches its controller.")
        val updateText = sheetViews.substring(update)
        val handed = HANDED_ON.find(updateText) ?: fail("RowHiddenStack's update does not hand its hidden to the controller (controller.hidden = hidden).")
        val applied = APPLY_ON_CONTROLLER.find(updateText) ?: fail("RowHiddenStack's update does not call the controller's apply(), so a new hidden is not set on the stack.")
        assertTrue(handed.range.first < applied.range.first, "RowHiddenStack's update calls apply() before it hands its hidden to the controller, so the stack is set from the value before.")

        val controller = body(sheetViews, CONTROLLER_HEAD) ?: fail("RowSheetViews.swift declares no final class RowHiddenStackController: UIViewController, the controller that sets the stack's hiding.")
        val controllerText = sheetViews.substring(controller)
        assertTrue(HIDDEN_STARTS_FALSE.containsMatchIn(controllerText), "RowHiddenStackController's hidden does not start false (var hidden = false), so its stack could be hidden before the list's frozen is read.")
        assertEquals(1, HIDDEN_ASSIGNED.findAll(controllerText).count(), "RowHiddenStackController assigns its hidden somewhere besides its declaration; it may take it only from RowHiddenStack's update.")
        val apply = body(sheetViews, APPLY_HEAD, controller.first, controller.last + 1) ?: fail("RowHiddenStackController has no apply(), the one place that sets the stack's hiding.")
        assertEquals(APPLY_STATEMENT, flat(sheetViews.substring(apply)), "RowHiddenStackController's apply() is not exactly \"$APPLY_STATEMENT\": the view of the navigation controller, which holds the bar, its presses and the search field, hidden from accessibility from hidden.")
        val moved = body(sheetViews, DID_MOVE_HEAD, controller.first, controller.last + 1) ?: fail("RowHiddenStackController does not override didMove(toParent:), so the hiding is not set when it joins the stack.")
        val movedText = sheetViews.substring(moved)
        assertTrue(SUPER_DID_MOVE.containsMatchIn(movedText), "RowHiddenStackController's didMove(toParent:) does not call super.didMove(toParent: parent).")
        assertTrue(BARE_APPLY.containsMatchIn(movedText), "RowHiddenStackController's didMove(toParent:) does not call apply(), so the hiding is not set when it joins the stack.")
        val appeared = body(sheetViews, DID_APPEAR_HEAD, controller.first, controller.last + 1) ?: fail("RowHiddenStackController does not override viewDidAppear, so the hiding is not set when the stack appears.")
        val appearedText = sheetViews.substring(appeared)
        assertTrue(SUPER_DID_APPEAR.containsMatchIn(appearedText), "RowHiddenStackController's viewDidAppear does not call super.viewDidAppear(animated).")
        assertTrue(BARE_APPLY.containsMatchIn(appearedText), "RowHiddenStackController's viewDidAppear does not call apply(), so the hiding is not set when the stack appears.")
        val loaded = body(sheetViews, LOAD_VIEW_HEAD, controller.first, controller.last + 1) ?: fail("RowHiddenStackController does not override loadView, so its own view is not made empty, untouchable and no element.")
        val loadedText = sheetViews.substring(loaded)
        assertTrue(NO_TOUCH.containsMatchIn(loadedText), "RowHiddenStackController's view takes touches: its loadView does not set isUserInteractionEnabled = false.")
        assertTrue(NO_ELEMENT.containsMatchIn(loadedText), "RowHiddenStackController's view can be an element: its loadView does not set isAccessibilityElement = false.")
    }

    /** Attack: another line that hides a live list, or shows a frozen base again, through the same UIKit flag. */
    @Test
    fun nothingElseSetsAccessibilityElementsHidden() {
        val sources = File(root, APP).walkTopDown().filter { it.isFile && it.extension in SOURCE_KINDS }.sortedBy { it.path }.toList()
        val names = sources.map { it.relativeTo(root).invariantSeparatorsPath }
        assertTrue(SHEET_VIEWS in names && LIST_VIEW in names, "The walk of $APP did not read $SHEET_VIEWS and $LIST_VIEW; it read ${names.size} files.")
        val sets = mutableListOf<Found>()
        val overrides = mutableListOf<Found>()
        val others = mutableListOf<Found>()
        sources.forEachIndexed { index, file ->
            val src = code(file.readText())
            for (match in FLAG_ANY.findAll(src)) {
                val start = src.lastIndexOf('\n', match.range.first) + 1
                val end = src.indexOf('\n', match.range.first).let { if (it < 0) src.length else it }
                val line = src.substring(start, end)
                val seen = Found(names[index], match.range.first, lineOf(src, match.range.first), line)
                when {
                    FLAG_SET.containsMatchIn(line) -> sets += seen
                    FLAG_OVERRIDE.containsMatchIn(line) -> overrides += seen
                    else -> others += seen
                }
            }
        }
        assertTrue(others.isEmpty(), "$APP names accessibilityElementsHidden other than by setting it or overriding its getter, which this test cannot read: $others")
        val strayOverrides = overrides.filterNot { it.file == SCAN_CAMERA }
        assertTrue(strayOverrides.isEmpty(), "accessibilityElementsHidden is overridden outside RowScanCamera.swift, whose view keeps the camera's picture out of the tree: $strayOverrides")
        assertTrue(sets.isNotEmpty(), "No line of $APP sets accessibilityElementsHidden: the one that must, RowHiddenStackController's apply() in RowSheetViews.swift, is missing.")
        assertEquals(1, sets.size, "accessibilityElementsHidden is set in ${sets.size} places, and only RowHiddenStackController's apply() may set it: $sets")
        val only = sets.single()
        val controller = body(sheetViews, CONTROLLER_HEAD) ?: fail("RowSheetViews.swift declares no final class RowHiddenStackController: UIViewController, whose apply() is the one line that may set accessibilityElementsHidden.")
        val apply = body(sheetViews, APPLY_HEAD, controller.first, controller.last + 1) ?: fail("RowHiddenStackController has no apply(), the one place that may set accessibilityElementsHidden.")
        assertTrue(only.file == SHEET_VIEWS && only.offset in apply, "The one line that sets accessibilityElementsHidden is not in RowHiddenStackController's apply(): $only")
    }

    /** Attack: a second frozen list, or one built outside the one sheet's host, hidden with no sheet over it. */
    @Test
    fun theFrozenBaseIsBuiltOnceInTheOneSheetsHost() {
        val sources = File(root, APP).walkTopDown().filter { it.isFile && it.extension == "swift" }.sortedBy { it.path }.toList()
        val frozen = mutableListOf<Found>()
        for (file in sources) {
            val name = file.relativeTo(root).invariantSeparatorsPath
            val src = code(file.readText())
            for (call in LIST_VIEW_CALL.findAll(src)) {
                val line = lineOf(src, call.range.first)
                val close = closing(src, call.range.last)
                assertTrue(close > call.range.last, "The call of RowListView at $name:$line is never closed, so what it is passed cannot be read.")
                val passed = src.substring(call.range.last + 1, close)
                if (FROZEN_ARG.containsMatchIn(passed)) frozen += Found(name, call.range.first, line, passed)
            }
        }
        assertTrue(frozen.isNotEmpty(), "No RowListView in $APP is built with frozen:, so no sheet has a frozen base under it.")
        assertEquals(1, frozen.size, "RowListView is built with frozen: in ${frozen.size} places, and only RowSheetHost's base may be: $frozen")
        val base = frozen.single()
        assertEquals(SHEET_VIEWS, base.file, "The frozen RowListView is built outside RowSheetViews.swift: $base")
        assertTrue(FROZEN_TRUE_ARG.containsMatchIn(base.text), "RowSheetHost builds its base as RowListView(${flat(base.text)}); it must pass frozen: true.")
        val host = body(sheetViews, SHEET_HOST_HEAD) ?: fail("RowSheetViews.swift declares no struct RowSheetHost: View, the host of the one sheet.")
        assertTrue(base.offset in host, "The frozen RowListView at line ${base.line} of RowSheetViews.swift is built outside RowSheetHost, the host of the one sheet.")
        val sheets = ANY_SHEET.findAll(sheetViews).toList()
        assertEquals(1, sheets.size, "RowSheetViews.swift presents a sheet in ${sheets.size} places, at lines ${sheets.map { lineOf(sheetViews, it.range.first) }}; RowSheetHost's one .sheet(item:) must be the only one.")
        val presenter = ITEM_SHEET.find(sheetViews) ?: fail("RowSheetViews.swift has no .sheet(item:), the one presenter of Settings and the editors.")
        assertTrue(presenter.range.first in host, "The .sheet(item:) at line ${lineOf(sheetViews, presenter.range.first)} of RowSheetViews.swift is not RowSheetHost's, whose base is the frozen list.")
    }

    /** A line or a call found in [file], at [offset] of its source with comment lines blanked, on [line]. */
    private data class Found(val file: String, val offset: Int, val line: Int, val text: String) {
        override fun toString() = "$file:$line: ${text.trim().replace(Regex("""\s+"""), " ")}"
    }

    private fun source(path: String): String {
        val file = File(root, path)
        assertTrue(file.isFile, "$file is there")
        return code(file.readText())
    }

    /** [text] with every line that is wholly a comment blanked to spaces, so offsets and line numbers stay the file's. */
    private fun code(text: String): String =
        text.split("\n").joinToString("\n") { line -> if (line.trimStart().startsWith("//")) " ".repeat(line.length) else line }

    /** [text] on one line, each run of white space made one space. */
    private fun flat(text: String): String = text.trim().replace(Regex("""\s+"""), " ")

    private fun lineOf(code: String, offset: Int): Int = code.substring(0, offset).count { it == '\n' } + 1

    /**
     * The offsets inside the braces of the first declaration whose head, which ends at its opening brace, matches [head]
     * at or after [from] and closes before [until]; null where there is none.
     */
    private fun body(code: String, head: Regex, from: Int = 0, until: Int = code.length): IntRange? {
        val match = head.find(code, from) ?: return null
        if (match.range.last >= until) return null
        val close = closing(code, match.range.last)
        if (close < 0 || close >= until) return null
        return (match.range.last + 1) until close
    }

    /**
     * The offset of the bracket that closes the one at [open], a brace or a parenthesis, counting only the brackets that
     * stand outside string literals; -1 where none does.
     */
    private fun closing(code: String, open: Int): Int {
        val opener = code[open]
        val closer = if (opener == '{') '}' else ')'
        var depth = 0
        var i = open
        while (i < code.length) {
            val c = code[i]
            if (c == '"') {
                i = afterString(code, i)
                continue
            }
            if (c == opener) depth++
            if (c == closer) {
                depth--
                if (depth == 0) return i
            }
            i++
        }
        return -1
    }

    /** How many braces outside string literals stand open just before [at], counted from the one at [from]. */
    private fun depth(code: String, from: Int, at: Int): Int {
        var depth = 0
        var i = from
        while (i < at) {
            val c = code[i]
            if (c == '"') {
                i = afterString(code, i)
                continue
            }
            if (c == '{') depth++
            if (c == '}') depth--
            i++
        }
        return depth
    }

    /**
     * The offset just after the string literal that opens at [start]: three quotes end at the next three, one quote at
     * the next quote that no backslash escapes, or at the end of its line.
     */
    private fun afterString(code: String, start: Int): Int {
        if (code.startsWith("\"\"\"", start)) {
            val end = code.indexOf("\"\"\"", start + 3)
            return if (end < 0) code.length else end + 3
        }
        var i = start + 1
        while (i < code.length) {
            when (code[i]) {
                '\\' -> i += 2
                '"', '\n' -> return i + 1
                else -> i++
            }
        }
        return code.length
    }

    private companion object {
        const val APP = "app-ios/Andvari"
        const val LIST_VIEW = "app-ios/Andvari/Views/Rows/RowListView.swift"
        const val SHEET_VIEWS = "app-ios/Andvari/Views/Rows/RowSheetViews.swift"
        const val SCAN_CAMERA = "app-ios/Andvari/Views/Rows/RowScanCamera.swift"
        const val APPLY_STATEMENT = "navigationController?.view.accessibilityElementsHidden = hidden"
        val SOURCE_KINDS = setOf("swift", "m", "mm", "h")

        val LIST_VIEW_HEAD = Regex("""\bstruct\s+RowListView\s*:\s*View\s*\{""")
        val STACK_OPEN = Regex("""\bNavigationStack\s*\{""")
        val HIDDEN_STACK_CALL = Regex("""\bRowHiddenStack\s*\(""")
        val AS_BACKGROUND = Regex("""\.background\s*\{\s*RowHiddenStack\s*\(\s*hidden\s*:\s*frozen\s*\)\s*\}""")
        val FROZEN_STARTS_FALSE = Regex("""\bvar\s+frozen\s*=\s*false\b""")

        val STACK_HEAD = Regex("""\bstruct\s+RowHiddenStack\s*:\s*UIViewControllerRepresentable\s*\{""")
        val HIDDEN_LET = Regex("""\blet\s+hidden\s*:\s*Bool\b""")
        val UPDATE_HEAD = Regex("""\bfunc\s+updateUIViewController\s*\([^)]*\)\s*\{""")
        val HANDED_ON = Regex("""\bcontroller\.hidden\s*=\s*hidden\b""")
        val APPLY_ON_CONTROLLER = Regex("""\bcontroller\.apply\s*\(\s*\)""")

        val CONTROLLER_HEAD = Regex("""\bfinal\s+class\s+RowHiddenStackController\s*:\s*UIViewController\s*\{""")
        val HIDDEN_STARTS_FALSE = Regex("""\bvar\s+hidden\s*=\s*false\b""")
        val HIDDEN_ASSIGNED = Regex("""\bhidden\s*=(?!=)""")
        val APPLY_HEAD = Regex("""\bfunc\s+apply\s*\(\s*\)\s*\{""")
        val DID_MOVE_HEAD = Regex("""\boverride\s+func\s+didMove\s*\(\s*toParent\s+parent\s*:\s*UIViewController\?\s*\)\s*\{""")
        val SUPER_DID_MOVE = Regex("""\bsuper\.didMove\s*\(\s*toParent\s*:\s*parent\s*\)""")
        val DID_APPEAR_HEAD = Regex("""\boverride\s+func\s+viewDidAppear\s*\(\s*_\s+animated\s*:\s*Bool\s*\)\s*\{""")
        val SUPER_DID_APPEAR = Regex("""\bsuper\.viewDidAppear\s*\(\s*animated\s*\)""")
        val BARE_APPLY = Regex("""(?<![\w.])apply\s*\(\s*\)""")
        val LOAD_VIEW_HEAD = Regex("""\boverride\s+func\s+loadView\s*\(\s*\)\s*\{""")
        val NO_TOUCH = Regex("""\bisUserInteractionEnabled\s*=\s*false\b""")
        val NO_ELEMENT = Regex("""\bisAccessibilityElement\s*=\s*false\b""")

        val FLAG_ANY = Regex("""accessibilityElementsHidden""")
        val FLAG_SET = Regex("""\baccessibilityElementsHidden\s*=(?!=)""")
        val FLAG_OVERRIDE = Regex("""\boverride\s+var\s+accessibilityElementsHidden\s*:\s*Bool\b""")

        val LIST_VIEW_CALL = Regex("""\bRowListView\s*\(""")
        val FROZEN_ARG = Regex("""\bfrozen\s*:""")
        val FROZEN_TRUE_ARG = Regex("""\bfrozen\s*:\s*true\b""")
        val SHEET_HOST_HEAD = Regex("""\bstruct\s+RowSheetHost\s*:\s*View\s*\{""")
        // A sheet modifier, never a call such as RowNames.sheet(list): the dot follows no name.
        val ANY_SHEET = Regex("""(?<![\w.])\.sheet\s*\(""")
        val ITEM_SHEET = Regex("""\.sheet\s*\(\s*item\s*:""")
    }
}
