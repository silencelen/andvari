package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.crypto.KeysGoneException
import kotlin.coroutines.cancellation.CancellationException
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.CredentialIdentity
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.engine.AppEngine
import io.silencelen.andvari.core.app.engine.EngineAppApi
import io.silencelen.andvari.core.app.engine.RestoredStopRig
import io.silencelen.andvari.core.app.engine.RestoredStopRig.STRONG
import io.silencelen.andvari.core.app.engine.RestoredStopRig.signUp
import io.silencelen.andvari.core.app.engine.RestoredStopRig.unlock
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** What the model says the system's list of logins should hold, over the real engine. */
class IphoneSystemLoginsTest {
    private val crypto = createCryptoProvider()

    private class Bed(crypto: CryptoProvider, signedUp: Boolean = true, offlineCopy: Boolean = true) {
        var now = 0L
        val e = RestoredStopRig.env(crypto)
        val crashes = Crashes()
        val m: IphoneTrustModel

        init {
            e.server.offlineCache = offlineCopy
            // Opened a second time, so that the rules of the server are read before the content is.
            if (signedUp) runBlocking {
                e.signUp()
                e.app.lock()
                e.unlock()
            }
            m = model(e.app, crashes, clock = { now })
            seen()
        }

        fun seen() = m.onSnapshot(e.app.snapshot)

        fun save(vararg logins: LoginInput) = runBlocking {
            val c = assertNotNull(e.app.content, "the bed: a vault is open")
            for (l in logins) assertEquals(ActionResult.Ok, c.saveLogin(null, l, null), "the bed: saved")
            assertEquals(ActionResult.Ok, c.syncQuietly(), "the bed: sent")
            seen()
        }

        fun idOf(name: String): String = assertNotNull(e.app.content).state.items.single { it.name == name }.itemId
    }

