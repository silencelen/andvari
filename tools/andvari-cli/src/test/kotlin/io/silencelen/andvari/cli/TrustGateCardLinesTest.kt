package io.silencelen.andvari.cli

import io.silencelen.andvari.cli.e2e.Steps
import io.silencelen.andvari.cli.e2e.TestServer
import io.silencelen.andvari.core.client.pin.CardPin
import io.silencelen.andvari.core.client.pin.PinRoot
import io.silencelen.andvari.core.client.pin.PinStore
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A sign-in stopped at the Trust Gate by the server's card, said in the words of the fixture: no card served, and an older
 * card than the one this device pinned. Any other refusal of the card, and every refusal on the sign-up road, keeps the
 * tool's line naming the card check's reason. In each, only the card is read: nothing is worked out from the password and
 * nothing is sent with it, and the device's pin stays as it was.
 */
class TrustGateCardLinesTest {
    private val today = "the server's identity card does not verify: "

    private fun serve(proxy: LyingProxy, cards: (List<JsonElement>) -> List<JsonElement>) {
        proxy.lie = mapOf(WireRoute.INSTANCE to { o: JsonElement ->
            JsonObject(o.jsonObject + ("cards" to JsonArray(cards(o.jsonObject.getValue("cards").jsonArray))))
        })
    }

    private fun pin(home: File, s: TestServer): CardPin? = PinStore(CliHome(home).deviceState()).get(s.origin)

    /** Every request after [mark] was a read of the card: no prelogin, no login. */
    private fun onlyTheCardRead(proxy: LyingProxy, mark: Int) {
        val sent = proxy.seen.drop(mark).map { it.substringBefore('?') }
        assertTrue(sent.isNotEmpty() && sent.all { it == "GET /api/v1/instance" }, "only the card is read: $sent")
        assertFalse(sent.any { it == "POST ${WireRoute.PRELOGIN.path}" || it == "POST ${WireRoute.LOGIN.path}" }, "no prelogin and no login: $sent")
    }

    private fun theNewLines(r: CliRun, s: TestServer) = listOf(
        fill(ToolPageWords.of("Commands.kt signIn CARD_NOT_SERVED"), s.origin),
        fill(ToolPageWords.of("Host.kt SIGN_IN_CARD_OLDER"), s.origin),
    ).filter { r.err.contains(it) }

    @Test fun aSignInAtTheTrustGate_withNoCardServed_isSaidInTheWordsForNoCard() {
        TestServer().use { s -> LyingProxy(s).use { proxy ->
            val w = CliWorld(s)
            w.account("me@example.org")
            val home = w.home("me2@example.org")
            assertNull(pin(home, s))
            serve(proxy) { emptyList() }
            val mark = proxy.seen.size
            val r = w.run(home, "sign-in", "--email", "me@example.org", dial = proxy.address)
            assertEquals(1, r.code, r.out + r.err)
            onlyTheCardRead(proxy, mark)
            assertNull(pin(home, s), "no pin is made")
            assertTrue(r.err.contains(fill(ToolPageWords.of("Commands.kt signIn CARD_NOT_SERVED"), s.origin)), r.err)
            assertFalse(r.err.contains(today), r.err)
        } }
    }

    @Test fun aSignInAtTheTrustGate_withAnOlderCardThanThePin_isSaidInTheWordsForAnOlderCard() {
        TestServer().use { s -> LyingProxy(s).use { proxy ->
            val w = CliWorld(s)
            assertTrue(w.run(w.op, "card", "sign", "--name", "Renamed").ok().contains("card 1 stored"))
            // A device that came in through an enrol link holds that link's pin, which is no password pin: its sign-in
            // takes the Trust Gate, which judges the served chain against the pin.
            val email = "me2@example.org"
            val home = w.home(email)
            w.run(home, "enrol", Steps.enrolLink(s, email), "--email", email, "--kit-out", w.kit(email).path, "--trust-card", w.card0, "--device-name", "me2").ok()
            w.run(home, "sign-out").ok()
            val before = assertNotNull(pin(home, s))
            assertEquals(PinRoot.ENROL, before.root)
            assertEquals(1L, before.seq)
            serve(proxy) { it.dropLast(1) }
            val mark = proxy.seen.size
            val r = w.run(home, "sign-in", "--email", email, dial = proxy.address)
            assertEquals(1, r.code, r.out + r.err)
            onlyTheCardRead(proxy, mark)
            assertEquals(before, pin(home, s), "the pin is unchanged")
            assertTrue(r.err.contains(fill(ToolPageWords.of("Host.kt SIGN_IN_CARD_OLDER"), s.origin)), r.err)
            assertFalse(r.err.contains(fill(ToolPageWords.of("Commands.kt signIn CARD_NOT_SERVED"), s.origin)), r.err)
            assertFalse(r.err.contains(today), r.err)
        } }
    }

    @Test fun aSignInAtTheTrustGate_withABadSignature_keepsTheLineNamingTheReason() {
        TestServer().use { s -> LyingProxy(s).use { proxy ->
            val w = CliWorld(s)
            w.account("me@example.org")
            val home = w.home("me2@example.org")
            // One byte of the signature of the newest card turned: the frame still reads, its signature does not hold.
            serve(proxy) { cards ->
                val frame = Base64.getUrlDecoder().decode(cards.last().jsonPrimitive.content)
                frame[40] = (frame[40].toInt() xor 0x01).toByte()
                cards.dropLast(1) + JsonPrimitive(Base64.getUrlEncoder().withoutPadding().encodeToString(frame))
            }
            val mark = proxy.seen.size
            val r = w.run(home, "sign-in", "--email", "me@example.org", dial = proxy.address)
            assertEquals(1, r.code, r.out + r.err)
            onlyTheCardRead(proxy, mark)
            assertNull(pin(home, s), "no pin is made")
            assertTrue(r.err.contains(today + "bad_signature"), r.err)
            assertEquals(emptyList(), theNewLines(r, s), r.err)
        } }
    }

    @Test fun aSignUpAtTheTrustGate_withNoCardServed_keepsTheLineNamingTheReason() {
        TestServer().use { s -> LyingProxy(s).use { proxy ->
            val w = CliWorld(s)
            val email = "new@example.org"
            val home = w.home(email)
            serve(proxy) { emptyList() }
            val mark = proxy.seen.size
            val r = w.run(home, "sign-up", "--email", email, "--age-confirm", "--kit-out", w.kit(email).path, dial = proxy.address)
            assertEquals(1, r.code, r.out + r.err)
            onlyTheCardRead(proxy, mark)
            assertNull(pin(home, s), "no pin is made")
            assertTrue(r.err.contains(today + "withheld"), r.err)
            assertEquals(emptyList(), theNewLines(r, s), r.err)
        } }
    }
}
