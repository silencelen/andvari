package io.silencelen.andvari.core.app.content

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Only the editor's own Save takes the open editor's file draft, and only the three weak-password offers are sent first:
 * checked by reading the shipped sources as text (JVM only; the tree's root is found as AskSourceScanTest finds it, from
 * the system property `andvari.vectors.dir`). No test source is read.
 *
 * The controller's write() takes the draft of the item it saves while its `fromEditor` is true (ContentController.kt,
 * write(): `val d = if (fromEditor) draft?.takeIf { it.itemId == itemId } else null`); a draft taken carries the
 * editor's added and removed files into the put and, with an added file, into a save kept for the next unlock. The flag
 * comes from the save's input: every input is an editor's form except one made by one of the two marks (AppState.kt),
 * and `edited()`, `keptAt()` and the constructors make an editor's form again, with neither mark:
 *  - `fromNoEditor()`: no editor's draft; the save may wait in the queue as any other.
 *  - `fromOffer()`: no editor's draft, and sent first (`sendsFirst`): the save is Ok only once the server took it, one
 *    that would wait in the queue fails instead and leaves nothing waiting, and saveLogin gives it the offer's end
 *    (OfferEnd), which tells how it ended.
 * So a save that is not the editor's own marks its input at the very call: an input marked earlier and held in a variable
 * is not taken, since any rebuild after the mark undoes it. `.fromNoEditor()` at an offer loses its end; `.fromOffer()`
 * elsewhere sends first where the queue is meant.
 * Read here:
 *  - Kotlin: every main source set of core (commonMain with the iPhone's model, androidMain, jvmMain, jvmShared and the
 *    iOS sets), Android's main and release, the desktop's main.
 *  - Swift: the shipped iPhone targets, only to show that they hold no content (case 5).
 *
 * 1. THE EDITOR'S OWN SAVES are these functions, each calling saveLogin, saveCard and saveNote once: Android's and the
 *    desktop's saveTyped (trust/VaultItemsScreens.kt), and the iPhone model's saveOf and saveAddingItemAnswering
 *    (iphone/IphoneTrustModel.kt). They hand the content an editor's form: none calls `fromNoEditor()` or `fromOffer()`.
 * 2. THE OFFERS AND EVERY OTHER CALL. The weak-password offers are a fixed list, by file and function: Android's and the
 *    desktop's takeNewPasswordOffer (trust/VaultHealthScreens.kt) and the iPhone model's makeBadOfferPassword
 *    (iphone/IphoneTrustModel.kt), each calling saveLogin once with an input that ends in `.fromOffer()` at that call.
 *    Every other call of saveLogin, saveCard or saveNote hands an input that ends in `.fromNoEditor()` at that call. A
 *    `.fromOffer()` anywhere else in the Kotlin sources, its own declaration aside, is refused.
 * 3. A FORWARDER, an override of one of the three that hands the call to another content, is one of the listed wrappers
 *    (Android's Contained, the iPhone's GuardedContent) and hands its own input parameter on unchanged, so the mark its
 *    caller made reaches the controller. Any other forwarder fails until it is listed.
 * 4. INSIDE THE CONTROLLER every call of write() names the flag: saveLogin, saveCard and saveNote pass
 *    `fromEditor = input.fromEditor` (of their own input parameter); removePasskey, savePasskey and any other caller pass
 *    `fromEditor = false`. write() is private, so no other file can call it.
 * 5. SWIFT is not scanned for the marks, because it holds no content. Its saves are the app model's own
 *    (AppModel.swift), which run on IosSessionController, a SessionController (core iosMain IosSessionController.kt)
 *    whose saveLogin, saveCard and saveNote put through their own draft and the engine (SessionController.kt,
 *    saveWithFiles), never through the controller's write(). Any Kotlin that a Swift call reaches is read with the
 *    Kotlin sources above.
 *
 * A function's own lines run from its declaration, at a file's top or in a class's body (no indent, or four spaces), to
 * the next such declaration; a local function inside it (saveOf's `given`, saveAddingItemAnswering's `t`) does not end
 * it. An argument is read by its place, or by its name where it is named (`input = ...`, `fromEditor = ...`). A failure
 * names each place by file:line and its function, and says what is missing there. Change a list or a pattern here only
 * together with the rule it guards.
 */
