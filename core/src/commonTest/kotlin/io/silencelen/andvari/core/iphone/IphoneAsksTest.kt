package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.MoveNote
import io.silencelen.andvari.core.app.MoveNotes
import io.silencelen.andvari.core.app.OpenedInvite
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.SharedVaultsApi
import io.silencelen.andvari.core.app.VaultActionResult
import io.silencelen.andvari.core.app.fake.FakeAccount
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeMoveNote
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.app.fake.FakeScript
import io.silencelen.andvari.core.client.OriginCanon
import io.silencelen.andvari.core.crypto.KeysGoneException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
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

/**
 * The person's asks on the iPhone: a sign-out, the switch to another server, forgetting an account whose deletion got
 * no answer, removing the operator's account held on this phone, and the name asked before a link. Nothing goes before
 * the person's answer; an ask never outlives what it is about; an end runs once; the lock closes every ask in the
 * same call; a notice goes only by the person's dismissal of the one shown.
 */
class IphoneAsksTest {
    /** One ask, open over its bed: whether it is open, the person's answer, and how many times the end itself ran. */
    private class Open(val bed: Ends, val m: IphoneTrustModel, val isOpen: () -> Boolean, val answer: () -> Unit, val done: () -> Int)

    private fun bed(scene: FakeScene, clock: HandClock = HandClock()): Pair<Ends, IphoneTrustModel> {
        val api = Ends(fake(scene))
        return api to model(api, clock = clock.read)
    }

    /** As on a second device: this phone keeps no name for the signed-in account. */
    private fun madeElsewhere(api: Ends): FakeAccount {
        val origin = assertNotNull(api.snapshot.instance).label.origin
        val me = assertNotNull(api.fake.script.server(origin)).accounts.values.single { it.email.equals(FakeScenes.EMAIL, ignoreCase = true) }
        me.nameHere = null
        return me
    }

    private val asks: List<Pair<String, (HandClock) -> Open>> = listOf(
        "the sign-out" to { clock ->
            val (api, m) = bed(FakeScene.VAULTS, clock)
            api.fake.offlineSave("Bank")
            val ask = m.signOutAsk().also { it.open() }
            Open(api, m, { ask.step != SignOutStep.CLOSED }, { ask.confirm(); ask.confirm() }, { api.count("signOut") })
        },
        "the switch" to { clock ->
            val (api, m) = bed(FakeScene.OPENED_OTHER_INSTANCE, clock)
            val opened = assertIs<OpenedInvite.OtherInstance>(api.snapshot.account?.opened)
            val ask = m.switchAsk(opened).also { it.open() }
            Open(api, m, { ask.step != SignOutStep.CLOSED }, { ask.confirm(); ask.confirm() }, { api.count("switch") })
        },
        "the forgetting after an unknown deletion" to { clock ->
            val (api, m) = bed(FakeScene.DELETION_OUTCOME_UNKNOWN, clock)
            m.askToForgetUnknownDeletion()
            Open(api, m, { m.forgetUnknownAsked.value != null }, { m.forgetUnknownDeletion() }, { api.count("forgetUnknown") })
        },
        "the name before a link" to { clock ->
            val (api, m) = bed(FakeScene.VAULTS, clock)
            val me = madeElsewhere(api)
            m.linkAct(LinkAct.makeConnectLink(emptyList(), 60))
            Open(api, m, { m.nameAsk.value != null }, { m.giveOwnName("Ada") }, { if (me.nameHere != null) 1 else 0 })
        },
    )

    /**
     * Attack (P1): the device or the server is changed before the person's answer: by the ask's opening, by a snapshot,
     * a tick, a return or a refresh. Each ask does nothing until it is answered, and then does it.
     */
    @Test
    fun nothingGoesBeforeThePersonsAnswer() {
        for ((name, open) in asks) {
            val o = open(HandClock())
            assertTrue(o.isOpen(), "$name: open")
            o.m.onSnapshot(o.bed.snapshot)
            o.m.tick()
            o.m.returnedToForeground()
            o.m.touched()
            assertTrue(o.isOpen(), "$name: still open")
            assertEquals(0, o.done(), "$name: nothing before the answer")
            o.answer()
            assertEquals(1, o.done(), "$name: the answer does it")
        }

        // The operator's account held on this phone: removed only by the confirmation's own answer.
        val (api, m) = heldOnFirstScreen()
        m.askRemoveHeldOperator()
        assertTrue(m.removeHeldAsked.value)
        m.onSnapshot(api.snapshot)
        m.tick()
        assertEquals(0, api.count("removeHeld"))
        assertNotNull(heldOn(api))
        m.removeHeldOperator()
        assertEquals(1, api.count("removeHeld"))
        assertNull(heldOn(api), "removed by the answer")
        assertFalse(m.removeHeldAsked.value)
    }

