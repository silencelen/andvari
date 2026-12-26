package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EntryApi
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.ServerKind
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The engine's fake, keeping each sign-in it is asked with the origin of its screen; it may hold the call open. */
private class JourneyRecorder(val inner: FaultyEngine) : AppApi by inner {
    val asked = ArrayList<Triple<EntryScreen.SignIn, String, String>>()
    var hold: CompletableDeferred<Unit>? = null

    override val entry: EntryApi = object : EntryApi by inner.entry {
        override suspend fun submitSignIn(screen: EntryScreen.SignIn, email: String, password: String): SignInAnswer {
            asked += Triple(screen, email, password)
            hold?.await()
            return SignInAnswer.WRONG
        }
    }
}

/** The iPhone's model and screens over the sign-in of the fake, with two more servers to move between. */
private class JourneyBed(scene: FakeScene = FakeScene.SIGN_IN) {
    val crashes = Crashes()
    val faulty = FaultyEngine(fake(scene))
    val api = JourneyRecorder(faulty)
    val m = model(api, crashes)
    val screens = IphoneScreens(m, crashes.scope, {})

    init {
        faulty.fake.script.addServer(ONE, "one", ServerKind.PRIVATE_SERVER)
        faulty.fake.script.addServer(OTHER, "other", ServerKind.PRIVATE_SERVER)
    }

    fun all(list: IphoneRowList): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }

    inline fun <reified T : IphoneRow> row(list: IphoneRowList, id: String): T = assertIs<T>(all(list).single { it.id == id }, id)

    fun signIn(): EntryScreen.SignIn = assertIs(api.snapshot.entry, "the bed: a sign-in is on show")

    /** Back to the choice of the server; no list is read on the way. */
    fun backToServer(): EntryScreen.SignInServer {
        crashes.scope.launch { api.entry.back() }
        m.onSnapshot(api.snapshot)
        return assertIs(api.snapshot.entry, "the bed: the choice of the server is on show")
    }

    /** Back to the choice of the server and on to the sign-in of [origin], the gate confirmed; no list is read on the way. */
    fun moveTo(origin: String): EntryScreen.SignIn = choose(backToServer(), origin)

    /** From the choice of the server [server] on to the sign-in of [origin], the gate confirmed; no list is read on the way. */
    fun choose(server: EntryScreen.SignInServer, origin: String): EntryScreen.SignIn {
        crashes.scope.launch {
            api.entry.chooseOwnServer(server, origin)
            val gate = api.snapshot.entry as? EntryScreen.TrustGate
            if (gate != null) api.entry.confirmTrustGate(gate)
        }
        m.onSnapshot(api.snapshot)
        val s = signIn()
        assertEquals(origin, s.prompt.instance.origin, "the bed: the sign-in of the server moved to")
        return s
    }

    companion object {
        const val ONE = "https://one.example"
        const val OTHER = "https://other.example"
    }
}

/**
 * The form keeps what a person typed, and honours a kept tap, only while the journey of the entry screen is the same
 * object: two sign-ins of two servers are two keys, a screen published again in one journey is one key, and a screen
 * with no journey keeps the key of its phase and class.
 */
class IphoneFormJourneyKeyTest {
    private val email = "signIn.email"
    private val password = "signIn.password"
    private val send = "signIn.send"
    private val title = "signIn.title"
    private val typed = mapOf(email to "ada@example.com", password to "typed-for-A")

    /** Attack: a send kept from the sign-in of one server, pressed once the engine shows the sign-in of another. */
    @Test
    fun aKeptSendOfOneServerAsksNothingOnTheSignInOfAnother() {
        val b = JourneyBed()
        val a = b.signIn()
        val listA = b.screens.rows
        val kept = b.row<IphoneRow.Press>(listA, send)
        val other = b.moveTo(JourneyBed.OTHER)
        assertNotEquals(a.prompt.instance.origin, other.prompt.instance.origin, "the bed: another origin")
        assertNotSame(a.journey, other.journey, "the bed: another journey")
        assertNull(b.m.wentWrong.value, "the bed: nothing is said")
        assertNull(b.m.saidOn(b.api.snapshot), "the bed: nothing is said on the screen")

        kept.tap.press(typed)
        assertTrue(b.api.asked.isEmpty(), "the engine is asked nothing: ${b.api.asked.map { it.first.prompt.instance.origin }}")
        assertFalse(b.api.snapshot.busy, "the engine is not busy")
        assertFalse(b.row<IphoneRow.Press>(b.screens.rows, send).busy, "the other server's send is not shown busy")
        assertNull(b.m.wentWrong.value, "nothing is said")
        assertNull(b.m.saidOn(b.api.snapshot), "nothing is said on the screen")
        assertNull(b.screens.form.said, "the form says nothing")
        b.crashes.none()
    }

