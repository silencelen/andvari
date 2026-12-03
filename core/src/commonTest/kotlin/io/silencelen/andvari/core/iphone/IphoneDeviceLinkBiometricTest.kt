package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.DeviceLinkHost
import io.silencelen.andvari.core.app.DevicesApi
import io.silencelen.andvari.core.app.HealthTilesView
import io.silencelen.andvari.core.app.HealthView
import io.silencelen.andvari.core.app.ProofResult
import io.silencelen.andvari.core.app.content.ItemText
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeHostLink
import io.silencelen.andvari.core.app.fake.FakeHostStep
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CompletableDeferred
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The device link's step of approval by fingerprint or face: the press, its ask, its looks and its answers. */
class IphoneDeviceLinkBiometricTest {
    /** The engine's devices, counting every approval and able to hold or answer the one by fingerprint or face. */
    private class Counted(val inner: DevicesApi) : DevicesApi by inner {
        val screens = ArrayList<DeviceLinkHost.Approvable>()
        val reasons = ArrayList<String?>()
        var typed = 0
        var typedGate: CompletableDeferred<ProofResult>? = null
        var gate: CompletableDeferred<ProofResult>? = null
        var answer: ProofResult? = null

        val asked: Int get() = screens.size

        override suspend fun approveWithPassword(screen: DeviceLinkHost.Approvable, password: String): ProofResult {
            typed++
            typedGate?.let { return it.await() }
            return inner.approveWithPassword(screen, password)
        }

        override suspend fun approveWithBiometrics(screen: DeviceLinkHost.Approvable, reason: String?): ProofResult {
            screens += screen
            reasons += reason
            gate?.let { return it.await() }
            answer?.let { return it }
            return inner.approveWithBiometrics(screen, reason)
        }
    }

    private class Api(val fake: FakeAppApi) : AppApi by fake {
        var busy = false
        val counted = Counted(fake.devices)
        override val devices: DevicesApi get() = counted
        override val snapshot: AppSnapshot
            get() {
                val s = fake.snapshot
                return if (busy) AppSnapshot(s.phase, s.entry, s.locked, s.account, s.instance, s.oldData, true) else s
            }
    }

    private class Bed {
        val crashes = Crashes()
        val api = Api(fake(FakeScene.VAULTS))
        val m = model(api, crashes, { 1_000L })
        val screens = IphoneScreens(m, crashes.scope, {})
        val asks: Counted get() = api.counted

        init {
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun all(list: IphoneRowList = screens.rows): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }
        fun ids(): List<String> = all().map { it.id }.filter { !it.startsWith("frame.") }
        fun page(): List<String> = ids().filter { it.startsWith(PAGE) }
        fun press(id: String, list: IphoneRowList = screens.rows): IphoneRow.Press = assertIs<IphoneRow.Press>(all(list).single { it.id == id }, id)
        fun line(id: String): IphoneRow.Line = assertIs<IphoneRow.Line>(all().single { it.id == id }, id)
        fun tap(id: String) {
            press(id).tap.press(emptyMap())
            seen()
        }

        fun number(): Long = assertNotNull(m.deviceLinkNumberNow, "the bed: the link's number")
        fun bio(): String = BIOMETRIC + number()
        fun approve(): String = APPROVE + number()

        fun publish() {
            api.fake.publish()
            seen()
        }

        fun start(step: FakeHostStep = FakeHostStep.APPROVABLE) {
            if (!m.settingsOnShow()) tap(SETTINGS)
            if (api.snapshot.account?.devices == null) tap(OPEN)
            tap(ADD)
            assertIs<DeviceLinkHost.Shown>(host(), "the bed: a link stands")
            to(step)
        }

        fun host(): DeviceLinkHost? = api.snapshot.account?.deviceLink
        fun hostLink(): FakeHostLink = assertNotNull(api.fake.session?.hostLink, "the bed: the engine's link")
        fun step(change: (FakeHostLink) -> Unit) {
            change(hostLink())
            publish()
        }

        fun to(step: FakeHostStep) = step { it.step = step }

        fun offer(on: Boolean) {
            api.fake.script.quickUnlock = on
            publish()
            assertEquals(on, assertIs<DeviceLinkHost.Approvable>(host(), "the bed: approvable").biometricsOffered, "the bed: offered $on")
        }

