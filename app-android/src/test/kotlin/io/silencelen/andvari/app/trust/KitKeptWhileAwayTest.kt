package io.silencelen.andvari.app.trust

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.IntentResult
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.KitReason
import io.silencelen.andvari.core.app.KitStep
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.engine.AppEngine
import io.silencelen.andvari.core.app.engine.EngineAppApi
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.client.DeviceState
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A recovery kit on show before the vault opens survives the person leaving the app to look at the copy they saved (a
 * PDF in the Files app, Home, Recents): leaving covers the kit and does not lock at once, the kit's own idle limit keeps
 * running while the app is away, a return past that limit locks before anything is drawn, and a return in time shows the
 * same kit behind the cover's one press, so that the copy just saved is the one typed back. A kit made in Settings with
 * the vault open still locks with the vault. Nothing new is written to the device for it.
 */
class KitKeptWhileAwayTest {
    private var now = 0L
    private val newPassword = "a brand new master password"

    private fun main(name: String) = File("src/main/kotlin/io/silencelen/andvari/app/$name").readText()

    private fun at(scene: FakeScene, prep: (FakeAppApi) -> Unit = {}): Triple<FakeAppApi, EngineLike, TrustModel> {
        val fake = FakeScenes.onPlatform(AppPlatform.ANDROID, scene)
        prep(fake)
        val api = EngineLike(fake)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { now })
        m.onSnapshot(api.snapshot)
        return Triple(fake, api, m)
    }

    /**
     * The process stops with the kit step on show and no excursion armed: the stop the app's lifecycle observer hands to
     * [TrustModel.backgrounded].
     */
    private fun leave(m: TrustModel) = m.backgrounded()

    /** Leave at the kit step, come back [awayMs] later, and press the cover's one button: the words drawn then. */
    private fun leaveAndReturn(api: EngineLike, m: TrustModel, awayMs: Long): List<String>? {
        leave(m)
        now += awayMs
        m.returnedToForeground()
        m.onSnapshot(api.snapshot)
        val kit = (api.snapshot.entry as? EntryScreen.Kit)?.kit ?: return null
        assertTrue(m.kitCovered.value, "the cover comes first at the return")
        m.uncoverKit()
        return assertNotNull(api.kit.kitDocument(kit)).groups
    }

    /** The kit's words in [api] now, and its own limit. */
    private fun words(api: EngineLike): Pair<List<String>, Long> {
        val kit = assertIs<EntryScreen.Kit>(api.snapshot.entry).kit
        return assertNotNull(api.kit.kitDocument(kit)).groups to assertNotNull(kit.idleLockAfterMs)
    }

    /** One kit before the vault opens, made the way [make] makes it: kept while away, locked past its limit. */
    private fun keptThenLockedPastItsLimit(scene: FakeScene, prep: (FakeAppApi) -> Unit = {}, make: (EngineLike, TrustModel) -> Unit = { _, _ -> }) {
        now = 0L
        val (_, api, m) = at(scene, prep)
        make(api, m)
        m.onSnapshot(api.snapshot)
        val (before, limit) = words(api)
        assertEquals(before, leaveAndReturn(api, m, limit - 1), "back in time: the same kit, the same words")
        assertEquals(0, api.locks, "leaving did not lock")
        assertEquals(AppPhase.ENTRY, api.snapshot.phase)

        // Again, and back only after the kit's own limit: locked at the return, before anything of the kit is drawn.
        now += 1
        m.touched()
        m.tick()
        leave(m)
        assertEquals(0, api.locks, "not at the stop")
        assertTrue(m.kitCovered.value, "covered at the stop")
        assertEquals(limit, m.idleLockDueInMs(), "the hard lock's wait while away: the kit's own limit")
        now += limit
        m.returnedToForeground()
        assertEquals(1, api.locks, "past the limit: locked as the app comes back")
        assertFalse(api.snapshot.entry is EntryScreen.Kit, "nothing of the kit is left to draw")
        assertNull(m.kitScreen.document)
    }

    // ---- the kit at sign-up, at an unlock while none is confirmed, and after a recovery ----

    @Test
    fun theSignUpKitLeftForTheSavedCopyIsTheSameKitAtTheReturnAndLocksPastItsLimit() =
        keptThenLockedPastItsLimit(FakeScene.KIT_REVEAL)

    @Test
    fun theKitAnUnlockMakesWhileNoneIsConfirmedIsKeptTheSameWay() = keptThenLockedPastItsLimit(
        FakeScene.LOCKED,
        prep = { it.script.publicInstance.accounts.values.first().kitSaved = false },
        make = { api, m ->
            m.touched()
            m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
            assertEquals(KitReason.NEVER_SAVED, assertIs<EntryScreen.Kit>(api.snapshot.entry).kit.reason)
        },
    )

    @Test
    fun theKitAfterARecoveryIsKeptTheSameWay() = keptThenLockedPastItsLimit(
        FakeScene.REPLACE_PASSWORD,
        make = { api, m ->
            m.run({ entry.chooseReplacementPassword(assertIs(snapshot.entry), newPassword) })
            assertIs<EntryScreen.Kit>(api.snapshot.entry, "the recovery's new kit")
        },
    )

    @Test
    fun theConfirmStepLeftAndBackInTimeIsTheSameStepOfTheSameKit() {
        now = 0L
        val (_, api, m) = at(FakeScene.KIT_CONFIRM)
        val confirm = assertIs<EntryScreen.Kit>(api.snapshot.entry).kit
        leave(m)
        now += 60_000
        m.returnedToForeground()
        m.onSnapshot(api.snapshot)
        assertEquals(0, api.locks)
        assertTrue(m.kitCovered.value)
        m.uncoverKit()
        val back = assertIs<EntryScreen.Kit>(api.snapshot.entry).kit
        assertEquals(confirm.groupsToType, back.groupsToType, "the same step, the same groups asked for")
        assertFalse(m.kitCovered.value)
    }

    // ---- only the kit itself on show is kept; the vault never opens behind the app ----

    @Test
    fun aConfirmAnsweredAfterThePersonLeftLocksAtOnceAndTheReturnIsTheUnlockScreen() {
        now = 0L
        val (fake, api, m) = at(FakeScene.KIT_REVEAL)
        val (saved, _) = words(api)
        m.act { kit.proceedToConfirm(assertIs<EntryScreen.Kit>(snapshot.entry).kit) }
        m.onSnapshot(api.snapshot)
        val confirm = assertIs<EntryScreen.Kit>(api.snapshot.entry).kit
        assertEquals(KitStep.CONFIRM, confirm.step)
        // Confirm is pressed, and the person leaves before the server answers.
        fake.script.holdNext()
        var result: KitConfirmResult? = null
        m.run({ kit.confirmKit(confirm, confirm.groupsToType.map { saved[it - 1] }) }) { result = it }
        assertTrue(fake.script.holding, "the answer has not come yet")
        leave(m)
        assertEquals(0, api.locks, "the confirm step is kept at the stop")
        fake.script.releaseHold()
        assertEquals(KitConfirmResult.DONE, result, "the kit was confirmed while the app was away")
        assertEquals(1, api.locks, "the vault that opened while away was locked at once")
        assertFalse(api.snapshot.phase == AppPhase.UNLOCKED, "never open behind the app")
        now += 1_000
        m.returnedToForeground()
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.LOCKED, api.snapshot.phase, "the return draws the unlock screen")
        assertNotNull(api.snapshot.locked)
        assertNull(api.snapshot.account, "never the vault list")
    }

    @Test
    fun aConfirmAnsweredWhileAwayThatVoidsTheKitLocksAtOnceAndKeepsNoKeysToTheLimit() {
        now = 0L
        val (fake, api, m) = at(FakeScene.KIT_CONFIRM)
        val confirm = assertIs<EntryScreen.Kit>(api.snapshot.entry).kit
        // Confirm is pressed; the server will say the kit was replaced elsewhere, and the person leaves before it answers.
        fake.script.kitReplacedElsewhere = true
        fake.script.holdNext()
        var result: KitConfirmResult? = null
        m.run({ kit.confirmKit(confirm, confirm.groupsToType.map { "grp-$it" }) }) { result = it }
        assertTrue(fake.script.holding, "the answer has not come yet")
        leave(m)
        assertEquals(0, api.locks, "the confirm step is kept at the stop")
        fake.script.releaseHold()
        assertEquals(KitConfirmResult.REPLACED, result, "the kit was void, answered while the app was away")
        assertEquals(1, api.locks, "no kit is left to keep: locked at once, not at the kit's limit")
        assertFalse(api.snapshot.entry is EntryScreen.Kit, "nothing of the step is left to draw")
        assertFalse(m.kitOnShow(api.snapshot))
        assertNull(m.idleLockDueInMs(), "nothing waits under the clock while away")
        now += 1_000
        m.returnedToForeground()
        m.onSnapshot(api.snapshot)
        assertFalse(api.snapshot.entry is EntryScreen.Kit, "the return shows no kit step")
        assertFalse(api.snapshot.phase == AppPhase.UNLOCKED)
    }

    @Test
    fun aKeptKitStepThatStaysWhileAwayIsNotLockedByLaterSnapshots() {
        now = 0L
        val (_, api, m) = at(FakeScene.KIT_REVEAL)
        leave(m)
        // Whatever the shared code publishes while away, the same step kept at the stop is not locked by it.
        m.onSnapshot(api.snapshot)
        assertEquals(0, api.locks)
        assertEquals(KitStep.REVEAL, assertIs<EntryScreen.Kit>(api.snapshot.entry).kit.step)
    }

    /** At [scene], made as [make] makes it, the step on show is [step]: the stop locks it, as before the kit was kept. */
    private fun locksAtTheStop(scene: FakeScene, step: KitStep, make: (FakeAppApi, EngineLike, TrustModel) -> Unit = { _, _, _ -> }): EntryScreen.Kit {
        now = 0L
        val (fake, api, m) = at(scene)
        make(fake, api, m)
        m.onSnapshot(api.snapshot)
        val kitStep = assertIs<EntryScreen.Kit>(api.snapshot.entry)
        assertEquals(step, kitStep.kit.step)
        leave(m)
        assertEquals(1, api.locks, "locked at the stop")
        assertFalse(api.snapshot.entry is EntryScreen.Kit, "nothing of the step is left to draw")
        assertNull(m.kitScreen.document)
        now += 1_000
        m.returnedToForeground()
        m.onSnapshot(api.snapshot)
        assertFalse(api.snapshot.entry is EntryScreen.Kit, "the return shows no kit step")
        assertFalse(api.snapshot.phase == AppPhase.UNLOCKED)
        return kitStep
    }

    @Test
    fun theStepWhereAKitWasNotMadeLocksAtTheStopWithTheFieldForTheMasterPasswordGone() {
        locksAtTheStop(FakeScene.KIT_NOT_MADE, KitStep.NOT_MADE)
    }

    @Test
    fun theStepWhileAKitIsBeingMadeLocksAtTheStopSoNoKitComesOnShowWhileAway() {
        now = 0L
        val (_, api, m) = at(FakeScene.KIT_MAKING)
        assertEquals(KitStep.MAKING, assertIs<EntryScreen.Kit>(api.snapshot.entry).kit.step)
        leave(m)
        assertEquals(1, api.locks, "locked at the stop")
        // Whatever the shared code publishes from here on, no kit is on show: the lock took the step and its keys.
        assertFalse(m.kitOnShow(api.snapshot))
        now += 1_000
        m.returnedToForeground()
        m.onSnapshot(api.snapshot)
        assertFalse(m.kitOnShow(api.snapshot), "no kit made while away is drawn at the return")
        assertFalse(api.snapshot.phase == AppPhase.UNLOCKED)
    }

    @Test
    fun aKitShownWithARefusalLocksAtTheStop() {
        val kit = locksAtTheStop(FakeScene.REPLACE_PASSWORD, KitStep.REVEAL) { fake, api, m ->
            fake.script.anotherAccountTakenDuringCommit = true
            m.run({ entry.chooseReplacementPassword(assertIs(snapshot.entry), newPassword) })
            assertNotNull(assertIs<EntryScreen.Kit>(api.snapshot.entry).kit.notKeptLine, "the kit with its refusal")
        }
        assertNotNull(kit.kit.notKeptLine)
    }

    // ---- a kit made in Settings with the vault open ----

    @Test
    fun aKitMadeInSettingsWithTheVaultOpenLocksWithTheVaultAsBefore() {
        now = 0L
        val (_, api, m) = at(FakeScene.KIT_IN_SETTINGS)
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
        assertNotNull(assertNotNull(api.snapshot.account).kit, "a kit in Settings")
        leave(m)
        assertEquals(1, api.locks, "the vault and its kit lock at the stop")
        assertEquals(AppPhase.LOCKED, api.snapshot.phase)
    }

    // ---- the cover in the recents picture, and the hard lock while away ----

    @Test
    fun theRecentsPictureNeverHoldsTheKitAndTheHardLockRunsWhileAway() {
        now = 0L
        val (_, api, m) = at(FakeScene.KIT_REVEAL)
        val kit = assertIs<EntryScreen.Kit>(api.snapshot.entry).kit
        assertNotNull(m.kitScreen.documentFor(kit) { api.kit.kitDocument(kit) })
        leave(m)
        assertTrue(m.kitCovered.value, "covered at the stop itself, before any picture of the app is taken")
        assertNull(m.kitScreen.document, "the screens hold nothing of the kit while away")
        assertFalse(m.keepScreenOn.value)
        // The app's window is secure: the system takes no picture of it for Recents at all.
        val activity = main("MainActivity.kt").lines().map { it.substringBefore("//") }
        assertTrue(activity.any { "window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)" in it })
        assertTrue(activity.none { "clearFlags" in it })
        // The stop that does not lock the kit step arms the hard lock, as the print screen's trip does.
        val app = main("trust/TrustApp.kt").lines().joinToString("\n") { it.substringBefore("//") }
        val lockBranch = app.substringAfter("ProcessStop.LOCK -> ").lineSequence().first()
        assertTrue("model.backgrounded()" in lockBranch && "ContentFillSession.HardLock.arm(appContext)" in lockBranch, lockBranch)
    }

    @Test
    fun aTaskSwipedAwayRightAfterLeavingArmsTheHardLockBesideTheStop() {
        // A finishing activity can be destroyed before the process stop is heard; that road calls backgrounded(), which
        // keeps the kit step, so it arms the hard lock too and the kit never outlives its own limit in a living process.
        val activity = main("MainActivity.kt").lines().joinToString("\n") { it.substringBefore("//") }
        val onDestroy = activity.substringAfter("override fun onDestroy()").substringBefore("super.onDestroy()")
        val finishing = onDestroy.lines().filter { "isFinishing" in it }
        assertEquals(1, finishing.size, onDestroy)
        assertTrue("model.backgrounded()" in finishing[0], finishing[0])
        assertTrue("ContentFillSession.HardLock.arm(applicationContext)" in finishing[0], finishing[0])
    }

    // ---- the verify step: "Show the kit again" above the fields ----

    @Test
    fun theVerifyStepsShowAgainPressStandsAboveTheFieldsAsAFullWidthOutlinedButtonWithAnEye() {
        val src = main("trust/KitScreens.kt")
        val confirm = src.substringAfter("private fun KitConfirm(").substringBefore("\n}\n")
        val title = confirm.indexOf("kit.confirmLine?.let { Title(")
        val tries = confirm.indexOf("Placeholder.KIT_FAILED_TRIES")
        val again = confirm.indexOf("ShowKitAgain(")
        val fields = confirm.indexOf("NoCopyOut {")
        val main = confirm.indexOf("Main(UiText.ph(Placeholder.KIT_CONFIRM)")
        assertTrue(title in 0 until tries && tries < again && again < fields && fields < main, "title, tries, the press, the fields, Confirm last")
        assertFalse("Quieter(UiText.ph(Placeholder.KIT_SHOW_AGAIN)" in confirm, "no longer a quiet link after Confirm")
        val press = src.substringAfter("private fun ShowKitAgain(").substringBefore("\n}\n")
        assertTrue("OutlinedButton(" in press && "fillMaxWidth()" in press && "heightIn(min = 48.dp)" in press, press)
        assertTrue("Icons.Default.Visibility" in press && "UiText.ph(Placeholder.KIT_SHOW_AGAIN)" in press, press)
        assertTrue("this.kit.showKitAgain(kit)" in confirm)
        // No copy out and the cover stay as they are.
        assertTrue("modifier = Modifier.semantics(properties = noCopyOutActions)" in confirm)
    }

    // ---- over the shared code's real implementation and its own test server ----

    private val crypto = createCryptoProvider()
    private val strong = "correct horse Battery 9 staple"
    private val alice = "alice@example.com"

    /** A device store that counts every write. */
    private class Counting : DeviceState {
        private val inner = MemoryDeviceState()
        var writes = 0
            private set
        override fun get(key: String): String? = inner.get(key)
        override fun keys(): Set<String> = inner.keys()
        override fun set(key: String, value: String?) {
            writes++
            inner.set(key, value)
        }
    }

    private val opened = ArrayList<EngineAppApi>()

    private fun app(server: FakeInstance, state: DeviceState, secure: DeviceState): EngineAppApi = EngineAppApi(
        AppEngine(
            AppPlatform.ANDROID, "Pixel", BearerTransport(mapOf(server.origin to server)), state, secure, crypto, { server.now },
            baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
        ),
    ).also { opened += it }

    private fun model(api: EngineAppApi): TrustModel =
        TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { now }).also {
            it.start()
            it.onSnapshot(api.snapshot)
        }

    private fun walk(body: suspend () -> Unit) = try {
        runBlocking { body() }
    } finally {
        opened.forEach { runCatching { it.close() } }
    }

    private inline fun <reified T : EntryScreen> AppApi.at(): T = assertIs<T>(snapshot.entry, "on ${snapshot.entry}")

    private fun <R : IntentResult> TrustModel.done(intent: suspend AppApi.() -> R): R {
        var result: R? = null
        runBlocking { run(intent) { result = it }.join() }
        onSnapshot(api.snapshot)
        return assertNotNull(result, "the intent ended without a result: ${wentWrong.value?.text}")
    }

    private fun TrustModel.step(intent: AppApi.() -> Unit) {
        act(intent)
        onSnapshot(api.snapshot)
    }

    private fun TrustModel.signUpToKit(email: String) {
        step { entry.openOwnServer(at()) }
        assertEquals(ServerResult.DONE, done { entry.submitServerAddress(at(), "h.example") })
        (api.snapshot.entry as? EntryScreen.TrustGate)?.let { gate -> assertEquals(ServerResult.DONE, done { entry.confirmTrustGate(gate) }) }
        assertEquals(ServerResult.DONE, done { entry.createAccountHere(at()) })
        assertEquals(SignUpStartResult.DONE, done { entry.startSignUp(at(), email, true) })
        assertEquals(CodeResult.DONE, done { entry.verifySignUpCode(at(), "482915") })
        assertEquals(CreateAccountResult.DONE, done { entry.createAccount(at(), NewAccountInput("", "P", strong, true)) })
        api.at<EntryScreen.Kit>()
    }

    @Test
    fun overTheRealEngineTheSavedCopyIsTheKitTypedBackAndNothingIsWrittenForIt() = walk {
        now = 0L
        val server = FakeInstance(crypto)
        val state = Counting()
        val secure = Counting()
        val a = app(server, state, secure)
        val m = model(a)
        m.signUpToKit(alice)
        val reveal = a.at<EntryScreen.Kit>().kit
        val saved = assertNotNull(a.kit.kitDocument(reveal)).groups
        val limit = assertNotNull(reveal.idleLockAfterMs)
        val piece = server.account(alice).pieceId
        val writes = state.writes + secure.writes

        // The person printed to a PDF and opens it in the Files app: the process stops with the kit on show.
        m.backgrounded()
        now += limit - 1
        m.returnedToForeground()
        m.onSnapshot(a.snapshot)
        assertEquals(AppPhase.ENTRY, a.snapshot.phase, "the kit step is still there")
        assertTrue(m.kitCovered.value, "behind the cover")
        m.uncoverKit()
        val back = a.at<EntryScreen.Kit>().kit
        assertEquals(saved, assertNotNull(a.kit.kitDocument(back)).groups, "the same kit as the saved copy")
        assertNull(kitVoidLine(back), "no earlier kit was voided")
        assertEquals(piece, server.account(alice).pieceId, "the server's kit was not replaced")
        assertEquals(writes, state.writes + secure.writes, "nothing was written to the device for leaving and coming back")

        // The saved copy's groups pass the verify step.
        m.step { kit.proceedToConfirm(back) }
        val confirm = a.at<EntryScreen.Kit>().kit
        assertEquals(KitConfirmResult.DONE, m.done { kit.confirmKit(confirm, confirm.groupsToType.map { saved[it - 1] }) })
        assertEquals(AppPhase.UNLOCKED, a.snapshot.phase)
        assertTrue(server.account(alice).recoveryConfirmed, "the server holds the kit that was saved and typed back")
        assertNull(m.wentWrong.value)
    }

    @Test
    fun aKitLostWithTheProcessIsANewKitThatSaysTheEarlierNoLongerWorks() = walk {
        now = 0L
        val server = FakeInstance(crypto)
        val state = MemoryDeviceState()
        val secure = MemoryDeviceState()
        val m = model(app(server, state, secure))
        m.signUpToKit(alice)
        val first = server.account(alice).pieceId
        m.backgrounded()
        // The phone ended the process while the app was away: the next opening is a new start on the same phone.
        val b = app(server, state, secure)
        val m2 = model(b)
        assertEquals(AppPhase.LOCKED, b.snapshot.phase, "the kept session's lock screen")
        assertEquals(VaultUnlockResult.DONE, m2.done { unlock(assertNotNull(snapshot.locked), strong) })
        val next = b.at<EntryScreen.Kit>().kit
        assertEquals(KitReason.NEVER_SAVED, next.reason, "a new kit")
        assertTrue(first != server.account(alice).pieceId, "the earlier kit was replaced at the server")
        assertEquals(UiText.of(CopyKey.KIT_EARLIER_NOT_CONFIRMED_VOID).shown(), assertNotNull(kitVoidLine(next)).shown(), "the existing notice")
    }
}