class OnlyTheEditorsSaveTakesTheDraftSourceScanTest {
    private val repo = File(System.getProperty("andvari.vectors.dir") ?: error("andvari.vectors.dir not set")).resolve("../..").canonicalFile

    private fun rel(f: File): String = f.relativeTo(repo).invariantSeparatorsPath

    /** The code of a line: a line comment cut off, and nothing for a line that is only a comment. */
    private fun code(line: String): String {
        val t = line.trimStart()
        if (t.startsWith("//") || t.startsWith("*") || t.startsWith("/*")) return ""
        val at = line.indexOf("//").takeIf { it >= 0 && !line.substring(0, it).endsWith(":") } ?: return line
        return line.substring(0, at)
    }

    private fun files(dirs: List<File>, ext: String): List<File> =
        dirs.filter { it.isDirectory }.flatMap { d ->
            d.walkTopDown().onEnter { it.name !in setOf("build", ".gradle", "node_modules") }.filter { it.isFile && it.extension == ext }.toList()
        }.sortedBy(::rel)

    /** A function a line belongs to: its name, whether it overrides, and where its parameter list opens (line, column). */
    private class Fun(val name: String, val overrides: Boolean, val line: Int, val open: Int)

    /** One source file as the scan reads it: its lines, their code, the code joined, and the function each line is in. */
    private inner class Source(file: File) {
        val path = rel(file)
        val lines: List<String> = file.readLines()
        val stripped: List<String> = lines.map { code(it) }
        val text: String = stripped.joinToString("\n")
        private val starts: List<Int> = stripped.runningFold(0) { at, l -> at + l.length + 1 }
        val owner: List<Fun?> = run {
            var now: Fun? = null
            stripped.mapIndexed { i, l ->
                DECLARED.find(l)?.let { m -> now = Fun(m.groupValues[2], OVERRIDE.containsMatchIn(m.groupValues[1]), i, m.range.last) }
                now
            }
        }

        /** The arguments of the call whose opening parenthesis is at [column] of line [index]. */
        fun args(index: Int, column: Int): String = between(text, at(index, column))

        /** Where [column] of line [index] stands in [text]. */
        fun at(index: Int, column: Int): Int = starts[index] + column

        /** The line (from 0) that [offset] of [text] stands on. */
        fun lineAt(offset: Int): Int = starts.indexOfLast { it <= offset }

        /** The name of the parameter at [place] (from 0) of [f]'s declaration. */
        fun parameter(f: Fun, place: Int): String? =
            split(args(f.line, f.open)).getOrNull(place)?.substringBefore(":")?.trim()?.split(Regex("\\s+"))?.last()
    }

    /** The text between the parenthesis at [open] and the one that closes it; string and character literals are passed over. */
    private fun between(text: String, open: Int): String {
        var depth = 0
        var quote: Char? = null
        var i = open
        while (i < text.length) {
            val ch = text[i]
            if (quote != null) {
                if (ch == '\\') i++ else if (ch == quote) quote = null
            } else {
                when (ch) {
                    '"', '\'' -> quote = ch
                    '(' -> depth++
                    ')' -> if (--depth == 0) return text.substring(open + 1, i)
                }
            }
            i++
        }
        return text.substring(open + 1)
    }

    /** [args] cut at its commas that stand outside any parentheses, brackets, braces or literal; each part trimmed. */
    private fun split(args: String): List<String> {
        val parts = ArrayList<String>()
        var depth = 0
        var quote: Char? = null
        var start = 0
        var i = 0
        while (i < args.length) {
            val ch = args[i]
            if (quote != null) {
                if (ch == '\\') i++ else if (ch == quote) quote = null
            } else {
                when (ch) {
                    '"', '\'' -> quote = ch
                    '(', '[', '{' -> depth++
                    ')', ']', '}' -> depth--
                    ',' -> if (depth == 0) {
                        parts += args.substring(start, i).trim()
                        start = i + 1
                    }
                }
            }
            i++
        }
        parts += args.substring(start).trim()
        return parts.filter { it.isNotEmpty() }
    }

