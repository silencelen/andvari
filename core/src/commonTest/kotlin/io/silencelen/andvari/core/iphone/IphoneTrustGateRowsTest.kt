package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EntryApi
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.InstanceCardState
import io.silencelen.andvari.core.app.JoinMode
import io.silencelen.andvari.core.app.ServerKind
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.TrustGatePrompt
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.client.pin.TrustGateWording
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The engine's fake, keeping each gate it is asked to confirm or decline. Its snapshots follow the fake's at each
 * [sync] and after each of those two calls, except while a snapshot of the test's own is [pinned] on show.
 */
private class GateRecorder(val inner: FaultyEngine) : AppApi by inner {
    val confirmed = ArrayList<EntryScreen.TrustGate>()
    val declined = ArrayList<EntryScreen.TrustGate>()
    var pinned: AppSnapshot? = null
    private val flow = MutableStateFlow(inner.snapshot)

    fun sync() {
        flow.value = pinned ?: inner.snapshot
    }

    override val snapshots: StateFlow<AppSnapshot> get() = flow
    override val snapshot: AppSnapshot get() = flow.value

    override val entry: EntryApi = object : EntryApi by inner.entry {
        override suspend fun confirmTrustGate(screen: EntryScreen.TrustGate): ServerResult {
            confirmed += screen
            return inner.entry.confirmTrustGate(screen).also { sync() }
        }

        override fun declineTrustGate(screen: EntryScreen.TrustGate) {
            declined += screen
            inner.entry.declineTrustGate(screen)
            sync()
        }
    }
}

/** [this] with the values given changed: a prompt the engine could publish for the same journey. */
private fun TrustGatePrompt.with(
    wording: TrustGateWording = this.wording,
    origin: String = this.origin,
    name: String = this.name,
    key: String = this.operatorKeyShort,
    punycode: Boolean = this.punycodeCaution,
    http: Boolean = this.httpCaution,
    kitChanged: Boolean = this.kitIdentityChanged,
    claimedKind: ServerKind? = this.claimedKind,
): TrustGatePrompt = TrustGatePrompt(wording, origin, name, key, switching, punycode, http, kitChanged, typedKit, claimedKind)

/** The iPhone's model and screens over a fake whose Trust Gate is on show. */
private class GateBed(scene: FakeScene = FakeScene.GATE_TYPED_ADDRESS) {
    val crashes = Crashes()
    val faulty = FaultyEngine(fake(scene))
    val api = GateRecorder(faulty)
    val m = model(api, crashes)
    val screens = IphoneScreens(m, crashes.scope, {})

    fun seen() {
        api.sync()
        m.onSnapshot(api.snapshot)
    }

    fun all(list: IphoneRowList = screens.rows): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }

    /** The screen's own rows, the rows above every screen left out. */
    fun own(list: IphoneRowList = screens.rows): List<IphoneRow> = all(list).filter { it.id.startsWith("trustGate.") }

    fun ids(list: IphoneRowList = screens.rows): List<String> = own(list).map { it.id }

    inline fun <reified T : IphoneRow> row(id: String, list: IphoneRowList = screens.rows): T = assertIs<T>(all(list).single { it.id == id }, id)

    fun confirm(list: IphoneRowList = screens.rows): IphoneRow.Press = assertIs(own(list).single { it.id.startsWith(CONFIRM) }, "the confirm")

    fun cancel(list: IphoneRowList = screens.rows): IphoneRow.Press = assertIs(own(list).single { it.id.startsWith(CANCEL) }, "the cancel")

    fun gate(): EntryScreen.TrustGate = assertIs(api.snapshot.entry, "the bed: the gate is on show")

    /** [prompt] published as a new screen of the journey of the gate on show, as the model is told of a snapshot. */
    fun publish(prompt: TrustGatePrompt, journeyOf: EntryScreen.TrustGate = gate()): EntryScreen.TrustGate {
        val screen = EntryScreen.TrustGate(assertNotNull(journeyOf.flow, "the bed: a journey"), prompt)
        api.pinned = AppSnapshot(AppPhase.ENTRY, screen, null, null, null, null, false)
        seen()
        return screen
    }

    fun holdBusy() {
        faulty.fake.script.holdNext()
        crashes.scope.launch { faulty.fake.openAppLink("andvari://held") }
        seen()
        assertTrue(api.snapshot.busy, "the bed: the engine is busy")
    }

    companion object {
        const val TITLE = "trustGate.title"
        const val ORIGIN = "trustGate.origin"
        const val PUNYCODE = "trustGate.punycode"
        const val HTTP = "trustGate.http"
        const val KEY_LABEL = "trustGate.keyLabel"
        const val KEY = "trustGate.key"
        const val GAP = "trustGate.gap"
        const val CANCEL = "trustGate.cancel"
        const val CONFIRM = "trustGate.confirm"
    }
}