        fun back() {
            assertIs<IphoneRow.Back>(all().single { it.id == BACK }).tap.press(emptyMap())
            seen()
        }

        fun lockAndUnlock() {
            screens.actions.lock()
            seen()
            assertEquals(AppPhase.LOCKED, api.snapshot.phase, "the bed: locked")
            m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
            seen()
        }

        /** A direct call of the action; the answer it gave. */
        fun direct(number: Long): ProofResult? {
            val answers = ArrayList<ProofResult?>()
            screens.actions.approveDeviceLinkWithBiometrics(number) { answers += it }
            seen()
            assertTrue(answers.size <= 1, "answered once")
            return answers.firstOrNull()
        }

        fun said(): Said? = m.saidIn(api.snapshot, SaidSection.DEVICE_LINK)

        fun busyPage(): IphoneRowList {
            api.busy = true
            val s = api.snapshot
            api.busy = false
            return IphoneDeviceLinkRows.page(IphoneForm(m, null, {}, {}), m, "case", { s }, screens.actions) { it }
        }
    }

    private companion object {
        const val PAGE = "vault.deviceLink."
        const val SETTINGS = "vault.settings"
        const val OPEN = "vault.settings.devices.open"
        const val ADD = "vault.settings.devices.add"
        const val BACK = "vault.deviceLink.back"
        const val TITLE = "vault.deviceLink.title"
        const val TIME = "vault.deviceLink.timeLeft"
        const val SAID = "vault.deviceLink.said"
        const val CANCEL = "vault.deviceLink.cancel"
        const val APPROVE_LINE = "vault.deviceLink.approve.line"
        const val FIELD = "vault.deviceLink.password"
        const val APPROVE = "vault.deviceLink.approve."
        const val BIOMETRIC = "vault.deviceLink.approveBiometric."
        const val WRONG_WORD = "amber-orchard-47"
    }

    /** Attack: the press drawn where the state does not offer it, a quiet line left beside it, or a direct call asking there. */
    @Test
    fun thePressIsDrawnOnlyWhereTheStateOffersIt() {
        val b = Bed()
        b.start()
        b.offer(true)
        val bio = b.bio()
        assertEquals(listOf(BACK, TITLE, TIME, APPROVE_LINE, FIELD, b.approve(), bio, CANCEL), b.page())
        val press = b.press(bio)
        assertEquals(IphonePlaceholder.DEVICE_LINK_APPROVE_BIOMETRIC, assertIs<IphoneText.Ph>(press.label).placeholder)
        assertEquals(IphonePressStyle.SECOND, press.style)
        assertTrue(press.sends.isEmpty(), "it sends no field")
        assertTrue(press.enabled, "free: enabled")
        assertFalse(b.press(bio, b.busyPage()).enabled, "busy: not enabled")
        assertTrue(b.all().none { it is IphoneRow.Line && it.id.endsWith("notDrawn") }, "no quiet line: ${b.ids()}")

        b.offer(false)
        assertEquals(listOf(BACK, TITLE, TIME, APPROVE_LINE, FIELD, b.approve(), CANCEL), b.page())
        assertTrue(b.all().none { it is IphoneRow.Line && it.id.endsWith("notDrawn") }, "no quiet line: ${b.ids()}")
        assertNull(b.direct(b.number()), "not offered: nothing asked")
        assertEquals(0, b.asks.asked)

        // No other step draws it, and a direct call there asks nothing.
        b.offer(true)
        for (step in listOf(FakeHostStep.SHOWN, FakeHostStep.CLAIMED, FakeHostStep.TYPE_DIGITS, FakeHostStep.APPROVED)) {
            b.to(step)
            assertFalse(b.ids().any { it.startsWith(BIOMETRIC) }, "$step: ${b.ids()}")
            assertNull(b.direct(b.number()), "$step")
        }
        assertEquals(0, b.asks.asked, "no step but approval")
        b.crashes.none()
    }

