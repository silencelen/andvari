package io.silencelen.andvari.core.client.onboard

import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.trust.G3
import io.silencelen.andvari.core.trust.G3Fields
import io.silencelen.andvari.core.trust.G3Keys
import io.silencelen.andvari.core.trust.GenesisV3TestSeam as Seam
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * The genesis check at every unlock (spec 01 §5.4, §5.6), through the one open every unlock funnels into
 * (`AccountOpen.open`, and `openWithPassword`, the command line's):
 *
 * 1. An honest version-3 genesis opens, and the account's verified genesis names the seed's `kemKey`.
 * 2. A stored version-2 genesis is the identity fault (`bad_statement`): the open RETURNS the fault (no exception), and
 *    every array the account's secrets passed through is zero afterwards, the ML-KEM dk the open derived included.
 * 3. A version-3 genesis whose `kemKey` is not the SHA-256 of the ek the opened seed derives is the identity fault
 *    (`identity_mismatch`): the open derived the ML-KEM key from the seed and handed its hash to the genesis check.
 * 4. A filled `pqSig` is the identity fault (`needs_newer_andvari`), never an account opened as if the place were empty;
 *    a malformed version-3 genesis is the identity fault with its parse verdict. Each leaves nothing un-wiped.
 *
 * Change an assertion only with a written security review.
 */
class GenesisV3UnlockTest {
    private val base = createCryptoProvider()
    private val rows = G3.f3Rows()
    private val alice: G3Keys = G3.keys(base, rows[0].identitySeed)
    private val bob: G3Keys = G3.keys(base, rows[1].identitySeed)

    private fun aliceFrame(f: G3Fields) = G3.frame(base, alice.signing, f.render())

    private fun honest(k: G3Keys) = G3.frame(base, k.signing, G3.v3(G3.USER, k.identityB64, k.kemKey).render())

    /** Opens [served] through a spy, and checks the fault and that nothing is left. */
    private fun assertFault(served: G3Served, reason: String, what: String) {
        val spy = G3OpenSpy(base)
        val uvk = served.uvk()
        val result = AccountOpen.open(spy, G3.USER, uvk, served.keys, G3.INSTANCE)
        assertEquals(reason, assertIs<AccountOpenResult.IdentityFault>(result, "$what: the identity fault, returned, not thrown").reason, what)
        assertTrue(G3.allZero(uvk), "$what: the UVK the open was handed is wiped")
        assertTrue(spy.seen.any { it.what == "opened envelope" }, "$what: the seed was opened (the check ran after it)")
        assertTrue(spy.kemKeygens.isNotEmpty(), "$what: the open derived the seed's ML-KEM key before the genesis check (spec 01 §5.6)")
        assertEquals(emptyList(), spy.notWiped(), "$what: every array that held a secret of the account is zero")
    }

    @Test fun anHonestVersion3GenesisOpensAndNamesTheSeedsKemKey() {
        for ((row, k) in rows.zip(listOf(alice, bob))) {
            val served = G3OpenRig.served(base, row.identitySeed, honest(k))
            val spy = G3OpenSpy(base)
            val account = assertIs<AccountOpenResult.Opened>(AccountOpen.open(spy, G3.USER, served.uvk(), served.keys, G3.INSTANCE), row.name).account
            try {
                assertEquals(Bytes.toHexLower(row.ekSha256), Seam.kemKeyOfFields(account.genesis.fields), "${row.name}: f3.json's ek hash")
                // The ek the open derived is the one the genesis names.
                assertTrue(spy.kemKeygens.any { base.sha256(it.publicKey).contentEquals(row.ekSha256) }, row.name)
            } finally {
                account.wipe()
            }
            // The seeds the open derived from, the ML-KEM seed and the dk: zero once the account is wiped.
            val held = setOf("X25519 seed", "Ed25519 seed", "ML-KEM seed", "ML-KEM dk")
            assertEquals(emptyList(), spy.seen.filter { it.what in held && !G3.allZero(it.array) }.map { it.what }, "${row.name}: after the wipe")
        }
    }

    @Test fun aStoredVersion2GenesisIsTheIdentityFaultAndLeavesNoKey() {
        val v2 = aliceFrame(G3.v2(G3.USER, alice.identityB64))
        assertFault(G3OpenRig.served(base, alice.seed, v2), "bad_statement", "a version-2 genesis")
        // A version-2 genesis marked for another instance: refused as version 2 first, before the instance check.
        assertFault(G3OpenRig.served(base, alice.seed, aliceFrame(G3.v2(G3.USER, alice.identityB64, instanceId = G3.OTHER_INSTANCE))),
            "bad_statement", "a version-2 genesis of another instance")
    }

    @Test fun theCommandLinesPasswordOpenRefusesAVersion2GenesisToo() {
        val served = G3OpenRig.served(base, alice.seed, aliceFrame(G3.v2(G3.USER, alice.identityB64)), G3OpenRig.PASSWORD)
        val spy = G3OpenSpy(base)
        val result = AccountOpen.openWithPassword(spy, G3.USER, G3OpenRig.PASSWORD.toCharArray(), served.keys, G3.INSTANCE)
        assertEquals("bad_statement", assertIs<PasswordOpen.IdentityFault>(result).reason)
        assertEquals(emptyList(), spy.notWiped(), "nothing is left after the password open's fault")
    }

    @Test fun aKemKeyThatIsNotTheSeedsIsTheIdentityFault() {
        // Alice's genesis, validly signed by her, naming bob's ML-KEM key.
        assertFault(G3OpenRig.served(base, alice.seed, aliceFrame(G3.v3(G3.USER, alice.identityB64, bob.kemKey))), "identity_mismatch",
            "another account's kemKey")
        // A kemKey of 64 zeros (in grammar; no key's hash).
        assertFault(G3OpenRig.served(base, alice.seed, aliceFrame(G3.v3(G3.USER, alice.identityB64, "0".repeat(64)))), "identity_mismatch",
            "a kemKey of zeros")
        // Control: the same open with alice's own kemKey passes, so the fault above is the kemKey's.
        val control = G3OpenRig.served(base, alice.seed, honest(alice))
        assertIs<AccountOpenResult.Opened>(AccountOpen.open(base, G3.USER, control.uvk(), control.keys, G3.INSTANCE)).account.wipe()
    }

    @Test fun aFilledPqSigOrAMalformedVersion3IsTheIdentityFault() {
        val good = G3.v3(G3.USER, alice.identityB64, alice.kemKey)
        assertFault(G3OpenRig.served(base, alice.seed, aliceFrame(good.with("pqSig", G3.q("ed25519")))), G3.NEEDS_NEWER, "a filled pqSig")
        assertFault(G3OpenRig.served(base, alice.seed, aliceFrame(good.with("pqSig", G3.q("NONE")))), G3.NEEDS_NEWER, "pqSig NONE")
        assertFault(G3OpenRig.served(base, alice.seed, aliceFrame(good.moved("kemKey", after = "pqSig"))), "non_canonical", "pqSig before kemKey")
        assertFault(G3OpenRig.served(base, alice.seed, aliceFrame(good.doubled("kemKey"))), "non_canonical", "kemKey twice")
        assertFault(G3OpenRig.served(base, alice.seed, aliceFrame(good.without("pqSig"))), "non_canonical", "no pqSig")
        assertFault(G3OpenRig.served(base, alice.seed, aliceFrame(good.with("kemKey", G3.q(alice.kemKey.uppercase())))), "non_canonical",
            "kemKey in upper case")
        assertFault(G3OpenRig.served(base, alice.seed, G3.frame(base, bob.signing, good.render())), "signer_not_pinned_key", "signed by bob")
    }

    @Test fun theOpenedSeedsEkIsWhatTheCheckComparesNotAnythingServed() {
        // The served keys carry no ML-KEM key at all: the ek can only come from the seed. Two accounts' honest genesis
        // frames swapped between their served keys are both refused, each at its signer.
        assertFault(G3OpenRig.served(base, alice.seed, honest(bob)), "signer_not_pinned_key", "bob's genesis served to alice")
        val served = G3OpenRig.served(base, alice.seed, honest(alice))
        val account = assertIs<AccountOpenResult.Opened>(AccountOpen.open(base, G3.USER, served.uvk(), served.keys, G3.INSTANCE)).account
        try {
            assertContentEquals(alice.identityPub, account.identityPub())
            assertEquals(alice.kemKey, Seam.kemKeyOfFields(account.genesis.fields))
        } finally {
            account.wipe()
        }
    }
}
