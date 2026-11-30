package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountDeletedNotice
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.DeletionOutcomeUnknownNotice
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.FirstRunNotice
import io.silencelen.andvari.core.app.InstanceLabel
import io.silencelen.andvari.core.app.KeptWayOut
import io.silencelen.andvari.core.app.LateRecoveryNotice
import io.silencelen.andvari.core.app.LateRecoveryResult
import io.silencelen.andvari.core.app.PayloadSource
import io.silencelen.andvari.core.app.RecoveryRoute
import io.silencelen.andvari.core.app.ServerKind
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScript
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The first screen's notices drawn as rows above its choices, in the phone's order: each with the shared code's words, a
 * close that takes it away with the screen as it stands at the tap, nothing pressable while the engine is busy, and every
 * one announced.
 */
class IphoneFirstRunNoticesTest {
    private val notice = "firstRun.notice"
    private val notConfirmed = "firstRun.sessionNotConfirmed"
    private val late = "firstRun.lateRecovery"
    private val deleted = "firstRun.accountDeleted"
    private val unknown = "firstRun.deletionUnknown"
    private val invite = "firstRun.invite"
    private val choices = setOf(invite, "firstRun.createAccount", "firstRun.ownServer", "firstRun.gap", "firstRun.signIn", "firstRun.resumeHelp")

    private val label = InstanceLabel("Example", "https://example.com", ServerKind.PUBLIC_SERVER, false)

    private fun firstRun(b: RowsBed): EntryScreen.FirstRun = assertIs(b.api.snapshot.entry, "the bed: the first screen is on show")

    private fun top(l: IphoneRowList): List<String> = l.rows.map { it.id }.filter { !it.startsWith("frame.") }

    private fun ids(b: RowsBed, l: IphoneRowList): List<String> = b.all(l).map { it.id }.filter { !it.startsWith("frame.") }

    private fun notices(l: IphoneRowList): List<IphoneRow.Notice> = l.rows.filterIsInstance<IphoneRow.Notice>()

    /** The first screen says what is given, as the engine would hand it, and the model is told of the snapshot. */
    private fun says(
        b: RowsBed,
        n: FirstRunNotice? = null,
        d: AccountDeletedNotice? = null,
        u: DeletionOutcomeUnknownNotice? = null,
        nc: Boolean = false,
    ) {
        b.api.fake.entryFlow.reset(n, d, u, nc)
        b.api.fake.publish()
        b.m.onSnapshot(b.api.snapshot)
    }

    private fun lateSaid(b: RowsBed, result: LateRecoveryResult) {
        b.api.fake.entryFlow.lateOutcome(LateRecoveryNotice("ada@example.com", label, RecoveryRoute.OPERATOR_HELP, result))
        b.m.onSnapshot(b.api.snapshot)
    }

    private fun sameWords(expected: IphoneText, actual: IphoneText, what: String) {
        assertEquals(expected.shown(), actual.shown(), "$what: its words")
        assertEquals(expected.isPlaceholder, actual.isPlaceholder, "$what: a placeholder only where its source is one")
    }

    /** One notice alone: its row, above the first choice, and every choice of before after it in the same order. */
    private fun alone(b: RowsBed, id: String, before: List<String>): IphoneRow.Notice {
        val l = b.screens.rows
        val n = b.row<IphoneRow.Notice>(l, id)
        assertEquals(listOf(id), notices(l).map { it.id }, "$id: the only notice")
        assertTrue(top(l).indexOf(id) < top(l).indexOf(invite), "$id: above the first choice")
        assertEquals(before, top(l).filter { it != id }, "$id: the choices as before")
        val close = assertNotNull(n.dismiss, "$id: a close")
        assertEquals("$id.dismiss", close.id, "$id: its close's id")
        assertTrue(close.enabled, "$id: its close enabled")
        assertNull(n.action, "$id: no other control")
        assertTrue(n.announce, "$id: announced")
        return n
    }

