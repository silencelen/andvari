package io.silencelen.andvari.desktop.trust

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The file dialogs that pick a file to read on request, the restore's and the CSV import's, drawn as the window draws
 * them with the file a person picks handed in ([LocalFileOpenDialog]): the picked file is read, and only over the vault
 * it was picked for. And the source: no system file dialog opens inside a coroutine, where the loop the dialog runs
 * draws the window while the coroutine's task is still running.
 */
internal class OpenDialogsOutsideCoroutinesTest : RestoreTestKit() {
    private val restoreWord = UiText.ph(Placeholder.RESTORE_ENTRY).shown()
    private val importWord = UiText.ph(Placeholder.IMPORT_CSV).shown()

    /**
     * A file the test wrote whose size is told only once [go] counts down, so that a read of it waits there; [reached]
     * counts down when the read asks for it. The frames after a request are drawn while the read waits, as the system's
     * dialog draws them while it is open.
     */
    private class HeldFile(file: File) : File(file.path) {
        val reached = CountDownLatch(1)
        val go = CountDownLatch(1)

        override fun length(): Long {
            reached.countDown()
            go.await(20, TimeUnit.SECONDS)
            return super.length()
        }
    }

    private fun heldCsv(): HeldFile =
        HeldFile(File(newDir("open-dialog-csv"), "passwords.csv").apply { writeText("name,url,username,password\nBank,https://bank.example,me,pw\n") })

    private fun backupFile(): File = File(newDir("open-dialog-backup"), "family.andvari").apply { writeBytes(backup(3)) }

    /** The vault page's import requests, the system's file dialog answering as [dialog] does. */
    private fun importDrawn(w: World, dialog: (String, String?) -> File?): Drawn {
        val c = assertNotNull(w.m.content.value)
        return Drawn {
            CompositionLocalProvider(LocalFileOpenDialog provides dialog) {
                val s by c.states.collectAsState()
                ImportRequests(w.m, c, s)
            }
        }
    }

    /** The backup card in Settings, the system's file dialog answering as [dialog] does. */
    private fun backupDrawn(w: World, dialog: (String, String?) -> File?): Drawn = Drawn {
        CompositionLocalProvider(LocalFileOpenDialog provides dialog) { BackupSection(w.m) }
    }

    private fun lockNow(w: World) {
        w.api.lock()
        w.m.onSnapshot(w.api.snapshot)
    }

    // ---- the CSV import ----

    @Test
    fun theImportsPickedCsvIsReadAndItsPlanOpens() {
        val w = world("open-dialog-import")
        val c = assertNotNull(w.m.content.value)
        val held = heldCsv()
        val asked = CopyOnWriteArrayList<Pair<String, String?>>()
        val d = importDrawn(w) { title, extension ->
            asked += title to extension
            held
        }
        try {
            // As the toolbar's import asks.
            w.m.requestImport()
            assertTrue(w.m.importRequested.value, "control: the import is asked for")
            d.lines()
            assertTrue(held.reached.await(20, TimeUnit.SECONDS), "the picked file's read starts: asked $asked")
            // The frames that follow the request, drawn while the read waits.
            d.lines()
            d.lines()
            held.go.countDown()
            assertTrue(until { c.state.csvImport != null }, "the picked CSV is read and its plan opens: asked $asked, still asked for ${w.m.importRequested.value}")
            assertEquals(listOf(importWord to null), asked.toList(), "one dialog for the one request, showing every file")
        } finally {
            held.go.countDown()
            d.close()
        }
    }

    @Test
    fun aLockWhileTheImportsDialogIsOpenReadsNothing() {
        val w = world("open-dialog-import-lock")
        val held = heldCsv()
        held.go.countDown()
        val shown = CountDownLatch(1)
        val d = importDrawn(w) { _, _ ->
            lockNow(w)
            shown.countDown()
            held
        }
        try {
            w.m.requestImport()
            d.lines()
            assertTrue(shown.await(20, TimeUnit.SECONDS), "control: the import's dialog opens")
            assertNull(w.m.content.value, "control: the vault locked while the dialog was open")
            Thread.sleep(300)
            d.lines()
            assertEquals(1L, held.reached.count, "nothing of the pick is read")
        } finally {
            d.close()
        }
    }