    private fun heldOnFirstScreen(): Pair<Ends, IphoneTrustModel> {
        val (api, m) = bed(FakeScene.VAULTS)
        api.fake.script.handoverMadeThisAccountTheOperator()
        m.onSnapshot(api.snapshot)
        assertNotNull(heldOn(api), "the first screen holds the operator's account")
        return api to m
    }

    private fun heldOn(api: Ends) = (api.snapshot.entry as? EntryScreen.FirstRun)?.heldAsOperator

    /**
     * Attack (P1): the answer is given on facts that changed under the ask: a save sent, another queued, the held
     * account changed, the forgetting's count changed. Nothing is done, and the ask is put again with the new facts, or
     * closes so that the person asks again.
     */
    @Test
    fun anAskWhoseFactsChangedIsAskedAgainNotAnsweredOnTheOldFacts() {
        // A save sent under the second step: the second step's old count is not answered.
        val (api, m) = bed(FakeScene.VAULTS)
        api.fake.offlineSave("Bank")
        val ask = m.signOutAsk().also { it.open() }
        ask.confirm()
        assertEquals(SignOutStep.SECOND, ask.step)
        api.fake.sendWaiting()
        ask.confirm()
        assertEquals(0, api.count("signOut"), "not answered on the old facts")
        assertEquals(SignOutStep.FIRST, ask.step, "asked again")
        assertEquals(0, ask.check?.unsentChanges, "with the new count")
        ask.confirm()
        assertEquals(1, api.count("signOut"), "the answer to the new facts signs out")

        // Another queued under the first step: asked again with the new count, not taken to the second on the old one.
        val (api2, m2) = bed(FakeScene.VAULTS)
        api2.fake.offlineSave("Bank")
        val ask2 = m2.signOutAsk().also { it.open() }
        api2.fake.offlineSave("Mail")
        ask2.confirm()
        assertEquals(SignOutStep.FIRST, ask2.step)
        assertEquals(listOf("2"), ask2.check?.line?.values)
        assertEquals(0, api2.count("signOut"))

        // The held account changed under its confirmation: nothing removed, the confirmation closes; asked again, it removes.
        val (api3, m3) = heldOnFirstScreen()
        m3.askRemoveHeldOperator()
        val before = assertNotNull(heldOn(api3))
        val h = assertNotNull(api3.fake.script.heldAsOperator)
        api3.fake.script.heldAsOperator = FakeScript.HeldOperator(h.email, h.serverName, h.origin, unsentChanges = 3)
        // The fake draws the first screen again at a start over (the engine's first screen follows its store).
        api3.fake.entry.startOver()
        assertNotEquals<Any?>(before, heldOn(api3))
        m3.removeHeldOperator()
        assertEquals(0, api3.count("removeHeld"), "not removed on the old facts")
        assertFalse(m3.removeHeldAsked.value, "the confirmation closed")
        m3.removeHeldOperator()
        assertEquals(0, api3.count("removeHeld"), "an answer after it removes nothing")
        m3.askRemoveHeldOperator()
        m3.removeHeldOperator()
        assertEquals(1, api3.count("removeHeld"))

        // The forgetting's count changed under its second step: nothing forgotten; the offer asks again, with the new count.
        val (api4, m4) = bed(FakeScene.DELETION_OUTCOME_UNKNOWN)
        m4.askToForgetUnknownDeletion()
        val first = assertNotNull(m4.forgetUnknownAsked.value).check
        api4.fake.offlineSave("Bank")
        m4.forgetUnknownDeletion()
        assertEquals(0, api4.count("forgetUnknown"))
        assertNull(m4.forgetUnknownAsked.value, "the second step closed: the offer asks again")
        m4.askToForgetUnknownDeletion()
        val second = assertNotNull(m4.forgetUnknownAsked.value).check
        assertNotEquals(first.unsentChanges, second.unsentChanges)
        m4.forgetUnknownDeletion()
        assertEquals(1, api4.count("forgetUnknown"))
    }