    /** Attack: a notice missing, in other words than the shared code's, below the choices, or a change of the list without one. */
    @Test
    fun eachNoticeAloneStandsAboveTheChoicesInTheSharedCodesWords() {
        val plain = RowsBed(FakeScene.FIRST_RUN)
        val before = top(plain.screens.rows)
        assertEquals(listOf(invite, "firstRun.createAccount", "firstRun.ownServer", "firstRun.gap", "firstRun.signIn"), before, "with none, the list of before")
        assertTrue(notices(plain.screens.rows).isEmpty(), "with none, no notice")
        plain.crashes.none()

        val kinds = listOf(
            FirstRunNotice.RECOVERY_STOPPED to IphonePlaceholder.RECOVERY_CHECK_STOPPED,
            FirstRunNotice.SIGNED_OUT_BY_SERVER to IphonePlaceholder.NOTICE_SIGNED_OUT_BY_SERVER,
            FirstRunNotice.OPERATOR_NEEDS_COMPUTER to IphonePlaceholder.NOTICE_OPERATOR_NEEDS_COMPUTER,
        )
        for ((kind, words) in kinds) {
            val b = RowsBed(FakeScene.FIRST_RUN)
            says(b, n = kind)
            val n = alone(b, notice, before)
            assertEquals(words, assertIs<IphoneText.Ph>(n.text, "$kind").placeholder, "$kind: its line")
            assertEquals(IphoneTone.PLAIN, n.tone, "$kind: plain")
            b.crashes.none()
        }

        val nc = RowsBed(FakeScene.FIRST_RUN)
        says(nc, nc = true)
        val ncRow = alone(nc, notConfirmed, before)
        sameWords(IphoneText.of(CopyKey.SESSION_NOT_CONFIRMED), ncRow.text, "not confirmed")
        assertEquals(IphoneTone.PLAIN, ncRow.tone, "not confirmed: plain")
        nc.crashes.none()

        for (result in LateRecoveryResult.entries) {
            val b = RowsBed(FakeScene.FIRST_RUN)
            lateSaid(b, result)
            val shown = assertNotNull(firstRun(b).lateRecovery, "the bed: a late recovery")
            val n = alone(b, late, before)
            sameWords(IphoneText.of(shown.line), n.text, "late $result")
            assertEquals(if (result == LateRecoveryResult.RESET) IphoneTone.PLAIN else IphoneTone.ERROR, n.tone, "late $result: its tone")
            b.crashes.none()
        }

        for (forgotten in listOf(true, false)) {
            val b = RowsBed(FakeScene.FIRST_RUN)
            val d = AccountDeletedNotice("ada@example.com", label, forgotten)
            says(b, d = d)
            val n = alone(b, deleted, before)
            sameWords(IphoneText.of(d.line), n.text, "deleted, server forgotten $forgotten")
            assertEquals(IphoneTone.PLAIN, n.tone, "deleted: plain")
            b.crashes.none()
        }

        val ub = RowsBed(FakeScene.FIRST_RUN)
        val u = DeletionOutcomeUnknownNotice("ada@example.com", label)
        says(ub, u = u)
        val un = alone(ub, unknown, before)
        sameWords(IphoneText.of(u.line), un.text, "unknown deletion")
        assertEquals(IphoneTone.PLAIN, un.tone, "unknown deletion: plain")
        ub.crashes.none()
    }

    /** A first screen after "Sign in again" from a session this phone could not confirm, the account kept signed out. */
    private fun notConfirmedBed(): RowsBed {
        val b = RowsBed(FakeScene.LOCKED)
        b.api.fake.script.sessionNotConfirmed()
        b.api.fake.signInAgain(assertNotNull(b.api.snapshot.locked, "the bed: locked"))
        b.m.onSnapshot(b.api.snapshot)
        assertNotNull(b.api.snapshot.keptSignedOut, "the bed: an account kept signed out")
        return b
    }

    /** Runs a suspending intent of the fake on the bed's scope, and checks that it ended. */
    private fun ran(b: RowsBed, what: String, call: suspend () -> Unit) {
        val job = b.crashes.scope.launch { call() }
        assertTrue(job.isCompleted, "the bed: $what ended")
    }

