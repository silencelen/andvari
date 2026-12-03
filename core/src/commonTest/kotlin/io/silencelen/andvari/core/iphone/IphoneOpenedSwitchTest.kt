package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountSnapshot
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.ConnectResult
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CopyLine
import io.silencelen.andvari.core.app.InstanceLabel
import io.silencelen.andvari.core.app.LinksApi
import io.silencelen.andvari.core.app.OpenedInvite
import io.silencelen.andvari.core.app.PayloadSource
import io.silencelen.andvari.core.app.ServerKind
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignOutCheck
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CompletableDeferred
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The page of a link opened for another server: its rows, the switch, its second question, and every kept press. */
class IphoneOpenedSwitchTest {
    /** The engine's links, counting every switch and every way out the page could ask for. */
    private class Counted(val inner: LinksApi) : LinksApi by inner {
        val plain = ArrayList<OpenedInvite.OtherInstance>()
        val confirmed = ArrayList<OpenedInvite.OtherInstance>()
        var dismisses = 0
        var connects = 0

        /** While set, a switch or a connect waits for it before it answers. */
        var hold: CompletableDeferred<Unit>? = null

        /** While set, a switch answers this and asks the engine nothing. */
        var answer: ServerResult? = null

        /** Every switch asked, of either kind. */
        val switches: Int get() = plain.size + confirmed.size

        override suspend fun switchInstance(prompt: OpenedInvite.OtherInstance): ServerResult {
            plain += prompt
            hold?.await()
            answer?.let { return it }
            return inner.switchInstance(prompt)
        }

        override suspend fun switchInstanceConfirmed(prompt: OpenedInvite.OtherInstance, check: SignOutCheck): ServerResult {
            confirmed += prompt
            hold?.await()
            answer?.let { return it }
            return inner.switchInstanceConfirmed(prompt, check)
        }

        override suspend fun connect(prompt: OpenedInvite.Connect): ConnectResult {
            connects++
            hold?.await()
            return inner.connect(prompt)
        }

        override fun dismissOpened() {
            dismisses++
            inner.dismissOpened()
        }
    }

    private class Api(val fake: FakeAppApi) : AppApi by fake {
        val counted = Counted(fake.links)
        override val links: LinksApi get() = counted
    }

    private class Bed(scene: FakeScene = FakeScene.OPENED_OTHER_INSTANCE, unsent: Boolean = false) {
        val crashes = Crashes()
        var now = 0L
        val api = Api(fake(scene).also { if (unsent) it.offlineSave("Bank") })
        val m = model(api, crashes, { now })
        val screens = IphoneScreens(m, crashes.scope, {})
        val asks: Counted get() = api.counted

        init {
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun all(list: IphoneRowList = screens.rows): List<IphoneRow> =
            ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }
        fun ids(): List<String> = all().map { it.id }.filter { !it.startsWith("frame.") }
        fun page(): List<String> = ids().filter { it.startsWith(IphoneOpenedRows.ROOT) }
        fun press(id: String): IphoneRow.Press = assertIs<IphoneRow.Press>(all().single { it.id == id }, id)
        fun line(id: String): IphoneRow.Line = assertIs<IphoneRow.Line>(all().single { it.id == id }, id)

        fun tap(id: String) {
            press(id).tap.press(emptyMap())
            seen()
        }

        fun opened(): OpenedInvite? = api.snapshot.account?.opened
        fun other(): OpenedInvite.OtherInstance = assertIs<OpenedInvite.OtherInstance>(opened(), "the bed: a link for another server")

        /** The second step's hold is waited out on the model's clock. */
        fun holdOver() {
            now += IphoneTrustModel.SIGN_OUT_SECOND_YES_HOLD_MS
        }

        fun lock() {
            screens.actions.lock()
            seen()
        }

        fun unlock() {
            m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
            seen()
        }

        /** The link on show is put away by the engine, and the same link to the same server is opened anew. */
        fun openAnother() {
            api.fake.links.dismissOpened()
            seen()
            val script = api.fake.script
            val server = assertNotNull(script.server(FakeScenes.FAMILY_ORIGIN), "the bed: the other server")
            val engine = api.fake.links
            m.run({ engine.openInvite(script.connectInvite(server, "Gus"), PayloadSource.SCANNED) })
            seen()
        }

