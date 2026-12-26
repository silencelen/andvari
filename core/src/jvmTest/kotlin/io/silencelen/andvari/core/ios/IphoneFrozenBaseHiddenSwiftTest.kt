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
 * (`app-ios/Andvari/Views/Rows/RowSheetViews.swift`), from its `frozen` alone. That representable draws a plain view
 * which, while it hides and stands in a window, sets the view and the bar of the first navigation controller up the
 * responder chain from it hidden from accessibility, each time it enters a window or is updated, and shows again only
 * what it hid once it stops hiding, leaves its window or is taken down. RowListView also makes the stack's root content
 * inert (`RowInert`), so the rows are hidden from a screen reader inside the stack as well. No other code sets that
 * flag, and the one frozen list is the base that RowSheetHost draws under its one sheet, so the hiding holds while a
 * sheet stands and only then. Swift cannot be compiled here, so this reads the sources, with every line that is wholly
 * a comment left out.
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

    /**
     * Attack: the stack looked for only through view controller parenthood, which SwiftUI need not give what it draws;
     * looked for only before the view stands in the stack, and never again; the hiding set on the wrong view, left off
     * the bar, or set from a constant; or a stack left hidden after its frozen base went. Each body is read whole, so a
     * later line in it cannot undo what it must do.
     */
    @Test
    fun theViewHidesTheStackItFindsUpTheResponderChainFromHidden() {
        val stack = body(sheetViews, STACK_HEAD) ?: fail("RowSheetViews.swift declares no struct RowHiddenStack: UIViewRepresentable, so nothing hides a frozen base's stack at the UIKit level, where its bar is drawn.")
        assertTrue(HIDDEN_LET.containsMatchIn(sheetViews.substring(stack)), "RowHiddenStack has no let hidden: Bool for the list's frozen to set.")
        assertBody(sheetViews, stack, UPDATE_HEAD, UPDATE_BODY, "RowHiddenStack's updateUIView", "each new hidden is handed to the view and then set on the stack")
        assertBody(sheetViews, stack, DISMANTLE_HEAD, DISMANTLE_BODY, "RowHiddenStack's static func dismantleUIView(_ view: RowHiddenStackView, coordinator: ())", "what the view hid is shown again when SwiftUI takes the view down")

        val view = body(sheetViews, VIEW_HEAD) ?: fail("RowSheetViews.swift declares no final class RowHiddenStackView: UIView, the view that sets the stack's hiding.")
        val viewText = sheetViews.substring(view)
        assertTrue(HIDES_STARTS_FALSE.containsMatchIn(viewText), "RowHiddenStackView's hides does not start false (var hides = false), so its stack could be hidden before the list's frozen is read.")
        assertEquals(1, HIDES_ASSIGNED.findAll(viewText).count(), "RowHiddenStackView assigns its hides somewhere besides its declaration; it may take it only from RowHiddenStack's update.")
        assertTrue(WEAK_HIDDEN_VIEW.containsMatchIn(viewText) && WEAK_HIDDEN_BAR.containsMatchIn(viewText), "RowHiddenStackView does not keep what it hid as private weak var hiddenView: UIView? and private weak var hiddenBar: UINavigationBar?, so it could keep a stack that went alive, or be set from outside.")
        assertBody(sheetViews, view, INIT_HEAD, INIT_BODY, "RowHiddenStackView's init()", "the view takes no touch and is no element")
        assertBody(sheetViews, view, DID_MOVE_TO_WINDOW_HEAD, DID_MOVE_TO_WINDOW_BODY, "RowHiddenStackView's didMoveToWindow()", "the stack is looked for each time the view enters a window, once the chain up to it is whole, and what it hid is shown again when it leaves")
        assertBody(sheetViews, view, APPLY_HEAD, APPLY_BODY, "RowHiddenStackView's apply()", "while it hides and stands in a window, the view and the bar of the stack it finds are hidden from accessibility and kept as what it hid; otherwise, or where it finds none, what it hid is shown again")
        assertBody(sheetViews, view, RESTORE_HEAD, RESTORE_BODY, "RowHiddenStackView's restore()", "the view and the bar it hid are shown again, and nothing is kept")
        assertBody(sheetViews, view, FIND_HEAD, FIND_BODY, "RowHiddenStackView's private func stack() -> UINavigationController?", "the stack is the first navigation controller up the responder chain from this view, whatever view controller parenthood SwiftUI gave it")
    }

    /**
     * Attack: the rows under a sheet left to the inert modifier on the stack, which does not reach what the stack hosts;
     * the inner one moved where it wraps the bar's modifiers, or RowInert made to hide in its other branch.
     */
    @Test
    fun theStacksRootContentIsInertFromFrozen() {
        val stack = STACK_OPEN.find(listView) ?: fail("RowListView draws no NavigationStack, so it has no root content to make inert.")
        val stackOpen = stack.range.last
        val stackClose = closing(listView, stackOpen)
        assertTrue(stackClose > stackOpen, "RowListView's NavigationStack at line ${lineOf(listView, stackOpen)} is never closed.")
        val atRoot = { mark: Regex -> mark.findAll(listView).filter { it.range.first in stackOpen..stackClose && depth(listView, stackOpen, it.range.first) == 1 }.toList() }
        val inside = atRoot(INERT_CALL)
        assertEquals(1, inside.size, "RowListView applies .modifier(RowInert(on: frozen)) to its NavigationStack's root content ${inside.size} times, at lines ${inside.map { lineOf(listView, it.range.first) }}; it must apply it once, so that a frozen base's rows are hidden from a screen reader inside the stack.")
        val inertAt = inside.single().range.first
        for ((name, mark) in listOf("the bar's search field (.modifier(RowBarSearch(...)))" to SEARCH_CALL, "the bar (.toolbar)" to TOOLBAR_CALL)) {
            val after = atRoot(mark).firstOrNull() ?: fail("RowListView's NavigationStack has no $name at the root content's level, so where the inner RowInert stands against it cannot be read.")
            assertTrue(inertAt < after.range.first, "RowListView's inner RowInert at line ${lineOf(listView, inertAt)} stands after $name at line ${lineOf(listView, after.range.first)}; it must stand before it, on the rows alone, so that it wraps neither the bar nor its search field.")
        }
        val inert = body(sheetViews, INERT_HEAD) ?: fail("RowSheetViews.swift declares no struct RowInert: ViewModifier.")
        assertBody(sheetViews, inert, INERT_BODY_HEAD, INERT_BODY, "RowInert's body(content:)", "a frozen part is disabled, takes no touch and is hidden from accessibility, and a part that is not frozen is left as it is")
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
        assertTrue(sets.isNotEmpty(), "No line of $APP sets accessibilityElementsHidden: the four that must, in RowHiddenStackView's apply() and restore() in RowSheetViews.swift, are missing.")
        assertEquals(4, sets.size, "accessibilityElementsHidden is set in ${sets.size} places, and only RowHiddenStackView's apply() and restore() may set it, twice each: $sets")
        val view = body(sheetViews, VIEW_HEAD) ?: fail("RowSheetViews.swift declares no final class RowHiddenStackView: UIView, whose apply() and restore() hold the lines that may set accessibilityElementsHidden.")
        val apply = body(sheetViews, APPLY_HEAD, view.first, view.last + 1) ?: fail("RowHiddenStackView has no apply(), one of the two places that may set accessibilityElementsHidden.")
        val restore = body(sheetViews, RESTORE_HEAD, view.first, view.last + 1) ?: fail("RowHiddenStackView has no restore(), one of the two places that may set accessibilityElementsHidden.")
        val inApply = sets.filter { it.file == SHEET_VIEWS && it.offset in apply }
        val inRestore = sets.filter { it.file == SHEET_VIEWS && it.offset in restore }
        assertEquals(2, inApply.size, "accessibilityElementsHidden is not set exactly twice in RowHiddenStackView's apply(), on the stack's view and on its bar: $sets")
        assertEquals(2, inRestore.size, "accessibilityElementsHidden is not set exactly twice in RowHiddenStackView's restore(), on the view and the bar it hid: $sets")
        assertTrue(inApply.all { FLAG_TRUE.containsMatchIn(it.text) }, "RowHiddenStackView's apply() sets accessibilityElementsHidden to something other than true: $inApply")
        assertTrue(inRestore.all { FLAG_FALSE.containsMatchIn(it.text) }, "RowHiddenStackView's restore() sets accessibilityElementsHidden to something other than false: $inRestore")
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

    /**
     * The body of the first declaration matching [head] inside [within] of [code], on one line, is exactly [expected];
     * [what] names that declaration and [why] says what its body must do.
     */
    private fun assertBody(code: String, within: IntRange, head: Regex, expected: String, what: String, why: String) {
        val found = body(code, head, within.first, within.last + 1) ?: fail("$what is missing, so it is not shown that $why.")
        assertEquals(expected, flat(code.substring(found)), "$what is not exactly \"$expected\", so it is not shown that $why.")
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
        const val UPDATE_BODY = "view.hides = hidden view.apply()"
        const val DISMANTLE_BODY = "view.restore()"
        const val INIT_BODY = "super.init(frame: .zero) isUserInteractionEnabled = false isAccessibilityElement = false"
        const val DID_MOVE_TO_WINDOW_BODY = "super.didMoveToWindow() apply()"
        const val APPLY_BODY = "guard hides, window != nil, let navigation = stack(), let container = navigation.viewIfLoaded else { restore() return } let bar = navigation.navigationBar if hiddenView !== container || hiddenBar !== bar { restore() } container.accessibilityElementsHidden = true bar.accessibilityElementsHidden = true hiddenView = container hiddenBar = bar"
        const val RESTORE_BODY = "hiddenView?.accessibilityElementsHidden = false hiddenBar?.accessibilityElementsHidden = false hiddenView = nil hiddenBar = nil"
        const val FIND_BODY = "var next: UIResponder? = self while let responder = next { if let navigation = responder as? UINavigationController { return navigation } next = responder.next } return nil"
        const val INERT_BODY = "if on { content .disabled(true) .allowsHitTesting(false) .accessibilityHidden(true) } else { content }"
        val SOURCE_KINDS = setOf("swift", "m", "mm", "h")

        val LIST_VIEW_HEAD = Regex("""\bstruct\s+RowListView\s*:\s*View\s*\{""")
        val STACK_OPEN = Regex("""\bNavigationStack\s*\{""")
        val HIDDEN_STACK_CALL = Regex("""\bRowHiddenStack\s*\(""")
        val AS_BACKGROUND = Regex("""\.background\s*\{\s*RowHiddenStack\s*\(\s*hidden\s*:\s*frozen\s*\)\s*\}""")
        val FROZEN_STARTS_FALSE = Regex("""\bvar\s+frozen\s*=\s*false\b""")

        val STACK_HEAD = Regex("""\bstruct\s+RowHiddenStack\s*:\s*UIViewRepresentable\s*\{""")
        val HIDDEN_LET = Regex("""\blet\s+hidden\s*:\s*Bool\b""")
        val UPDATE_HEAD = Regex("""\bfunc\s+updateUIView\s*\([^)]*\)\s*\{""")
        val DISMANTLE_HEAD = Regex("""\bstatic\s+func\s+dismantleUIView\s*\(\s*_\s+view\s*:\s*RowHiddenStackView\s*,\s*coordinator\s*:\s*\(\s*\)\s*\)\s*\{""")

        val VIEW_HEAD = Regex("""\bfinal\s+class\s+RowHiddenStackView\s*:\s*UIView\s*\{""")
        val HIDES_STARTS_FALSE = Regex("""\bvar\s+hides\s*=\s*false\b""")
        val HIDES_ASSIGNED = Regex("""\bhides\s*=(?!=)""")
        val WEAK_HIDDEN_VIEW = Regex("""\bprivate\s+weak\s+var\s+hiddenView\s*:\s*UIView\?""")
        val WEAK_HIDDEN_BAR = Regex("""\bprivate\s+weak\s+var\s+hiddenBar\s*:\s*UINavigationBar\?""")
        // The view's own initializer, never super.init(frame:) or init?(coder:).
        val INIT_HEAD = Regex("""(?<![\w.])init\s*\(\s*\)\s*\{""")
        val DID_MOVE_TO_WINDOW_HEAD = Regex("""\boverride\s+func\s+didMoveToWindow\s*\(\s*\)\s*\{""")
        val APPLY_HEAD = Regex("""\bfunc\s+apply\s*\(\s*\)\s*\{""")
        val RESTORE_HEAD = Regex("""\bfunc\s+restore\s*\(\s*\)\s*\{""")
        val FIND_HEAD = Regex("""\bprivate\s+func\s+stack\s*\(\s*\)\s*->\s*UINavigationController\?\s*\{""")

        val INERT_CALL = Regex("""\.modifier\s*\(\s*RowInert\s*\(\s*on\s*:\s*frozen\s*\)\s*\)""")
        val SEARCH_CALL = Regex("""\.modifier\s*\(\s*RowBarSearch\s*\(""")
        // The bar's items, never .toolbarBackground: the brace follows the name.
        val TOOLBAR_CALL = Regex("""\.toolbar\s*\{""")
        val INERT_HEAD = Regex("""\bstruct\s+RowInert\s*:\s*ViewModifier\s*\{""")
        val INERT_BODY_HEAD = Regex("""\bfunc\s+body\s*\(\s*content\s*:\s*Content\s*\)\s*->\s*some\s+View\s*\{""")

        val FLAG_ANY = Regex("""accessibilityElementsHidden""")
        val FLAG_SET = Regex("""\baccessibilityElementsHidden\s*=(?!=)""")
        val FLAG_TRUE = Regex("""\baccessibilityElementsHidden\s*=\s*true\b""")
        val FLAG_FALSE = Regex("""\baccessibilityElementsHidden\s*=\s*false\b""")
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