private val BREAK_MARK: Char = Char(0x200B)

private fun sameText(expected: IphoneText, got: IphoneText, what: String) {
    assertEquals(expected.shown(), got.shown(), what)
    assertEquals(expected.isPlaceholder, got.isPlaceholder, "$what: as its source is")
}

/** The title by the rule: the prompt's own, or the approved one where it gives none. */
private fun titleOf(p: TrustGatePrompt): IphoneText = p.title?.let { IphoneText.of(it) } ?: IphoneText.Plain(IphoneApproved.GATE_TITLE_KIND_CHANGE)

/** The confirm's label by the rule: the prompt's own, the approved one of the kind change, or the placeholder. */
private fun confirmOf(p: TrustGatePrompt): IphoneText = p.confirmLabel?.let { IphoneText.of(it) }
    ?: if (p.wording == TrustGateWording.KIND_CHANGE) IphoneText.Plain(IphoneApproved.GATE_KIND_CHANGE_CONTINUE) else IphoneText.ph(IphonePlaceholder.TRUST_GATE_CONNECT)

/** The ids the gate of [p] shows, the two presses without their mark. */
private fun expectedIds(p: TrustGatePrompt): List<String> {
    val ids = arrayListOf(GateBed.TITLE, GateBed.ORIGIN)
    if (p.punycodeCaution) ids += GateBed.PUNYCODE
    if (p.httpCaution) ids += GateBed.HTTP
    for (i in p.lines.indices) ids += "trustGate.line.$i"
    if (p.wording != TrustGateWording.DEVICE_LINK) ids += listOf(GateBed.KEY_LABEL, GateBed.KEY)
    ids += listOf(GateBed.GAP, GateBed.CANCEL, GateBed.CONFIRM)
    return ids
}

private fun unmarked(id: String): String = when {
    id.startsWith(GateBed.CANCEL + ".") -> GateBed.CANCEL
    id.startsWith(GateBed.CONFIRM + ".") -> GateBed.CONFIRM
    else -> id
}

/** Every row of the gate of [p] in [b], checked against the prompt, in the phone's order. */
private fun checkList(b: GateBed, p: TrustGatePrompt, what: String) {
    val l = b.screens.rows
    val ids = b.ids(l)
    assertEquals(ids.size, ids.toSet().size, "$what: no id twice: $ids")
    assertEquals(expectedIds(p), ids.map(::unmarked), "$what: the phone's order")
    assertEquals(ids.size, b.all(l).count { it.id.startsWith("trustGate.") }, "$what: nothing nested")

    val title = b.row<IphoneRow.Title>(GateBed.TITLE, l)
    sameText(titleOf(p), title.text, "$what: the title")
    assertFalse(title.small, "$what: the phone's large title")

    val origin = b.row<IphoneRow.Line>(GateBed.ORIGIN, l)
    assertEquals(IphoneLineLook.MONO, origin.look, "$what: the origin is monospaced")
    assertEquals(p.origin, origin.text.shown().filter { it != BREAK_MARK }, "$what: the origin exactly")

    p.lines.forEachIndexed { i, line ->
        val r = b.row<IphoneRow.Line>("trustGate.line.$i", l)
        sameText(IphoneSentences.line(line), r.text, "$what: line $i")
        assertEquals(IphoneLineLook.PLAIN, r.look, "$what: line $i plain")
    }

    if (p.wording != TrustGateWording.DEVICE_LINK) {
        val label = b.row<IphoneRow.Line>(GateBed.KEY_LABEL, l)
        sameText(IphoneText.ph(IphonePlaceholder.OPERATOR_KEY), label.text, "$what: the key's label")
        assertEquals(IphoneLineLook.QUIET, label.look, "$what: the key's label is quiet")
        val key = b.row<IphoneRow.Line>(GateBed.KEY, l)
        assertEquals(IphoneLineLook.MONO, key.look, "$what: the key is monospaced")
        assertEquals(p.operatorKeyShort.chunked(4).joinToString(" "), key.text.shown(), "$what: the key's short form in groups of four")
        assertTrue(p.operatorKeyShort.length > 4, "$what: the bed: a key of more than one group")
    }

    val cancel = b.cancel(l)
    sameText(IphoneText.of(CopyKey.CANCEL), cancel.label, "$what: cancel")
    assertEquals(IphonePressStyle.SECOND, cancel.style, "$what: cancel is the second button")
    val confirm = b.confirm(l)
    sameText(confirmOf(p), confirm.label, "$what: the confirm's label")
    assertEquals(IphonePressStyle.MAIN, confirm.style, "$what: the confirm is the main button")
    for (press in listOf(cancel, confirm)) {
        assertTrue(press.enabled, "$what: ${press.id} enabled while the engine is not busy")
        assertFalse(press.busy, "$what: ${press.id} not busy")
        assertTrue(press.sends.isEmpty(), "$what: ${press.id} sends no typed text")
        assertFalse(press.returnsFile, "$what: ${press.id} makes no file")
    }
    assertTrue(b.all(l).none { it is IphoneRow.Input }, "$what: no input")
}

