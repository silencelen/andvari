package io.silencelen.andvari.core.client.onboard

import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals

/**
 * The account ID is the short form of F3 (spec 01 §5: "Identity fingerprint = lowercase-hex F3 ... Short form = first 32
 * hex chars"; §5.6: F3 replaces the old form for "the account ID on the recovery kit and in every notice"), computed over
 * the SEED-derived keys, never over what the server serves (§5).
 *
 * 1. For each seed row of f3.json, the opened account's ID is the row's `shortForm`, through the open and through the
 *    command line's password open; the old form (`SHA-256(identityPub)` cut to 32 hex) is never what it shows.
 * 2. A registration's kit names the short form of F3 of the new seed.
 * 3. The ID does not follow a served key: an account opened with a served `identityPub` that is not the seed's is the
 *    identity fault, never an ID.
 * 4. The ID is public: after `wipe()` it is still the short form of F3 (the registration shows the kit of a session the
 *    keeper refused and wiped).
 *
 * The other sites follow from these through tests that already hold them equal and must stay as they are:
 * `AssistedRecoveryTest` compares the assisted recovery's account check (`AssistedStep.CheckAccount.accountId`) and its
 * new kit with the registered account's `accountId` (its lines comparing `check.accountId`, `done.newKit.accountId`, and
 * the delivered account's); `SessionKeeperTest` compares the kit's ID with the unlocked account's. The kit page, the
 * account view and the export are in `AccountIdF3EngineTest`. No site computes the old form: `AccountIdOldFormSourceGuardTest`.
 * The operator's tool anchors on this same ID: `EscrowF3AnchorTest`.
 * Change an assertion only with a written security review.
 */
class AccountIdF3Test {
    private val base = createCryptoProvider()

    private class Sink : SessionSink {
        val sessions = ArrayList<EstablishedSession>()
        override suspend fun established(session: EstablishedSession) { sessions += session }
    }

    @Test fun theOpenedAccountsIdIsTheVectorsShortFormOfF3() {
        for (row in F3Vectors.rows()) {
            val account = KeysRig.open(base, KeysRig.keysFor(base, row.identitySeed))
            try {
                assertEquals(row.shortForm, account.accountId(base), "${row.name}: f3.json's short form")
                assertEquals(32, account.accountId(base).length)
                assertNotEquals(AccountIdRig.oldAccountId(base, row.identityPub), account.accountId(base), "${row.name}: never the old form")
                assertEquals(AccountIdRig.accountIdOf(base, row.identitySeed), account.accountId(base), row.name)
            } finally {
                account.wipe()
            }
        }
    }

    @Test fun theCommandLinesPasswordOpenShowsTheSameId() {
        for (row in F3Vectors.rows()) {
            val keys = KeysRig.keysFor(base, row.identitySeed, KeysRig.STRONG)
            val account = assertIs<PasswordOpen.Opened>(
                AccountOpen.openWithPassword(base, KeysRig.USER, KeysRig.STRONG.toCharArray(), keys.keys, KeysRig.INSTANCE), row.name,
            ).account
            try {
                assertEquals(row.shortForm, account.accountId(base), "${row.name}: openWithPassword")
            } finally {
                account.wipe()
            }
        }
    }

    @Test fun aRegistrationsKitNamesTheShortFormOfF3OfTheNewSeed() = runBlocking<Unit> {
        val spy = KemSpy(base)
        val server = FakeInstance(spy)
        val state = MemoryDeviceState()
        val sink = Sink()
        val o = WireOnboarding(server.origin, server, server.pinnedTrust(state), KnownDevices(state, spy), sink, spy, state, "android", "Pixel",
            { server.now }, work = Dispatchers.Unconfined)
        o.signupStart(KeysRig.EMAIL, true)
        val ticket = assertIs<SignupVerify.Ticket>(o.signupVerify(KeysRig.EMAIL, "482915"))
        val reg = assertIs<Registration.Registered>(o.register(RegistrationAuth.Ticket(ticket),
            RegistrationForm(KeysRig.EMAIL, "Alice", KeysRig.STRONG.toCharArray(), true, RecoveryChoiceKind.PRIVATE, "Pixel", "android")))
        val account = sink.sessions.single().account
        val expected = AccountIdRig.accountIdOf(base, spy.seedOf(account.identityPub()))
        assertEquals(expected, reg.kit.accountId, "the kit names the short form of F3")
        assertEquals(expected, account.accountId(base), "the session's account shows the same ID")
        assertNotEquals(AccountIdRig.oldAccountId(base, account.identityPub()), reg.kit.accountId, "never the old form")
        account.wipe()
    }

    @Test fun theAccountIdIsTheShortFormOfF3BeforeAndAfterTheWipe() {
        for (row in F3Vectors.rows()) {
            val account = KeysRig.open(KemSpy(base), KeysRig.keysFor(base, row.identitySeed))
            assertEquals(row.shortForm, account.accountId(base), "${row.name}: the account ID before the wipe")
            account.wipe()
            assertEquals(row.shortForm, account.accountId(base), "${row.name}: the account ID is readable after the wipe")
        }
    }

    @Test fun aServedIdentityKeyThatIsNotTheSeedsGivesNoId() {
        val rows = F3Vectors.rows()
        val keys = KeysRig.keysFor(base, rows[0].identitySeed)
        val other = KeysRig.keysFor(base, rows[1].identitySeed)
        val result = AccountOpen.open(base, KeysRig.USER, keys.uvk(), keys.keys.copy(identityPub = other.keys.identityPub), KeysRig.INSTANCE)
        assertEquals(AccountOpen.IDENTITY_MISMATCH, assertIs<AccountOpenResult.IdentityFault>(result).reason)
    }
}
