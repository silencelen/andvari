package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.client.onboard.KemSpy
import io.silencelen.andvari.core.client.onboard.KeysAccountIdTestSeam as Seam
import io.silencelen.andvari.core.client.onboard.KeysRig
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Over the real app interface: the account's ML-KEM key lives exactly as long as the session (spec 01 §5.6, "Keys in
 * memory and the lock"). After the sign-up the session's account holds the pair of the seed the product derived its
 * identity key from; the app's lock zeroes its dk and leaves none alive; the unlock holds the same pair again; the
 * sign-out zeroes that dk and leaves none alive.
 *
 * The seed is the one the product derived the identity key from, as the spy provider saw it; the expected pair is made
 * from it outside the product. Test bed, used as it is: `SweepSteps` (`AccountSweepWorld.kt`: sign-up keeping the kit,
 * lock, unlock, sign-out). Change an assertion only with a written security review.
 */
class AccountKemEngineWipeTest {
    private val base = createCryptoProvider()

    @Test fun theAppsLockAndSignOutLeaveNoDk() = runBlocking<Unit> {
        val spy = KemSpy(base)
        val steps = SweepSteps(spy)
        val w = steps.world()
        steps.registerKeepingKit(w.app, "h.example", steps.alice)
        val account = assertNotNull(w.app.keeper.established).account
        val expected = KeysRig.kemOf(base, spy.seedOf(account.identityPub()))
        try {
            assertContentEquals(expected.publicKey, Seam.kemPublicKey(account), "the session holds the seed's ek")
            assertContentEquals(expected.privateKey, Seam.liveKemPrivateKey(account), "the session holds the seed's dk")
        } finally {
            expected.privateKey.fill(0)
        }
        val dk = Seam.liveKemPrivateKey(account)

        w.app.lock()
        assertEquals(AppPhase.LOCKED, w.app.snapshot.phase)
        assertNull(w.app.keeper.established, "no session is open after the lock")
        assertTrue(KeysRig.allZero(dk), "the lock zeroes the dk")
        assertEquals(emptyList(), spy.liveDks().map { it.mark }, "a dk is alive after the lock")

        assertEquals(VaultUnlockResult.DONE, w.app.unlock(assertNotNull(w.app.snapshot.locked), steps.strong))
        val again = assertNotNull(w.app.keeper.established).account
        assertContentEquals(Seam.kemPublicKey(account), Seam.kemPublicKey(again), "the unlock holds the same pair again")
        val dkAgain = Seam.liveKemPrivateKey(again)

        steps.signOut(w.app)
        assertNull(w.app.keeper.established, "no session is open after the sign-out")
        assertNull(w.app.snapshot.account)
        assertTrue(KeysRig.allZero(dkAgain), "the sign-out zeroes the dk")
        assertEquals(emptyList(), spy.liveDks().map { it.mark }, "a dk is alive after the sign-out")
    }
}
