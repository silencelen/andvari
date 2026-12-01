package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EntryApi
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.JoinMode
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.app.fake.FakeServer
import io.silencelen.andvari.core.client.pin.PinRoot
import kotlinx.coroutines.launch
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The mark the phone puts before each dot and slash of an origin so that it breaks between its parts. */
private val ORIGIN_BREAK: Char = Char(0x200B)

/** The engine's fake, keeping each server screen it is asked to create an account on or to sign in on. */
private class ConnectedRecorder(val inner: FaultyEngine) : AppApi by inner {
    val created = ArrayList<EntryScreen.Server>()
    val signedIn = ArrayList<EntryScreen.Server>()

    override val entry: EntryApi = object : EntryApi by inner.entry {
        override suspend fun createAccountHere(screen: EntryScreen.Server): ServerResult {
            created += screen
            return inner.entry.createAccountHere(screen)
        }

        override suspend fun signInHere(screen: EntryScreen.Server): ServerResult {
            signedIn += screen
            return inner.entry.signInHere(screen)
        }
    }

    fun asked(): Int = created.size + signedIn.size
}

/** The iPhone's model and screens over the app connected to a typed server, nobody signed in. */
private class ConnectedBed(scene: FakeScene = FakeScene.SERVER) {
    val crashes = Crashes()
    val faulty = FaultyEngine(fake(scene))
    val api = ConnectedRecorder(faulty)
    val m = model(api, crashes)
    val screens = IphoneScreens(m, crashes.scope, {})

    val family: FakeServer get() = assertNotNull(faulty.fake.script.server(FakeScenes.FAMILY_ORIGIN), "the bed: the typed server")

    fun seen() = m.onSnapshot(api.snapshot)

    fun all(list: IphoneRowList = screens.rows): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }

    /** The ids of the screen's own rows, the rows above every screen left out. */
    fun ids(list: IphoneRowList = screens.rows): List<String> = all(list).map { it.id }.filter { it.startsWith("server.") }

    inline fun <reified T : IphoneRow> row(id: String, list: IphoneRowList = screens.rows): T = assertIs<T>(all(list).single { it.id == id }, id)

    fun server(): EntryScreen.Server = assertIs(api.snapshot.entry, "the bed: the server's screen is on show")

    fun holdBusy() {
        faulty.fake.script.holdNext()
        crashes.scope.launch { faulty.fake.openAppLink("andvari://held") }
        seen()
        assertTrue(api.snapshot.busy, "the bed: the engine is busy")
    }

    /** The same journey's screen published again by the engine itself, after a create the server refused. */
    fun refusedByTheServer() {
        val screen = server()
        crashes.scope.launch { faulty.fake.entry.createAccountHere(screen) }
        seen()
    }

    /** The first screen, then the same address typed again: a new journey reaches the server's screen. */
    fun anotherJourney() {
        screens.actions.startOver()
        seen()
        screens.actions.openOwnServer(assertIs(api.snapshot.entry, "the bed: the first screen"))
        seen()
        screens.actions.submitServerAddress(assertIs(api.snapshot.entry, "the bed: the own server"), FakeScenes.FAMILY_ORIGIN) {}
        seen()
        var steps = 0
        while (api.snapshot.entry is EntryScreen.TrustGate) {
            assertTrue(steps++ < 3, "the bed: the gate is confirmed")
            screens.actions.confirmTrustGate(assertIs(api.snapshot.entry)) {}
            seen()
        }
        server()
    }

    /** A new journey to the server as it now names itself, takes accounts, and is vouched for. */
    fun reopened(name: String, vouched: Boolean, mode: JoinMode, full: Boolean) {
        family.name = name
        family.mode = mode
        family.full = full
        if (vouched) faulty.fake.pin(family, PinRoot.SETUP, null)
        anotherJourney()
    }

    companion object {
        const val INSTANCE = "server.instance"
        const val ORIGIN = "server.origin"
        const val SELF_NAMED = "server.selfNamed"
        const val INSTANCE_GAP = "server.instanceGap"
        const val CREATE = "server.create"
        const val NOT_TAKING = "server.notTaking"
        const val NOT_TAKING_WHY = "server.notTakingWhy"
        const val SIGN_IN = "server.signIn"
        const val GAP = "server.gap"
        const val BACK = "server.back"
    }
}

