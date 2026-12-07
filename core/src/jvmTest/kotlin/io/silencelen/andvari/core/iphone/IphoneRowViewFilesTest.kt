package io.silencelen.andvari.core.iphone

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.fail

/**
 * The iPhone app's row views (`app-ios/Andvari/Views/Rows/`) are kept one group to a file: every row view is declared
 * once in the whole folder, in the file of its group, and the measures enum is declared once in `RowLook.swift`. Swift
 * cannot be compiled here, so this keeps the split in place.
 */
class IphoneRowViewFilesTest {
    private val rowsFolder: File = run {
        var dir: File? = File("").absoluteFile
        var steps = 0
        while (dir != null && steps < 40) {
            val folder = File(dir, "app-ios/Andvari/Views/Rows")
            if (folder.isDirectory) return@run folder
            dir = dir.parentFile
            steps++
        }
        fail("no app-ios/Andvari/Views/Rows above ${File("").absolutePath}")
    }

    private val swiftFiles: List<File> by lazy {
        (rowsFolder.listFiles() ?: emptyArray())
            .filter { it.isFile && it.name.endsWith(".swift") }
            .sortedBy { it.name }
            .take(200)
    }

    private val homes: Map<String, String> = mapOf(
        "RowWords" to "RowLook.swift",
        "RowStandIn" to "RowLook.swift",
        "RowTitleView" to "RowWordViews.swift",
        "RowLineView" to "RowWordViews.swift",
        "RowMomentView" to "RowWordViews.swift",
        "RowNoticeView" to "RowWordViews.swift",
        "RowWaitingView" to "RowWordViews.swift",
        "RowCodeView" to "RowWordViews.swift",
        "RowMarkView" to "RowWordViews.swift",
        "RowGapView" to "RowWordViews.swift",
        "RowUnknownView" to "RowWordViews.swift",
        "RowPressView" to "RowPressView.swift",
        "RowPressLook" to "RowPressView.swift",
        "RowPressBody" to "RowPressView.swift",
        "RowBackView" to "RowPressView.swift",
        "RowPickView" to "RowChoiceViews.swift",
        "RowTickView" to "RowChoiceViews.swift",
        "RowScanView" to "RowScanView.swift",
        "RowPictureView" to "RowPictureView.swift",
        "RowAskView" to "RowAskView.swift",
    )

    /** The files that declare [keyword] [name] at the start of a line, one entry per declaration. */
    private fun declaredIn(keyword: String, name: String): List<String> {
        val declaration = Regex("""^$keyword\s+$name\b""", RegexOption.MULTILINE)
        return swiftFiles.flatMap { file ->
            declaration.findAll(file.readText()).map { file.name }.toList()
        }
    }

    @Test
    fun theFolderIsFound() {
        assertEquals(20, homes.size)
        assertFalse(swiftFiles.isEmpty(), "no Swift file in $rowsFolder")
    }

    @Test
    fun everyRowViewIsDeclaredOnceInTheFileOfItsGroup() {
        val wrong = homes.mapNotNull { (name, file) ->
            val where = declaredIn("struct", name)
            if (where == listOf(file)) null else "$name: expected [$file], found $where"
        }
        assertEquals(emptyList<String>(), wrong)
    }

    @Test
    fun theOldFileOfControlViewsIsGone() {
        assertFalse(File(rowsFolder, "RowControlViews.swift").exists(), "RowControlViews.swift is still there")
    }

    @Test
    fun theMeasuresAreDeclaredOnceInRowLook() {
        assertEquals(listOf("RowLook.swift"), declaredIn("enum", "RowLook"))
    }
}
