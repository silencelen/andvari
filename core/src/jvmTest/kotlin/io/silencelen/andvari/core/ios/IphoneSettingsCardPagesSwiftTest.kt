package io.silencelen.andvari.core.ios

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Settings' four cards open as pages of Settings, so the iPhone app draws each card's open press as a row that opens a
 * page (`RowPressIds.pageIds` in `app-ios/Andvari/Views/Rows/RowPressKind.swift`), and no card keeps a Close press for
 * the link list (`RowPressIds.linkIds`) to name. Swift cannot be compiled here, so this reads the two lists from the source.
 */
class IphoneSettingsCardPagesSwiftTest {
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

    private val pressKind: String by lazy {
        val file = File(root, "app-ios/Andvari/Views/Rows/RowPressKind.swift")
        assertTrue(file.isFile, "$file is there")
        file.readText()
    }

    /** The ids quoted in RowPressIds' list [name], from its opening to its closing bracket, without commented-out lines. */
    private fun listed(name: String): List<String> {
        val holder = pressKind.indexOf("enum RowPressIds")
        assertTrue(holder >= 0, "RowPressIds is declared")
        val start = pressKind.indexOf("static let $name = [", holder)
        assertTrue(start >= 0, "RowPressIds' $name is declared")
        val end = pressKind.indexOf("\n    ]", start)
        assertTrue(end > start, "RowPressIds' $name ends")
        return pressKind.substring(start, end).lines()
            .filterNot { it.trimStart().startsWith("//") }
            .flatMap { line -> QUOTED.findAll(line).map { it.groupValues[1] }.toList() }
    }

    /** Attack: a card's open press drawn as an action row with no chevron, though it opens the card's page. */
    @Test
    fun theFourCardOpensAreListedAsPageIds() {
        val pageIds = listed("pageIds")
        val missing = OPENS.filter { it !in pageIds }
        assertTrue(missing.isEmpty(), "not listed in RowPressIds' pageIds: $missing, seen $pageIds")
    }

    /** Attack: a card's Close, a press no card page draws, kept in the link list. */
    @Test
    fun noCardCloseStaysListedAsALinkId() {
        val linkIds = listed("linkIds")
        val kept = CLOSES.filter { it in linkIds }
        assertTrue(kept.isEmpty(), "still listed in RowPressIds' linkIds: $kept")
    }

    private companion object {
        val QUOTED = Regex("\"([^\"]*)\"")

        val OPENS = listOf(
            "vault.settings.twoStep.open",
            "vault.settings.devices.open",
            "vault.settings.passChange.open",
            "vault.settings.recovery.open",
        )

        val CLOSES = listOf(
            "vault.settings.devices.close",
            "vault.settings.passChange.close",
            "vault.settings.recovery.close",
            "vault.settings.twoStep.close",
        )
    }
}