/**
 * The Trust Gate drawn as rows: what the phone's screen draws in its order, the origin exactly, the cautions, the
 * operator key, cancel before confirm, each press making its own call once, nothing pressable while the engine is busy,
 * and a confirm that stands only for the gate its list showed.
 */
class IphoneTrustGateRowsTest {
    /** Attack: a row missing or out of order, a title or a label by another rule, the key's rows in the device-link wording, an id twice. */
    @Test
    fun theListOfEveryWordingIsThePhonesScreen() {
        val wordings = HashSet<TrustGateWording>()
        for (scene in FakeScene.entries) {
            val b = GateBed(scene)
            val screen = b.api.snapshot.entry as? EntryScreen.TrustGate ?: continue
            wordings += screen.prompt.wording
            assertEquals(IphoneScreenRows.keyOf(b.screens.form, b.m.placeOf(b.api.snapshot), b.api.snapshot), b.screens.rows.screenKey, "$scene: its key")
            checkList(b, screen.prompt, "$scene")
            b.crashes.none()
        }
        assertTrue(TrustGateWording.DEVICE_LINK in wordings && TrustGateWording.TYPED_ADDRESS in wordings, "the bed: the wordings: $wordings")

        // The kind change's wording, as the server's card hands it, on a gate of a journey.
        val card = GateBed(FakeScene.CARD_KIND_CHANGED)
        val kind = assertIs<InstanceCardState.KindChanged>(card.api.snapshot.instance?.card, "the bed: the kind changed").gate
        assertEquals(TrustGateWording.KIND_CHANGE, kind.wording, "the bed: the kind change's wording")
        val b = GateBed()
        b.publish(kind)
        checkList(b, kind, "the kind change")
        b.crashes.none()
    }

    /** Attack: the server's name in place of the origin, or anywhere but the engine's own lines. */
    @Test
    fun theOriginIsTheOriginAndTheNameIsOnlyInTheEnginesLines() {
        val b = GateBed()
        val base = b.gate().prompt
        for (p in listOf(base, base.with(name = "Totally Your Bank"), base.with(wording = TrustGateWording.DEVICE_LINK, name = "Totally Your Bank"))) {
            b.publish(p)
            val origin = b.row<IphoneRow.Line>(GateBed.ORIGIN)
            assertEquals(p.origin, origin.text.shown().filter { it != BREAK_MARK }, "the origin's line is the origin")
            for (r in b.own()) {
                if (r.id.startsWith("trustGate.line.")) continue
                val text = when (r) {
                    is IphoneRow.Title -> r.text.shown()
                    is IphoneRow.Line -> r.text.shown()
                    is IphoneRow.Press -> r.label.shown()
                    else -> ""
                }
                assertFalse(text.contains(p.name), "${r.id}: no server's name: $text")
            }
        }
        b.crashes.none()
    }