    /**
     * Attack (P2): an ask outlives what it is about and a later answer acts on it: after the app went away, the model's
     * end, the server's end of the session, another opening the model never saw drawn (a lock and an unlock between two
     * drawings), or another ask opened over it. Each closes it, and an answer to it does nothing.
     */
    @Test
    fun anAskNeverOutlivesItsSubject() {
        val roads: List<Pair<String, (Open) -> Unit>> = listOf(
            "the app went away" to { o -> o.m.wentAway() },
            "the app went to the background" to { o -> o.m.backgrounded() },
            "the model ended" to { o -> o.m.close() },
            "the server ended the session" to { o ->
                o.bed.fake.script.sessionEndedByServer()
                o.m.onSnapshot(o.bed.snapshot)
            },
            "another opening, never drawn" to { o ->
                o.bed.fake.lock()
                runBlocking { o.bed.fake.unlock(assertNotNull(o.bed.fake.snapshot.locked), FakeScenes.PASSWORD) }
                assertEquals(AppPhase.UNLOCKED, o.bed.snapshot.phase)
            },
            "another ask" to { o -> o.m.signOutAsk().open() },
        )
        for ((road, close) in roads) {
            for ((name, open) in asks) {
                val o = open(HandClock())
                assertTrue(o.isOpen(), "$name: open")
                close(o)
                o.answer()
                assertFalse(o.isOpen(), "$name, $road: closed")
                assertEquals(0, o.done(), "$name, $road: an answer to a closed ask does nothing")
            }
        }

        // The answer first, then the lock while its end is under way: nothing is signed out and the ask is not shown again.
        val (api, m) = bed(FakeScene.VAULTS)
        api.fake.offlineSave("Bank")
        val ask = m.signOutAsk().also { it.open() }
        ask.confirm()
        api.hold = CompletableDeferred()
        ask.confirm()
        assertEquals(1, api.count("signOut"), "under way")
        m.act { lock() }
        api.release()
        assertEquals(AppPhase.LOCKED, api.snapshot.phase, "nothing signed out")
        assertEquals(SignOutStep.CLOSED, ask.step, "not shown again over the lock screen")

        // The held account gone from the first screen closes its confirmation.
        val (api2, m2) = heldOnFirstScreen()
        m2.askRemoveHeldOperator()
        api2.fake.script.heldAsOperator = null
        api2.fake.entry.startOver()
        m2.onSnapshot(api2.snapshot)
        assertFalse(m2.removeHeldAsked.value)
        m2.removeHeldOperator()
        assertEquals(0, api2.count("removeHeld"))
    }

    /**
     * Attack (P3): two taps, or a tap and its repeat, run an end twice; or an end that throws leaves the model unable to
     * end again. Each end runs once while one is under way; one that threw is said in place and can be asked again.
     */
    @Test
    fun anEndIsDoneOnce() {
        val (api, m) = bed(FakeScene.VAULTS)
        val ask = m.signOutAsk().also { it.open() }
        api.hold = CompletableDeferred()
        ask.confirm()
        ask.confirm()
        ask.open()
        ask.confirm()
        api.release()
        assertEquals(1, api.count("signOut"), "the sign-out ran once")
        assertEquals(AppPhase.ENTRY, api.snapshot.phase)

        val (d, dm) = bed(FakeScene.DELETION)
        val screen = assertNotNull(d.snapshot.account?.deletion)
        d.hold = CompletableDeferred()
        dm.deleteAccount(screen, FakeScenes.EMAIL, FakeScenes.PASSWORD, null)
        dm.deleteAccount(screen, FakeScenes.EMAIL, FakeScenes.PASSWORD, null)
        d.release()
        assertEquals(1, d.count("delete"), "the deletion ran once")

        val (f, fm) = bed(FakeScene.DELETION_OUTCOME_UNKNOWN)
        fm.askToForgetUnknownDeletion()
        f.hold = CompletableDeferred()
        fm.forgetUnknownDeletion()
        fm.forgetUnknownDeletion()
        f.release()
        assertEquals(1, f.count("forgetUnknown"), "the forgetting ran once")
        assertEquals(AppPhase.ENTRY, f.snapshot.phase)

        val (h, hm) = heldOnFirstScreen()
        hm.askRemoveHeldOperator()
        h.hold = CompletableDeferred()
        hm.removeHeldOperator()
        hm.removeHeldOperator()
        h.release()
        assertEquals(1, h.count("removeHeld"), "the removal ran once")

        // An end that throws: said in place, nothing left running, and the person can ask it again.
        val (t, tm) = bed(FakeScene.VAULTS)
        val thrown = tm.signOutAsk().also { it.open() }
        t.throwNext = IllegalStateException("the end failed")
        thrown.confirm()
        assertEquals(ModelLine.WENT_WRONG, ownSaid(t, tm))
        assertEquals(AppPhase.UNLOCKED, t.snapshot.phase)
        thrown.open()
        thrown.confirm()
        assertEquals(2, t.count("signOut"), "asked again, it runs")
        assertEquals(AppPhase.ENTRY, t.snapshot.phase)

        // An end a lock overtook leaves no half state: the next ask works on the lock screen.
        val (l, lm) = bed(FakeScene.VAULTS)
        val overtaken = lm.signOutAsk().also { it.open() }
        l.hold = CompletableDeferred()
        overtaken.confirm()
        lm.act { lock() }
        l.release()
        lm.onSnapshot(l.snapshot)
        assertEquals(AppPhase.LOCKED, l.snapshot.phase)
        val again = lm.signOutAsk().also { it.open() }
        again.confirm()
        assertEquals(SignOutStep.SECOND, again.step, "the lock screen cannot count: asked twice, and nothing is stuck")
    }

