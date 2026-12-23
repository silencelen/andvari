package io.silencelen.andvari.hostile

import io.silencelen.andvari.cli.AccountSession
import io.silencelen.andvari.cli.Host
import io.silencelen.andvari.cli.SyncOutcome
import io.silencelen.andvari.cli.e2e.Steps
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.onboard.SignIn
import io.silencelen.andvari.core.client.pin.FirstPin
import io.silencelen.andvari.core.client.pin.TrustGateWording
import io.silencelen.andvari.core.model.wire.WirePlatform
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.uitestseed.runControl
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The UI-test seed tool's `app-device revoke` and `item delete` (tools/uitest-seed), run against the real server exactly
 * as the test site runs them. What they did is read by devices of the test account through the shared code, never from
 * the tool's own word: a revoked device's next call is refused by the server, and a deleted item is gone from the
 * account's next sync.
 */
class UitestSeedEditorRoadsTest {
    private val email = "alice@example.org"

    private class Rig(val world: World, val origin: String, val card0: String, val device: Host) {
        val account: AccountSession get() = world.account(device)

        /** The folder of the seed tool's records: a new one for each case. */
        val state: File = Files.createTempDirectory("uitest-seed-state").toFile()
    }

    /** What one run printed: [output] is both streams, the standard output first. */
    private class Ran(val code: Int, val output: String, printed: String) {
        /**
         * The lines of its standard output alone, without the lines of this test's server: the server runs in this
         * process and writes its log lines and its audit records (JSON objects) to standard output as well.
         */
        val lines: List<String> = printed.lines().filter { it.isNotEmpty() && !serverLine.matches(it) }

        private companion object {
            val serverLine = Regex("""\d{4}-\d\d-\d\d \d\d:\d\d:\d\d\.\d{3} .*|\{"audit":true.*""")
        }
    }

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

    /** One run of the control command [args] as the test site makes it; everything it prints, both streams. */
    private fun Rig.seed(vararg args: String): Ran {
        val standard = ByteArrayOutputStream()
        val errors = ByteArrayOutputStream()
        val code = synchronized(System::class.java) {
            val out = System.out
            val err = System.err
            System.setOut(PrintStream(standard, true, Charsets.UTF_8))
            System.setErr(PrintStream(errors, true, Charsets.UTF_8))
            try {
                runControl(args.toList(), card0, {}, state)
            } finally {
                System.setOut(out)
                System.setErr(err)
            }
        }
        val printed = standard.toString(Charsets.UTF_8)
        val text = printed + errors.toString(Charsets.UTF_8)
        assertFalse(text.contains(Steps.PASSWORD), "the account's password is never printed")
        return Ran(code, text, printed)
    }

    private fun Rig.revoke(at: String = origin) = seed("app-device", "revoke", at, email, Steps.PASSWORD)

    private fun Rig.delete(name: String, at: String = origin) = seed("item", "delete", at, email, Steps.PASSWORD, name)

    /**
     * The stand-in for the iPhone app: a new device of the test account that registers with the iOS platform, as the app
     * does, and signs in with the password after the typed address's Trust Gate (as [World.passwordDevice] does).
     */
    private suspend fun Rig.iphone(tag: String): Host {
        val h = Host(
            MemoryDeviceState(), MemoryDeviceState(), world.server::now,
            http = world.server.httpFor(world.proxy.dial(tag)), platform = WirePlatform.IOS, deviceName = tag,
        )
        val gate = assertIs<FirstPin.NeedsTrustGate>(h.trust.beginTrustGate(world.origin, TrustGateWording.TYPED_ADDRESS), "the typed address shows the Trust Gate")
        assertIs<FirstPin.Pinned>(h.trust.confirmTrustGate(gate.confirm))
        val signedIn = h.onboarding(world.origin).signIn(email, Steps.PASSWORD.toCharArray())
        assertIs<SignIn.SignedIn>(signedIn, "password sign-in of $email on the stand-in for the app: $signedIn")
        return h
    }

    /** A note named [name], saved into the test account's personal vault by its own device. */
    private suspend fun Rig.save(name: String) {
        val s = account
        assertIs<SyncOutcome.Synced>(s.sync(), "the test account's device syncs")
        val vault = assertNotNull(s.personalVaultId, "the test account has a personal vault")
        val doc = Json.encodeToJsonElement(ItemDoc.serializer(), ItemDoc(type = "note", name = name, notes = "A note for the seed tool's test.")).jsonObject
        val (saved, err) = s.putItem(vault, doc)
        assertNotNull(saved, "the note $name is stored: $err")
    }

    /** The names of the items in the test account's personal vault, as its own device reads them after a sync. */
    private suspend fun Rig.names(): List<String> {
        val s = account
        assertIs<SyncOutcome.Synced>(s.sync(), "the test account's device syncs")
        val vault = assertNotNull(s.personalVaultId, "the test account has a personal vault")
        return s.items(vault).mapNotNull { (it.doc["name"] as? JsonPrimitive)?.content }
    }