    /** On [b], a kit recovery refused for the kept account, its kit wiped at a lock: the notice names the kept account's sign-out. */
    private fun keptSignOutStands(b: RowsBed) {
        val f = b.api.fake
        val e = f.entry
        e.openSignIn(assertIs(f.snapshot.entry))
        e.openForgot(assertIs(f.snapshot.entry))
        e.openKitEntry(assertIs(f.snapshot.entry))
        ran(b, "the kit") { e.submitKit(assertIs(f.snapshot.entry), f.script.kitOf(f.script.publicInstance.accounts.values.first()), PayloadSource.SCANNED) }
        ran(b, "the recovery") { e.confirmKitRecovery(assertIs(f.snapshot.entry)) }
        f.script.anotherAccountTakenDuringCommit = true
        ran(b, "the new password") { e.chooseReplacementPassword(assertIs(f.snapshot.entry), "a brand new master password") }
        f.lock()
        b.m.onSnapshot(f.snapshot)
        val wiped = assertNotNull(f.snapshot.kitWiped, "the bed: the kit was wiped")
        assertEquals(KeptWayOut.SIGN_OUT_KEPT_ACCOUNT, wiped.wayOut, "the bed: its way out signs the kept account out")
        assertEquals(f.snapshot.keptSignedOut?.keptMark, wiped.namedKept, "the bed: for the account kept here")
    }

    /** Attack: the plain wording beside a way out that signs the kept account out, the other wording without one, or both. */
    @Test
    fun aSessionNotConfirmedIsSaidInTheWordingThatFitsTheWayOutBesideIt() {
        val plain = notConfirmedBed()
        assertTrue(firstRun(plain).sessionNotConfirmed, "the bed: not confirmed")
        val pl = plain.screens.rows
        val p = notices(pl).single()
        assertEquals(notConfirmed, p.id)
        sameWords(IphoneText.of(CopyKey.SESSION_NOT_CONFIRMED), p.text, "without a way out that signs it out")
        plain.crashes.none()

        val b = notConfirmedBed()
        keptSignOutStands(b)
        says(b, nc = true)
        assertTrue(firstRun(b).sessionNotConfirmed, "the bed: not confirmed")
        val l = b.screens.rows
        val n = notices(l).single()
        assertEquals(notConfirmed, n.id)
        sameWords(IphoneText.of(CopyKey.SESSION_NOT_CONFIRMED_SIGN_OUT_FIRST), n.text, "beside a way out that signs it out")
        assertNotEquals(IphoneText.of(CopyKey.SESSION_NOT_CONFIRMED).shown(), n.text.shown(), "never \"sign in again\" beside it")
        b.crashes.none()
    }

    /** Attack: a close that acts with the screen object of the read, or acts once another screen is on show. */
    @Test
    fun aCloseActsOnTheScreenAsItStandsAtTheTap() {
        val b = RowsBed(FakeScene.FIRST_RUN_SIGNUP_NOT_KNOWN)
        says(b, d = AccountDeletedNotice("ada@example.com", label))
        val old = firstRun(b)
        val kept = assertNotNull(b.row<IphoneRow.Notice>(b.screens.rows, deleted).dismiss)
        b.api.fake.script.publicStatusNotFetched = false
        b.api.fake.script.changed()
        b.m.onSnapshot(b.api.snapshot)
        val newer = firstRun(b)
        assertTrue(old !== newer, "the bed: a newer first screen")
        assertNotNull(newer.accountDeleted, "the bed: the notice still stands")
        kept.tap.press(emptyMap())
        assertNull(firstRun(b).accountDeleted, "the close acted with the newer screen")
        b.crashes.none()

        val o = RowsBed(FakeScene.FIRST_RUN)
        says(o, n = FirstRunNotice.SIGNED_OUT_BY_SERVER)
        val close = assertNotNull(o.row<IphoneRow.Notice>(o.screens.rows, notice).dismiss)
        o.screens.actions.openSignIn(firstRun(o))
        o.m.onSnapshot(o.api.snapshot)
        val choice = assertIs<EntryScreen.SignInChoice>(o.api.snapshot.entry, "the bed: another screen")
        close.tap.press(emptyMap())
        assertSame(choice, o.api.snapshot.entry, "a close kept from the first screen does nothing on another screen")
        o.crashes.none()
    }

