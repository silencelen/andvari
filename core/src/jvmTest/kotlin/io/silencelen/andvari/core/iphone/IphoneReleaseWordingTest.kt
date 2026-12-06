package io.silencelen.andvari.core.iphone

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The iPhone's release wording check on lines planted for it: a stand-in planted among drawn lines is named, and lines
 * with words name nothing. The check's own list for the real code is the release task's output, never this test's.
 */
class IphoneReleaseWordingTest {

    private val withWords = listOf(
        "Plain" to IphoneText.Plain("Words a person reads."),
        "Approved" to IphoneText.approved("Moved {0}.", "3"),
        "Nothing" to null,
    )

    @Test
    fun linesWithWordsNameNothing() {
        assertEquals(emptyList(), IphoneReleaseWording.offenders(withWords))
    }

    /** A stand-in with a gloss of its own, as a line without words would be drawn. */
    private fun standIn(): IphoneText = IphoneText.Ph(IphonePlaceholder.REFUSAL, emptyList(), ownGloss = "a gloss")

    @Test
    fun aPlantedKeyWithoutWordsIsNamed() {
        val planted = "CopyKey.PLANTED" to standIn()
        assertEquals(listOf("CopyKey.PLANTED: REFUSAL"), IphoneReleaseWording.offenders(withWords + planted))
    }

    @Test
    fun aPlantedOutcomeWithoutWordsIsNamedOnce() {
        val planted = "PlantedResult.REFUSED" to standIn()
        assertEquals(listOf("PlantedResult.REFUSED: REFUSAL"), IphoneReleaseWording.offenders(listOf(planted) + withWords + planted))
    }

    /** The result types the walk leaves out are named by no iPhone source but the outcome tables of IphoneSentences.kt. */
    @Test
    fun noIphoneScreenAsksAResultTheWalkLeavesOut() {
        val folders = listOf("src/commonMain/kotlin/io/silencelen/andvari/core/iphone", "src/iosMain/kotlin")
        val files = folders.map { File(it) }.filter { it.isDirectory }.flatMap { d -> d.walkTopDown().filter { it.isFile && it.name.endsWith(".kt") }.toList() }
        assertTrue(files.any { it.name == "IphoneTrustModel.kt" }, "the walk reached the iPhone's sources: ${files.size}")
        for (c in IphoneReleaseWording.NOT_ASKED_ON_THE_IPHONE) {
            val name = Regex("""\b${c.simpleName}\b""")
            val naming = files.filter { it.name != "IphoneSentences.kt" && name.containsMatchIn(it.readText()) }.map { it.name }
            assertEquals(emptyList(), naming, "${c.simpleName} is asked on the iPhone: walk it")
        }
    }

    /** A placeholder with no words counts though no walked line draws it; with its words it counts nothing. */
    @Test
    fun aPlantedWordlessPlaceholderIsCountedThoughNoWalkReachesIt() {
        val planted = IphoneReleaseWording.wordless(IphonePlaceholder.entries) { if (it == IphonePlaceholder.ITEM_PASSKEY) null else it.words }
        assertEquals(listOf("IphonePlaceholder.ITEM_PASSKEY: ITEM_PASSKEY"), planted)
        assertEquals(listOf("IphonePlaceholder.ITEM_PASSKEY: ITEM_PASSKEY"), IphoneReleaseWording.releaseOffenders(withWords, planted))
        val worded = IphoneReleaseWording.wordless(listOf(IphonePlaceholder.ITEM_PASSKEY)) { "w" }
        assertEquals(emptyList(), IphoneReleaseWording.releaseOffenders(withWords, worded))
    }

    @Test
    fun thePlantedLineIsFoundAmongEveryLineTheIphoneDraws() {
        val lines = IphoneReleaseWording.everyLine()
        assertTrue(lines.size > 500, "the walk reached the keys and the results: ${lines.size}")
        val planted = "PlantedResult.REFUSED" to standIn()
        assertTrue("PlantedResult.REFUSED: REFUSAL" in IphoneReleaseWording.offenders(lines + planted))
    }
}