    /** Attack: a second ask while one is awaited, by either press, or the other press left on while one is awaited. */
    @Test
    fun oneTapAsksOnceWithTheLinkOnShowAndEitherAwaitedApprovalHoldsBoth() {
        val b = Bed()
        b.start()
        b.offer(true)
        val host = assertIs<DeviceLinkHost.Approvable>(b.host())
        val gate = CompletableDeferred<ProofResult>()
        b.asks.gate = gate
        val bio = b.bio()
        val kept = b.press(bio)
        b.tap(bio)
        assertEquals(1, b.asks.asked, "asked once")
        assertSame(host, b.asks.screens.single(), "the link on show")
        assertEquals(IphoneDeviceLinkRows.approvalReason(host), b.asks.reasons.single(), "the device's reason")
        assertTrue(b.m.deviceLinkApprovalAwaited, "awaited")
        kept.tap.press(emptyMap())
        b.tap(bio)
        assertNull(b.direct(b.number()), "a direct call")
        assertEquals(1, b.asks.asked, "nothing more while awaited")
        assertFalse(b.press(bio).enabled, "this press off while awaited")
        assertFalse(b.press(b.approve()).enabled, "the password's press off while awaited")
        b.press(b.approve()).tap.press(mapOf(FIELD to WRONG_WORD))
        b.seen()
        assertEquals(0, b.asks.typed, "the password's tap asks nothing")
        gate.complete(ProofResult.PROOF_REFUSED)
        b.seen()
        assertFalse(b.m.deviceLinkApprovalAwaited, "answered")
        assertTrue(b.press(bio).enabled && b.press(b.approve()).enabled, "both stand again")

        // The other way round: a password approval awaited holds this press.
        val c = Bed()
        c.start()
        c.offer(true)
        val held = CompletableDeferred<ProofResult>()
        c.asks.typedGate = held
        c.press(c.approve()).tap.press(mapOf(FIELD to WRONG_WORD))
        c.seen()
        assertEquals(1, c.asks.typed, "the bed: the password's approval asked")
        assertTrue(c.m.deviceLinkApprovalAwaited, "the bed: the password's approval awaited")
        assertFalse(c.press(c.bio()).enabled, "off while the password's approval is awaited")
        c.tap(c.bio())
        assertNull(c.direct(c.number()), "a direct call")
        assertEquals(0, c.asks.asked, "its tap asks nothing")
        held.complete(ProofResult.UNREACHABLE)
        c.seen()
        assertFalse(c.m.deviceLinkApprovalAwaited, "answered")
        assertTrue(c.press(c.bio()).enabled, "stands again")
        b.crashes.none()
        c.crashes.none()
    }

    /** Attack: a press kept from a page that went, another device's link, an earlier unlock, or behind a recovery kit. */
    @Test
    fun keptPressesAskNothingAndNothingDrawnForOneDeviceIsAskedForAnother() {
        // The page gone, then another device's link on show.
        val b = Bed()
        b.start()
        b.offer(true)
        val first = b.number()
        val kept = b.press(b.bio())
        b.back()
        assertNull(b.host(), "the bed: the link went")
        kept.tap.press(emptyMap())
        b.seen()
        assertNull(b.direct(first), "the page gone")
        b.start()
        b.step { it.name = "other-device"; it.platform = AppPlatform.WEB }
        b.offer(true)
        assertNotEquals(first, b.number(), "the bed: a new number")
        kept.tap.press(emptyMap())
        b.seen()
        assertNull(b.direct(first), "an earlier link's number")
        for (n in listOf(first + 100, 0L, -1L, Long.MIN_VALUE)) assertNull(b.direct(n), "number $n")
        assertEquals(0, b.asks.asked, "nothing kept acts")

        // After a lock and an unlock.
        val c = Bed()
        c.start()
        c.offer(true)
        val number = c.number()
        val keptLock = c.press(c.bio())
        c.lockAndUnlock()
        keptLock.tap.press(emptyMap())
        c.seen()
        assertNull(c.direct(number), "after a lock")
        assertEquals(0, c.asks.asked, "nothing after a lock")

        // A recovery kit's page in front.
        val k = Bed()
        k.start()
        k.offer(true)
        val keptKit = k.press(k.bio())
        val kitNumber = k.number()
        k.m.run({ recovery.makeKit(FakeScenes.PASSWORD) })
        k.seen()
        assertNotNull(k.api.snapshot.account?.kit, "the bed: a kit stands")
        assertTrue(k.page().isEmpty(), "no row of the page: ${k.page()}")
        keptKit.tap.press(emptyMap())
        k.seen()
        assertNull(k.direct(kitNumber), "behind the kit")
        assertEquals(0, k.asks.asked, "nothing behind the kit")
        b.crashes.none()
        c.crashes.none()
        k.crashes.none()
    }

