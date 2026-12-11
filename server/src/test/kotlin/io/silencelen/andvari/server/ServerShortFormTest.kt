package io.silencelen.andvari.server

import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.F3Verdict
import io.silencelen.andvari.core.crypto.Fingerprint
import io.silencelen.andvari.core.crypto.IdentityF3
import io.silencelen.andvari.server.GenesisV3ServerTestSeam as Seam
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * The server's short form (spec 03 §18.6; spec 01 §5.6: "the server's own short form for the operator's list and its
 * mails, which it computes from the stored genesis"), at the level of the one function every caller uses:
 *
 * 1. For a version-3 genesis it is F3's short form over `identityKey` and `kemKey` with the empty place: f3.json's
 *    `shortForm` for both seed rows, equal to core's value from the hash and to the client's from the seed's keys.
 * 2. For a version-2 genesis (no identity step), a genesis that does not read, or a filled `pqSig`, it is the one fixed
 *    "no ID" answer: never the old `SHA-256(identityPub)` form, never F3 computed as if the place were empty.
 * 3. The "no ID" answer can never pass for an account ID: not 32 hex, not 32 hex after any normalising a compare makes
 *    (the command line's `--account-id` compare keeps letters and digits; `Fingerprint.matchesShort` keeps hex), no
 *    32-hex run inside, one line, not empty.
 *
 * Change an assertion only with a written security review.
 */
class ServerShortFormTest {
    private val crypto = TestKit.crypto
    private val inst = "eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee"
    private val hex32 = Regex("^[0-9a-f]{32}$")

    @Test fun aVersion3GenesisGivesTheShortFormOfF3() {
        for (row in G3Server.f3Rows()) {
            val a = V3Account("${row.name}@example.com", row.seed)
            assertEquals(Bytes.toHexLower(row.ekSha256), a.kemKey, "${row.name}: the rig's ek is f3.json's")
            val core = IdentityF3.shortForm(assertIs<F3Verdict.Value>(IdentityF3.fromEkHash(crypto, row.identityPub, row.ekSha256, IdentityF3.EMPTY_PLACE)).f3)
            assertEquals(row.shortForm, core, row.name)
            assertEquals(row.shortForm, a.clientAccountId, "${row.name}: what the account's own devices show")
            val server = Seam.accountIdOfStoredGenesis(a.v3Genesis(inst))
            assertEquals(row.shortForm, server, "${row.name}: the server's short form from the stored genesis (f3.json)")
            assertNotEquals(G3Server.oldForm(row.identityPub), server, "${row.name}: never the old form")
        }
    }

    @Test fun anAccountWithNoF3HasTheFixedNoIdAnswer() {
        val row = G3Server.f3Rows()[0]
        val a = V3Account("a@example.com", row.seed)
        val emptyPlaceF3 = row.shortForm
        val cases = listOf(
            "a version-2 genesis" to a.v2Genesis(inst),
            "a filled pqSig" to a.genesisOf(a.v3Statement(inst, pqSig = "ed25519")),
            "a frame that does not split" to "YXZzAgU",
            "not base64url" to "!!!",
            "empty" to "",
            "a card frame" to Bytes.toB64(a.identity.frame(4, a.v3Statement(inst))),
        )
        for ((name, genesis) in cases) {
            val id = Seam.accountIdOfStoredGenesis(genesis)
            assertEquals(Seam.NO_ACCOUNT_ID, id, "$name: the fixed no-ID answer")
            assertNotEquals(G3Server.oldForm(row.identityPub), id, "$name: never the old form")
            assertNotEquals(emptyPlaceF3, id, "$name: never F3 as if the place were empty")
        }
    }

    @Test fun theNoIdAnswerCanNeverPassForAnAccountId() {
        val none = Seam.NO_ACCOUNT_ID
        assertTrue(none.isNotBlank(), "a mail shows a value, never nothing")
        assertFalse('\n' in none || '\r' in none, "one line")
        assertFalse(hex32.matches(none), "not 32 lowercase hex")
        assertFalse(Regex("[0-9a-fA-F]{32}").containsMatchIn(none), "no 32-hex run inside")
        // The command line's --account-id compare: lower case, letters and digits kept, then equality with the ID.
        val typed = none.lowercase().filter { it.isLetterOrDigit() }
        assertFalse(hex32.matches(typed), "as typed into --account-id it is no account ID: '$typed'")
        // Fingerprint.matchesShort keeps hex digits only and needs exactly 32.
        val rows = G3Server.f3Rows()
        for (row in rows) {
            assertNotEquals(row.shortForm, typed, row.name)
            assertFalse(Fingerprint.matchesShort(none, Bytes.toHexLower(row.f3)), "${row.name}: no short match with an F3")
            assertFalse(Fingerprint.matchesShort(none, sha256Hex(row.identityPub)), "${row.name}: nor with an old fingerprint")
        }
    }
}
