package io.silencelen.andvari.core.ios

import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The iPhone app hands its screens the count of the logins autofill caught, read from the very queue the engine empties
 * at a sign-out. The app's own part runs only on an iPhone, so this reads its sources, leaving out every line that is
 * wholly a comment.
 */
class IphoneCaughtLoginsCountedTest {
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

    /** The source [name] of the iPhone's part holds each of [parts], in this order; white space and comment lines do not count. */
    private fun assertHolds(name: String, vararg parts: String) {
        val file = File(root, "core/src/iosMain/kotlin/io/silencelen/andvari/core/$name")
        assertTrue(file.isFile, "$file is there")
        val code = bare(file.readLines().filterNot { it.trimStart().let { l -> l.startsWith("//") || l.startsWith("*") || l.startsWith("/*") } }.joinToString("\n"))
        var from = 0
        for (part in parts) {
            val at = code.indexOf(bare(part), from)
            assertTrue(at >= 0, "$name does not hold this where it belongs: $part")
            from = at + bare(part).length
        }
    }

    private fun bare(text: String): String = text.filterNot { it.isWhitespace() }

    /** Attack: a count of another queue than the one a sign-out empties. */
    @Test
    fun theCountReadsTheQueueTheEngineEmpties() {
        assertHolds(
            "ios/IosAppSeam.kt",
            "fun caughtLoginsWaiting(count: (SaveQueueStore) -> Int?): Int? = count(saveQueue)",
            "val saveQueue = layout.saveQueueDir?.let(::FileSaveQueue) ?: SaveQueueStore.None",
            "contentStores = ContentStores(crypto, IosKeptStorage(IosFiles.dir(layout.keptDir, FileClasses.AFTER_FIRST_UNLOCK)), saveQueue,",
            "return IosAppSeam(api, spec?.joinBase, spec?.placeholders.orEmpty(), secureFile, crypto, saveQueue)",
        )
    }

    /** Attack: screens left with the count of none that the pictures of a made-up vault are drawn with. */
    @Test
    fun theScreensGetTheCount() {
        assertHolds("iphone/IphoneApp.kt", "val seam = AndvariBridgeApp.app()", "{ seam.caughtLoginsWaiting(it) }", "keepAppearance, caughtLogins)")
    }
}