/**
 * The screen of the server the app is connected to, nobody signed in, drawn as rows: the instance as the sign-in names
 * it, then the create press or the lines that say the server takes no new account, then the sign-in press and the way
 * out; each press asking once for the screen at the tap, and nothing pressable while the engine is busy.
 */
class IphoneServerScreenRowsTest {
    private fun instanceRows(b: ConnectedBed, what: String): List<String> {
        val label = b.server().instance
        val ids = ArrayList<String>()
        if (label.name.isNotEmpty()) {
            ids += ConnectedBed.INSTANCE
            val name = b.row<IphoneRow.Line>(ConnectedBed.INSTANCE)
            assertEquals(label.name, name.text.shown(), "$what: the instance's name")
            assertEquals(IphoneLineLook.PLAIN, name.look, "$what: the name plain")
        } else {
            assertTrue(b.all().none { it.id == ConnectedBed.INSTANCE }, "$what: no name row")
        }
        ids += ConnectedBed.ORIGIN
        val origin = b.row<IphoneRow.Line>(ConnectedBed.ORIGIN)
        assertEquals(label.origin, origin.text.shown().filter { it != ORIGIN_BREAK }, "$what: the origin's line is the origin")
        assertEquals(IphoneLineLook.MONO, origin.look, "$what: the origin monospaced")
        if (label.selfNamed) {
            ids += ConnectedBed.SELF_NAMED
            val mark = b.row<IphoneRow.Line>(ConnectedBed.SELF_NAMED)
            assertEquals(IphoneText.of(CopyKey.AS_THE_SERVER_NAMES_ITSELF).shown(), mark.text.shown(), "$what: the mark by its key")
            assertEquals(IphoneLineLook.QUIET, mark.look, "$what: the mark quiet")
        } else {
            assertTrue(b.all().none { it.id == ConnectedBed.SELF_NAMED }, "$what: no mark")
        }
        return ids
    }

    private fun assertPress(b: ConnectedBed, id: String, label: CopyKey, style: IphonePressStyle, what: String) {
        val p = b.row<IphoneRow.Press>(id)
        assertEquals(IphoneText.of(label).shown(), p.label.shown(), "$what $id: its key")
        assertEquals(style, p.style, "$what $id: the phone's button")
        assertTrue(p.enabled, "$what $id: enabled while the engine is not busy")
        assertFalse(p.busy, "$what $id: not busy")
        assertNull(p.under, "$what $id: no line under it")
        assertTrue(p.sends.isEmpty(), "$what $id: sends no typed text")
        assertFalse(p.returnsFile, "$what $id: makes no file")
    }

    /** Attack: a row missing or out of the phone's order, a label by another key, the instance drawn otherwise, an id twice. */
    @Test
    fun theListForAServerThatTakesAccounts() {
        val cases = listOf(
            Triple("as the scene has it", null as String?, null as Boolean?),
            Triple("no name, not vouched", "", false),
            Triple("named, vouched", "Family", true),
            Triple("no name, vouched", "", true),
        )
        var marks = 0
        var names = 0
        for ((what, name, vouched) in cases) {
            val b = ConnectedBed()
            if (name != null && vouched != null) b.reopened(name, vouched, JoinMode.ANYONE, false)
            assertFalse(b.api.snapshot.busy, "$what: the bed: the engine is not busy")
            val screen = b.server()
            assertNull(screen.notTaking, "$what: the bed: the server takes accounts")
            val l = b.screens.rows
            assertEquals(IphoneScreenRows.keyOf(b.screens.form, b.m.placeOf(b.api.snapshot), b.api.snapshot), l.screenKey, "$what: the screen's key")
            assertFalse(l.centred, "$what: the rows stand at the top")
            assertFalse(l.keepAwake, "$what: the screen keeps nothing awake")
            val all = b.all(l).map { it.id }
            assertEquals(all.size, all.toSet().size, "$what: no two rows share an id: $all")
            val head = instanceRows(b, what)
            if (screen.instance.selfNamed) marks++
            if (screen.instance.name.isNotEmpty()) names++
            assertEquals(head + listOf(ConnectedBed.INSTANCE_GAP, ConnectedBed.CREATE, ConnectedBed.SIGN_IN, ConnectedBed.GAP, ConnectedBed.BACK), b.ids(l), "$what: the phone's order")
            assertIs<IphoneRow.Gap>(b.all(l).single { it.id == ConnectedBed.INSTANCE_GAP }, "$what: a gap")
            assertPress(b, ConnectedBed.CREATE, screen.createAccountLabel, IphonePressStyle.MAIN, what)
            assertPress(b, ConnectedBed.SIGN_IN, screen.signInLabel, IphonePressStyle.SECOND, what)
            assertTrue(b.all(l).none { it.id == ConnectedBed.NOT_TAKING || it.id == ConnectedBed.NOT_TAKING_WHY }, "$what: no line of a server that takes none")
            assertTrue(b.all(l).none { it is IphoneRow.Input }, "$what: no input")
            b.crashes.none()
        }
        assertTrue(marks in 1 until cases.size, "the bed: the mark both present and absent: $marks")
        assertTrue(names in 1 until cases.size, "the bed: the name both present and absent: $names")
    }