        /** The page drawn over the snapshot of now, with [o] as the link on show. */
        fun drawn(o: OpenedInvite.OtherInstance): List<IphoneRow> {
            val s = api.snapshot
            val shown = AppSnapshot(s.phase, s.entry, s.locked, withOpened(assertNotNull(s.account), o), s.instance, s.oldData, s.busy)
            return all(IphoneOpenedRows.page(IphoneForm(m, null, {}, {}), m, "case", { shown }, screens.actions) { it })
        }
    }

    @Test
    fun thePageShowsBothServersTheQuietLineAndTheSwitchInOrderWithNothingRaw() {
        val b = Bed()
        val opened = b.other()
        val server = IphoneEntryRows.instanceRows(IphoneOpenedRows.SERVER, opened.inviteInstance).map { it.id }
        assertEquals(listOf(IphoneOpenedRows.OTHER) + server + listOf(IphoneOpenedRows.SIGNS_OUT, IphoneOpenedRows.SWITCH, IphoneOpenedRows.OUT), b.page())
        assertEquals("vault.opened.other", IphoneOpenedRows.OTHER)
        assertEquals("vault.opened.signsOut", IphoneOpenedRows.SIGNS_OUT)
        assertEquals("vault.opened.switch", IphoneOpenedRows.SWITCH)
        assertEquals(IphoneSharingRows.line(opened.line).shown(), b.line(IphoneOpenedRows.OTHER).text.shown())
        assertEquals(IphoneSharingRows.line(opened.signOutLine).shown(), b.line(IphoneOpenedRows.SIGNS_OUT).text.shown())
        assertEquals(IphoneLineLook.QUIET, b.line(IphoneOpenedRows.SIGNS_OUT).look)
        val sw = b.press(IphoneOpenedRows.SWITCH)
        assertEquals(IphonePressStyle.SECOND, sw.style)
        assertEquals(IphoneSharingRows.line(opened.switchLabel).shown(), sw.label.shown())
        assertTrue(sw.enabled)
        assertFalse(sw.busy)
        assertEquals(IphonePressStyle.QUIET, b.press(IphoneOpenedRows.OUT).style)
        assertEquals(IphoneSentences.key(CopyKey.CANCEL).shown(), b.press(IphoneOpenedRows.OUT).label.shown())
        assertEquals(0, b.asks.switches, "drawing asks nothing")
        // Each answer of the account's setting has the engine's own line, and a direction mark in a name is never drawn.
        val mark = Char(0x202E)
        val far = InstanceLabel(mark.toString() + "Far", "https://far.example", ServerKind.PRIVATE_SERVER, false)
        val near = InstanceLabel(mark.toString() + "Near", "https://near.example", ServerKind.PRIVATE_SERVER, false)
        val keys = mapOf(
            false to CopyKey.OTHER_INSTANCE_SIGNS_OUT,
            true to CopyKey.OTHER_INSTANCE_SIGNS_OUT_LINK_REQUIRED,
            null to CopyKey.OTHER_INSTANCE_SIGNS_OUT_LINK_UNKNOWN,
        )
        for ((required, key) in keys) {
            val standIn = OpenedInvite.OtherInstance(far, near, required)
            assertEquals(key, standIn.signOutLine.key, "the bed: $required")
            val rows = b.drawn(standIn)
            val quiet = assertIs<IphoneRow.Line>(rows.single { it.id == IphoneOpenedRows.SIGNS_OUT })
            assertEquals(IphoneSharingRows.line(CopyLine(key, listOf(near.name, near.origin))).shown(), quiet.text.shown(), "$required")
            val other = assertIs<IphoneRow.Line>(rows.single { it.id == IphoneOpenedRows.OTHER })
            val press = assertIs<IphoneRow.Press>(rows.single { it.id == IphoneOpenedRows.SWITCH })
            for (shown in listOf(quiet.text.shown(), other.text.shown(), press.label.shown())) {
                assertFalse(mark in shown, "$required: no direction mark is drawn")
            }
            val serverLines = rows.filter { it.id.startsWith(IphoneOpenedRows.SERVER) }.map { assertIs<IphoneRow.Line>(it, it.id) }
            assertTrue(serverLines.any { it.id == "${IphoneOpenedRows.SERVER}.instance" }, "$required: the other server's name is drawn")
            for (l in serverLines) assertFalse(mark in l.text.shown(), "$required: no direction mark in ${l.id}")
            assertTrue(rows.none { mark in it.id }, "$required: nothing of a name is in an id")
        }
        b.crashes.none()
    }

