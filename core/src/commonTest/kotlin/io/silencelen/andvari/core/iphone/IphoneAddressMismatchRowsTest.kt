package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AddressMismatchFor
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EntryApi
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.KitScanResult
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The engine's fake, keeping each screen it is asked to recover at the address the card names. Its snapshots follow the
 * fake's at each [sync] and after that call, except while a snapshot of the test's own is [pinned] on show.
 */
private class RecoverRecorder(val inner: FaultyEngine) : AppApi by inner {
    val recovered = ArrayList<EntryScreen.AddressMismatch>()
    var pinned: AppSnapshot? = null
    private val flow = MutableStateFlow(inner.snapshot)

    fun sync() {
        flow.value = pinned ?: inner.snapshot
    }

    override val snapshots: StateFlow<AppSnapshot> get() = flow
    override val snapshot: AppSnapshot get() = flow.value

    override val entry: EntryApi = object : EntryApi by inner.entry {
        override suspend fun recoverAtNamedAddress(screen: EntryScreen.AddressMismatch): KitScanResult {
            recovered += screen
            return inner.entry.recoverAtNamedAddress(screen).also { sync() }
        }
    }
}

/** The iPhone's model and screens over a fake whose address-mismatch screen is on show. */
private class MismatchBed(scene: FakeScene = FakeScene.ADDRESS_MISMATCH_KIT) {
    val crashes = Crashes()
    val faulty = FaultyEngine(fake(scene))
    val api = RecoverRecorder(faulty)
    val m = model(api, crashes)
    val screens = IphoneScreens(m, crashes.scope, {})

    fun seen() {
        api.sync()
        m.onSnapshot(api.snapshot)
    }

    fun all(list: IphoneRowList = screens.rows): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }

    /** The screen's own rows, the rows above every screen left out. */
    fun own(list: IphoneRowList = screens.rows): List<IphoneRow> = all(list).filter { it.id.startsWith(PREFIX) }

    fun ids(list: IphoneRowList = screens.rows): List<String> = own(list).map { it.id }

    inline fun <reified T : IphoneRow> row(id: String, list: IphoneRowList = screens.rows): T = assertIs<T>(all(list).single { it.id == id }, id)

    fun recover(list: IphoneRowList = screens.rows): IphoneRow.Press = assertIs(own(list).single { it.id.startsWith(RECOVER) }, "the recover press")

    fun shown(): EntryScreen.AddressMismatch = assertIs(api.snapshot.entry, "the bed: the mismatch is on show")

    /** A new screen of the values given, of the journey of the screen on show, as the model is told of a snapshot. */
    fun publish(
        dialed: String = shown().dialed,
        cardNames: String = shown().cardNames,
        opening: AddressMismatchFor = shown().opening,
        publicInstance: Boolean = shown().publicInstance,
    ): EntryScreen.AddressMismatch {
        val screen = EntryScreen.AddressMismatch(shown().flow, dialed, cardNames, opening, publicInstance)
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
        const val PREFIX = "addressMismatch."
        const val TITLE = "addressMismatch.title"
        const val DIALED_LABEL = "addressMismatch.dialedLabel"
        const val DIALED = "addressMismatch.dialed"
        const val CARD_LABEL = "addressMismatch.cardLabel"
        const val CARD = "addressMismatch.card"
        const val ADDRESS_GAP = "addressMismatch.addressGap"
        const val LINE = "addressMismatch.line"
        const val NEXT = "addressMismatch.next"
        const val RECOVER = "addressMismatch.recover"
        const val GAP = "addressMismatch.gap"
        const val BACK = "addressMismatch.back"
    }
}

private val BREAK_MARK: Char = Char(0x200B)

private fun sameText(expected: IphoneText, got: IphoneText, what: String) {
    assertEquals(expected.shown(), got.shown(), what)
    assertEquals(expected.isPlaceholder, got.isPlaceholder, "$what: as its source is")
}

/** The dialed address's label by the opening, as the phone chooses it. */
private fun labelOf(opening: AddressMismatchFor): IphonePlaceholder = when (opening) {
    AddressMismatchFor.TYPED_ADDRESS, AddressMismatchFor.TYPED_KIT -> IphonePlaceholder.ADDRESS_YOU_TYPED
    AddressMismatchFor.INVITE -> IphonePlaceholder.ADDRESS_THE_LINK_NAMES
    AddressMismatchFor.DEVICE_LINK -> IphonePlaceholder.ADDRESS_DEVICE_LINK_NAMES
    AddressMismatchFor.KIT -> IphonePlaceholder.ADDRESS_THE_KIT_NAMES
}

