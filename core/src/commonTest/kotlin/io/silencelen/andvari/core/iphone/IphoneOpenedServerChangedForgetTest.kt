package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountSnapshot
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.ForgetServerCheck
import io.silencelen.andvari.core.app.InstanceApi
import io.silencelen.andvari.core.app.InstanceCardState
import io.silencelen.andvari.core.app.InstanceSnapshot
import io.silencelen.andvari.core.app.OpenedInvite
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The engine's fake with a link on show whose server is stopped: the forget check it answers is [check], and every
 * forgetting asked of it is kept.
 */
private class LinkForgetApi(val fake: FakeAppApi) : AppApi by fake {
    private val flow = MutableStateFlow(fake.snapshot)
    override val snapshots: StateFlow<AppSnapshot> get() = flow

    var link: OpenedInvite? = null
    var check: ForgetServerCheck? = null
    val plain = ArrayList<InstanceSnapshot>()
    val confirmed = ArrayList<ForgetServerCheck>()

    fun publish() {
        flow.value = snapshot
    }

    override val instance: InstanceApi = object : InstanceApi by fake.instance {
        override fun forgetServerCheck(instance: InstanceSnapshot): ForgetServerCheck? = check

        override suspend fun forgetServer(instance: InstanceSnapshot): PlainResult {
            plain += instance
            return PlainResult.DONE
        }

        override suspend fun forgetServerConfirmed(check: ForgetServerCheck): PlainResult {
            confirmed += check
            return PlainResult.DONE
        }
    }

    private var lastIn: AppSnapshot? = null
    private var lastLink: OpenedInvite? = null
    private var lastOut: AppSnapshot? = null

    override val snapshot: AppSnapshot
        get() {
            val s = fake.snapshot
            val held = lastOut
            if (held != null && lastIn === s && lastLink === link) return held
            val a = s.account
            val out = AppSnapshot(s.phase, s.entry, s.locked, if (a != null) withOpened(a, link) else a, s.instance, s.oldData, s.busy)
            lastIn = s
            lastLink = link
            lastOut = out
            return out
        }