    /** Attack: the plain sign-out's yes, called while the held question is the switch's, switching servers. */
    @Test
    fun thePlainSignOutYesNeverSwitches() {
        val b = Bed()
        assertTrue(b.m.signOutAskOpenNow?.switching == true, "the bed: the switch's question is held")
        b.screens.actions.confirmSignOutAsk()
        b.seen()
        b.holdOver()
        b.screens.actions.confirmSignOutAsk()
        b.seen()
        assertEquals(0, b.asks.switches, "nothing switches")
        assertNotNull(b.api.snapshot.account, "still signed in")
        b.crashes.none()
    }

    /** Attack: with a plain question held when the link came, one tap over waiting changes switching servers. */
    @Test
    fun aPlainQuestionHeldWhenTheLinkCameThenOneTapOverWaitingChangesSwitchesNothing() {
        val b = Bed(unsent = true)
        b.m.signOutAskOpenNow?.close()
        b.m.signOutAsk().open()
        b.seen()
        assertFalse(b.m.signOutAskOpenNow?.switching == true, "the bed: the plain question is the one held")
        assertTrue(b.page().none { it.startsWith(IphoneOpenedRows.UNSENT) }, "the bed: no lines yet: ${b.page()}")
        b.tap(IphoneOpenedRows.SWITCH)
        assertEquals(0, b.asks.switches, "one tap over waiting changes switches nothing")
        assertNotNull(b.api.snapshot.account, "still signed in")
        assertTrue(b.page().any { it.startsWith(IphoneOpenedRows.UNSENT) }, "the lines now stand: ${b.page()}")
        assertEquals(SignOutStep.FIRST, b.m.signOutAskShown.value.step)
        b.crashes.none()
    }

    @Test
    fun withNothingWaitingOneTapSwitchesOnceAndASecondTapAsksNothing() {
        val b = Bed()
        val opened = b.other()
        val hold = CompletableDeferred<Unit>()
        b.asks.hold = hold
        val kept = b.press(IphoneOpenedRows.SWITCH)
        b.tap(IphoneOpenedRows.SWITCH)
        assertEquals(listOf(opened), b.asks.plain.toList(), "asked once, for the very link")
        assertSame(opened, b.asks.plain.single())
        assertTrue(b.m.openedSwitchAwaited(opened), "awaited")
        val waiting = b.press(IphoneOpenedRows.SWITCH)
        assertFalse(waiting.enabled, "off while awaited")
        assertTrue(waiting.busy, "the busy look while awaited")
        kept.tap.press(emptyMap())
        b.seen()
        waiting.tap.press(emptyMap())
        b.seen()
        b.screens.actions.switchOpened(opened)
        b.seen()
        assertEquals(1, b.asks.plain.size, "a second tap asks nothing")
        assertTrue(b.asks.confirmed.isEmpty())
        hold.complete(Unit)
        b.seen()
        assertNull(b.api.snapshot.account, "switched: signed out here")
        assertFalse(b.m.openedSwitchAwaited(opened), "no mark is left")
        assertEquals(1, b.asks.switches)
        b.crashes.none()
    }