/** What to do next by the rule: only where the screen gives no sentence of its own, for an invite or a device link. */
private fun nextOf(s: EntryScreen.AddressMismatch): IphonePlaceholder? = when {
    s.sentence != null -> null
    s.opening == AddressMismatchFor.INVITE -> IphonePlaceholder.ADDRESS_MISMATCH_INVITE
    s.opening == AddressMismatchFor.DEVICE_LINK -> IphonePlaceholder.ADDRESS_MISMATCH_DEVICE_LINK
    else -> null
}

/** The line by the rule: the screen's own sentence, else the approved one filled with the dialed address, then the card's. */
private fun lineOf(s: EntryScreen.AddressMismatch): IphoneText =
    s.sentence?.let { IphoneText.of(it) } ?: IphoneText.approved(IphoneApproved.CARD_OTHER_ADDRESS_BODY, s.dialed, s.cardNames)

private fun expectedIds(s: EntryScreen.AddressMismatch): List<String> {
    val ids = ArrayList<String>()
    if (s.sentence == null) ids += MismatchBed.TITLE
    ids += listOf(MismatchBed.DIALED_LABEL, MismatchBed.DIALED, MismatchBed.CARD_LABEL, MismatchBed.CARD, MismatchBed.ADDRESS_GAP, MismatchBed.LINE)
    if (nextOf(s) != null) ids += MismatchBed.NEXT
    if (s.canRecoverThere) ids += MismatchBed.RECOVER
    ids += listOf(MismatchBed.GAP, MismatchBed.BACK)
    return ids
}

private fun unmarked(id: String): String = if (id.startsWith(MismatchBed.RECOVER + ".")) MismatchBed.RECOVER else id

/** Every row of the screen [s] in [b], checked against the screen, in the phone's order. */
private fun checkList(b: MismatchBed, s: EntryScreen.AddressMismatch, what: String) {
    val l = b.screens.rows
    val ids = b.ids(l)
    assertEquals(ids.size, ids.toSet().size, "$what: no id twice: $ids")
    assertEquals(expectedIds(s), ids.map(::unmarked), "$what: the phone's order")

    if (s.sentence == null) {
        val title = b.row<IphoneRow.Title>(MismatchBed.TITLE, l)
        sameText(IphoneText.Plain(IphoneApproved.CARD_OTHER_ADDRESS_TITLE), title.text, "$what: the title")
    }
    val dialedLabel = b.row<IphoneRow.Line>(MismatchBed.DIALED_LABEL, l)
    sameText(IphoneSentences.placeholder(labelOf(s.opening)), dialedLabel.text, "$what: the dialed address's label")
    assertEquals(IphoneLineLook.QUIET, dialedLabel.look, "$what: the dialed label is quiet")
    val cardLabel = b.row<IphoneRow.Line>(MismatchBed.CARD_LABEL, l)
    sameText(IphoneSentences.placeholder(IphonePlaceholder.ADDRESS_CARD_NAMES), cardLabel.text, "$what: the card's label")
    assertEquals(IphoneLineLook.QUIET, cardLabel.look, "$what: the card's label is quiet")
    for ((id, address) in listOf(MismatchBed.DIALED to s.dialed, MismatchBed.CARD to s.cardNames)) {
        val r = b.row<IphoneRow.Line>(id, l)
        assertEquals(IphoneLineLook.MONO, r.look, "$what: $id is monospaced")
        assertEquals(address, r.text.shown().filter { it != BREAK_MARK }, "$what: $id whole")
    }
    val line = b.row<IphoneRow.Line>(MismatchBed.LINE, l)
    sameText(lineOf(s), line.text, "$what: the line")
    assertEquals(IphoneLineLook.PLAIN, line.look, "$what: the line is plain")
    nextOf(s)?.let {
        val next = b.row<IphoneRow.Line>(MismatchBed.NEXT, l)
        sameText(IphoneSentences.placeholder(it), next.text, "$what: the next line")
    }
    if (s.canRecoverThere) {
        val recover = b.recover(l)
        sameText(IphoneSentences.placeholder(IphonePlaceholder.RECOVER_THERE), recover.label, "$what: the recover press")
        assertEquals(IphonePressStyle.MAIN, recover.style, "$what: the main button")
        assertTrue(recover.enabled, "$what: enabled while the engine is not busy")
        assertFalse(recover.busy, "$what: not busy")
        assertTrue(recover.sends.isEmpty(), "$what: sends no typed text")
    }
    sameText(IphoneText.ph(IphonePlaceholder.BACK), b.row<IphoneRow.Back>(MismatchBed.BACK, l).label, "$what: the way back")
    assertTrue(b.all(l).none { it is IphoneRow.Input }, "$what: no input")
}