    /** Attack: a caution missing, shown when not asked, in another look, or the loopback words for a host that is not exactly loopback. */
    @Test
    fun theCautionsAreTheRightRowsTextsAndLooks() {
        val b = GateBed()
        val base = b.gate().prompt.with(punycode = false, http = false)
        b.publish(base)
        assertTrue(b.ids().none { it == GateBed.PUNYCODE || it == GateBed.HTTP }, "no caution asked: ${b.ids()}")

        val puny = base.with(origin = "https://xn--vlt-xla.example", punycode = true)
        b.publish(puny)
        checkList(b, puny, "punycode")
        val p = b.row<IphoneRow.Line>(GateBed.PUNYCODE)
        sameText(IphoneText.Plain(IphoneApproved.PUNYCODE_CAUTION), p.text, "the punycode caution")
        assertEquals(IphoneLineLook.ERROR, p.look, "the punycode caution is an error")
        assertTrue(b.ids().none { it == GateBed.HTTP }, "no http caution")

        val loopback = base.with(origin = "http://127.0.0.1:8080", http = true)
        b.publish(loopback)
        checkList(b, loopback, "loopback")
        val l = b.row<IphoneRow.Line>(GateBed.HTTP)
        sameText(IphoneText.Plain(IphoneApproved.HTTP_LOOPBACK_CAUTION), l.text, "the loopback caution")
        assertEquals(IphoneLineLook.QUIET, l.look, "the loopback caution is quiet")
        assertTrue(b.ids().none { it == GateBed.PUNYCODE }, "no punycode caution")

        for (origin in listOf("http://vault.lan:8080", "http://localhost:8080", "http://127.0.0.1.evil.example", "http://127.0.0.10", "http://127.0.0.1@evil.example")) {
            val other = base.with(origin = origin, http = true)
            b.publish(other)
            checkList(b, other, origin)
            val o = b.row<IphoneRow.Line>(GateBed.HTTP)
            assertEquals(IphonePlaceholder.HTTP_OTHER_DEVICE_CAUTION, assertIs<IphoneText.Ph>(o.text, origin).placeholder, "$origin: the other device's caution")
            assertEquals(IphoneLineLook.ERROR, o.look, "$origin: an error")
        }

        for (origin in listOf("http://127.0.0.1:80@evil.example", "http://127.0.0.1:8080@evil.example", "http://127.0.0.1/x", "http://127.0.0.1:", "http://127.0.0.1:80a")) {
            val other = base.with(origin = origin, http = true)
            b.publish(other)
            checkList(b, other, origin)
            val o = b.row<IphoneRow.Line>(GateBed.HTTP)
            assertEquals(IphonePlaceholder.HTTP_OTHER_DEVICE_CAUTION, assertIs<IphoneText.Ph>(o.text, origin).placeholder, "$origin: the other device's caution")
            assertEquals(IphoneLineLook.ERROR, o.look, "$origin: an error")
        }

        for (origin in listOf("http://127.0.0.1", "http://127.0.0.1:8080")) {
            val same = base.with(origin = origin, http = true)
            b.publish(same)
            checkList(b, same, origin)
            val o = b.row<IphoneRow.Line>(GateBed.HTTP)
            sameText(IphoneText.Plain(IphoneApproved.HTTP_LOOPBACK_CAUTION), o.text, "$origin: the loopback caution")
            assertEquals(IphoneLineLook.QUIET, o.look, "$origin: quiet")
        }

        val both = base.with(origin = "http://xn--vlt-xla.lan", punycode = true, http = true)
        b.publish(both)
        checkList(b, both, "both cautions")
        b.crashes.none()
    }