    /** Attack: the other server's list read before the kept send is pressed, or the address typed for one echoed on the other. */
    @Test
    fun theOtherServersListReadFirstStillAsksNothingAndEchoesNothing() {
        val b = JourneyBed()
        val listA = b.screens.rows
        val kept = b.row<IphoneRow.Press>(listA, send)
        val e = b.row<IphoneRow.Input>(listA, email)
        e.tap!!.typed("ada@example.com")
        assertEquals("ada@example.com", b.screens.form.keptTexts[email], "the bed: the address is echoed")
        assertEquals("Account, ada@example.com, Server, ${b.signIn().prompt.instance.origin}", b.row<IphoneRow.Input>(b.screens.rows, password).described?.shown(), "the bed: the password's description follows the address")

        b.moveTo(JourneyBed.OTHER)
        val listB = b.screens.rows
        assertNotEquals(listA.screenKey, listB.screenKey, "another journey is another key")
        assertEquals(IphoneText.of(CopyKey.SIGN_IN_PASSWORD).shown(), b.row<IphoneRow.Title>(listB, title).text.shown(), "the title as for an empty address")
        assertEquals("Server, ${JourneyBed.OTHER}", b.row<IphoneRow.Input>(listB, password).described?.shown(), "the password described as for an empty address")
        assertTrue(b.screens.form.keptTexts.isEmpty(), "nothing typed for the first server is kept: ${b.screens.form.keptTexts.keys}")

        kept.tap.press(typed)
        assertTrue(b.api.asked.isEmpty(), "the engine is asked nothing")
        assertFalse(b.row<IphoneRow.Press>(b.screens.rows, send).busy, "nothing is shown busy")
        b.crashes.none()
    }

    /** Attack: a screen published again in one journey taken for another, dropping what was typed or a fresh tap. */
    @Test
    fun oneJourneyPublishedAgainKeepsItsKeyItsTextsAndItsFreshTap() {
        val b = JourneyBed()
        val a = b.signIn()
        val first = b.screens.rows
        b.row<IphoneRow.Input>(first, email).tap!!.typed("ada@example.com")

        // As a refusal does: the same screen published again as a new object of the same journey.
        val again = EntryScreen.SignIn(a.flow!!, a.prompt, false)
        b.faulty.fake.entryScreen = again
        b.faulty.fake.publish()
        b.m.onSnapshot(b.api.snapshot)
        assertSame(again, b.api.snapshot.entry, "the bed: the screen published again is on show")
        assertNotSame(a, again, "the bed: a new object")
        assertSame(a.journey, again.journey, "the bed: the same journey")

        val second = b.screens.rows
        assertEquals(first.screenKey, second.screenKey, "one journey: one key")
        assertEquals("ada@example.com", b.screens.form.keptTexts[email], "what was typed is kept")
        assertEquals("Account, ada@example.com, Server, ${a.prompt.instance.origin}", b.row<IphoneRow.Input>(second, password).described?.shown(), "the password's description still follows the address")

        b.row<IphoneRow.Press>(second, send).tap.press(typed)
        assertEquals(1, b.api.asked.size, "the newest send asks once")
        assertSame(again, b.api.asked.single().first, "for the screen on show")
        b.crashes.none()
    }

    /** Attack: a new journey to the first server taken for the first journey, so that its kept send acts there. */
    @Test
    fun aNewJourneyToTheSameServerIsAnotherKey() {
        val b = JourneyBed()
        val one = b.moveTo(JourneyBed.ONE)
        val listOne = b.screens.rows
        val kept = b.row<IphoneRow.Press>(listOne, send)
        b.moveTo(JourneyBed.OTHER)
        val oneAgain = b.moveTo(JourneyBed.ONE)
        assertEquals(one.prompt.instance.origin, oneAgain.prompt.instance.origin, "the bed: the same server")
        assertNotSame(one.journey, oneAgain.journey, "the bed: a new journey")

        kept.tap.press(typed)
        assertTrue(b.api.asked.isEmpty(), "the engine is asked nothing")
        val listAgain = b.screens.rows
        assertNotEquals(listOne.screenKey, listAgain.screenKey, "a new journey is another key")
        kept.tap.press(typed)
        assertTrue(b.api.asked.isEmpty(), "the engine is still asked nothing once the new list was read")
        b.crashes.none()
    }