    // ---- the restore ----

    @Test
    fun theRestoresPickedFileStillReachesItsPage() {
        val w = world("open-dialog-restore")
        val c = assertNotNull(w.m.content.value)
        val file = backupFile()
        val asked = CopyOnWriteArrayList<Pair<String, String?>>()
        val d = backupDrawn(w) { title, extension ->
            asked += title to extension
            file
        }
        try {
            assertTrue(d.press(restoreWord), "control: the restore's entry takes a press")
            assertTrue(until { w.m.restoring.value != null }, "the picked file is read and the restore's page opens: asked $asked")
            assertTrue(assertNotNull(w.m.restoring.value).content === c, "over the vault it was picked for")
            assertEquals(listOf(restoreWord to "andvari"), asked.toList(), "one dialog, showing backup files")
        } finally {
            d.close()
        }
    }

    @Test
    fun aLockWhileTheRestoresDialogIsOpenOpensNothing() {
        val w = world("open-dialog-restore-lock")
        val file = backupFile()
        val d = backupDrawn(w) { _, _ ->
            lockNow(w)
            file
        }
        try {
            assertTrue(d.press(restoreWord), "control: the restore's entry takes a press")
            assertNull(w.m.content.value, "control: the vault locked while the dialog was open")
            Thread.sleep(300)
            assertNull(w.m.restoring.value, "nothing of the pick is used")
        } finally {
            d.close()
        }
    }

    // ---- the source: no system file dialog opens inside a coroutine ----

    /** The desktop's shipped Kotlin files, each with its text, wherever the run starts. */
    private fun mainSources(): List<Pair<File, String>> {
        val root = listOf(File("src/main/kotlin"), File("app-desktop/src/main/kotlin")).first { it.isDirectory }
        return root.walkTopDown().filter { it.isFile && it.extension == "kt" }.sortedBy { it.path }.map { it to it.readText() }.toList()
    }

    /** A name a screen gives to a file dialog it is handed (`val name = LocalSomeDialog.current`). */
    private val handedIn = Regex("""\bval\s+(\w+)\s*=\s*Local\w*Dialog\s*\.\s*current\b""")

    private val opener = Regex("""\b(launch|async|LaunchedEffect|DisposableEffect|produceState|withContext|runBlocking|coroutineScope|supervisorScope)\b|\bsuspend\s+fun\b""")

    private fun dialogCall(names: Set<String>): Regex =
        Regex("""\b(FilePicker\s*\.\s*(open|save)|FileDialog|JFileChooser""" + names.joinToString("") { "|$it" } + """)\s*\(""")

    @Test
    fun noSystemFileDialogOpensInsideACoroutine() {
        val sources = mainSources()
        val names = sources.flatMap { (_, text) -> handedIn.findAll(codeOnly(text)).map { it.groupValues[1] }.toList() }.toSet()
        assertTrue("saveDialog" in names && "openDialog" in names, "control: the dialogs the screens are handed are known by name: $names")
        val calls = sources.sumOf { (_, text) -> dialogCall(names).findAll(codeOnly(text)).count() }
        assertTrue(calls >= 8, "control: the dialogs are found where they open ($calls)")
        val inside = sources.flatMap { (file, text) ->
            val lines = text.lines()
            dialogsInCoroutines(text, names).map { "${file.name}:$it: ${lines[it - 1].trim()}" }
        }
        assertEquals(emptyList(), inside, "a system file dialog opens inside a coroutine, where the loop it runs draws the window")
    }

    @Test
    fun theSourceCheckTellsACoroutineFromAPressOrAPostedRunnable() {
        val sample = listOf(
            "fun a() { Button(onClick = { FilePicker.open(\"t\") }) }",
            "suspend fun b(): File? { return FilePicker.open(\"t\") }",
            "fun c(scope: WorkScope) { scope.launch { FileDialog(null as Frame?, \"t\", 0) } }",
            "fun d() { LaunchedEffect(Unit) { val f = pick(\"t\", null) } }",
            "fun e() { LaunchedEffect(Unit) { EventQueue.invokeLater { pick(\"t\", null) } } }",
            "fun f() { LaunchedEffect(Unit) { EventQueue.invokeLater { scope.launch { FilePicker.save(\"t\", \"n\") } } } }",
            "// launch { FilePicker.open(\"t\") }",
            "fun g() { scope.launch { say(\"FilePicker.open( \${n.size} }\") } }",
            "suspend fun h(): String? =",
            "    FilePicker.open(\"t\")?.name",
            "fun i() { FilePicker.open(\"t\") }",
        ).joinToString("\n")
        assertEquals(listOf(2, 3, 4, 6, 10), dialogsInCoroutines(sample, setOf("pick")))
    }