    /** Attack: the confirm asking twice on a double tap or for another screen, the cancel declining twice. */
    @Test
    fun eachPressMakesItsOwnCallOnce() {
        val b = GateBed()
        val screen = b.gate()
        val confirm = b.confirm()
        confirm.tap.press(emptyMap())
        confirm.tap.press(emptyMap())
        b.seen()
        assertEquals(1, b.api.confirmed.size, "asked once: ${b.api.confirmed.size}")
        assertSame(screen, b.api.confirmed.single(), "for the screen at the tap")
        assertTrue(b.api.declined.isEmpty(), "nothing declined")
        assertFalse(b.api.snapshot.entry is EntryScreen.TrustGate, "the gate was left")
        b.crashes.none()

        val c = GateBed()
        val gate = c.gate()
        val cancel = c.cancel()
        cancel.tap.press(emptyMap())
        cancel.tap.press(emptyMap())
        c.seen()
        assertEquals(1, c.api.declined.size, "declined once")
        assertSame(gate, c.api.declined.single(), "the screen at the tap")
        assertTrue(c.api.confirmed.isEmpty(), "nothing confirmed")
        assertFalse(c.api.snapshot.entry is EntryScreen.TrustGate, "the gate was left")
        c.crashes.none()
    }

    /** Attack: a press enabled while the engine is busy, a confirm not drawn busy then, or a kept press acting. */
    @Test
    fun nothingIsPressableWhileTheEngineIsBusy() {
        for (confirming in listOf(true, false)) {
            val b = GateBed()
            val kept = if (confirming) b.confirm() else b.cancel()
            b.holdBusy()
            val busy = b.screens.rows
            val confirm = b.confirm(busy)
            val cancel = b.cancel(busy)
            assertFalse(confirm.enabled, "the confirm is disabled while busy")
            assertTrue(confirm.busy, "the confirm is drawn busy")
            assertFalse(cancel.enabled, "the cancel is disabled while busy")
            assertFalse(cancel.busy, "the cancel is not drawn busy")
            val before = b.api.snapshot.entry
            kept.tap.press(emptyMap())
            confirm.tap.press(emptyMap())
            cancel.tap.press(emptyMap())
            assertTrue(b.api.confirmed.isEmpty(), "nothing confirmed")
            assertTrue(b.api.declined.isEmpty(), "nothing declined")
            assertSame(before, b.api.snapshot.entry, "the gate stays on show")
            b.crashes.none()
        }
    }

    /** Attack: a press kept from the gate of one server acting on the gate of another journey. */
    @Test
    fun aKeptPressAsksNothingOnAnotherJourneysGate() {
        val b = GateBed()
        val first = b.gate()
        val key = b.screens.rows.screenKey
        val keptConfirm = b.confirm()
        val keptCancel = b.cancel()
        b.faulty.entry.declineTrustGate(first)
        b.seen()
        val own = assertIs<EntryScreen.OwnServer>(b.api.snapshot.entry, "the bed: back to the address")
        b.faulty.fake.script.addServer("https://vault.other.example", "Other", ServerKind.PRIVATE_SERVER).mode = JoinMode.ANYONE
        b.crashes.scope.launch { b.faulty.entry.submitServerAddress(own, "https://vault.other.example") }
        b.seen()
        val second = b.gate()
        assertNotSame(first.journey, second.journey, "the bed: another journey")
        assertNotEquals(first.prompt.origin, second.prompt.origin, "the bed: another server")
        assertNotEquals(key, b.screens.rows.screenKey, "the bed: another key")
        keptConfirm.tap.press(emptyMap())
        keptCancel.tap.press(emptyMap())
        assertTrue(b.api.confirmed.isEmpty(), "another journey: nothing confirmed")
        assertTrue(b.api.declined.isEmpty(), "another journey: nothing declined")
        assertSame(second, b.api.snapshot.entry, "another journey: its gate stays on show")
        b.crashes.none()
    }

