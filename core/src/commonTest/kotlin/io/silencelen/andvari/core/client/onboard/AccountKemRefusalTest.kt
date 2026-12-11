package io.silencelen.andvari.core.client.onboard

import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.F3Verdict
import io.silencelen.andvari.core.crypto.IdentityF3
import io.silencelen.andvari.core.crypto.KeyPairBytes
import io.silencelen.andvari.core.crypto.MlKem768
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.trust.AccountIdOutcome
import io.silencelen.andvari.core.trust.G3
import io.silencelen.andvari.core.trust.GenesisV3TestSeam as Seam
import io.silencelen.andvari.core.trust.VerifiedGenesis
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * No account ID is ever made over an ML-KEM key that FIPS 203 refuses (spec 01 §5.6: F3 is computed over the account's
 * ML-KEM key; IdentityF3: "no F3 is ever made of a key no engine may encapsulate to").
 *
 * An opened account's ek comes from its seed and passes the check by construction (`AccountKemDerivationTest`). An
 * account built directly from its keys, as the content fake builds its pretend account, can carry any ek; with one of the
 * four refused eks of ml-kem-768.json (a coefficient equal to q, the last coefficient at 4,095, 1,183 bytes, 1,185 bytes)
 * its ID is refused: ONE refusal, the same type and message for all four, no value, no other exception, and no hash of the
 * refused key is taken (the check comes before any hash, as in `IdentityF3.compute`). The same account with its seed's
 * own ek shows the short form of F3: the control that proves the path reads the ek at all.
 *
 * Change an assertion only with a written security review.
 */
class AccountKemRefusalTest {
    private val base = createCryptoProvider()

    /**
     * An account of [seed] (its X25519 and Ed25519 keys) whose ML-KEM pair is [kemSeed]'s, with [ek] in place of that
     * pair's ek when given.
     */
    private fun build(seed: ByteArray, ek: ByteArray?, kemSeed: ByteArray = seed): () -> OpenedAccount = {
        val identity = base.boxKeypairFromSeed(seed.copyOf())
        val signing = base.signKeypairFromSeed(seed.copyOf())
        val own = KeysRig.kemOf(base, kemSeed)
        val kem = if (ek == null) own else KeyPairBytes(ek.copyOf(), own.privateKey)
        // A version-3 genesis taken as verified, as the content fake makes it for its pretend account: it names the
        // seed's own ML-KEM key, whatever ek the account is then given.
        val genesis = VerifiedGenesis(
            Seam.fields(KeysRig.USER, Bytes.toB64(identity.publicKey), Bytes.toHexLower(base.sha256(own.publicKey)), "fake-instance", KeysRig.VAULT, 0),
            "00".repeat(32),
        )
        Seam.openedAccountWith(KeysRig.USER, base.randomBytes(32), identity, signing, kem, genesis, KeysRig.VAULT, base.randomBytes(32))
    }

    @Test fun anAccountWhoseEkFailsTheFips203CheckHasNoIdAndTheRefusalIsOne() {
        val seed = base.randomBytes(32)
        val refused = G3.refusedEks()
        val outcomes = refused.map { (name, ek) ->
            assertFalse(MlKem768.ekPasses(ek), name)
            val pub = base.boxKeypairFromSeed(seed.copyOf()).publicKey
            assertIs<F3Verdict.Malformed>(IdentityF3.compute(base, pub, ek, IdentityF3.EMPTY_PLACE), "$name: IdentityF3.compute refuses it")
            val spy = KemSpy(base)
            val hashes = ArrayList<ByteArray>()
            spy.hashes = hashes
            val outcome = Seam.accountIdOf(spy, build(seed, ek))
            assertTrue(hashes.none { it.contentEquals(ek) }, "$name: the refused key was hashed")
            name to assertIs<AccountIdOutcome.Refused>(outcome, "$name: an account ID was made over a refused ML-KEM key")
        }
        assertEquals(4, outcomes.size)
        val kinds = outcomes.map { (_, r) -> r.refusalType to r.message }.toSet()
        assertEquals(1, kinds.size, "one refusal for every refused key, whatever was wrong with it: $kinds")
    }

    @Test fun theSameAccountWithItsSeedsOwnEkShowsTheShortFormOfF3() {
        val seed = base.randomBytes(32)
        val outcome = assertIs<AccountIdOutcome.Value>(Seam.accountIdOf(KemSpy(base), build(seed, null)))
        assertEquals(AccountIdRig.accountIdOf(base, seed), outcome.accountId)
    }

    @Test fun aWholePairOfAnotherSeedGivesThatKeysF3NeverTheOldForm() {
        // Not a refusal: the account ID names exactly the keys the account holds (the seed binding is the open's check).
        val seed = base.randomBytes(32)
        val otherSeed = base.randomBytes(32)
        val otherEk = KeysRig.kemOf(base, otherSeed).let { p -> p.privateKey.fill(0); p.publicKey }
        val outcome = assertIs<AccountIdOutcome.Value>(Seam.accountIdOf(KemSpy(base), build(seed, null, kemSeed = otherSeed)))
        val pub = base.boxKeypairFromSeed(seed.copyOf()).publicKey
        assertEquals(IdentityF3.shortForm(KeysRig.f3Of(base, pub, otherEk)), outcome.accountId)
        assertTrue(outcome.accountId != AccountIdRig.accountIdOf(base, seed) && outcome.accountId != AccountIdRig.oldAccountId(base, pub))
    }
}