    /** Attack: a close drawn enabled while the engine is busy, or a close read before the busy that acts. */
    @Test
    fun everyCloseIsDisabledWhileTheEngineIsBusy() {
        val setups: List<Pair<String, (RowsBed) -> Unit>> = listOf(
            notice to { b -> says(b, n = FirstRunNotice.SIGNED_OUT_BY_SERVER) },
            notConfirmed to { b -> says(b, nc = true) },
            late to { b -> lateSaid(b, LateRecoveryResult.REFUSED) },
            deleted to { b -> says(b, d = AccountDeletedNotice("ada@example.com", label)) },
            unknown to { b -> says(b, u = DeletionOutcomeUnknownNotice("ada@example.com", label)) },
        )
        for ((id, setup) in setups) {
            val b = RowsBed(FakeScene.FIRST_RUN)
            setup(b)
            val kept = assertNotNull(b.row<IphoneRow.Notice>(b.screens.rows, id).dismiss)
            assertTrue(kept.enabled, "$id, the bed: enabled while the engine is not busy")
            b.api.fake.script.holdNext()
            b.crashes.scope.launch { b.api.fake.openAppLink("andvari://held") }
            assertTrue(b.api.snapshot.busy, "the bed: the engine is busy")
            val n = b.row<IphoneRow.Notice>(b.screens.rows, id)
            assertFalse(assertNotNull(n.dismiss).enabled, "$id: its close disabled while busy")
            val before = firstRun(b)
            kept.tap.press(emptyMap())
            assertSame(before, b.api.snapshot.entry, "$id: a close read before the busy does nothing")
            b.crashes.none()
        }
    }

    /** Attack: notices drawn twice, out of the phone's order, under one id, or left standing after the close. */
    @Test
    fun threeNoticesStandInThePhonesOrderAndOneCloseTakesThemAll() {
        val b = RowsBed(FakeScene.FIRST_RUN)
        says(b, n = FirstRunNotice.SIGNED_OUT_BY_SERVER, d = AccountDeletedNotice("ada@example.com", label), u = DeletionOutcomeUnknownNotice("ada@example.com", label))
        val l = b.screens.rows
        assertEquals(listOf(notice, deleted, unknown), notices(l).map { it.id }, "each once, in the phone's order")
        val all = ids(b, l)
        assertEquals(all.size, all.toSet().size, "every id its own: $all")
        assertTrue(top(l).indexOf(unknown) < top(l).indexOf(invite), "all above the first choice")
        assertNotNull(b.row<IphoneRow.Notice>(l, deleted).dismiss).tap.press(emptyMap())
        b.m.onSnapshot(b.api.snapshot)
        assertTrue(notices(b.screens.rows).isEmpty(), "none after one close")
        b.crashes.none()
    }

    /**
     * Attack: a row for the wiped kit's way out or the offer to forget an unknown deletion, or the held operator account
     * drawn as anything but its own notice with its one action.
     */
    @Test
    fun nothingIsDrawnForWhatThisScreenDoesNotDrawYet() {
        val b = notConfirmedBed()
        keptSignOutStands(b)
        b.api.fake.script.heldAsOperator = FakeScript.HeldOperator("held@example.com", "Held", "https://held.example.com", 0)
        says(b, u = DeletionOutcomeUnknownNotice("ada@example.com", label))
        val s = b.api.snapshot
        val first = firstRun(b)
        assertNotNull(first.heldAsOperator, "the bed: an operator account held")
        assertNotNull(s.kitWiped?.wayOut, "the bed: a wiped kit's way out")
        assertNotNull(first.deletionOutcomeUnknown, "the bed: an unknown deletion")
        val l = b.screens.rows
        val heldRow = "firstRun.heldOperator"
        assertEquals(listOf(heldRow, unknown), notices(l).map { it.id }, "the held account's notice and the unknown deletion's only")
        val n = b.row<IphoneRow.Notice>(l, unknown)
        assertNull(n.action, "no offer beside it")
        assertEquals("$unknown.dismiss", assertNotNull(n.dismiss).id, "its close")
        val other = ids(b, l).filter { it !in choices }.map { if (it.startsWith("$heldRow.remove.")) "$heldRow.remove" else it }
        assertEquals(listOf(heldRow, "$heldRow.remove", unknown, "$unknown.dismiss"), other, "nothing else is new (the action's id read by its prefix)")
        b.crashes.none()
    }
}
