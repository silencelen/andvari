package io.silencelen.andvari.server

import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import io.silencelen.andvari.core.model.wire.WireJson
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The operator card check with an operator whose stored genesis is version 2 (spec 01 §5.7; the server's
 * `Instance.kt` `genesisSigner`, through `AccountGenesis.signerOf`): an instance whose operator registered before version 3
 * keeps signing its cards, because the check reads the signer of the stored version-2 genesis, and the version-2 frame
 * stays in the column byte for byte. That reading is no way in: the register check refuses the same frame
 * (`GenesisV3RegisterTest`), and so does every unlock (`GenesisV3UnlockTest`).
 *
 * Control: a version-2 genesis signed by ANOTHER key is not the operator's anchor (`400 bad_card`), so the check does read
 * the stored frame's signer and compares it with the card's operator key, as before.
 *
 * Change an assertion only with a written security review.
 */
class GenesisV3OperatorCardTest {

    @Test fun anOperatorsStoredVersion2GenesisStillAnchorsItsNextCard() = testApplication {
        val s = TestKit.services()
        application { andvariModule(s) }
        val c = client
        val op = G3Flow.setup(c, s)
        val inst = G3Server.instanceId(s)
        // The database of a development build: the operator's genesis is the version-2 one it signed then.
        val v2 = op.v2Genesis(inst)
        G3Flow.storeGenesis(s, op, v2)

        val r1 = G3Flow.putCard(c, op, G3Flow.card(s, op, 1, G3Flow.cardHash(s, 0)))
        assertEquals(200, r1.status.value, "no bad_card for a version-2 operator genesis: ${r1.bodyAsText()}")
        val r2 = G3Flow.putCard(c, op, G3Flow.card(s, op, 2, G3Flow.cardHash(s, 1)))
        assertEquals(200, r2.status.value, r2.bodyAsText())

        // The column keeps the frame byte for byte, and serves it as it is.
        assertEquals(v2, G3Flow.storedGenesis(s, op))
        val keys = c.call(HttpMethod.Get, "/api/v1/account/keys", token = op.token).bodyAsText()
        assertEquals(v2, WireJson.json.parseToJsonElement(keys).jsonObject["genesis"]!!.jsonPrimitive.content, keys)
    }

    @Test fun aVersion2GenesisOfAnotherKeyIsNotTheOperatorsAnchor() = testApplication {
        val s = TestKit.services()
        application { andvariModule(s) }
        val c = client
        val op = G3Flow.setup(c, s)
        val inst = G3Server.instanceId(s)
        // A version-2 genesis naming the operator, but signed by another key.
        G3Flow.storeGenesis(s, op, op.v2Genesis(inst, signer = TestKit.Identity()))
        val r = G3Flow.putCard(c, op, G3Flow.card(s, op, 1, G3Flow.cardHash(s, 0)))
        assertEquals(400, r.status.value, r.bodyAsText())
        assertEquals("bad_card", r.errorCode())
        // Its own version-2 genesis back: the card goes through.
        G3Flow.storeGenesis(s, op, op.v2Genesis(inst))
        assertEquals(200, G3Flow.putCard(c, op, G3Flow.card(s, op, 1, G3Flow.cardHash(s, 0))).status.value)
    }
}