    private fun withOpened(a: AccountSnapshot, o: OpenedInvite?) = AccountSnapshot(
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

/** The iPhone's model and screens with a link open whose server is stopped, on a clock the case sets. */
private class LinkForgetBed(check: ForgetServerCheck?) {
    val crashes = Crashes()
    val api = LinkForgetApi(fake(FakeScene.OPENED_SERVER_CHANGED))
    var t = 5_000L
    val m = model(api, crashes, clock = { t })
    val screens = IphoneScreens(m, crashes.scope, {})
    val actions: IphoneActions get() = screens.actions

    /** The link on show: the scene's server with a stopped card. */
    val link: OpenedInvite.ServerChanged

    init {
        val first = assertIs<OpenedInvite.ServerChanged>(api.fake.snapshot.account?.opened,"the bed: a link whose server changed")
        link = OpenedInvite.ServerChanged(InstanceSnapshot(first.instance.label, InstanceCardState.Stopped(), first.instance.details))
        api.link = link
        api.check = check
        seen()
    }

    fun seen() {
        api.publish()
        m.onSnapshot(api.snapshot)
    }

    fun rows(): List<IphoneRow> {
        val out = ArrayList<IphoneRow>()
        IphoneForm.walk(screens.rows.rows) { out += it }
        return out.filter { it.id.startsWith(IphoneOpenedRows.ROOT) }
    }

    fun pressEnding(end: String): IphoneRow.Press =
        rows().filterIsInstance<IphoneRow.Press>().single { it.id.endsWith(end) }

    /** The card's forget press, then the question it opens. */
    fun openQuestion(): IphoneTrustModel.ForgetServerAsk {
        pressEnding(".forget.forget").tap.press(emptyMap())
        seen()
        return assertNotNull(actions.forgetServerAsked, "the bed: the question is open")
    }
}

/** What the yes of the forget question does on the page of an opened link whose server changed. */
class IphoneOpenedServerChangedForgetTest {
    private val hold = IphoneTrustModel.SIGN_OUT_SECOND_YES_HOLD_MS

    private fun backupOffering() = ForgetServerCheck("https://stopped.example", true, 3, true)

    private fun confirming() = ForgetServerCheck("https://stopped.example", true, 3, false)

    private fun nothingToConfirm() = ForgetServerCheck("https://stopped.example", false, 0, false)

    /** Attack: the yes forgetting while a backup file could still be made, or closing the question or the link when refused. */
    @Test
    fun aYesWhereABackupCouldStillBeMadeAsksNothing() {
        val check = backupOffering()
        assertTrue(check.backupOffered, "the bed: a backup offered")
        val b = LinkForgetBed(check)
        val ask = b.openQuestion()
        assertSame(check, ask.check, "the question holds the check")
        b.t += 10 * hold
        // Every press the question draws, and the model's own yes, after the hold.
        for (p in b.rows().filterIsInstance<IphoneRow.Press>().filter { it.enabled && it.id.contains(".forget.") && !it.id.endsWith(".forget.forget") && !it.id.endsWith(".forget.cancel") }) {
            p.tap.press(emptyMap())
        }
        b.actions.forgetServer(ask) {}
        b.seen()
        b.t += hold
        b.actions.forgetServer(ask) {}
        b.seen()
        assertEquals(0, b.api.plain.size, "the plain forgetting never asked")
        assertEquals(0, b.api.confirmed.size, "the confirmed forgetting never asked")
        assertSame(ask, b.actions.forgetServerAsked, "the question stays as it is")
        assertSame(b.link, b.api.snapshot.account?.opened, "the link is still on show")
        b.crashes.none()

        // The same steps with no backup to make ask the engine once, so the refusal above is the model's.
        val c = LinkForgetBed(confirming())
        val open = c.openQuestion()
        c.t += hold
        c.actions.forgetServer(open) {}
        c.seen()
        assertEquals(1, c.api.confirmed.size, "no backup offered: the confirmed forgetting asked once")
        assertSame(open.check, c.api.confirmed.single(), "for the check the question holds")
        c.crashes.none()
    }

    /** Attack: the forgetting of an opened link's server marked as the person's own end of the session. */
    @Test
    fun forgettingTheLinksServerIsNotThePersonsEndOfTheSession() {
        val b = LinkForgetBed(nothingToConfirm())
        b.openQuestion()
        b.t += hold
        b.pressEnding(".forget.yes").tap.press(emptyMap())
        b.seen()
        assertEquals(1, b.api.plain.size, "the plain forgetting asked once")
        assertSame(b.link.instance, b.api.plain.single(), "for the link's server")
        assertEquals(0, b.api.confirmed.size, "not the confirmed one")
        assertNull(b.actions.forgetServerAsked, "the question is closed")
        assertEquals(AppPhase.UNLOCKED, b.api.snapshot.phase, "the session stands, unlocked")
        assertEquals(ModelLine.SESSION_ENDED_OVERTOOK, b.m.overtookWords(b.api.snapshot), "no end of the person's own is marked")
        b.crashes.none()

        // The same forgetting from the entry screen of a changed server is the person's own end.
        val crashes = Crashes()
        val api = fake(FakeScene.SERVER_STOPPED)
        var t = 5_000L
        val m = model(api, crashes, clock = { t })
        val screens = IphoneScreens(m, crashes.scope, {})
        fun press(end: String) {
            val rows = ArrayList<IphoneRow>()
            IphoneForm.walk(screens.rows.rows) { rows += it }
            assertIs<IphoneRow.Press>(rows.single { it.id == end }).tap.press(emptyMap())
        }
        press("serverChanged.forget.forget")
        assertNotNull(screens.actions.forgetServerAsked, "the bed: the question is open")
        t += hold
        press("serverChanged.forget.yes")
        m.onSnapshot(api.snapshot)
        assertEquals(ModelLine.PERSON_ENDED_OVERTOOK, m.overtookWords(api.snapshot), "the person's own end is marked")
        crashes.none()
    }
}
