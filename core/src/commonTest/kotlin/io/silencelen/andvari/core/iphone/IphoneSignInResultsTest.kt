package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.DeletionResult
import io.silencelen.andvari.core.app.DeviceLinkHost
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.IntentResult
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.OperatorResult
import io.silencelen.andvari.core.app.PasswordChangeResult
import io.silencelen.andvari.core.app.ProofResult
import io.silencelen.andvari.core.app.RecoveryChangeResult
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.TwoStepResult
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * The sign-in's results on the iPhone's model (Android's SignInResultsTest, the model's parts; the screens' own words,
 * the way out and the sign-out's confirmation are other parts'): the server's keys not known here, a copy that followed
 * the server's password, a registration refused for its recovery copy's form, and a refused proof that is never a
 * wrong password. The words are the engine's keys, handed as values.
 */
class IphoneSignInResultsTest {
    private inline fun <reified S : EntryScreen> FakeAppApi.on(): S = assertIs<S>(snapshot.entry)

    /** The server signed this phone's account out; it is kept, and the sign-in screen of the same server is open. */
    private fun signInOverTheKeptAccount(): Pair<FakeAppApi, IphoneTrustModel> {
        val api = fake(FakeScene.VAULTS)
        val m = model(api)
        api.script.sessionEndedByServer()
        api.signInAgain(assertNotNull(api.snapshot.locked))
        assertNotNull(api.snapshot.keptSignedOut)
        api.entry.openSignIn(api.on())
        api.entry.openPasswordSignIn(api.on())
        assertEquals(ServerResult.DONE, runBlocking { api.entry.choosePublicInstance(api.on()) })
        return api to m
    }

    /** Attack: the server's keys that this phone does not know are said as a wrong password, or something kept is replaced. */
    @Test
    fun theServersKeysNotKnownHereIsSaidAndNeverAsAWrongPassword() {
        val (api, m) = signInOverTheKeptAccount()
        api.script.signInServerKeysNotKnown = true
        m.run({ entry.submitSignIn(api.on(), FakeScenes.EMAIL, FakeScenes.PASSWORD) })
        val said = assertNotNull(m.saidOn(api.snapshot), "said on the sign-in screen")
        assertEquals(SignInAnswer.SERVER_KEYS_NOT_KNOWN_HERE, said.result)
        assertEquals(CopyKey.SIGN_IN_SERVER_KEYS_NOT_KNOWN_HERE, said.words.key)
        assertNotEquals(m.wordsFor(SignInAnswer.WRONG)?.key, said.words.key, "never a wrong password")
        assertIs<EntryScreen.SignIn>(api.snapshot.entry, "nothing was opened")
        assertNotNull(api.snapshot.keptSignedOut, "nothing kept was replaced")
    }

    /** Attack: the notice that the copy followed the server's password is not the engine's, or is dismissed twice. */
    @Test
    fun aCopyThatFollowedTheServersPasswordIsSaidOnceUntilDismissed() {
        val (api, m) = signInOverTheKeptAccount()
        api.script.signInOverOtherPasswordCopy = true
        m.run({ entry.submitSignIn(api.on(), FakeScenes.EMAIL, FakeScenes.PASSWORD) })
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
        assertEquals(CopyKey.SIGNED_IN_COPY_FOLLOWS_SERVER, assertNotNull(assertNotNull(api.snapshot.account).signInNotice).key)
        m.act { dismissSignInNotice() }
        assertNull(assertNotNull(api.snapshot.account).signInNotice, "once")
    }

    /** Attack: a registration refused for its recovery copy's form is said as something else, or makes an account. */
    @Test
    fun aRegistrationRefusedForTheRecoveryCopysFormSaysSo() {
        val api = fake(FakeScene.CREATE_ACCOUNT)
        val m = model(api)
        api.script.escrowWrongForm = true
        val form = assertIs<EntryScreen.CreateAccount>(api.snapshot.entry)
        m.run({ entry.createAccount(form, NewAccountInput(form.fixedEmail ?: "new@example.com", "Ada", "a much longer master password, 2026!", true)) })
        val said = assertNotNull(m.saidOn(api.snapshot))
        assertEquals(CreateAccountResult.ESCROW_WRONG_FORM, said.result)
        assertEquals(CopyKey.REGISTER_ESCROW_WRONG_FORM, said.words.key)
        assertIs<EntryScreen.CreateAccount>(api.snapshot.entry, "no account was made")
    }