    private companion object {
        const val SAMPLE_WORD_ONE = "Kq7-river-lantern-41"
        const val SAMPLE_WORD_TWO = "Zt3-amber-orchard-88"
        const val SAMPLE_WORD_THREE = "Wm5-cobalt-harbor-27"
        const val SEED = "JBSWY3DPEHPK3PXP"
        const val OTHER_ORIGIN = "https://other.example"

        fun bank() = LoginInput("Bank", "ann", SAMPLE_WORD_ONE, listOf("https://bank.test"), "", SEED, false)
        fun mail() = LoginInput("Mail", "bea", SAMPLE_WORD_TWO, listOf("https://mail.test", "https://webmail.test"), "", "", false)
        fun shop() = LoginInput("Shop", "cy", SAMPLE_WORD_THREE, listOf("https://shop.test"), "", "", false)

        fun held(answer: IphoneSystemLogins): List<CredentialIdentity> = assertIs<IphoneSystemLogins.Hold>(answer, "held: $answer").list

        suspend fun signOut(a: EngineAppApi) {
            val check = assertNotNull(a.signOutCheck(), "the bed: a check")
            assertEquals(PlainResult.DONE, if (check.needsConfirmation) a.signOutConfirmed(check) else a.signOut(), "the bed: signed out")
        }

        suspend fun forgetTheServer(a: EngineAppApi) {
            val card = assertNotNull(a.snapshot.instance, "the bed: the server's card")
            val check = a.instance.forgetServerCheck(card)
            val r = if (check?.needsConfirmation == true) a.instance.forgetServerConfirmed(check) else a.instance.forgetServer(card)
            assertEquals(PlainResult.DONE, r, "the bed: forgotten")
        }

        inline fun <reified T : EntryScreen> EngineAppApi.at(): T = assertIs<T>(snapshot.entry, "on ${snapshot.entry}")

        /** Sign up at [address] through the first screens and confirm the kit. */
        suspend fun signUpAt(a: EngineAppApi, address: String, email: String) {
            a.entry.openOwnServer(a.at())
            assertEquals(ServerResult.DONE, a.entry.submitServerAddress(a.at(), address))
            assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(a.at()))
            assertEquals(ServerResult.DONE, a.entry.createAccountHere(a.at()))
            assertEquals(SignUpStartResult.DONE, a.entry.startSignUp(a.at(), email, true))
            assertEquals(CodeResult.DONE, a.entry.verifySignUpCode(a.at(), "482915"))
            assertEquals(CreateAccountResult.DONE, a.entry.createAccount(a.at(), NewAccountInput("", "Cyd", STRONG, true)))
            val kit = a.at<EntryScreen.Kit>()
            val doc = assertNotNull(a.kit.kitDocument(kit.kit))
            a.kit.proceedToConfirm(kit.kit)
            val confirm = a.at<EntryScreen.Kit>().kit
            assertEquals(KitConfirmResult.DONE, a.kit.confirmKit(confirm, confirm.groupsToType.map { doc.groups[it - 1] }))
            assertEquals(AppPhase.UNLOCKED, a.snapshot.phase)
        }
    }

    /** Attack: a list kept in the system while nobody is signed in on this device. */
    @Test
    fun nobodySignedInEmptiesTheList() {
        val b = Bed(crypto, signedUp = false)
        assertEquals(AppPhase.ENTRY, b.e.app.snapshot.phase, "the bed: the first screens")
        assertEquals(IphoneSystemLogins.Forget, b.m.systemLogins())
        b.crashes.none()
    }

    /** Attack: a host or username lost or swapped, an address dropped, or a password carried along. */
    @Test
    fun anOpenVaultHoldsOneEntryPerWebAddressAndNoPassword() {
        val b = Bed(crypto)
        b.save(bank(), mail())
        val bank = b.idOf("Bank")
        val mail = b.idOf("Mail")
        val list = held(b.m.systemLogins())
        assertEquals(3, list.size, "one entry per web address: $list")
        assertEquals(
            setOf(
                CredentialIdentity(bank, "bank.test", "ann", true),
                CredentialIdentity(mail, "mail.test", "bea", false),
                CredentialIdentity(mail, "webmail.test", "bea", false),
            ),
            list.toSet(),
        )
        val texts = list.flatMap { listOf(it.itemId, it.host, it.username, it.toString()) } + b.m.systemLogins().toString()
        for (word in listOf(SAMPLE_WORD_ONE, SAMPLE_WORD_TWO)) {
            assertTrue(texts.none { word in it }, "no password in the answer")
        }
        assertTrue(texts.none { SEED in it }, "no one-time code seed in the answer")
        assertNull(b.m.wentWrong.value, "nothing said")
        b.crashes.none()
    }

    /** Attack: a locked vault's list replaced, or a lock that fell due made by the call itself. */
    @Test
    fun aLockedVaultAndALockThatFellDueLeaveTheList() {
        val b = Bed(crypto)
        b.save(bank())
        b.e.app.lock()
        b.seen()
        assertEquals(AppPhase.LOCKED, b.e.app.snapshot.phase, "the bed: locked, the session kept")
        assertEquals(IphoneSystemLogins.Leave, b.m.systemLogins())

        runBlocking { b.e.unlock() }
        b.seen()
        assertEquals(1, held(b.m.systemLogins()).size, "the bed: open again")
        b.now += RestoredStopRig.JUMP
        assertEquals(0L, b.m.idleLockDueInMs(), "the bed: the lock fell due")
        val shown = b.m.content.value
        val snapshot = b.e.app.snapshot
        assertEquals(IphoneSystemLogins.Leave, b.m.systemLogins())
        assertEquals(AppPhase.UNLOCKED, b.e.app.snapshot.phase, "no lock made by the call")
        assertSame(snapshot, b.e.app.snapshot, "the engine moved nothing")
        assertSame(shown, b.m.content.value, "the content on show stays")
        assertNull(b.m.wentWrong.value, "nothing said")
        b.crashes.none()
    }

    /** Attack: logins offered while the server's rules forbid a copy on this device. */
    @Test
    fun aServerThatForbidsTheCopyHoldsAnEmptyList() {
        val b = Bed(crypto, offlineCopy = false)
        b.save(bank())
        assertTrue(assertNotNull(b.e.app.content).state.items.isNotEmpty(), "the bed: a login is saved")
        assertEquals(emptyList(), held(b.m.systemLogins()))
        b.crashes.none()
    }

    /** Attack: a list kept after the account left this device. */
    @Test
    fun aSignOutAndAForgottenServerEmptyTheList() {
        val out = Bed(crypto)
        out.save(bank())
        runBlocking { signOut(out.e.app) }
        out.seen()
        assertEquals(IphoneSystemLogins.Forget, out.m.systemLogins(), "after the sign-out")
        out.crashes.none()

        val forgot = Bed(crypto)
        forgot.save(bank())
        runBlocking { forgetTheServer(forgot.e.app) }
        forgot.seen()
        assertEquals(AppPhase.ENTRY, forgot.e.app.snapshot.phase, "the bed: the first screens")
        assertEquals(IphoneSystemLogins.Forget, forgot.m.systemLogins(), "after the server was forgotten")
        forgot.crashes.none()
    }

    /** Attack: a reading that starts work, moves what a screen draws, or keeps more at every call. */
    @Test
    fun aHundredCallsGiveOneAnswerAndKeepNothing() {
        val b = Bed(crypto)
        b.save(bank(), mail())
        val first = b.m.systemLogins()
        assertEquals(3, held(first).size, "the bed: open with logins")
        val calls = b.e.server.seen.size
        val snapshot = b.e.app.snapshot
        val shown = b.m.content.value
        val state = b.m.contentState.value
        val kept = b.m.handedEarlyCount()
        repeat(100) { n ->
            assertEquals(first, b.m.systemLogins(), "call $n")
        }
        assertEquals(calls, b.e.server.seen.size, "nothing asked of the server")
        assertSame(snapshot, b.e.app.snapshot, "the engine moved nothing")
        assertSame(shown, b.m.content.value, "the content on show stays")
        assertSame(state, b.m.contentState.value, "its state stays")
        assertEquals(kept, b.m.handedEarlyCount(), "nothing more kept")
        assertEquals(0, b.m.handedEarlyCount(), "nothing kept at all")
        assertNull(b.m.said.value, "nothing said")
        assertNull(b.m.wentWrong.value, "nothing went wrong")
        b.crashes.none()
    }

    /** The engine's api, whose open content throws [toThrow] when asked for its identities. */
    private class Throwing(private val real: AppApi, private val toThrow: Throwable) : AppApi by real {
        private var wrapped: Pair<VaultContent, VaultContent>? = null

        override val content: VaultContent?
            get() {
                val inner = real.content ?: return null
                wrapped?.let { if (it.first === inner) return it.second }
                val outer = object : VaultContent by inner {
                    override fun credentialIdentities(): List<CredentialIdentity> = throw toThrow
                }
                wrapped = inner to outer
                return outer
            }
    }

    private fun answerWhenReadingThrows(toThrow: Throwable): IphoneSystemLogins {
        val b = Bed(crypto)
        b.save(bank())
        val crashes = Crashes()
        val m = model(Throwing(b.e.app, toThrow), crashes, clock = { b.now })
        val answer = m.systemLogins()
        assertNull(m.wentWrong.value, "nothing said")
        crashes.none()
        return answer
    }

    /** Attack: the lock overtakes the reading and the signal is thrown out of a plain function into Swift. */
    @Test
    fun aLockMetWhileReadingAnswersLeaveAndThrowsNothing() {
        assertEquals(IphoneSystemLogins.Leave, answerWhenReadingThrows(KeysGoneException()))
    }

    /** Attack: a cancellation met while reading is thrown out of a plain function into Swift. */
    @Test
    fun aCancellationMetWhileReadingAnswersLeaveAndThrowsNothing() {
        assertEquals(IphoneSystemLogins.Leave, answerWhenReadingThrows(CancellationException()))
    }

    /** Attack: a login of the forgotten account offered under the account signed in after it. */
    @Test
    fun anotherServerAfterTheFirstWasForgottenHoldsOnlyItsOwnLogins() {
        val home = FakeInstance(crypto)
        val other = FakeInstance(crypto, origin = OTHER_ORIGIN, instanceId = "dddddddd-dddd-4ddd-8ddd-dddddddddddd")
        val homeWire = RestoredStopRig.Server(home)
        val otherWire = RestoredStopRig.Server(other)
        val records = RestoredStopRig.Records()
        val engine = AppEngine(AppPlatform.ANDROID, "Device", BearerTransport(mapOf(home.origin to homeWire, other.origin to otherWire)),
            MemoryDeviceState(), MemoryDeviceState(), crypto,
            { home.now }, baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
            cacheFiles = RestoredStopRig.Files(), keepsAtRest = { true }, contentStores = ContentStores(crypto, records, InMemorySaveQueue()), keyWrap = null, clocks = null)
        val a = EngineAppApi(engine).also { it.start() }
        val crashes = Crashes()
        val m = model(a, crashes)
        fun seen() = m.onSnapshot(a.snapshot)
        suspend fun reopen() {
            a.lock()
            assertEquals(io.silencelen.andvari.core.app.VaultUnlockResult.DONE, a.unlock(assertNotNull(a.snapshot.locked), STRONG))
        }
        suspend fun save(l: LoginInput) {
            val c = assertNotNull(a.content)
            assertEquals(ActionResult.Ok, c.saveLogin(null, l, null))
            assertEquals(ActionResult.Ok, c.syncQuietly())
        }
        runBlocking {
            signUpAt(a, "h.example", RestoredStopRig.EMAIL)
            reopen()
            save(bank())
            save(mail())
        }
        seen()
        val first = held(m.systemLogins()).map { it.itemId }.toSet()
        assertEquals(2, first.size, "the bed: the first account's logins held")
        runBlocking { forgetTheServer(a) }
        seen()
        assertEquals(IphoneSystemLogins.Forget, m.systemLogins(), "the bed: the first server forgotten")
        runBlocking {
            signUpAt(a, "other.example", "cyd@example.com")
            reopen()
            save(shop())
        }
        seen()
        val list = held(m.systemLogins())
        val shop = assertNotNull(a.content).state.items.single { it.name == "Shop" }.itemId
        assertEquals(listOf(CredentialIdentity(shop, "shop.test", "cy", false)), list)
        assertTrue(list.none { it.itemId in first || it.username == "ann" || it.username == "bea" }, "nothing of the first account")
        crashes.none()
    }
}