    /** Attack: an answer said in other words or elsewhere, a cancelled prompt moving the page, or a word said after a lock. */
    @Test
    fun eachAnswerIsSaidWhereThePasswordsAnswersAreSaid() {
        // Done: approved, nothing said.
        val d = Bed()
        d.start()
        d.offer(true)
        d.tap(d.bio())
        assertEquals(1, d.asks.asked)
        assertIs<DeviceLinkHost.Approved>(d.host(), "done: approved")
        assertFalse(SAID in d.page(), "done: nothing said")

        // Cancelled, the master password asked for, and a refusal: said under the field, the page as it was.
        val how = listOf(ProofResult.CANCELLED, ProofResult.BIOMETRICS_NOT_USED, ProofResult.PROOF_REFUSED)
        for (r in how) {
            val b = Bed()
            b.start()
            b.offer(true)
            val standing = assertIs<DeviceLinkHost.Approvable>(b.host())
            if (r == ProofResult.CANCELLED) b.api.fake.script.biometricsCancelled = true else b.asks.answer = r
            b.tap(b.bio())
            assertEquals(1, b.asks.asked, "$r: asked")
            val said = assertNotNull(b.said(), "$r: said under the link")
            assertEquals(r, said.result)
            assertNull(said.words?.placeholder, "$r: the result's own words")
            val want = assertNotNull(IphoneText.forResult(r, said.retryAfterSeconds), "$r: words")
            assertEquals(want.shown(), b.line(SAID).text.shown(), "$r: its words")
            assertEquals(IphoneLineLook.ERROR, b.line(SAID).look)
            assertSame(standing, b.host(), "$r: the state as it was")
            assertEquals(listOf(BACK, TITLE, TIME, APPROVE_LINE, FIELD, SAID, b.approve(), b.bio(), CANCEL), b.page(), "$r: where the password's are")
            assertTrue(b.press(b.approve()).enabled && b.press(b.bio()).enabled, "$r: both stand")
            assertFalse(b.m.deviceLinkApprovalAwaited, "$r: nothing awaited")
            b.crashes.none()
        }

        // The engine's own refusal of a changed quick unlock: the master password asked for, in the result's words.
        val n = Bed()
        n.start()
        n.offer(true)
        n.api.fake.script.biometricsRefused = true
        n.tap(n.bio())
        assertEquals(ProofResult.BIOMETRICS_NOT_USED, n.said()?.result)

        // Stale: a lock overtook the prompt; nothing is said on the link's page, before or after the unlock.
        val s = Bed()
        s.start()
        s.offer(true)
        s.api.fake.script.lockDuringPresence = true
        s.tap(s.bio())
        assertEquals(1, s.asks.asked)
        assertNull(s.said(), "stale: nothing said under the link")
        s.m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        s.seen()
        assertNull(s.said(), "stale: nothing after the unlock")
        assertFalse(SAID in s.page(), "stale: no said line")

        // An answer that lands on another link's page says nothing there.
        val o = Bed()
        o.start()
        o.offer(true)
        val gate = CompletableDeferred<ProofResult>()
        o.asks.gate = gate
        o.tap(o.bio())
        o.back()
        o.start()
        o.offer(true)
        gate.complete(ProofResult.PROOF_REFUSED)
        o.seen()
        assertNull(o.said(), "another link: nothing said")
        assertFalse(SAID in o.page(), "another link: no said line")
        d.crashes.none()
        n.crashes.none()
        s.crashes.none()
        o.crashes.none()
    }