    /** The value of the argument named [name] in [args] (`name = value`); null where none is so named. */
    private fun named(args: String, name: String): String? =
        split(args).firstNotNullOfOrNull { Regex("^" + name + """\s*=(?!=)\s*([\s\S]+)$""").find(it)?.groupValues?.get(1)?.trim() }

    /** The input a call of saveLogin, saveCard or saveNote hands over: the argument named `input`, else the second by its place. */
    private fun inputOf(args: String): String? = named(args, "input") ?: split(args).getOrNull(1)?.takeIf { !NAMED_ARG.containsMatchIn(it) }

    /** [text] short enough for a message. */
    private fun short(text: String?): String = text?.let { if (it.length > 60) it.take(57) + "..." else it } ?: "(none)"

    private enum class Kind { EDITOR, FORWARDER, OFFER, OTHER }

    /**
     * One call: where it is, the function it is in, the entry it calls and its arguments, the input it hands over, for a
     * forwarder or an entry of the controller the name of the function's own input parameter, and where its opening
     * parenthesis stands in its source's code ([open]; -1 where not kept).
     */
    private class Call(
        val path: String, val line: Int, val function: String, val entry: String, val args: String, val kind: Kind,
        val shown: String, val input: String?, val ownInput: String?, val open: Int = -1,
    ) {
        /** This call named for a failure, with what is [missing] there. */
        fun at(missing: String): String = "$path:$line ($function): $missing: $shown"

        /** Whether [offset] of its source's code lies inside this call's arguments. */
        fun holds(offset: Int): Boolean = open >= 0 && offset > open && offset <= open + args.length
    }

    private val kotlinSources: List<Source> by lazy {
        for (must in listOf("core/src/commonMain", "app-android/src/main", "app-desktop/src/main")) {
            assertTrue(repo.resolve(must).isDirectory, "the scan found $must")
        }
        val roots = repo.resolve("core/src").listFiles().orEmpty().filter { it.isDirectory && (it.name.endsWith("Main") || it.name == "jvmShared") } +
            listOf("app-android/src/main", "app-android/src/release", "app-desktop/src/main").map(repo::resolve)
        files(roots, "kt").map { Source(it) }
    }

    /** Every call of saveLogin, saveCard or saveNote in the Kotlin sources, a declaration of one not counted. */
    private val calls: List<Call> by lazy {
        kotlinSources.flatMap { s ->
            s.stripped.flatMapIndexed { i, l ->
                ENTRY.findAll(l).filterNot { DECLARES.containsMatchIn(l.substring(0, it.range.first)) }.map { m ->
                    val f = s.owner[i]
                    val kind = when {
                        f != null && f.overrides && f.name in ENTRIES -> Kind.FORWARDER
                        f != null && (s.path to f.name) in EDITOR_SAVES -> Kind.EDITOR
                        f != null && (s.path to f.name) in OFFER_SITES -> Kind.OFFER
                        else -> Kind.OTHER
                    }
                    val args = s.args(i, m.range.last)
                    val own = if (kind == Kind.FORWARDER && f != null) s.parameter(f, 1) else null
                    Call(s.path, i + 1, f?.name ?: "-", m.groupValues[1], args, kind, s.lines[i].trim(), inputOf(args), own, s.at(i, m.range.last))
                }.toList()
            }
        }
    }