    @Test
    fun theRevocationEndsOnlyTheIphoneDeviceAndPrintsNoDeviceId() = rig {
        val app = world.account(iphone("app"))
        val enrolled = account
        assertIs<SyncOutcome.Synced>(app.sync(), "the stand-in for the app is signed in before the call")
        assertIs<SyncOutcome.Synced>(enrolled.sync(), "so is the command-line device the account was enrolled on")
        val ids = listOf(app.held.session.deviceId, enrolled.held.session.deviceId)
        val ran = revoke()
        assertEquals(0, ran.code, ran.output)
        assertEquals(listOf("revoked 1 device"), ran.lines, "a plain count of the one iPhone device and nothing else: ${ran.output}")
        for (id in ids) assertFalse(ran.output.contains(id), "no device id is printed")
        assertIs<SyncOutcome.Refused>(app.sync(), "the server refuses the stand-in's next call: its session is ended")
        assertIs<SyncOutcome.Synced>(enrolled.sync(), "the command-line device still syncs: it was not revoked")
    }

    @Test
    fun withNoSignedInIphoneDeviceTheRevocationEndsNothing() = rig {
        // An iPhone device that signed out, beside two command-line devices that stay signed in: the one the account was
        // enrolled on, and one signed in with the password, as every call of the seed tool leaves one.
        val app = iphone("app")
        app.client(world.origin).call(WireRoute.LOGOUT, decode = { })
        app.dropSession(world.origin)
        val cli = world.account(world.passwordDevice("cli", email))
        val enrolled = account
        assertIs<SyncOutcome.Synced>(cli.sync(), "the command-line device that signed in with the password syncs before the call")
        assertIs<SyncOutcome.Synced>(enrolled.sync(), "so does the one the account was enrolled on")
        val ran = revoke()
        assertEquals(1, ran.code, ran.output)
        assertTrue(ran.output.contains("no signed-in iPhone device"), "the call says it ended nothing: ${ran.output}")
        assertIs<SyncOutcome.Synced>(cli.sync(), "the command-line device still syncs afterwards: nothing was revoked")
        assertIs<SyncOutcome.Synced>(enrolled.sync(), "and so does the one the account was enrolled on")
    }

    @Test
    fun anItemSavedFirstIsGoneAfterTheCallAndOnlyThatOne() = rig {
        save("UITest Doomed")
        save("UITest Doomed copy")
        assertTrue("UITest Doomed" in names(), "the item is there before the call")
        val ran = delete("UITest Doomed")
        assertEquals(0, ran.code, ran.output)
        val after = names()
        assertFalse("UITest Doomed" in after, "the item is gone: $after")
        assertEquals(listOf("UITest Doomed copy"), after, "only the item of exactly that name went")
    }

    @Test
    fun aMissingNameDeletesNothing() = rig {
        save("UITest Kept")
        val ran = delete("UITest Missing")
        assertEquals(1, ran.code, ran.output)
        assertTrue(ran.output.contains("no item named"), "the call says what it did not find: ${ran.output}")
        assertEquals(listOf("UITest Kept"), names(), "nothing was deleted")
    }

    @Test
    fun twoItemsOfTheNameAreBothKept() = rig {
        save("UITest Twice")
        save("UITest Twice")
        val ran = delete("UITest Twice")
        assertEquals(1, ran.code, ran.output)
        assertTrue(ran.output.contains("names 2 items"), "the call found both on the server: ${ran.output}")
        assertEquals(2, names().count { it == "UITest Twice" }, "both items stay")
    }

    @Test
    fun aServerOffTheLoopbackIsSentNothing() = rig {
        for (server in listOf("https://andvari.invalid", "http://127.0.0.1.invalid:8087", "http://127.0.0.1@andvari.invalid")) {
            for (ran in listOf(revoke(at = server), delete("UITest Kept", at = server))) {
                assertEquals(1, ran.code, "$server: ${ran.output}")
                assertTrue(
                    ran.output.contains("only on a loopback server") && ran.output.contains("nothing was sent"),
                    "$server is refused for where it is, before anything is sent: ${ran.output}",
                )
            }
        }
    }

    @Test
    fun aWrongCallIsAUsageAnswerAndChangesNothing() = rig {
        save("UITest Kept")
        val first = seed("app-device", "revoke", origin, email)
        assertTrue(
            first.output.contains("app-device revoke <origin> <email> <password>") &&
                first.output.contains("item delete <origin> <email> <password> <name>"),
            "the usage line names the two forms: ${first.output}",
        )
        assertEquals(2, first.code, "revoke needs the password")
        assertEquals(2, seed("app-device", "revoke", origin, email, Steps.PASSWORD, "extra").code, "revoke takes nothing after the password")
        assertEquals(2, seed("app-device", "drop", origin, email, Steps.PASSWORD).code, "no such action")
        assertEquals(2, seed("item", "delete", origin, email, Steps.PASSWORD).code, "delete needs the name")
        assertEquals(2, seed("item", "delete", origin, email, Steps.PASSWORD, "UITest Kept", "extra").code, "delete takes one name")
        assertEquals(2, seed("item", "delete", origin, email, Steps.PASSWORD, " ").code, "a blank name")
        assertEquals(2, seed("item", "put", origin, email, Steps.PASSWORD, "UITest Kept").code, "no such action")
        assertEquals(listOf("UITest Kept"), names(), "nothing was deleted, and the enrolled device still syncs")
    }
}