    /**
     * The lines of [text] where a system file dialog (or one of [names], the dialogs a screen is handed) is called inside
     * a coroutine: a coroutine builder's block or a suspending function's body, unless a runnable posted to the window's
     * thread (`invokeLater`) holds the call more closely.
     */
    private fun dialogsInCoroutines(text: String, names: Set<String>): List<Int> {
        val code = codeOnly(text)
        val inside = ArrayList<IntRange>()
        for (m in opener.findAll(code)) {
            val start = m.range.first
            val end = m.range.last + 1
            if (m.value.startsWith("suspend")) {
                suspendBody(code, end)?.let { inside += it }
            } else if (!code.substring(maxOf(0, start - 6), start).trimEnd().endsWith("fun")) {
                blockAfter(code, end)?.let { inside += it }
            }
        }
        val posted = Regex("""\binvokeLater\b""").findAll(code).mapNotNull { blockAfter(code, it.range.last + 1) }.toList()
        val around = inside.map { it to true } + posted.map { it to false }
        return dialogCall(names).findAll(code).mapNotNull { call ->
            val at = call.range.first
            val closest = around.filter { at in it.first }.maxByOrNull { it.first.first }
            if (closest?.second == true) code.substring(0, at).count { it == '\n' } + 1 else null
        }.distinct().toList()
    }

    /** After a name that ends at [from]: its trailing block, else what its parentheses hold; null when neither follows. */
    private fun blockAfter(code: String, from: Int): IntRange? {
        val k = skipSpaces(code, from)
        if (k >= code.length) return null
        if (code[k] == '{') return closing(code, k)?.let { k until it }
        if (code[k] != '(') return null
        val shut = closing(code, k) ?: return null
        val after = skipSpaces(code, shut)
        if (after < code.length && code[after] == '{') return closing(code, after)?.let { after until it }
        return k until shut
    }

    /** The body of a suspending function whose name follows [from]: its block or its expression; null when it has none. */
    private fun suspendBody(code: String, from: Int): IntRange? {
        val open = code.indexOf('(', from)
        if (open < 0) return null
        var k = closing(code, open) ?: return null
        var depth = 0
        while (k < code.length) {
            val ch = code[k]
            when {
                ch == '(' -> depth++
                ch == ')' -> depth--
                depth > 0 -> {}
                ch == '{' -> return closing(code, k)?.let { k until it }
                ch == '=' && code.getOrNull(k + 1) != '=' && code.getOrNull(k + 1) != '>' -> return expressionAfter(code, k + 1)
                ch == '}' || ch == ';' -> return null
                ch == '\n' -> {
                    val next = nextNonBlank(code, k) ?: return null
                    if (code[next] !in "{=:") return null
                    k = next - 1
                }
            }
            k++
        }
        return null
    }

    /** An expression body that starts after [from]: to the end of the line where it ends, with no bracket left open. */
    private fun expressionAfter(code: String, from: Int): IntRange? {
        val begin = nextNonBlank(code, from) ?: return null
        var depth = 0
        var k = begin
        while (k < code.length) {
            when (code[k]) {
                '(', '{', '[' -> depth++
                ')', '}', ']' -> if (--depth < 0) return begin until k
                '\n' -> if (depth == 0 && !goesOn(code, k)) return begin until k
            }
            k++
        }
        return begin until code.length
    }