    @Test
    fun withChangesWaitingTheLinesStandBeforeTheTapAndOnlyTheSecondQuestionSwitches() {
        val b = Bed(unsent = true)
        val opened = b.other()
        val check = assertNotNull(b.m.signOutAskShown.value.check, "the check was read when the page came")
        val line = assertNotNull(check.line, "the bed: changes wait")
        // Before any tap: the line of what is lost stands between the quiet line and the switch.
        val page = b.page()
        val at = page.indexOf("${IphoneOpenedRows.UNSENT}.line.0")
        assertTrue(at > page.indexOf(IphoneOpenedRows.SIGNS_OUT), "under the quiet line: $page")
        assertTrue(at < page.indexOf(IphoneOpenedRows.SWITCH), "above the switch: $page")
        assertEquals(IphoneText.of(line).shown(), b.line("${IphoneOpenedRows.UNSENT}.line.0").text.shown())
        assertTrue(IphoneOpenedRows.SEND_FIRST in page, "sending first is offered: $page")
        // The tap signs out of nothing: the second question is drawn in the switch's place.
        b.tap(IphoneOpenedRows.SWITCH)
        assertEquals(0, b.asks.switches, "nothing is asked yet")
        assertNotNull(b.api.snapshot.account, "still signed in")
        assertEquals(SignOutStep.SECOND, b.m.signOutAskShown.value.step)
        val second = b.page()
        assertTrue(IphoneOpenedRows.SWITCH_ASK in second, "$second")
        assertFalse(IphoneOpenedRows.SWITCH in second, "the switch's place: $second")
        val ask = assertIs<IphoneRow.Ask>(b.all().single { it.id == IphoneOpenedRows.SWITCH_ASK })
        val words = assertNotNull(IphoneSentences.signOutAsk(b.m.signOutAskShown.value))
        assertEquals(assertNotNull(words.title).shown(), ask.question.shown())
        assertEquals(assertNotNull(words.confirm).shown(), ask.yes.label.shown())
        assertEquals(IphoneOpenedRows.SWITCH_YES, ask.yes.id)
        assertEquals(IphoneOpenedRows.SWITCH_BACK, ask.no.id)
        // Its way back: the page again, nothing asked.
        b.tap(IphoneOpenedRows.SWITCH_BACK)
        assertEquals(SignOutStep.FIRST, b.m.signOutAskShown.value.step)
        assertTrue(IphoneOpenedRows.SWITCH in b.page())
        assertEquals(0, b.asks.switches)
        // Again, and confirmed once its hold is over: the confirmed switch, once, for the very link.
        b.tap(IphoneOpenedRows.SWITCH)
        val yes = b.press(IphoneOpenedRows.SWITCH_YES)
        yes.tap.press(emptyMap())
        b.seen()
        assertEquals(0, b.asks.switches, "nothing before the hold is over")
        b.holdOver()
        b.tap(IphoneOpenedRows.SWITCH_YES)
        assertEquals(listOf(opened), b.asks.confirmed.toList())
        assertTrue(b.asks.plain.isEmpty())
        assertNull(b.api.snapshot.account, "switched")
        yes.tap.press(emptyMap())
        b.seen()
        assertEquals(1, b.asks.switches, "once")
        b.crashes.none()
    }

    /** The five ways a kept press can outlive its page, each tried with a kept Switch and a kept confirm. */
    @Test
    fun aKeptSwitchOrConfirmDoesNothingOnceItsPageIsGoneOrCovered() {
        val ways = listOf("dismissed", "another", "lock", "kit", "deviceLink")
        for (way in ways) {
            // A kept Switch, drawn with nothing waiting.
            val a = Bed()
            val first = a.other()
            val keptSwitch = a.press(IphoneOpenedRows.SWITCH)
            leave(a, way)
            keptSwitch.tap.press(emptyMap())
            a.seen()
            a.screens.actions.switchOpened(first)
            a.seen()
            assertEquals(0, a.asks.switches, "$way: a kept Switch asks nothing")
            a.crashes.none()
            // A kept confirm, drawn with changes waiting, once its hold is over.
            val b = Bed(unsent = true)
            val opened = b.other()
            b.tap(IphoneOpenedRows.SWITCH)
            val keptYes = b.press(IphoneOpenedRows.SWITCH_YES)
            leave(b, way)
            if (way == "another") {
                // The link on show now has its own second question open, past its hold.
                assertFalse(opened === b.opened(), "the bed: another link")
                b.tap(IphoneOpenedRows.SWITCH)
                assertEquals(SignOutStep.SECOND, b.m.signOutAskShown.value.step, "the bed: the new link's second question")
            }
            b.holdOver()
            keptYes.tap.press(emptyMap())
            b.seen()
            b.screens.actions.confirmSwitch(opened)
            b.seen()
            assertEquals(0, b.asks.switches, "$way: a kept confirm asks nothing")
            assertNotNull(b.api.snapshot.account, "$way: still signed in")
            b.crashes.none()
        }
    }