    /**
     * Attack (P4): the switch is asked from a link a stranger can write. The ask opens only for the engine's invitation
     * on show, whose origin passed the engine's rule for an origin; nothing is sent to the other server and nothing here is
     * signed out before the answer; a link opened while it is asked does not answer it.
     */
    @Test
    fun theSwitchTakesOnlyTheEnginesInvitationOnShowAndSendsNothingBeforeTheAnswer() {
        val (api, m) = bed(FakeScene.OPENED_OTHER_INSTANCE)
        val opened = assertIs<OpenedInvite.OtherInstance>(api.snapshot.account?.opened)
        val origin = opened.inviteInstance.origin
        assertEquals(OriginCanon.canonicalOrigin(origin), origin, "the engine's origin, as its rule makes it")

        // An invitation no longer on show opens no ask.
        m.act { links.dismissOpened() }
        m.onSnapshot(api.snapshot)
        val stale = m.switchAsk(opened).also { it.open() }
        assertEquals(SignOutStep.CLOSED, stale.step)
        stale.confirm()
        assertEquals(0, api.count("switch"))
        assertNotNull(api.snapshot.account)

        val (api2, m2) = bed(FakeScene.OPENED_OTHER_INSTANCE)
        val shown = assertIs<OpenedInvite.OtherInstance>(api2.snapshot.account?.opened)
        val ask = m2.switchAsk(shown).also { it.open() }
        assertEquals(SignOutStep.FIRST, ask.step)
        m2.openLink("$JOIN_BASE/l#another-invitation")
        m2.onSnapshot(api2.snapshot)
        assertEquals(0, api2.count("switch"), "a link opened meanwhile does not answer the ask")
        assertNotNull(api2.snapshot.account, "nothing signed out")
        if (api2.snapshot.account?.opened !== shown) assertEquals(SignOutStep.CLOSED, ask.step, "its invitation gone, the ask closed")

        val (api3, m3) = bed(FakeScene.OPENED_OTHER_INSTANCE)
        val ask3 = m3.switchAsk(assertIs(api3.snapshot.account?.opened)).also { it.open() }
        ask3.confirm()
        assertEquals(1, api3.count("switch"), "the bed: the answer switches")
        assertNull(api3.snapshot.account)
    }

    /**
     * Attack (P7): the model dismisses a notice by itself, or a dismissal takes a newer notice that arrived after the one
     * shown. Only the person's dismissal of the notice on show takes it.
     */
    @Test
    fun aNoticeIsDismissedOnlyByThePersonAndOnlyTheOneShown() {
        val (api, m) = bed(FakeScene.VAULTS)
        api.fake.script.policyCopyRemoved(notSent = 1)
        val older = assertNotNull(api.snapshot.policyWipe)
        api.fake.script.policyCopyRemoved(notSent = 2)
        val newer = assertNotNull(api.snapshot.policyWipe)
        assertNotEquals<Any>(older, newer)
        m.onSnapshot(api.snapshot)
        m.tick()
        m.wentAway()
        m.returnedToForeground()
        m.act { lock() }
        m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        m.onSnapshot(api.snapshot)
        assertSame(newer, api.snapshot.policyWipe, "the model never dismisses it")
        m.dismissPolicyWipe(older)
        assertSame(newer, api.snapshot.policyWipe, "a dismissal of the older notice leaves the newer one")
        m.dismissPolicyWipe(newer)
        assertNull(api.snapshot.policyWipe, "the person's dismissal of the one shown takes it")

        // The kit's wiped notice: passed on to the engine only while it is the one on show.
        val b = KitBed(FakeScene.CREATE_ACCOUNT)
        b.fake.script.refusedAfterCommit = "self_identity_mismatch"
        b.m.backgrounded()
        b.createAccount()
        val notice = assertNotNull(b.api.snapshot.kitWiped)
        b.m.returnedToForeground()
        b.seen()
        assertEquals(0, b.api.dismissed.size, "never by the model")
        b.m.dismissKitWiped(notice)
        assertNull(b.api.snapshot.kitWiped)
        b.m.dismissKitWiped(notice)
        assertEquals(1, b.api.dismissed.size, "a notice no longer on show is not passed on")
    }