    /** Attack: a server's refusal of a right proof is worded as a wrong password in some result type. */
    @Test
    fun aRefusedProofHasTheSameKeyInEveryResultTypeAndItIsNeverAWrongPassword() {
        val m = model(fake(FakeScene.FIRST_RUN))
        val pairs: List<Pair<IntentResult, IntentResult>> = listOf(
            ProofResult.PROOF_REFUSED to ProofResult.WRONG_PASSWORD,
            TwoStepResult.PROOF_REFUSED to TwoStepResult.WRONG_PASSWORD,
            PasswordChangeResult.PROOF_REFUSED to PasswordChangeResult.WRONG_PASSWORD,
            DeletionResult.PROOF_REFUSED to DeletionResult.WRONG_PASSWORD,
            RecoveryChangeResult.PROOF_REFUSED to RecoveryChangeResult.WRONG_PASSWORD,
            KitConfirmResult.PROOF_REFUSED to KitConfirmResult.WRONG_PASSWORD,
            OperatorResult.PROOF_REFUSED to OperatorResult.WRONG_PASSWORD,
            ServerResult.PROOF_REFUSED to ServerResult.WRONG_PASSWORD,
        )
        for ((r, wrong) in pairs) {
            assertEquals(CopyKey.SERVER_REFUSED_PROOF, assertNotNull(m.wordsFor(r)).key, "$r")
            assertNotEquals(CopyKey.SERVER_REFUSED_PROOF, m.wordsFor(wrong)?.key, "$wrong")
        }
    }

    /** Walked against the fake: each screen that asks for the master password, with the server refusing the proof. */
    @Test
    fun everyScreenThatAsksForTheMasterPasswordSaysARefusedProofAsTheServersRefusal() {
        fun check(m: IphoneTrustModel, api: FakeAppApi, section: SaidSection? = null, what: String) {
            val said = assertNotNull(if (section == null) m.saidOn(api.snapshot) else m.saidIn(api.snapshot, section), what)
            assertEquals("PROOF_REFUSED", (said.result as Enum<*>).name, what)
            assertEquals(CopyKey.SERVER_REFUSED_PROOF, said.words.key, what)
        }

        var api = fake(FakeScene.VAULTS)
        var m = model(api)
        api.script.serverRefusesProof = true
        m.runIn(SaidSection.PASSWORD_CHANGE, { settings.changeMasterPassword(FakeScenes.PASSWORD, "a much longer master password, 2026!") })
        check(m, api, SaidSection.PASSWORD_CHANGE, "the password change")
        m.run({ settings.openTwoStep() })
        m.run({ settings.startTwoStep(assertNotNull(assertNotNull(snapshot.account).twoStep), FakeScenes.PASSWORD) })
        check(m, api, what = "turning two-step sign-in on")
        m.run({ devices.openDevices() })
        val other = assertNotNull(assertNotNull(assertNotNull(api.snapshot.account).devices).devices.firstOrNull { !it.current })
        m.run({ devices.revokeDevice(other, FakeScenes.PASSWORD) })
        check(m, api, what = "signing a device out")
        m.run({ devices.setRequireLink(true, FakeScenes.PASSWORD) })
        check(m, api, what = "new devices must be linked")
        m.run({ recovery.makeKit(FakeScenes.PASSWORD) })
        check(m, api, what = "a new kit")

        api = fake(FakeScene.HOST_LINK_TYPE_DIGITS)
        m = model(api)
        api.script.serverRefusesProof = true
        m.run({ devices.submitDeviceDigits(assertIs(assertNotNull(snapshot.account).deviceLink), api.script.joiningDeviceCode) })
        val host = assertIs<DeviceLinkHost.Approvable>(assertNotNull(api.snapshot.account).deviceLink)
        m.runIn(SaidSection.DEVICE_LINK, { devices.approveWithPassword(host, FakeScenes.PASSWORD) })
        check(m, api, SaidSection.DEVICE_LINK, "approving a new device")
        assertIs<DeviceLinkHost.Approvable>(assertNotNull(api.snapshot.account).deviceLink, "nothing was approved")

        api = fake(FakeScene.RECOVERY)
        m = model(api)
        api.script.serverRefusesProof = true
        m.run({ recovery.turnOffOperatorRecovery(assertNotNull(assertNotNull(snapshot.account).recovery), FakeScenes.PASSWORD) })
        check(m, api, what = "operator recovery off")

        api = fake(FakeScene.DELETION)
        m = model(api)
        api.script.serverRefusesProof = true
        val deletion = assertNotNull(assertNotNull(api.snapshot.account).deletion)
        m.runIn(SaidSection.DELETION, { settings.deleteAccount(deletion, deletion.email, FakeScenes.PASSWORD, null) })
        check(m, api, SaidSection.DELETION, "deleting the account")
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "nothing was deleted")

        api = fake(FakeScene.KIT_NOT_MADE)
        m = model(api)
        api.script.serverRefusesProof = true
        m.run({ kit.retryKit(assertIs<EntryScreen.Kit>(snapshot.entry).kit, FakeScenes.PASSWORD) })
        check(m, api, what = "making the kit again")
    }
}