    /** Attack: the create press drawn on a server that takes none, the reason missing or misplaced, the sign-in gone. */
    @Test
    fun theListForAServerThatTakesNone() {
        val closed = ConnectedBed().also { it.reopened("Family", false, JoinMode.CLOSED, false) }
        val full = ConnectedBed().also { it.reopened("Family", false, JoinMode.ANYONE, true) }
        val invitationOnly = ConnectedBed(FakeScene.SERVER_INVITATION_ONLY)
        val forms = listOf(
            Triple("closed", closed, CopyKey.SERVER_NOT_TAKING_ACCOUNTS to CopyKey.NOT_TAKING_CLOSED),
            Triple("full", full, CopyKey.SERVER_NOT_TAKING_ACCOUNTS to CopyKey.NOT_TAKING_FULL),
            Triple("invitation only", invitationOnly, CopyKey.SERVER_INVITATION_ONLY to null),
        )
        for ((what, b, keys) in forms) {
            val screen = b.server()
            assertEquals(keys.first, screen.notTaking, "$what: the bed: the screen's line")
            assertEquals(keys.second, screen.notTakingWhy, "$what: the bed: the screen's reason")
            val l = b.screens.rows
            val all = b.all(l).map { it.id }
            assertEquals(all.size, all.toSet().size, "$what: no two rows share an id: $all")
            val head = instanceRows(b, what)
            val lines = if (keys.second == null) listOf(ConnectedBed.NOT_TAKING) else listOf(ConnectedBed.NOT_TAKING, ConnectedBed.NOT_TAKING_WHY)
            assertEquals(head + listOf(ConnectedBed.INSTANCE_GAP) + lines + listOf(ConnectedBed.SIGN_IN, ConnectedBed.GAP, ConnectedBed.BACK), b.ids(l), "$what: the phone's order")
            assertTrue(b.all(l).none { it.id == ConnectedBed.CREATE }, "$what: no create press")
            val line = b.row<IphoneRow.Line>(ConnectedBed.NOT_TAKING)
            assertEquals(IphoneText.of(keys.first).shown(), line.text.shown(), "$what: the line by its key")
            keys.second?.let { why ->
                assertEquals(IphoneText.of(why).shown(), b.row<IphoneRow.Line>(ConnectedBed.NOT_TAKING_WHY).text.shown(), "$what: the reason by its key")
            }
            assertPress(b, ConnectedBed.SIGN_IN, screen.signInLabel, IphonePressStyle.SECOND, what)
            b.crashes.none()
        }
    }

    /** Attack: a press asking for another screen, asking twice on a double tap, or asking the other call. */
    @Test
    fun eachPressAsksItsOwnCallOnce() {
        val b = ConnectedBed()
        val screen = b.server()
        val create = b.row<IphoneRow.Press>(ConnectedBed.CREATE)
        create.tap.press(emptyMap())
        create.tap.press(emptyMap())
        b.seen()
        assertEquals(1, b.api.created.size, "create asked once: ${b.api.created.size}")
        assertSame(screen, b.api.created.single(), "for the screen at the tap")
        assertTrue(b.api.signedIn.isEmpty(), "no sign-in asked")
        b.crashes.none()

        val c = ConnectedBed()
        val shown = c.server()
        val signIn = c.row<IphoneRow.Press>(ConnectedBed.SIGN_IN)
        signIn.tap.press(emptyMap())
        signIn.tap.press(emptyMap())
        c.seen()
        assertEquals(1, c.api.signedIn.size, "sign-in asked once: ${c.api.signedIn.size}")
        assertSame(shown, c.api.signedIn.single(), "for the screen at the tap")
        assertTrue(c.api.created.isEmpty(), "no create asked")
        c.crashes.none()
    }

