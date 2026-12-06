package io.silencelen.andvari.core.iphone

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The apps wrap the vault's content in a guard (`GuardedContent`, `VaultContent by inner`) that overrides each guarded
 * call by hand. A call it does not override reaches the content under it with no guard, so every call of the interface
 * is either overridden here or named below as passed through on purpose. A new call of the interface turns this red
 * until its wrapper guards it.
 */
class GuardedContentCoversEveryCallTest {
    private val repo = File(System.getProperty("andvari.vectors.dir") ?: error("andvari.vectors.dir not set")).resolve("../..").canonicalFile
    private val contract = "core/src/commonMain/kotlin/io/silencelen/andvari/core/app/content/VaultContent.kt"
    private val iphone = "core/src/commonMain/kotlin/io/silencelen/andvari/core/iphone/IphoneContained.kt"
    private val android = "app-android/src/main/kotlin/io/silencelen/andvari/app/trust/Contained.kt"

    private val funName = Regex("""^\s*(?:override\s+)?(?:suspend\s+)?fun\s+([A-Za-z_][A-Za-z0-9_]*)\s*\(""")

    /** The lines of [path] from the one that opens [opening] to the first closing brace at the line's start after it. */
    private fun body(path: String, opening: String): List<String> {
        val lines = repo.resolve(path).readLines()
        assertTrue(lines.size < 20_000, "$path: too long to be read here")
        val start = lines.indexOfFirst { it.startsWith(opening) }
        assertTrue(start >= 0, "$path: no line starts with $opening")
        val end = (start + 1 until lines.size).firstOrNull { lines[it].startsWith("}") }
        assertTrue(end != null, "$path: $opening is never closed")
        return lines.subList(start + 1, end)
    }

    private fun declared(path: String): Set<String> {
        val names = body(path, "interface VaultContent").mapNotNull { funName.find(it)?.groupValues?.get(1) }.toSet()
        assertTrue(names.size in 40..400, "$path: ${names.size} calls read, the reading is wrong")
        return names
    }

    private fun overridden(path: String): Set<String> =
        body(path, "internal class GuardedContent(").filter { it.trimStart().startsWith("override ") }
            .mapNotNull { funName.find(it)?.groupValues?.get(1) }.toSet()

    private fun check(path: String, onPurpose: Map<String, String>) {
        val calls = declared(contract)
        val guarded = overridden(path)
        assertTrue(guarded.size in 20..400, "$path: ${guarded.size} overrides read, the reading is wrong")
        assertEquals(emptySet(), onPurpose.keys - calls, "$path: listed but not a call of the interface")
        assertEquals(emptySet(), onPurpose.keys.intersect(guarded), "$path: listed but overridden")
        assertEquals(emptySet(), calls - guarded - onPurpose.keys, "$path: calls that reach the content under it unguarded")
    }

    @Test
    fun thePhonesWrapperGuardsEveryCall() {
        check(iphone, mapOf("attachmentLimits" to "answers policy only"))
    }

    @Test
    fun theAndroidWrapperGuardsEveryCallButThoseListed() {
        check(
            android,
            mapOf(
                "observe" to "holds no work",
                "close" to "holds no work",
                "attachmentLimits" to "answers policy only",
                "keptSavesWaiting" to "not guarded yet",
                "movesWaiting" to "not guarded yet",
                "markVaultClosedForWriting" to "not guarded yet",
                "moveOrCopyItemWithId" to "not guarded yet",
                "bringHeldItemsInto" to "not guarded yet",
                "spaceForMoveEverything" to "not guarded yet",
                "noticeShown" to "not guarded yet",
            ),
        )
    }
}