    /**
     * PROVES: the editor's own Save sites are exactly the listed functions, each still calling its three entries, and none
     * marks its input with `fromNoEditor()` or `fromOffer()` (either would save without its draft; the second would also
     * send it first).
     * GREEN TODAY and after the change: the four functions hand an editor's form (Android VaultItemsScreens.kt:1278-1280,
     * desktop VaultItemsScreens.kt:1658-1660, IphoneTrustModel.kt:1948, :1963, :1968 and :10671, :10685, :10689).
     */
    @Test
    fun theEditorsOwnSaves_areTheListedSites_andNeverMarkTheirInput() {
        val editor = calls.filter { it.kind == Kind.EDITOR }
        val expected = EDITOR_SAVES.flatMap { (path, f) -> ENTRIES.map { "$path ($f): $it" } }.sorted()
        assertEquals(expected, editor.map { "${it.path} (${it.function}): ${it.entry}" }.sorted(), "the editor's own Save sites, each calling its three entries once")
        val bad = editor.mapNotNull { c ->
            when {
                FROM_NO_EDITOR.containsMatchIn(c.args) -> c.at("an editor's own Save marks its input with fromNoEditor(), so it would save without its draft")
                FROM_OFFER.containsMatchIn(c.args) -> c.at("an editor's own Save marks its input with fromOffer(), so it would save without its draft and be sent first")
                else -> null
            }
        }
        assertEquals(emptyList(), bad, "the editor's own Save sites hand the content an editor's form, with neither fromNoEditor() nor fromOffer()")
    }

    /**
     * PROVES: the three offers, a fixed list by file and function, each mark their saveLogin's input `.fromOffer()` at the
     * call; every other save that is not the editor's own marks its input `.fromNoEditor()` at the call; and `.fromOffer()`
     * stands nowhere else.
     * RED TODAY on exactly the three offers: Android's and the desktop's takeNewPasswordOffer hand the form they edited and
     * kept in a variable, unmarked (app/trust/VaultHealthScreens.kt:170, desktop/trust/VaultHealthScreens.kt:160), and the
     * iPhone's makeBadOfferPassword hands its input `.fromNoEditor()` (iphone/IphoneTrustModel.kt:9672), so its save is not
     * sent first, may wait in the queue, and has no end.
     * GREEN: each of the three hands `... .fromOffer()` at its call; every other call is as today.
     */
    @Test
    fun theThreeOffersMarkTheirInputFromOffer_andEveryOtherCallFromNoEditor() {
        val offers = calls.filter { it.kind == Kind.OFFER }
        val bad = ArrayList<String>()
        val expected = OFFER_SITES.map { (path, f) -> "$path ($f): saveLogin" }.sorted()
        val found = offers.map { "${it.path} (${it.function}): ${it.entry}" }.sorted()
        if (found != expected) bad += "the offers' save calls found are $found, not the listed $expected: an offer that moved is listed where it now is"
        offers.filter { it.input?.endsWith(".fromOffer()") != true }.mapTo(bad) {
            it.at("the offer's input `${short(it.input)}` does not end in .fromOffer() at this call, so its save is not sent first and has no end")
        }
        calls.filter { it.kind == Kind.OTHER && it.input?.endsWith(".fromNoEditor()") != true }.mapTo(bad) {
            it.at("its input `${short(it.input)}` does not end in .fromNoEditor() at this call")
        }
        for (s in kotlinSources) {
            val own = offers.filter { it.path == s.path }
            for (m in FROM_OFFER.findAll(s.text)) {
                val i = s.lineAt(m.range.first)
                if (DECLARED.find(s.stripped[i])?.groupValues?.get(2) == "fromOffer") continue
                if (own.any { it.holds(m.range.first) }) continue
                bad += "${s.path}:${i + 1} (${s.owner[i]?.name ?: "-"}): fromOffer() outside the listed offers' calls, which would send first where the queue is meant: ${s.lines[i].trim()}"
            }
        }
        assertEquals(
            emptyList(), bad,
            "the three offers hand `.fromOffer()` at their call, every other save that is not the editor's own hands `.fromNoEditor()` at its call, and `.fromOffer()` stands nowhere else",
        )
    }