    /** Attack: a send under way for one server keeping the other's send busy, or its answer spending the other's inputs. */
    @Test
    fun aSendUnderWayForOneServerLeavesTheOthersFormAlone() {
        val b = JourneyBed()
        val hold = CompletableDeferred<Unit>()
        b.api.hold = hold
        val listA = b.screens.rows
        b.row<IphoneRow.Input>(listA, email).tap!!.typed("ada@example.com")
        b.row<IphoneRow.Press>(listA, send).tap.press(typed)
        assertEquals(1, b.api.asked.size, "the bed: the send is under way")
        assertTrue(b.row<IphoneRow.Press>(b.screens.rows, send).busy, "the bed: the send is shown busy")

        b.moveTo(JourneyBed.OTHER)
        val listB = b.screens.rows
        assertFalse(b.row<IphoneRow.Press>(listB, send).busy, "the other server's send is not busy")
        val resetEmail = b.row<IphoneRow.Input>(listB, email).reset
        val resetPassword = b.row<IphoneRow.Input>(listB, password).reset

        hold.complete(Unit)
        val after = b.screens.rows
        assertFalse(b.row<IphoneRow.Press>(after, send).busy, "nothing is busy once the answer came")
        assertEquals(resetEmail, b.row<IphoneRow.Input>(after, email).reset, "the address as the list drew it")
        assertEquals(resetPassword, b.row<IphoneRow.Input>(after, password).reset, "the password as the list drew it")
        assertTrue(b.screens.form.keptTexts.isEmpty(), "nothing typed for the first server is kept")
        assertEquals("Server, ${JourneyBed.OTHER}", b.row<IphoneRow.Input>(after, password).described?.shown(), "the password described as for an empty address")
        b.crashes.none()
    }

    /** Attack: a screen with no journey given another key, or a row id given a mark or drawn twice. */
    @Test
    fun aScreenWithNoJourneyKeepsItsKeyAndNoIdIsDrawnTwice() {
        val first = JourneyBed(FakeScene.FIRST_RUN)
        assertEquals("ENTRY:FirstRun", first.screens.rows.screenKey, "the first screen's key")
        var withJourney = 0
        var without = 0
        for (scene in FakeScene.entries) {
            val b = JourneyBed(scene)
            val s = b.api.snapshot
            val place = b.m.placeOf(s)
            val l = b.screens.rows
            val ids = b.all(l).map { it.id }
            assertEquals(ids.size, ids.toSet().size, "$scene: no id twice in $ids")
            if (s.entry?.journey == null) {
                without++
                // The open vault's list adds the mark of the vault's opening after the key of its phase and class; a
                // device link's page, the mark of the link.
                if (drawsOpenVault(place, s)) {
                    val mark = when {
                        IphoneKitRows.showsInVault(place, s) -> "@vault"
                        IphoneOpenedRows.shows(place, s) -> "+opened"
                        IphoneCompareRows.shows(place, s) -> "+compare"
                        IphoneMoveRows.shows(place, s) -> "+move"
                        IphoneDeviceLinkRows.shows(place, s) -> "+deviceLink"
                        else -> "@vault"
                    }
                    assertTrue(l.screenKey.startsWith(IphoneScreenRows.keyOf(place) + mark), "$scene: the key of its phase and class, then the opening's mark: ${l.screenKey}")
                } else {
                    assertEquals(IphoneScreenRows.keyOf(place), l.screenKey, "$scene: the key of its phase and class")
                }
            } else {
                withJourney++
                assertTrue(l.screenKey.startsWith(IphoneScreenRows.keyOf(place)), "$scene: the key of its phase and class first")
                for (id in ids) assertFalse(id.contains('#'), "$scene: a row id holds no mark of the journey: $id")
            }
        }
        assertTrue(without > 0 && withJourney > 0, "the bed: screens of both kinds were read")
    }

    /** Attack: an address typed on the choice of the server kept for the same kind of screen after another journey. */
    @Test
    fun theServersAddressIsNotKeptAcrossJourneys() {
        val b = JourneyBed()
        val server = b.backToServer()
        val first = b.screens.rows
        assertEquals(IphoneScreenRows.keyOf(b.m.placeOf(b.api.snapshot)), first.screenKey, "the choice of the server belongs to no journey")
        val address = b.row<IphoneRow.Input>(first, "signInServer.address")
        assertFalse(address.echo, "the bed: the address is not echoed")
        b.screens.form.typed("signInServer.address", JourneyBed.ONE)
        assertTrue(b.screens.form.keptTexts.isEmpty(), "an address that is not echoed is not kept")

        b.choose(server, JourneyBed.OTHER)
        b.screens.rows
        b.backToServer()
        val second = b.screens.rows
        assertTrue(b.screens.form.keptTexts.isEmpty(), "nothing typed is kept: ${b.screens.form.keptTexts.keys}")
        assertEquals(address.reset, b.row<IphoneRow.Input>(second, "signInServer.address").reset, "the address as the list draws it")
        b.crashes.none()
    }
}