    /**
     * Attack (P8): an ask outlives a lock until the next drawing, and an answer in between acts. The model's own lock
     * (the idle window, work a lock overtook) and the person's lock close every ask in the same call, with nothing it
     * held left, before any snapshot reaches the model.
     */
    @Test
    fun theLockClosesEveryAskAndDropsWhatItHeldInTheSameCall() {
        val roads: List<Pair<String, (Open, HandClock) -> Unit>> = listOf(
            "the idle lock" to { o, clock ->
                clock.now += o.m.autoLockMs() + 1
                o.m.tick()
            },
            "a lock that overtook work" to { o, _ -> o.m.run<PlainResult>({ throw KeysGoneException() }) },
            "the person's lock" to { o, _ -> o.m.act { lock() } },
        )
        for ((road, lock) in roads) {
            for ((name, open) in asks) {
                val clock = HandClock()
                val o = open(clock)
                assertTrue(o.isOpen(), "$name: open")
                lock(o, clock)
                assertEquals(AppPhase.LOCKED, o.bed.snapshot.phase, "$name, $road: locked")
                assertFalse(o.isOpen(), "$name, $road: closed in the same call")
                assertNull(o.m.nameAsk.value, "$name, $road: nothing typed is held")
                o.answer()
                assertEquals(0, o.done(), "$name, $road: an answer after the lock does nothing")
            }
        }
    }

    /**
     * Attack: a dismissal of a notice that is no longer on show (an older one, or one already gone) is passed to the
     * engine, and only the engine's own check stands between it and a notice the person never saw. The model passes on
     * nothing for it; the person's dismissal of the notice on show is passed on (the bed).
     */
    @Test
    fun aDismissalOfANoticeNoLongerOnShowNeverReachesTheEngine() {
        val (api, m) = bed(FakeScene.VAULTS)
        api.fake.script.policyCopyRemoved(notSent = 1)
        val older = assertNotNull(api.snapshot.policyWipe)
        api.fake.script.policyCopyRemoved(notSent = 2)
        val newer = assertNotNull(api.snapshot.policyWipe)
        m.dismissPolicyWipe(older)
        assertEquals(0, api.count("dismissPolicyWipe"), "an older notice is not passed on")
        m.dismissPolicyWipe(newer)
        assertEquals(1, api.count("dismissPolicyWipe"), "the bed: the one on show is")
        m.dismissPolicyWipe(newer)
        assertEquals(1, api.count("dismissPolicyWipe"), "one already gone is not passed on")
    }

    /** The fake, counting the dismissals of a move's note that reach it. */
    private class MoveNoteDismissals(val fake: FakeAppApi) : AppApi by fake {
        var dismissed = 0
        override val vaults: SharedVaultsApi = object : SharedVaultsApi by fake.vaults, MoveNotes {
            override fun dismissMoveNote(note: MoveNote) {
                dismissed++
                (fake.vaults as MoveNotes).dismissMoveNote(note)
            }
        }
    }

    /**
     * Attack: a dismissal of a move's note (what a vault's move left to say) that is no longer on show is passed to the
     * engine, and only the engine's own check stands between it and a note the person never saw. The note on show is
     * passed on; once it is gone, a dismissal of it reaches the engine no more.
     */
    @Test
    fun aMoveNoteIsDismissedOnlyWhileItIsOnShow() {
        val fake = fake(FakeScene.VAULTS)
        val api = MoveNoteDismissals(fake)
        val m = model(api)
        val s = assertNotNull(fake.session)
        val vault = assertNotNull(s.account.vaults.firstOrNull(), "the bed: a vault to note")
        fake.moveNotesKept.getOrPut(s.server.origin + "|" + s.account.userId) { mutableListOf() } +=
            FakeMoveNote("vault-gone", vault.vaultId, listOf(CopyKey.MOVE_DELETE_WAITING to emptyList()), null)
        fake.publish()
        m.onSnapshot(api.snapshot)
        val note = assertNotNull(api.snapshot.account?.moveNotes?.singleOrNull(), "the bed: a move's note on show")
        m.dismissMoveNote(note)
        assertEquals(1, api.dismissed, "the one on show is passed on")
        assertTrue(api.snapshot.account?.moveNotes.orEmpty().isEmpty(), "and it is gone")
        m.dismissMoveNote(note)
        assertEquals(1, api.dismissed, "one no longer on show is not passed on")
    }