    /** Whether the expression whose line ends at [lineEnd] goes on: an operator ends this line or starts the next. */
    private fun goesOn(code: String, lineEnd: Int): Boolean {
        val line = code.substring(code.lastIndexOf('\n', lineEnd - 1) + 1, lineEnd).trimEnd()
        if (listOf("=", "(", ",", ".", "+", "-", "*", "/", "&&", "||", "?:", "->", "{", "[", ":").any { line.endsWith(it) }) return true
        val next = nextNonBlank(code, lineEnd) ?: return false
        return listOf(".", "?.", "?:", "&&", "||", "->", "+", "*", "/").any { code.startsWith(it, next) }
    }

    /** The index just past the bracket that closes the one at [open]; null when it is never closed. */
    private fun closing(code: String, open: Int): Int? {
        var depth = 0
        for (k in open until code.length) {
            when (code[k]) {
                '(', '{', '[' -> depth++
                ')', '}', ']' -> {
                    depth--
                    if (depth == 0) return k + 1
                }
            }
        }
        return null
    }

    private fun skipSpaces(code: String, from: Int): Int {
        var k = from
        while (k < code.length && (code[k] == ' ' || code[k] == '\t')) k++
        return k
    }

    private fun nextNonBlank(code: String, from: Int): Int? {
        var k = from
        while (k < code.length && code[k].isWhitespace()) k++
        return if (k < code.length) k else null
    }

    /** [text] with its comments, strings and characters blanked to spaces (line breaks kept): only the code is left. */
    private fun codeOnly(text: String): String {
        val inCode = 0
        val inPlain = 1
        val inRaw = 3
        val out = StringBuilder(text)
        fun blank(from: Int, to: Int) {
            for (k in from until minOf(to, out.length)) if (out[k] != '\n') out.setCharAt(k, ' ')
        }
        // Each string template still open: the kind of string it opened in, and the braces opened inside it since.
        val templates = ArrayList<IntArray>()
        var mode = inCode
        var i = 0
        val n = text.length
        while (i < n) {
            val ch = text[i]
            if (mode == inCode) {
                when {
                    text.startsWith("//", i) -> {
                        val end = text.indexOf('\n', i).let { if (it < 0) n else it }
                        blank(i, end)
                        i = end
                    }
                    text.startsWith("/*", i) -> {
                        var depth = 0
                        var k = i
                        while (k < n) {
                            if (text.startsWith("/*", k)) {
                                depth++
                                k += 2
                            } else if (text.startsWith("*/", k)) {
                                depth--
                                k += 2
                                if (depth == 0) break
                            } else {
                                k++
                            }
                        }
                        blank(i, k)
                        i = k
                    }
                    text.startsWith("\"\"\"", i) -> {
                        mode = inRaw
                        i += 3
                    }
                    ch == '"' -> {
                        mode = inPlain
                        i++
                    }
                    ch == '\'' -> {
                        val end = if (i + 1 < n && text[i + 1] == '\\') text.indexOf('\'', i + 3) else i + 2
                        val stop = if (end < 0 || end >= n) i + 1 else end + 1
                        blank(i, stop)
                        i = stop
                    }
                    ch == '{' && templates.isNotEmpty() -> {
                        val open = templates.last()
                        open[1] = open[1] + 1
                        i++
                    }
                    ch == '}' && templates.isNotEmpty() -> {
                        val open = templates.last()
                        if (open[1] == 0) {
                            templates.removeAt(templates.size - 1)
                            mode = open[0]
                            blank(i, i + 1)
                        } else {
                            open[1] = open[1] - 1
                        }
                        i++
                    }
                    else -> i++
                }
            } else {
                when {
                    mode == inPlain && ch == '\\' -> {
                        blank(i, i + 2)
                        i += 2
                    }
                    text.startsWith("\${", i) -> {
                        blank(i, i + 2)
                        templates.add(intArrayOf(mode, 0))
                        mode = inCode
                        i += 2
                    }
                    mode == inPlain && (ch == '"' || ch == '\n') -> {
                        mode = inCode
                        i++
                    }
                    mode == inRaw && text.startsWith("\"\"\"", i) -> {
                        var k = i + 3
                        while (k < n && text[k] == '"') k++
                        blank(i, k - 3)
                        mode = inCode
                        i = k
                    }
                    else -> {
                        blank(i, i + 1)
                        i++
                    }
                }
            }
        }
        return out.toString()
    }
}
