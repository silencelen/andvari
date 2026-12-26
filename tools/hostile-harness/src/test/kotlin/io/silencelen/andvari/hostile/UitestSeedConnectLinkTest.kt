package io.silencelen.andvari.hostile

import io.silencelen.andvari.cli.AccountSession
import io.silencelen.andvari.cli.Host
import io.silencelen.andvari.cli.e2e.Steps
import io.silencelen.andvari.core.client.link.LinkStop
import io.silencelen.andvari.core.client.link.RecipientStep
import io.silencelen.andvari.core.client.pin.GateEntry
import io.silencelen.andvari.core.trust.LinkUrl
import io.silencelen.andvari.uitestseed.runControl
import kotlinx.coroutines.runBlocking
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The UI-test seed tool's `connect-link make` and `connect-link revoke` (tools/uitest-seed), run against the real server
 * exactly as the test site runs them. What the link opens is read by a device of the test account through the shared
 * link flows, as the iPhone app opens a link it is handed, never from the tool's own word.
 */
class UitestSeedConnectLinkTest {
    private val email = "alice@example.org"

    private class Rig(val world: World, val origin: String, val card0: String, val device: Host) {
        val account: AccountSession get() = world.account(device)

        /** The folder of the seed tool's records: a new one for each case. */
        val state: File = Files.createTempDirectory("uitest-seed-state").toFile()

        /** A folder for the link files of one case, as the test site makes one for each request. */
        val out: File = Files.createTempDirectory("uitest-seed-link").toFile()
    }

    private class Ran(val code: Int, val output: String)

    /** The server, its operator, the test account (enrolled on [Rig.device]) and the origin the seed tool dials. */
    private fun rig(block: suspend Rig.() -> Unit) = World().use { w ->
        runBlocking {
            w.operator()
            val device = w.member("alice", email)
            val card0 = assertNotNull(device.trust.pinFor(w.origin), "the test account's device pinned the server").card0Hash
            val origin = w.originListener("seed")
            Rig(w, origin, card0, device).block()
        }
    }

    /**
     * One run of `connect-link <action>` as the test site makes it, then [rest], for the server at [at] (the rig's own
     * by default); everything it prints, both streams.
     */
    private fun Rig.seed(action: String, vararg rest: String, at: String = origin): Ran {
        val full = listOf("connect-link", action, at, email, Steps.PASSWORD) + rest
        val buffer = ByteArrayOutputStream()
        val code = synchronized(System::class.java) {
            val out = System.out
            val err = System.err
            val both = PrintStream(buffer, true, Charsets.UTF_8)
            System.setOut(both)
            System.setErr(both)
            try {
                runControl(full, card0, {}, state)
            } finally {
                System.setOut(out)
                System.setErr(err)
            }
        }
        val text = buffer.toString(Charsets.UTF_8)
        assertFalse(text.contains(Steps.PASSWORD), "the account's password is never printed")
        return Ran(code, text)
    }

    /** A made link: the tool's run checked, the link read from its file, and neither the link nor its secret printed. */
    private fun Rig.make(name: String = "link"): String {
        val file = File(out, name)
        val ran = seed("make", file.path)
        assertEquals(0, ran.code, ran.output)
        val link = file.readText().trim()
        assertTrue(link.startsWith(LinkUrl.JOIN_BASE + "/l#"), "the file holds an app link")
        val secret = link.substringAfter('#').split('.').getOrNull(2)
        assertNotNull(secret, "the link has its secret part")
        assertFalse(ran.output.contains(link) || ran.output.contains(secret), "the link is never printed")
        assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(file.toPath())), "the link file is its owner's alone")
        return link
    }

    private fun Rig.records(): List<String> = state.list().orEmpty().filter { it.startsWith("link-") }

    @Test
    fun theLinkOpensForTheTestAccountAsAnotherAccountsConnectLink() = rig {
        val link = make()
        val step = device.links.open(link, GateEntry.APP_LINK)
        val confirm = assertIs<RecipientStep.Confirm>(step, "the test account's device is asked to connect, as the app's link page asks")
        assertEquals("connect", confirm.offer.kind, "a connect link")
        assertFalse(confirm.needsAccount, "a signed-in account answers it: no sign-up")
        assertEquals("UI test linker", confirm.offer.creatorName, "the second account made it")
        assertNotEquals(account.userId, confirm.offer.creatorUserId, "not a link of the test account itself")
        device.links.dismiss(confirm)
        assertEquals(1, records().size, "the second account's device is on record for the revocation")
        val revoked = seed("revoke")
        assertEquals(0, revoked.code, revoked.output)
    }

    @Test
    fun theRevocationMakesTheLinkUnknownAndTakesTheRecordAway() = rig {
        val link = make()
        val revoked = seed("revoke")
        assertEquals(0, revoked.code, revoked.output)
        assertTrue(records().isEmpty(), "no record is left")
        val step = device.links.open(link, GateEntry.APP_LINK)
        assertEquals(LinkStop.UNKNOWN, assertIs<RecipientStep.Stopped>(step, "the revoked link opens nothing").reason)
        val again = seed("revoke")
        assertEquals(1, again.code, "a second revocation finds nothing on record: ${again.output}")
    }

    @Test
    fun aSecondMakeBeforeTheRevocationMakesNothingAndTheFirstLinkStillOpens() = rig {
        val first = make("first")
        val second = File(out, "second")
        val ran = seed("make", second.path)
        assertEquals(1, ran.code, "a link not revoked yet is on record: ${ran.output}")
        assertFalse(second.exists(), "no second link file")
        assertEquals(1, records().size, "the first link's record is kept")
        val step = device.links.open(first, GateEntry.APP_LINK)
        device.links.dismiss(assertIs<RecipientStep.Confirm>(step, "the first link still opens"))
        val revoked = seed("revoke")
        assertEquals(0, revoked.code, revoked.output)
    }

    @Test
    fun aServerOffTheLoopbackGetsNoLink() = rig {
        for (server in listOf("https://andvari.invalid", "http://127.0.0.1.invalid:8087", "http://127.0.0.1@andvari.invalid")) {
            val file = File(out, "link")
            val ran = seed("make", file.path, at = server)
            assertEquals(1, ran.code, "$server: ${ran.output}")
            assertTrue(ran.output.contains("only on a loopback server"), "$server is refused for where it is, before anything is sent: ${ran.output}")
            assertFalse(file.exists(), "$server: no link file")
            assertTrue(records().isEmpty(), "$server: nothing is on record")
        }
    }

    @Test
    fun aWrongCallMakesNothing() = rig {
        assertEquals(1, seed("revoke").code, "nothing made, nothing to revoke")
        assertEquals(2, seed("make").code, "make needs its link file")
        assertEquals(2, seed("revoke", File(out, "extra").path).code, "revoke takes no file")
        assertEquals(2, seed("drop").code, "no such action")
        assertTrue(records().isEmpty(), "nothing is on record")
        assertTrue(out.list().orEmpty().isEmpty(), "no link file")
    }
}