/**
 * The address-mismatch screen drawn as rows: both addresses whole under their labels, the line and what to do next by
 * the opening, the recover press only where the screen can recover there, asking once for the screen at the tap, never
 * while the engine is busy, and standing only for the addresses its list showed.
 */
class IphoneAddressMismatchRowsTest {
    /** Attack: a row missing or out of order, a label by another opening, a next line or a recover press where none belongs, an id twice. */
    @Test
    fun theListForEveryOpeningAndThePublicInstanceIsThePhonesScreen() {
        val b = MismatchBed()
        checkList(b, b.shown(), "the kit's scene")
        val typed = MismatchBed(FakeScene.ADDRESS_MISMATCH)
        assertEquals(AddressMismatchFor.TYPED_ADDRESS, typed.shown().opening, "the bed: a typed address")
        checkList(typed, typed.shown(), "the typed address's scene")
        typed.crashes.none()

        val dialed = "https://vault.old.example"
        val card = "https://vault.new.example"
        var recovers = 0
        for (opening in AddressMismatchFor.entries) {
            for (public in listOf(false, true)) {
                val s = b.publish(dialed, card, opening, public)
                val what = "$opening, public $public"
                checkList(b, s, what)
                assertEquals(public, b.ids().none { it == MismatchBed.TITLE }, "$what: the title only without the screen's sentence")
                if (public) assertEquals(CopyKey.CARD_MOVED_UPDATE, s.sentence, "the bed: the public instance's sentence")
                if (s.canRecoverThere) recovers++
            }
        }
        assertEquals(2, recovers, "the bed: a scanned and a typed kit, not on the public instance")
        b.crashes.none()
    }

    /** Attack: an address cut, changed or standing in the other's row; a look-alike host taken for the other. */
    @Test
    fun bothAddressesStandWhole() {
        val pairs = listOf(
            "https://vault.family.example:8443" to "https://vault.family.example:9443",
            "https://a-very-long-host-name-that-goes-on.and-on.through.many.parts.of.a.domain.example.org" to "https://short.example",
            "https://vau1t.family.example" to "https://vault.family.example",
            "http://127.0.0.1:8080" to "https://vault.family.example/path/x",
        )
        val b = MismatchBed()
        for ((dialed, card) in pairs + pairs.map { it.second to it.first }) {
            b.publish(dialed, card)
            val d = b.row<IphoneRow.Line>(MismatchBed.DIALED).text.shown().filter { it != BREAK_MARK }
            val c = b.row<IphoneRow.Line>(MismatchBed.CARD).text.shown().filter { it != BREAK_MARK }
            assertEquals(dialed, d, "$dialed: the dialed row is its address")
            assertEquals(card, c, "$card: the card's row is its address")
            assertNotEquals(card, d, "$dialed: the card's address is not in the dialed row")
            assertNotEquals(dialed, c, "$card: the dialed address is not in the card's row")
        }
        b.crashes.none()
    }

    /** Attack: the two addresses swapped in the approved line. */
    @Test
    fun theLineNamesTheDialedAddressFirstAndTheCardsSecond() {
        val b = MismatchBed()
        val s = b.publish("https://vau1t.family.example", "https://vault.family.example", AddressMismatchFor.TYPED_ADDRESS, false)
        val line = b.row<IphoneRow.Line>(MismatchBed.LINE).text.shown()
        assertEquals(IphoneText.approved(IphoneApproved.CARD_OTHER_ADDRESS_BODY, s.dialed, s.cardNames).shown(), line, "the dialed address first")
        assertNotEquals(IphoneText.approved(IphoneApproved.CARD_OTHER_ADDRESS_BODY, s.cardNames, s.dialed).shown(), line, "never the card's first")
        b.crashes.none()
    }