    /** Attack: a press enabled while the engine is busy, the create press not drawn busy, or a tap kept from before acting. */
    @Test
    fun nothingIsPressableWhileTheEngineIsBusy() {
        for (id in listOf(ConnectedBed.CREATE, ConnectedBed.SIGN_IN)) {
            val b = ConnectedBed()
            val kept = b.row<IphoneRow.Press>(id)
            b.holdBusy()
            val busy = b.screens.rows
            val presses = b.all(busy).filterIsInstance<IphoneRow.Press>().filter { it.id.startsWith("server.") }
            assertEquals(listOf(ConnectedBed.CREATE, ConnectedBed.SIGN_IN), presses.map { it.id }, "$id: both presses drawn")
            for (p in presses) assertFalse(p.enabled, "${p.id}: disabled while busy")
            assertTrue(b.row<IphoneRow.Press>(ConnectedBed.CREATE, busy).busy, "the create press drawn busy")
            assertFalse(b.row<IphoneRow.Press>(ConnectedBed.SIGN_IN, busy).busy, "the sign-in press not drawn busy")
            val before = b.api.snapshot.entry
            kept.tap.press(emptyMap())
            b.row<IphoneRow.Press>(id, busy).tap.press(emptyMap())
            assertEquals(0, b.api.asked(), "$id: nothing asked")
            assertSame(before, b.api.snapshot.entry, "$id: the screen stays on show")
            b.crashes.none()
        }
    }

    /** Attack: a press kept from another journey's server screen acting, or a kept create acting once the screen offers none. */
    @Test
    fun aKeptPressAsksNothingElsewhere() {
        val o = ConnectedBed()
        val first = o.server()
        val key = o.screens.rows.screenKey
        val keptCreate = o.row<IphoneRow.Press>(ConnectedBed.CREATE)
        val keptSignIn = o.row<IphoneRow.Press>(ConnectedBed.SIGN_IN)
        o.anotherJourney()
        assertNotSame(first.journey, o.server().journey, "the bed: another journey")
        assertNotEquals(key, o.screens.rows.screenKey, "the bed: another key")
        val now = o.api.snapshot.entry
        keptCreate.tap.press(emptyMap())
        keptSignIn.tap.press(emptyMap())
        assertEquals(0, o.api.asked(), "another journey: nothing asked")
        assertSame(now, o.api.snapshot.entry, "another journey: its screen stays on show")
        o.crashes.none()

        val b = ConnectedBed()
        val offered = b.server()
        val sameKey = b.screens.rows.screenKey
        val kept = b.row<IphoneRow.Press>(ConnectedBed.CREATE)
        b.family.mode = JoinMode.CLOSED
        b.refusedByTheServer()
        val refused = b.server()
        assertSame(offered.journey, refused.journey, "the bed: the same journey")
        assertNotNull(refused.notTaking, "the bed: the screen offers no create now")
        assertEquals(sameKey, b.screens.rows.screenKey, "the bed: the same key")
        kept.tap.press(emptyMap())
        assertEquals(0, b.api.asked(), "a create no longer offered: nothing asked")
        assertSame(refused, b.api.snapshot.entry, "the screen stays on show")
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
        var servers = 0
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
                    if (shown == EntryScreen.Server::class) servers++
                    val prefix = prefixes.getValue(shown)
                    assertTrue(own.isNotEmpty() && own.all { it.startsWith(prefix) }, "$scene: its own rows: $own")
                }
                else -> assertEquals(listOf("notDrawn." + (shown?.simpleName ?: "none")), own, "$scene: the not-drawn line")
            }
            b.crashes.none()
        }
        assertTrue(servers >= 2, "the bed: the scenes show the server's screen: $servers")
    }
}