    /**
     * PROVES: the mark a caller makes reaches the controller through every wrapper of the content.
     * GREEN TODAY and after the change: Android's Contained (app/trust/Contained.kt:119, :120, :126) and the iPhone's
     * GuardedContent (iphone/IphoneContained.kt:274, :275, :281) hand `input` on as they got it.
     */
    @Test
    fun everyForwarderOfTheSaveEntries_isListedAndHandsItsOwnInputOnUnchanged() {
        val forwarders = calls.filter { it.kind == Kind.FORWARDER }
        assertTrue(forwarders.map { it.path }.containsAll(FORWARDERS), "the scan found the forwarders of the three saves: ${forwarders.map { it.path }.toSet()}")
        val bad = forwarders.mapNotNull { c ->
            when {
                c.path !in FORWARDERS -> c.at("a forwarder that is not listed: list it, with its rule")
                c.ownInput == null || c.input != c.ownInput -> c.at("it hands on `${short(c.input)}`, not its own input parameter `${c.ownInput}` unchanged")
                else -> null
            }
        }
        assertEquals(emptyList(), bad, "a forwarder that does not hand its input on unchanged can lose its caller's mark")
    }

    /**
     * PROVES: the controller's own callers of write() never leave the flag to its default.
     * RED TODAY: saveLogin, saveCard and saveNote call write() with no flag (ContentController.kt:988, :1023, :1047), so
     * write() takes its default, true, whatever the input; removePasskey does the same (:2275). savePasskey passes
     * `fromEditor = false` already (:2311, :2313).
     * GREEN: the three pass `fromEditor = input.fromEditor`, and removePasskey passes `fromEditor = false`.
     */
    @Test
    fun insideTheController_everyCallOfWriteNamesTheFlag() {
        val s = Source(repo.resolve(CONTROLLER))
        assertTrue(Regex("""\bprivate\s+suspend\s+fun\s+write\s*\(""").containsMatchIn(s.text), "write() is private to the controller: no other file can call it")
        val writes = s.stripped.flatMapIndexed { i, l ->
            WRITE.findAll(l).filterNot { DECLARES.containsMatchIn(l.substring(0, it.range.first)) }.map { m ->
                val f = s.owner[i]
                val own = if (f != null && f.name in ENTRIES) s.parameter(f, 1) else null
                Call(s.path, i + 1, f?.name ?: "-", "write", s.args(i, m.range.last), Kind.OTHER, s.lines[i].trim(), null, own)
            }.toList()
        }
        val callers = writes.map { it.function }.toSet()
        assertTrue(callers.containsAll(ENTRIES + setOf("removePasskey", "savePasskey")), "the scan found write()'s callers: $callers")
        val bad = writes.mapNotNull { w ->
            val want = if (w.function in ENTRIES) "${w.ownInput}.fromEditor" else "false"
            val given = named(w.args, "fromEditor")
            if (given?.replace(Regex("\\s+"), "") == want) {
                null
            } else {
                w.at("write() here must name fromEditor = $want; it names ${given?.let { "fromEditor = $it" } ?: "no fromEditor, so write() takes its default, true"}")
            }
        }
        assertEquals(emptyList(), bad, "a call of write() in the controller does not name the flag its caller must pass")
    }

    /**
     * PROVES: the Swift app names no content type, and each of its saves is the app model's own or runs on the model's
     * IosSessionController (AppModel.swift:84, :93, :350-360, :915), so no Swift line reaches the controller's write().
     * GREEN TODAY and after the change.
     */
    @Test
    fun theSwiftAppHoldsNoContent_andItsSavesRunOnTheSessionController() {
        val swift = files(SWIFT_TARGETS.map(repo::resolve), "swift").map { Source(it) }
        assertTrue(swift.isNotEmpty(), "the scan found the iPhone's Swift targets")
        val naming = swift.flatMap { s -> s.stripped.mapIndexedNotNull { i, l -> if (CONTENT_TYPE.containsMatchIn(l)) "${s.path}:${i + 1}: ${s.lines[i].trim()}" else null } }
        assertEquals(emptyList(), naming, "a Swift source names the content: Swift would then call the save entries itself and must be read as the Kotlin sources are")
        val model = swift.singleOrNull { it.path == APP_MODEL }
        assertTrue(model != null && RUNS_ON_SESSION.containsMatchIn(model.text), "$APP_MODEL: its saves run on IosSessionController")
        var seen = 0
        val bad = ArrayList<String>()
        for (s in swift) {
            s.stripped.forEachIndexed { i, l ->
                for (m in ENTRY.findAll(l)) {
                    val before = l.substring(0, m.range.first)
                    if (DECLARES.containsMatchIn(before)) continue
                    seen++
                    val onSession = s.path == APP_MODEL && before.endsWith("\$0.")
                    val onModel = before.endsWith("model.") && MODEL_IS_APP_MODEL.containsMatchIn(s.text)
                    if (!onSession && !onModel) bad += "${s.path}:${i + 1}: ${s.lines[i].trim()}"
                }
            }
        }
        assertTrue(seen > 0, "the scan found the Swift saves")
        assertEquals(emptyList(), bad, "a Swift save that is neither the app model's own nor run on its IosSessionController")
    }