    private fun leave(b: Bed, way: String) {
        when (way) {
            "dismissed" -> {
                b.tap(IphoneOpenedRows.OUT)
                assertNull(b.opened(), "the bed: dismissed")
            }
            "another" -> {
                val was = b.opened()
                b.openAnother()
                val now = b.other()
                assertFalse(was === now, "the bed: another link")
                assertTrue(IphoneOpenedRows.SWITCH in b.page() || IphoneOpenedRows.SWITCH_ASK in b.page(), "the bed: its page")
            }
            "lock" -> {
                b.lock()
                assertEquals(AppPhase.LOCKED, b.api.snapshot.phase)
                b.unlock()
                assertEquals(AppPhase.UNLOCKED, b.api.snapshot.phase)
            }
            "kit" -> {
                val opened = b.opened()
                b.m.run({ recovery.makeKit(FakeScenes.PASSWORD) })
                b.seen()
                assertNotNull(b.api.snapshot.account?.kit, "the bed: a kit stands")
                assertSame(opened, b.opened(), "the bed: the link stands behind")
                assertTrue(b.page().isEmpty(), "the bed: the kit in front")
            }
            "deviceLink" -> {
                val opened = b.opened()
                val devices = b.api.fake.devices
                b.m.run({ devices.startDeviceLink() })
                b.seen()
                assertNotNull(b.api.snapshot.account?.deviceLink, "the bed: a device link runs")
                assertSame(opened, b.opened(), "the bed: the link stands behind")
                assertTrue(b.page().isEmpty(), "the bed: the device link in front")
            }
        }
    }

    @Test
    fun theWayOutClosesTheSecondQuestionAndAPlainSignOutLaterIsThePlainOne() {
        val b = Bed(unsent = true)
        b.tap(IphoneOpenedRows.SWITCH)
        assertEquals(SignOutStep.SECOND, b.m.signOutAskShown.value.step, "the bed: the second question")
        b.holdOver()
        b.tap(IphoneOpenedRows.OUT)
        assertEquals(SignOutStep.CLOSED, b.m.signOutAskShown.value.step, "the question is closed")
        assertNull(b.m.signOutAskOpenNow)
        assertEquals(1, b.asks.dismisses, "put away once")
        assertNull(b.opened())
        assertEquals(0, b.asks.switches, "no switch")
        assertNotNull(b.api.snapshot.account, "still signed in")
        b.screens.actions.openSettings()
        b.seen()
        b.tap(IphoneVaultRows.SETTINGS_SIGN_OUT)
        val shown = b.m.signOutAskShown.value
        assertEquals(SignOutStep.FIRST, shown.step)
        assertFalse(shown.switching, "the plain question")
        assertTrue(b.all().any { it.id == IphoneVaultRows.SETTINGS_SIGN_OUT_ASK }, "drawn in Settings: ${b.ids()}")
        assertEquals(0, b.asks.switches)
        b.crashes.none()
    }

    @Test
    fun whileTheSwitchQuestionIsOpenNoPlainSignOutQuestionIsDrawn() {
        val b = Bed(unsent = true)
        for (step in listOf(SignOutStep.FIRST, SignOutStep.SECOND)) {
            if (step == SignOutStep.SECOND) b.tap(IphoneOpenedRows.SWITCH)
            assertEquals(step, b.m.signOutAskShown.value.step, "the bed: $step")
            assertTrue(b.m.signOutAskShown.value.switching, "the bed: the switch's question")
            b.screens.actions.openSignOutAsk()
            b.seen()
            assertTrue(b.m.signOutAskShown.value.switching, "$step: the switch's question stays")
            assertEquals(step, b.m.signOutAskShown.value.step, "$step: as it was")
            val form = IphoneForm(b.m, null, {}, {})
            val settings = IphoneLockRows.signOut(form, IphoneVaultRows.SETTINGS_SIGN_OUT, IphoneVaultRows.SETTINGS_SIGN_OUT_ASK, true, b.screens.actions)
            val lock = IphoneLockRows.signOut(form, "lock.signOut", "lock.signOutAsk", true, b.screens.actions)
            assertTrue(settings.isEmpty(), "$step: Settings draws nothing of its own")
            assertTrue(lock.isEmpty(), "$step: the lock screen draws nothing of its own")
        }
        assertEquals(0, b.asks.switches)
        b.crashes.none()
    }