    /** Attack: a double tap asking twice, another screen asked, a press acting or enabled while the engine is busy. */
    @Test
    fun recoverAsksOnceForTheScreenAtTheTapAndNothingWhileBusy() {
        val b = MismatchBed()
        val screen = b.shown()
        assertTrue(screen.canRecoverThere, "the bed: the kit can recover there")
        val recover = b.recover()
        recover.tap.press(emptyMap())
        recover.tap.press(emptyMap())
        b.seen()
        assertEquals(1, b.api.recovered.size, "asked once: ${b.api.recovered.size}")
        assertSame(screen, b.api.recovered.single(), "for the screen at the tap")
        assertFalse(b.api.snapshot.entry is EntryScreen.AddressMismatch, "the mismatch was left")
        b.crashes.none()

        val c = MismatchBed()
        val kept = c.recover()
        c.holdBusy()
        val busy = c.recover()
        assertFalse(busy.enabled, "disabled while busy")
        assertTrue(busy.busy, "drawn busy")
        val before = c.api.snapshot.entry
        kept.tap.press(emptyMap())
        busy.tap.press(emptyMap())
        assertTrue(c.api.recovered.isEmpty(), "nothing asked while busy")
        assertSame(before, c.api.snapshot.entry, "the mismatch stays on show")
        c.crashes.none()
    }

    /** Attack: a recover kept from a list that showed other addresses or another opening asking for the screen on show. */
    @Test
    fun aKeptRecoverStandsOnlyForWhatItsListShowed() {
        val variants = listOf<Pair<String, (MismatchBed) -> EntryScreen.AddressMismatch>>(
            "another dialed address" to { it.publish(dialed = "https://vault.elsewhere.example") },
            "another card's address" to { it.publish(cardNames = "https://vault.elsewhere.example") },
            "another opening" to { it.publish(opening = if (it.shown().opening == AddressMismatchFor.KIT) AddressMismatchFor.TYPED_KIT else AddressMismatchFor.KIT) },
        )
        for ((what, change) in variants) {
            val b = MismatchBed()
            val kept = b.recover()
            val shown = change(b)
            assertTrue(shown.canRecoverThere, "$what: the bed: the new screen can recover there")
            kept.tap.press(emptyMap())
            assertTrue(b.api.recovered.isEmpty(), "$what: the kept press asks nothing")
            b.recover().tap.press(emptyMap())
            assertEquals(1, b.api.recovered.size, "$what: the newest list's press asks once")
            assertSame(shown, b.api.recovered.single(), "$what: for the screen on show")
            b.crashes.none()
        }

        val b = MismatchBed()
        val first = b.shown()
        val kept = b.recover()
        val shown = b.publish()
        assertNotSame(first, shown, "the bed: a new object")
        kept.tap.press(emptyMap())
        assertEquals(1, b.api.recovered.size, "the same values: the kept press still asks once")
        assertSame(shown, b.api.recovered.single(), "for the screen on show")
        b.crashes.none()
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
            EntryScreen.AddressMismatch::class to MismatchBed.PREFIX,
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
        var mismatches = 0
        for (scene in FakeScene.entries) {
            val b = RowsBed(scene)
            val s = b.api.snapshot
            val place = b.m.placeOf(s)
            val l = b.screens.rows
            assertTrue(l.rows.isNotEmpty(), "$scene: a list")
            assertEquals(IphoneScreenRows.keyOf(b.screens.form, place, s), l.screenKey, "$scene: its key")
            val shown = place.screen
            val own = b.all(l).map { it.id }.filter { !it.startsWith("frame.") }
            when {
                shown != null && shown in built -> assertEquals(built[shown], own, "$scene: its ids")
                shown != null && shown in prefixes -> {
                    if (shown == EntryScreen.AddressMismatch::class) mismatches++
                    val prefix = prefixes.getValue(shown)
                    assertTrue(own.isNotEmpty() && own.all { it.startsWith(prefix) }, "$scene: its own rows: $own")
                }
                else -> assertEquals(listOf("notDrawn." + (shown?.simpleName ?: "none")), own, "$scene: the not-drawn line")
            }
            b.crashes.none()
        }
        assertTrue(mismatches >= 2, "the bed: the scenes show the mismatch: $mismatches")
    }
}
