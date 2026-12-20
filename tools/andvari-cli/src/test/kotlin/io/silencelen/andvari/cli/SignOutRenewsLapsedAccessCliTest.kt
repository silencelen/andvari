package io.silencelen.andvari.cli

import io.silencelen.andvari.cli.e2e.TestServer
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The tool's sign-out against the real server: a saved access token that has lapsed (it lives an hour) is renewed once
 * through the host's own refresh rules, and the logout goes with the fresh one, so the device's sign-in ends there. The
 * server is said to have "already ended" the session only where it refused that renewal.
 */
class SignOutRenewsLapsedAccessCliTest {
    private val pastTheAccess = 3_600_000L + 60_000L

    private fun second(w: CliWorld): File {
        val two = File(w.tmp, "me-2")
        w.run(two, "sign-in", "--email", "me@example.org", "--trust-card", w.card0, "--device-name", "second").ok()
        return two
    }

    private fun secondLine(w: CliWorld, me: File): String = w.run(me, "account", "devices").ok().lines().first { it.contains("“second”") }

    @Test fun aLapsedAccessIsRenewedAndTheLogoutEndsTheDevicesSignIn() {
        TestServer().use { s ->
            val w = CliWorld(s)
            val me = w.account("me@example.org")
            val two = second(w)
            s.advance(pastTheAccess)
            val out = w.run(two, "sign-out").ok()
            assertFalse(out.contains("already ended"), "never \"already ended\" for an access the server renews: $out")
            assertTrue(out.contains("the server ended the session too"), out)
            assertTrue(secondLine(w, me).contains("not signed in"), "the device shows as signed out")
        }
    }

    @Test fun aLapsedAccessWhoseRenewalIsRefusedIsAlreadyEnded() {
        TestServer().use { s ->
            val w = CliWorld(s)
            val me = w.account("me@example.org")
            val two = second(w)
            w.run(me, "account", "revoke-device", secondLine(w, me).substringBefore(' ')).ok()
            s.advance(pastTheAccess)
            val out = w.run(two, "sign-out").ok()
            assertTrue(out.contains("the server had already ended the session"), out)
        }
    }

    @Test fun aServerThatDoesNotAnswerIsSaidSo() {
        TestServer().use { s ->
            val w = CliWorld(s)
            val me = w.account("me@example.org")
            val nobody = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { it.localPort }
            s.interpose(nobody)
            try {
                val out = w.run(me, "sign-out").ok()
                assertTrue(
                    out.contains(
                        "the server did not answer, so it may not have been told; " +
                            "the session may still be active there, and signing this device out on another device ends it",
                    ),
                    out,
                )
                assertFalse(out.contains("already ended"), out)
            } finally {
                s.interpose(null)
            }
        }
    }
}