    /** Attack: a direction mark of the device's name handed raw to the system prompt, or the platform left out. */
    @Test
    fun theReasonHoldsTheCleanedNameAndThePlatform() {
        val b = Bed()
        b.start()
        val name = "name-y" + Char(0x202E) + "turned"
        b.step { it.name = name; it.platform = AppPlatform.WEB }
        b.offer(true)
        b.asks.answer = ProofResult.CANCELLED
        b.tap(b.bio())
        val reason = assertNotNull(b.asks.reasons.single(), "a reason")
        assertFalse(Char(0x202E) in reason, "no raw direction mark")
        assertTrue(ItemText.label(name) in reason, "the cleaned name")
        assertTrue(AppPlatform.WEB.wireName in reason, "the platform")
        assertEquals(fillTemplate(IphoneDesignWords.DEVICE_APPROVAL_PROMPT, listOf(ItemText.label(name), AppPlatform.WEB.wireName)), reason)
        val host = assertIs<DeviceLinkHost.Approvable>(b.host())
        assertEquals(reason, IphoneDeviceLinkRows.approvalReason(host))
        b.crashes.none()
    }

    /** Attack: a lock while the prompt is out leaves an awaited mark, a word, or a press off after the unlock. */
    @Test
    fun aLockWhileThePromptIsOutLeavesNothingAfterTheUnlock() {
        val b = Bed()
        b.start()
        b.offer(true)
        val gate = CompletableDeferred<ProofResult>()
        b.asks.gate = gate
        b.tap(b.bio())
        assertTrue(b.m.deviceLinkApprovalAwaited, "the bed: awaited")
        b.lockAndUnlock()
        assertFalse(b.m.deviceLinkApprovalAwaited, "nothing awaited after the unlock")
        gate.complete(ProofResult.STALE)
        b.seen()
        assertNull(b.said(), "nothing said")
        if (b.host() == null) b.start()
        b.offer(true)
        assertFalse(SAID in b.page(), "no said line")
        assertTrue(b.press(b.approve()).enabled, "the password's press stands")
        assertTrue(b.press(b.bio()).enabled, "this press stands")
        b.asks.gate = null
        b.asks.answer = ProofResult.CANCELLED
        b.tap(b.bio())
        assertEquals(2, b.asks.asked, "a new tap asks")
        b.crashes.none()
    }

    /** Attack: a quiet line left on the Health page where every list of the view is drawn. */
    @Test
    fun theHealthPageDrawsNoQuietLineForListsNotDrawn() {
        val crashes = Crashes()
        val api = fake(FakeScene.VAULTS)
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})
        m.onSnapshot(api.snapshot)
        val state = assertNotNull(api.content, "the bed: an open vault").state
        val view = HealthView(
            HealthTilesView(0, 0, 0, null, null, 0, 0, 0),
            emptyList(), emptyList(), emptyList(), emptyList(),
            false, false, null, false, null, null, null, null,
        )
        val rows = IphoneHealthRows.rows(IphoneForm(m, null, {}, {}), state, view, api.snapshot, screens.actions)
        val all = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(rows) { out += it } }
        assertTrue(all.isNotEmpty(), "the bed: the page")
        for (r in all) {
            assertFalse(r.id.endsWith("notDrawn"), r.id)
            if (r is IphoneRow.Line) assertNotEquals(IphonePlaceholder.SCREEN_NOT_DRAWN, (r.text as? IphoneText.Ph)?.placeholder, r.id)
        }
        crashes.none()
    }

    /** Attack: a fingerprint press drawn free and tapped once the engine is busy, or a direct call then, asking the engine. */
    @Test
    fun aKeptFingerprintPressAndADirectCallWhileBusyAskNothing() {
        val b = Bed()
        b.start()
        b.offer(true)
        val n = b.number()
        val kept = b.press(b.bio())
        assertTrue(kept.enabled, "the bed: drawn free")
        b.api.busy = true
        kept.tap.press(emptyMap())
        b.seen()
        val answers = ArrayList<ProofResult?>()
        b.screens.actions.approveDeviceLinkWithBiometrics(n) { answers += it }
        b.seen()
        b.api.busy = false
        assertEquals(listOf<ProofResult?>(null), answers, "a direct call while busy: no answer of the engine")
        assertEquals(0, b.asks.asked, "busy: nothing asked")
        b.crashes.none()
    }
}
