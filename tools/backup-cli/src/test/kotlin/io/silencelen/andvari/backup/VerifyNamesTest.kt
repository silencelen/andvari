package io.silencelen.andvari.backup

import io.silencelen.andvari.core.client.AttachmentRef
import io.silencelen.andvari.core.client.BackupVault
import io.silencelen.andvari.core.crypto.Bytes
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * `verify` is the summary operators paste from restore drills, so by default it prints counts,
 * ids, sizes and states only. Vault names, the origin, item titles and file names show only when
 * the operator asks for them with `--show-names`. The output is read the way an operator gets it:
 * through the command's own entry point, stdout and stderr together.
 */
class VerifyNamesTest {
    private val ownVault = "Quill Private Shelf"
    private val sharedVault = "Kestrel Household"
    private val title0 = "Zephyr Ledger Login"
    private val title1 = "Heron Wifi Card"
    private val title2 = "Otter Router Admin"
    private val fileA = "marigold-scan.pdf"
    private val fileB = "heron-plan.txt"
    private val overCapName = "otter-tax-archive.zip"
    private val failedName = "lynx-photo.jpg"
    private val strayName = "wren-orphan.bin"
    private val origin = "https://andvari.example.net"
    private val overCapRef = "bbbb2222-0000-4000-8000-000000000001"
    private val failedRef = "bbbb2222-0000-4000-8000-000000000002"

    private fun sample(): TestBackups.Sample = TestBackups.buildSample(
        "verify names phrase",
        itemNames = mapOf(TestBackups.GITHUB_ITEM to title0, TestBackups.WIFI_ITEM to title1, TestBackups.ROUTER_ITEM to title2),
        attachmentNames = fileA to fileB,
        edit = { p ->
            p.copy(
                vaults = listOf(
                    BackupVault(TestBackups.PERSONAL_VAULT, "personal", ownVault, "owner"),
                    BackupVault(TestBackups.FAMILY_VAULT, "shared", sharedVault, "writer"),
                ),
                items = p.items.map {
                    if (it.itemId != TestBackups.ROUTER_ITEM) {
                        it
                    } else {
                        val k = Bytes.toB64(ByteArray(32) { 1 })
                        it.copy(doc = it.doc.copy(attachments = listOf(AttachmentRef(overCapRef, overCapName, 70L shl 20, k), AttachmentRef(failedRef, failedName, 10, k))))
                    }
                },
                skipped = p.skipped.copy(attachmentsOverCap = listOf(overCapName), attachmentFetchFailed = listOf(failedName, strayName)),
            )
        },
    )

    /** Runs the command as an operator would, passphrase piped on stdin; returns stdout + stderr bytes. */
    private fun runCli(s: TestBackups.Sample, vararg rest: String): ByteArray {
        val dir = createTempDirectory("verify-names").toFile()
        val path = File(dir, "drill.andvari").also { it.writeBytes(s.file) }.path
        val out = ByteArrayOutputStream()
        val (oldIn, oldOut, oldErr) = Triple(System.`in`, System.out, System.err)
        try {
            System.setIn(ByteArrayInputStream("${s.passphrase}\n".encodeToByteArray()))
            val ps = PrintStream(out, true, "UTF-8")
            System.setOut(ps)
            System.setErr(ps)
            // The tool's own entry point; the test source set has a sample writer named main too.
            Class.forName("io.silencelen.andvari.backup.MainKt")
                .getMethod("main", Array<String>::class.java)
                .invoke(null, arrayOf("verify", path, *rest))
            ps.flush()
        } finally {
            System.setIn(oldIn)
            System.setOut(oldOut)
            System.setErr(oldErr)
        }
        return out.toByteArray()
    }

    private fun contains(hay: ByteArray, needle: String): Boolean {
        val n = needle.encodeToByteArray()
        if (n.isEmpty() || n.size > hay.size) return false
        for (start in 0..hay.size - n.size) {
            var i = 0
            while (i < n.size && hay[start + i] == n[i]) i++
            if (i == n.size) return true
        }
        return false
    }

    private val names get() = listOf(ownVault, sharedVault, origin, title0, title1, title2, fileA, fileB, overCapName, failedName, strayName)

    @Test
    fun verify_byDefaultPrintsNoNameOfVaultItemOrFile() {
        val out = runCli(sample())
        val text = out.decodeToString()
        for (n in names) assertTrue(!contains(out, n), "the default verify shows '$n':\n$text")
        assertTrue(contains(out, "VERIFY PASS"), text)
        for (id in listOf(TestBackups.PERSONAL_VAULT, TestBackups.FAMILY_VAULT, TestBackups.GITHUB_ITEM, TestBackups.WIFI_ITEM)) {
            assertTrue(contains(out, id), "the id $id still shows:\n$text")
        }
        assertTrue(contains(out, "${TestBackups.GITHUB_ITEM} aaaa1111-0000-4000-8000-000000000001"), text)
        assertTrue(contains(out, "${TestBackups.WIFI_ITEM} aaaa1111-0000-4000-8000-000000000002"), text)
    }

    @Test
    fun verify_namesSkippedFilesByItemIdAndAttachmentIndex() {
        val text = runCli(sample()).decodeToString()
        val overCapLine = text.lines().single { "over cap" in it }
        val failedLine = text.lines().single { "fetch failed" in it }
        assertTrue("${TestBackups.ROUTER_ITEM} attachments[0]" in overCapLine, text)
        assertTrue("${TestBackups.ROUTER_ITEM} attachments[1]" in failedLine, text)
        // A recorded name that no item's attachment carries is given by its place in the list.
        assertTrue("attachmentFetchFailed[1]" in failedLine, text)
    }

    @Test
    fun verify_showNamesPrintsTheNames() {
        val out = runCli(sample(), "--show-names")
        val text = out.decodeToString()
        for (n in listOf(ownVault, sharedVault, origin, title0, title1, fileA, fileB, overCapName, failedName, strayName)) {
            assertTrue(contains(out, n), "verify --show-names leaves out '$n':\n$text")
        }
        assertTrue(contains(out, "VERIFY PASS"), text)
    }
}
