package io.silencelen.andvari.core.app.content

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Read from the sources (JVM only; the repository's root is found from the system property `andvari.vectors.dir`, as
 * the other source scans find it): every file of core's product sources that seals a backup file (`Backup.build(` or
 * `Backup.buildWithPayloadBytes(`) also runs the restore's own acceptance check on what it made
 * ([BackupDupRefsTestSeam.ACCEPTANCE_CALL]), so that a file the restore would refuse is never said to be saved. The
 * container itself (`client/Export.kt`) and the restore (`client/restore/`) are not writers.
 *
 * This scan backs the behaviour tests; it does not replace them. Change its pattern or its list only with a written
 * security review.
 */
class BackupWriterCheckSourceGuardTest {
    private val repo = File(System.getProperty("andvari.vectors.dir") ?: error("andvari.vectors.dir not set")).resolve("../..").canonicalFile

    private val seals = Regex("""\bBackup\s*\.\s*build(WithPayloadBytes)?\s*\(""")

    private fun rel(f: File): String = f.relativeTo(repo).invariantSeparatorsPath

    /** The code of [text]: line comments and block comments taken out, so a call named only in a comment is no call. */
    private fun code(text: String): String =
        text.replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), " ").lines().joinToString("\n") { line ->
            val at = line.indexOf("//").takeIf { it >= 0 && !line.substring(0, it).endsWith(":") }
            if (at == null) line else line.substring(0, at)
        }

    /** The writers under [root] (relative to the repository) that seal a backup and do not run the acceptance check. */
    private fun unchecked(root: File, base: File): List<String> =
        root.walkTopDown().filter { it.isFile && it.extension == "kt" }
            .filter { f ->
                val p = f.relativeTo(base).invariantSeparatorsPath
                !p.endsWith("/client/Export.kt") && !p.contains("/client/restore/")
            }
            .filter { f -> code(f.readText()).let { seals.containsMatchIn(it) && !BackupDupRefsTestSeam.ACCEPTANCE_CALL.containsMatchIn(it) } }
            .map { it.relativeTo(base).invariantSeparatorsPath }
            .sorted()
            .toList()

    @Test
    fun theScanFindsAWriterWithoutTheCheck_andPassesOneWithIt() {
        val dir = kotlin.io.path.createTempDirectory("writer-scan").toFile()
        try {
            val src = File(dir, "core/src/commonMain/kotlin/x").apply { mkdirs() }
            File(src, "Bare.kt").writeText("fun a() {\n    Backup.build(crypto, p, id, salt, kdf, payload) { }\n    Backup.open(crypto, p, file)\n}\n")
            File(src, "Long.kt").writeText("fun b() {\n    io.silencelen.andvari.core.client.Backup.build(\n        crypto = c,\n    ) { }\n}\n")
            File(src, "Checked.kt").writeText("fun c() {\n    Backup.build(crypto, p, id, salt, kdf, payload) { }\n    BackupRestore.open(crypto, p, file)\n}\n")
            File(src, "CommentOnly.kt").writeText("fun d() {\n    Backup.build(crypto, p, id, salt, kdf, payload) { }\n    // BackupRestore.open(crypto, p, file)\n}\n")
            File(src, "Reader.kt").writeText("fun e() {\n    Backup.open(crypto, p, file)\n}\n")
            File(dir, "core/src/commonMain/kotlin/client").mkdirs()
            File(dir, "core/src/commonMain/kotlin/client/Export.kt").writeText("object Backup { fun build() {} }\nfun f() { Backup.build() }\n")
            assertEquals(
                listOf("core/src/commonMain/kotlin/x/Bare.kt", "core/src/commonMain/kotlin/x/CommentOnly.kt", "core/src/commonMain/kotlin/x/Long.kt"),
                unchecked(File(dir, "core/src"), dir),
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun everyCoreWriterOfABackupRunsTheRestoresAcceptanceCheck() {
        val root = repo.resolve("core/src")
        assertTrue(root.isDirectory, "the scan found core/src")
        val product = root.listFiles().orEmpty().filter { it.isDirectory && it.name.endsWith("Main") }
        assertTrue(product.any { it.name == "commonMain" }, "the scan found commonMain")
        val hits = product.flatMap { unchecked(it, repo) }.sorted()
        assertEquals(emptyList(), hits, "files that seal a backup without the restore's acceptance check")
    }
}