    private companion object {
        val ENTRIES = setOf("saveLogin", "saveCard", "saveNote")
        const val CONTROLLER = "core/src/commonMain/kotlin/io/silencelen/andvari/core/app/content/ContentController.kt"
        const val APP_MODEL = "app-ios/Andvari/Model/AppModel.swift"
        val SWIFT_TARGETS = listOf("app-ios/Andvari", "app-ios/AndvariAutoFill", "app-ios/AndvariSafari")

        /** The editor's own Save: by file and function. */
        val EDITOR_SAVES = setOf(
            "app-android/src/main/kotlin/io/silencelen/andvari/app/trust/VaultItemsScreens.kt" to "saveTyped",
            "app-desktop/src/main/kotlin/io/silencelen/andvari/desktop/trust/VaultItemsScreens.kt" to "saveTyped",
            "core/src/commonMain/kotlin/io/silencelen/andvari/core/iphone/IphoneTrustModel.kt" to "saveOf",
            "core/src/commonMain/kotlin/io/silencelen/andvari/core/iphone/IphoneTrustModel.kt" to "saveAddingItemAnswering",
        )

        /** The weak-password offers, each calling saveLogin once with an input that ends in `.fromOffer()`: by file and function. */
        val OFFER_SITES = setOf(
            "app-android/src/main/kotlin/io/silencelen/andvari/app/trust/VaultHealthScreens.kt" to "takeNewPasswordOffer",
            "app-desktop/src/main/kotlin/io/silencelen/andvari/desktop/trust/VaultHealthScreens.kt" to "takeNewPasswordOffer",
            "core/src/commonMain/kotlin/io/silencelen/andvari/core/iphone/IphoneTrustModel.kt" to "makeBadOfferPassword",
        )

        /** The wrappers that hand the three saves on, their input unchanged. */
        val FORWARDERS = setOf(
            "app-android/src/main/kotlin/io/silencelen/andvari/app/trust/Contained.kt",
            "core/src/commonMain/kotlin/io/silencelen/andvari/core/iphone/IphoneContained.kt",
        )

        val DECLARED = Regex(
            """^(?: {4})?(?:@[\w.]+(?:\([^)]*\))?\s+)*((?:(?:private|internal|public|protected|override|suspend|inline|open|final|abstract|actual|expect|operator|infix|tailrec|external)\s+)*)fun\s+(?:<[^>]*>\s*)?(?:[\w.?<>, ]+\.)?(\w+)\s*\(""",
        )
        val OVERRIDE = Regex("""\boverride\b""")
        val DECLARES = Regex("""\bfunc?\s+$""")
        val ENTRY = Regex("""(?<![\w])(saveLogin|saveCard|saveNote)\s*\(""")
        val WRITE = Regex("""(?<![\w.])write\s*\(""")
        val FROM_NO_EDITOR = Regex("""\bfromNoEditor\s*\(""")
        val FROM_OFFER = Regex("""\bfromOffer\s*\(""")
        val NAMED_ARG = Regex("""^\w+\s*=(?!=)""")
        val CONTENT_TYPE = Regex("""\b\w*(VaultContent|ContentController|GuardedContent)\b""")
        val RUNS_ON_SESSION = Regex("""func\s+run\(\s*_\s+action:\s*\(IosSessionController\)""")
        val MODEL_IS_APP_MODEL = Regex("""\bvar\s+model\s*:\s*AppModel\b""")
    }
}