    @Test
    fun aRefusedSwitchLeavesThePageSaysItAndANewTapAsksAgain() {
        for (refusal in listOf(ServerResult.STALE, ServerResult.FAILED)) {
            val b = Bed()
            val opened = b.other()
            b.asks.answer = refusal
            b.tap(IphoneOpenedRows.SWITCH)
            assertEquals(1, b.asks.plain.size, "$refusal: asked once")
            assertSame(opened, b.opened(), "$refusal: the page stands")
            assertEquals(1, b.all().count { it.id == "frame.said" }, "$refusal: said once")
            assertFalse(b.m.openedSwitchAwaited(opened), "$refusal: no mark is left")
            assertTrue(b.press(IphoneOpenedRows.SWITCH).enabled, "$refusal: the press works again")
            b.tap(IphoneOpenedRows.SWITCH)
            assertEquals(2, b.asks.plain.size, "$refusal: a new tap asks again")
            b.asks.answer = null
            b.tap(IphoneOpenedRows.SWITCH)
            assertEquals(3, b.asks.plain.size)
            assertNull(b.api.snapshot.account, "$refusal: switched at last")
            b.crashes.none()
        }
    }

    @Test
    fun aConnectTapWhileANameGivenConnectIsAwaitedAsksNothing() {
        val b = Bed(FakeScene.OPENED_CONNECT)
        val opened = assertIs<OpenedInvite.Connect>(b.opened())
        assertNotNull(b.api.fake.session).account.nameHere = null
        val kept = b.press(IphoneOpenedRows.CONNECT)
        b.tap(IphoneOpenedRows.CONNECT)
        assertNotNull(b.m.nameAsk.value, "the bed: the question for the name")
        assertEquals(0, b.asks.connects)
        val hold = CompletableDeferred<Unit>()
        b.asks.hold = hold
        b.m.giveOwnName("Ada")
        b.seen()
        assertEquals(1, b.asks.connects, "the name given connects")
        assertTrue(b.m.openedConnectAwaited(opened), "awaited")
        assertFalse(b.press(IphoneOpenedRows.CONNECT).enabled, "off while awaited")
        kept.tap.press(emptyMap())
        b.seen()
        var answered = 0
        b.screens.actions.connectOpened(opened) { answered++ }
        b.seen()
        assertEquals(1, answered)
        assertEquals(1, b.asks.connects, "a Connect tap asks nothing meanwhile")
        hold.complete(Unit)
        b.seen()
        assertFalse(b.m.openedConnectAwaited(opened), "no mark is left")
        assertEquals(1, b.asks.connects)
        b.crashes.none()
    }

    private companion object {
        fun withOpened(a: AccountSnapshot, o: OpenedInvite) = AccountSnapshot(
            email = a.email,
            accountId = a.accountId,
            operatorAccount = a.operatorAccount,
            serverStopped = a.serverStopped,
            prompts = a.prompts,
            vaults = a.vaults,
            contacts = a.contacts,
            comparing = a.comparing,
            links = a.links,
            opened = o,
            members = a.members,
            shareWarning = a.shareWarning,
            moving = a.moving,
            devices = a.devices,
            deviceLink = a.deviceLink,
            recovery = a.recovery,
            kit = a.kit,
            deletion = a.deletion,
            quickUnlock = a.quickUnlock,
            policy = a.policy,
            twoStep = a.twoStep,
            kitAfterMove = a.kitAfterMove,
            contentRevision = a.contentRevision,
            signedOutByServer = a.signedOutByServer,
            sessionNotConfirmed = a.sessionNotConfirmed,
            endLine = a.endLine,
            inviteNotUsed = a.inviteNotUsed,
            liveUpdates = a.liveUpdates,
            unfinishedMoves = a.unfinishedMoves,
            movesStoredOutside = a.movesStoredOutside,
            signInNotice = a.signInNotice,
            kitDueAtOpening = a.kitDueAtOpening,
            moveNotes = a.moveNotes,
            waitingNotices = a.waitingNotices,
            restoredStop = a.restoredStop,
        )
    }
}