    /** Attack: a confirm kept from a list that showed another gate of the same journey pressing the gate on show. */
    @Test
    fun aKeptConfirmStandsOnlyForTheGateItsListShowed() {
        val base = GateBed().gate().prompt
        val variants = listOf(
            "another origin" to base.with(origin = "https://vault.elsewhere.example"),
            "another operator key" to base.with(key = base.operatorKeyShort.reversed().let { if (it == base.operatorKeyShort) "0".repeat(it.length) else it }),
            "another caution" to base.with(punycode = !base.punycodeCaution),
            "another line" to base.with(name = base.name + " Two"),
            "another wording" to base.with(wording = TrustGateWording.LINK_OFFER_SIGN_IN),
            "another http caution" to base.with(http = !base.httpCaution),
        )
        for ((what, variant) in variants) {
            val b = GateBed()
            val first = b.gate()
            val keptConfirm = b.confirm()
            val keptCancel = b.cancel()
            val shown = b.publish(variant, first)
            keptConfirm.tap.press(emptyMap())
            keptCancel.tap.press(emptyMap())
            assertTrue(b.api.confirmed.isEmpty(), "$what: the kept confirm asks nothing")
            assertTrue(b.api.declined.isEmpty(), "$what: the kept cancel asks nothing")
            b.confirm().tap.press(emptyMap())
            assertEquals(1, b.api.confirmed.size, "$what: the newest list's confirm asks once")
            assertSame(shown, b.api.confirmed.single(), "$what: for the gate on show")
            b.crashes.none()
        }

        for (same in listOf(true, false)) {
            val b = GateBed()
            val first = b.gate()
            val kept = b.confirm()
            val shown = b.publish(if (same) first.prompt else first.prompt.with(), first)
            assertNotSame(first, shown, "the bed: a new object")
            kept.tap.press(emptyMap())
            assertEquals(1, b.api.confirmed.size, "the same prompt: the kept confirm still asks once")
            assertSame(shown, b.api.confirmed.single(), "for the gate on show")
            b.crashes.none()
        }
    }

    /** Attack: a scene whose list cannot be built, or another drawn screen's ids changed by this one. */
    @Test
    fun everySceneBuildsAndTheOtherDrawnScreensKeepTheirIds() {
        val built = mapOf<KClass<*>, List<String>>(
            EntryScreen.SignInChoice::class to listOf("signInChoice.title", "signInChoice.link", "signInChoice.password", "signInChoice.forgot", "signInChoice.gap", "signInChoice.back"),
            EntryScreen.Forgot::class to listOf("forgot.title", "forgot.kit", "forgot.operator", "forgot.gap", "forgot.back"),
            EntryScreen.LinkRequired::class to listOf("linkRequired.title", "linkRequired.body", "linkRequired.gap", "linkRequired.link", "linkRequired.cancel"),
        )
        val prefixes = mapOf<KClass<*>, String>(
            EntryScreen.FirstRun::class to "firstRun.",
            EntryScreen.SignInServer::class to "signInServer.",
            EntryScreen.OwnServer::class to "ownServer.",
            EntryScreen.SignIn::class to "signIn.",
            EntryScreen.TrustGate::class to "trustGate.",
            EntryScreen.Server::class to "server.",
            EntryScreen.AddressMismatch::class to "addressMismatch.",
            EntryScreen.JoinInvite::class to "joinInvite.",
            EntryScreen.SignUpEmail::class to "signUpEmail.",
            EntryScreen.SignUpCode::class to "signUpCode.",
            EntryScreen.NotTakingAccounts::class to "notTaking.",
            EntryScreen.LinkDeviceWaiting::class to "linkWaiting.",
            EntryScreen.LinkDeviceEntry::class to "linkEntry.",
            EntryScreen.LinkDeviceCode::class to "linkCode.",
            EntryScreen.InviteEntry::class to "inviteEntry.",
            EntryScreen.LinkDevicePassword::class to "linkPassword.",
        )
        var gates = 0
        for (scene in FakeScene.entries) {
            val b = RowsBed(scene)
            val s = b.api.snapshot
            val place = b.m.placeOf(s)
            val l = b.screens.rows
            assertEquals(IphoneScreenRows.keyOf(b.screens.form, place, s), l.screenKey, "$scene: its key")
            val shown = place.screen
            val own = b.all(l).map { it.id }.filter { !it.startsWith("frame.") }
            when {
                shown != null && shown in built -> assertEquals(built[shown], own, "$scene: its ids")
                shown != null && shown in prefixes -> {
                    if (shown == EntryScreen.TrustGate::class) gates++
                    val prefix = prefixes.getValue(shown)
                    assertTrue(own.isNotEmpty() && own.all { it.startsWith(prefix) }, "$scene: its own rows: $own")
                }
                else -> assertEquals(listOf("notDrawn." + (shown?.simpleName ?: "none")), own, "$scene: the not-drawn line")
            }
            b.crashes.none()
        }
        assertTrue(gates > 0, "the bed: a scene shows the gate")
    }
}
