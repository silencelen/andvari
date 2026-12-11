package io.silencelen.andvari.cli

import io.silencelen.andvari.cli.e2e.DupRefsFiles
import io.silencelen.andvari.cli.e2e.TestServer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** `andvari-cli restore` over a backup whose item has no name: the line of a file it leaves out says "an item with no name". */
class RestoreUnnamedItemLineToolTest {
    private val f = DupRefsFiles
    private val x = "44444444-4444-4444-8444-4444444444e3"

    @Test fun aFileListedTwiceOnAnItemWithNoName_isPrintedWithAnItemWithNoName() {
        TestServer().use { s ->
            val w = CliWorld(s)
            val me = w.account("me@example.org")
            val k = List(2) { f.crypto.randomBytes(32) }
            val p = RestoreFiles.personalOnly(emptyList()).copy(
                items = listOf(f.item(1, RestoreFiles.PERSONAL, "", f.ref(x, "scan.pdf", 4)), RestoreFiles.login(2, RestoreFiles.PERSONAL, "Mail")),
                attachments = listOf(f.entry(1, x, 1, "scan.pdf", 4, k[0]), f.entry(2, x, 1, "scan.pdf", 4, k[1])),
            )
            val file = RestoreFiles.write(w.tmp, "unnamed.andvari", f.sealed(p, listOf(k[0] to "SCAN", k[1] to "SCAN"), "eeeeeeee-eeee-4eee-8eee-eeeeeeeee503"))
            val run = w.run(me, "restore", "--backup", file.path, env = { RestoreFiles.env[it] })
            assertEquals(0, run.code, run.out + run.err)
            assertTrue(
                run.out.lines().any { it.trim() == "“scan.pdf” is listed twice on an item with no name in the backup, so it isn't restored." },
                run.out,
            )
        }
    }
}