    /**
     * Attack: the engine ends what an ask is about (its own lock, the server's end of the session, the held account
     * gone from the first screen) and no screen has drawn it yet, so the ask stays on show over a subject that is gone
     * until the next drawing. The model's own subscription closes it as the engine publishes it, with no drawing between.
     * The bed: a publish that ends nothing leaves every ask open.
     */
    @Test
    fun anAskClosesAsTheEnginePublishesWhatEndsItBeforeAnyDrawing() {
        val roads: List<Pair<String, (Open) -> Unit>> = listOf(
            "the engine's lock" to { o -> o.bed.fake.lock() },
            "the server ended the session" to { o -> o.bed.fake.script.sessionEndedByServer() },
        )
        for ((road, end) in roads) {
            for ((name, open) in asks) {
                val o = open(HandClock())
                o.bed.fake.script.changed()
                assertTrue(o.isOpen(), "$name: the bed: a publish that ends nothing leaves it open")
                end(o)
                assertFalse(o.isOpen(), "$name, $road: closed as the engine publishes it")
            }
        }
        val (api, m) = heldOnFirstScreen()
        m.askRemoveHeldOperator()
        api.fake.script.changed()
        assertTrue(m.removeHeldAsked.value, "the bed: a publish that ends nothing leaves the removal asked")
        api.fake.script.heldAsOperator = null
        api.fake.entry.startOver()
        assertFalse(m.removeHeldAsked.value, "the held account gone: the removal's confirmation closes as it is published")
    }

    /**
     * Attack: the asks and the answers tell one opening of the vault from the next in two different ways, so the same
     * event is a new opening for one and not for the other. Over the same account's vault composed again with no lock
     * between (the server's "update required" ended), an ask stays open and an answer asked before is said with its own
     * result: one opening for both. Over a lock and an unlock no drawing saw, the ask closes and the late answer is said
     * as the lock that overtook it: a new opening for both.
     */
    @Test
    fun anAskAndAnAnswerTellOneOpeningFromTheNextAlike() {
        val (api, m) = bed(FakeScene.VAULTS)
        val server = assertNotNull(api.fake.script.server(assertNotNull(api.snapshot.instance).label.origin))
        server.tooNewForThisBuild = true
        m.run({ vaults.createVault("Trips") })
        m.onSnapshot(api.snapshot)
        val ask = m.signOutAsk().also { it.open() }
        val gate = CompletableDeferred<Unit>()
        m.run<VaultActionResult>({
            gate.await()
            VaultActionResult.NOT_ALLOWED
        })
        val composed = api.content
        server.tooNewForThisBuild = false
        runBlocking { api.fake.vaults.createVault("Trips") }
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
        assertNotSame(composed, api.content, "the bed: the vault was composed again, with no lock")
        m.onSnapshot(api.snapshot)
        assertNotEquals(SignOutStep.CLOSED, ask.step, "the same opening: the ask stays")
        gate.complete(Unit)
        assertEquals(VaultActionResult.NOT_ALLOWED, m.saidOn(api.snapshot)?.result, "the same opening: the answer is said as itself")

        val (api2, m2) = bed(FakeScene.VAULTS)
        val ask2 = m2.signOutAsk().also { it.open() }
        val gate2 = CompletableDeferred<Unit>()
        m2.run<VaultActionResult>({
            gate2.await()
            VaultActionResult.NOT_ALLOWED
        })
        api2.fake.lock()
        runBlocking { api2.fake.unlock(assertNotNull(api2.fake.snapshot.locked), FakeScenes.PASSWORD) }
        assertEquals(AppPhase.UNLOCKED, api2.snapshot.phase)
        m2.onSnapshot(api2.snapshot)
        assertEquals(SignOutStep.CLOSED, ask2.step, "another opening: the ask closes")
        gate2.complete(Unit)
        assertEquals(ModelLine.LOCK_OVERTOOK, ownSaid(api2, m2), "another opening: the answer is said as the lock")
    }
}
