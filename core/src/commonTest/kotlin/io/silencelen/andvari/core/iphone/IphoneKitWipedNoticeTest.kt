package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.IntentResult
import io.silencelen.andvari.core.app.KeptStops
import io.silencelen.andvari.core.app.KeptWayOut
import io.silencelen.andvari.core.app.KitRecoverResult
import io.silencelen.andvari.core.app.KitScanResult
import io.silencelen.andvari.core.app.KitWipedNotice
import io.silencelen.andvari.core.app.LinkPasswordResult
import io.silencelen.andvari.core.app.MasterPasswordPrompt
import io.silencelen.andvari.core.app.ReplacePasswordResult
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The fake, with the notice of a wiped kit handed in its snapshot as the test sets it ([notice]), and the kept account's
 * prompt replaced where [keptInstead] is set. Every dismiss that reaches it is recorded; only the notice on show is taken.
 */
private class WipedBeside(val ends: Ends) : AppApi by ends {
    var notice: KitWipedNotice? = null
    var keptInstead: MasterPasswordPrompt? = null
    val dismissed = ArrayList<KitWipedNotice>()
    private var cachedBase: AppSnapshot? = null
    private var cachedNotice: KitWipedNotice? = null
    private var cachedKept: MasterPasswordPrompt? = null
    private var cached: AppSnapshot? = null
    private val drawn = MutableStateFlow(ends.snapshot)

    override val snapshots: StateFlow<AppSnapshot> get() = drawn
    override val snapshot: AppSnapshot get() = derive().also { drawn.value = it }

    init {
        CoroutineScope(Dispatchers.Unconfined).launch { ends.snapshots.collect { drawn.value = derive() } }
    }

    private fun derive(): AppSnapshot {
        val base = ends.snapshot
        val n = notice
        val k = keptInstead
        val c = cached
        if (c != null && cachedBase === base && cachedNotice === n && cachedKept === k) return c
        val s = AppSnapshot(
            base.phase, base.entry, base.locked, base.account, base.instance, base.oldData, base.busy,
            keptSignedOut = k ?: base.keptSignedOut,
            keptSignedOutNotConfirmed = base.keptSignedOutNotConfirmed,
            keptSignedOutLine = base.keptSignedOutLine,
            keptSignedOutSignOutFirstLine = base.keptSignedOutSignOutFirstLine,
            containedFaults = base.containedFaults,
            kitWiped = n,
            earlierAccount = base.earlierAccount,
            rememberedNewAccount = base.rememberedNewAccount,
            policyWipe = base.policyWipe,
            closedForPolicy = base.closedForPolicy,
            policyWipeOwed = base.policyWipeOwed,
        )
        cachedBase = base
        cachedNotice = n
        cachedKept = k
        cached = s
        return s
    }

    fun publish() {
        drawn.value = derive()
    }

    override fun dismissKitWiped(notice: KitWipedNotice) {
        dismissed += notice
        if (this.notice !== notice) return
        this.notice = null
        publish()
    }
}

/** The iPhone's screens over the fake on [scene], with the account its server signed out kept here where [kept]. */
private class WipedBed(scene: FakeScene, kept: Boolean = false) {
    val crashes = Crashes()
    val ends = Ends(fake(scene))
    val api: WipedBeside
    var now = 60_000L
    val m: IphoneTrustModel
    val screens: IphoneScreens

    init {
        if (kept) {
            ends.fake.script.sessionEndedByServer()
            ends.fake.signInAgain(assertNotNull(ends.fake.snapshot.locked, "the bed: locked"))
        }
        api = WipedBeside(ends)
        m = model(api, crashes, { now })
        screens = IphoneScreens(m, crashes.scope, {})
    }

    /** [n] handed by the engine, as it hands a new notice. */
    fun wipe(n: KitWipedNotice?) {
        api.notice = n
        api.publish()
        m.onSnapshot(api.snapshot)
    }

    /** [screen] on show, published as the engine publishes it (the fake may hand the first screen as its own object). */
    fun show(screen: EntryScreen) {
        ends.fake.entryScreen = screen
        ends.fake.publish()
        m.onSnapshot(api.snapshot)
        assertEquals(screen::class, assertNotNull(api.snapshot.entry, "the bed: an entry screen")::class, "the bed: the screen is published")
    }

    /** The first screen, borrowed from a fake that shows it. */
    fun showFirstRun() = show(assertNotNull(fake(FakeScene.FIRST_RUN).snapshot.entry, "the bed: a first screen"))

    fun rows(): IphoneRowList = screens.rows

    fun all(l: IphoneRowList = rows()): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(l.rows) { out += it } }

    fun ids(l: IphoneRowList = rows()): List<String> = all(l).map { it.id }

    /** A touch on [p], [after] milliseconds from now: a second where none is given, when the lines drawn now can be put away. */
    fun tap(p: IphoneRow.Press, after: Long = 1_000) {
        now += after
        p.tap.press(emptyMap())
        m.onSnapshot(api.snapshot)
    }

    /** The kept account's mark now. */
    fun keptMark(): String = assertNotNull(api.snapshot.keptSignedOut, "the bed: an account is kept here").keptMark
}

private const val ADDRESS = "kit.owner@example.org"
private const val FRAME = "frame.kitWiped."
private const val ACCOUNT_ROW = "frame.kitWiped.account"
private const val DISMISS_ROW = "frame.kitWiped.dismiss."
private const val FIRST = "firstRun.kitWiped."

private fun notice(
    line: CopyKey = CopyKey.KIT_WIPED_AFTER_RECOVERY,
    whyHere: CopyKey? = null,
    wayOut: KeptWayOut? = null,
    namedKept: String? = null,
): KitWipedNotice = KitWipedNotice(ADDRESS, line, whyHere, wayOut, false, namedKept)

/** The rows of [l] the notice draws above the screen. */
private fun noticeRows(b: WipedBed, l: IphoneRowList): List<IphoneRow> = b.all(l).filter { it.id.startsWith(FRAME) }

/** The notice's one dismiss in [l]. */
private fun dismissOf(b: WipedBed, l: IphoneRowList = b.rows()): IphoneRow.Press =
    assertIs<IphoneRow.Press>(b.all(l).single { it.id.startsWith(DISMISS_ROW) }, "one dismiss: ${b.ids(l)}")

/** The text a row shows, where it shows one. */
private fun shownOf(r: IphoneRow): String? = when (r) {
    is IphoneRow.Title -> r.text.shown()
    is IphoneRow.Line -> r.text.shown()
    is IphoneRow.Press -> r.label.shown()
    else -> null
}

/** Every answer of a step of signing in or signing up that can name something kept here. */
private val RESULTS: List<IntentResult> =
    listOf<IntentResult>() + SignInAnswer.entries + SignUpStartResult.entries + CreateAccountResult.entries + ReplacePasswordResult.entries +
        KitRecoverResult.entries + KitScanResult.entries + LinkPasswordResult.entries

/**
 * The notice that a recovery kit on show was wiped ([AppSnapshot.kitWiped]), drawn above every screen as the phone's
 * other app draws it: the account, the shared code's lines in their order, one dismiss bound to the notice it was drawn
 * for; and, on the first screen, the way out the notice names while the account it names is still the one kept here.
 */
class IphoneKitWipedNoticeTest {
    /** Attack: the lines out of order, the reason here drawn where there is none or left out, the warning's look lost, a second press. */
    @Test
    fun theNoticeDrawsTheAccountItsLinesInOrderThenOneDismiss() {
        val b = WipedBed(FakeScene.SIGN_IN_CHOICE)
        assertTrue(noticeRows(b, b.rows()).isEmpty(), "the bed: nothing of a notice yet")

        b.wipe(notice())
        val plain = noticeRows(b, b.rows())
        assertEquals(3, plain.size, "the account, the line, the dismiss: ${plain.map { it.id }}")
        val account = assertIs<IphoneRow.Title>(plain[0], "the account first")
        assertEquals(ACCOUNT_ROW, account.id)
        assertEquals(ADDRESS, assertIs<IphoneText.Plain>(account.text, "the address as it is").text)
        assertTrue(account.small, "drawn as the small title the other app draws")
        val line = assertIs<IphoneRow.Line>(plain[1], "then the line")
        assertEquals(IphoneText.of(CopyKey.KIT_WIPED_AFTER_RECOVERY).shown(), line.text.shown(), "the engine's line as handed")
        assertEquals(IphoneLineLook.ERROR, line.look, "the first line in the look of a warning")
        val close = assertIs<IphoneRow.Press>(plain[2], "then the dismiss")
        assertTrue(close.id.startsWith(DISMISS_ROW), close.id)
        assertEquals(IphonePlaceholder.DISMISS, assertIs<IphoneText.Ph>(close.label).placeholder, "the dismiss says so")
        assertEquals(IphonePressStyle.QUIET, close.style, "a quiet press, as the other app's")
        assertTrue(close.enabled, "it can be pressed")

        b.wipe(notice(CopyKey.KIT_WIPED_AFTER_REGISTRATION_NOT_HERE, CopyKey.KIT_NOT_HERE_WHY_IDENTITY_FAULT))
        val why = noticeRows(b, b.rows())
        assertEquals(4, why.size, "the account, the line, what stands here, the dismiss: ${why.map { it.id }}")
        assertIs<IphoneRow.Title>(why[0], "the account first")
        val first = assertIs<IphoneRow.Line>(why[1], "then the line")
        assertEquals(IphoneText.of(CopyKey.KIT_WIPED_AFTER_REGISTRATION_NOT_HERE).shown(), first.text.shown())
        assertEquals(IphoneLineLook.ERROR, first.look, "the line a warning")
        val second = assertIs<IphoneRow.Line>(why[2], "then what stands in the way here")
        assertEquals(IphoneText.of(CopyKey.KIT_NOT_HERE_WHY_IDENTITY_FAULT).shown(), second.text.shown())
        assertEquals(IphoneLineLook.PLAIN, second.look, "the second line plain")
        assertIs<IphoneRow.Press>(why[3], "the dismiss last")
        assertEquals(1, why.count { it is IphoneRow.Press }, "one press only")
        b.crashes.none()
    }

    /** Attack: the notice left off a screen or a phase the other app draws it on, drawn where there is none, or drawn twice. */
    @Test
    fun theNoticeStandsAboveEveryScreenInEveryPhaseOnce() {
        val phases = HashSet<AppPhase>()
        var seen = 0
        for (scene in FakeScene.entries) {
            val b = WipedBed(scene)
            val bare = b.rows()
            assertTrue(b.ids(bare).none { it.startsWith(FRAME) || it.startsWith(FIRST) }, "$scene: nothing without a notice: ${b.ids(bare)}")
            b.wipe(notice(CopyKey.KIT_WIPED_AFTER_RECOVERY_NOT_HERE, CopyKey.KIT_NOT_HERE_WHY_ANOTHER_KEPT))
            val l = b.rows()
            val ids = b.ids(l)
            assertEquals(1, ids.count { it == ACCOUNT_ROW }, "$scene: the account once: $ids")
            assertEquals(1, ids.count { it.startsWith(DISMISS_ROW) }, "$scene: one dismiss: $ids")
            assertEquals(1, b.all(l).count { shownOf(it) == ADDRESS }, "$scene: the address once: $ids")
            assertEquals(ids.size, ids.toSet().size, "$scene: no two rows share an id: $ids")
            phases += b.api.snapshot.phase
            seen++
            b.crashes.none()
        }
        assertEquals(FakeScene.entries.size, seen, "the bed: every scene was seen")
        assertTrue(AppPhase.ENTRY in phases && AppPhase.LOCKED in phases && AppPhase.UNLOCKED in phases, "the entry, the lock and the open vault: $phases")
    }

    /** Attack: a dismiss kept from an earlier notice takes a newer one, or one already dismissed acts again. */
    @Test
    fun theDismissTakesTheNoticeOnShowAndOnlyThatOne() {
        val b = WipedBed(FakeScene.VAULTS)
        val a = notice()
        b.wipe(a)
        val keptA = dismissOf(b)
        // Another kit wiped since: a notice with the same words, the same account, another object.
        val n = notice()
        b.wipe(n)
        b.tap(keptA)
        assertSame(n, b.api.snapshot.kitWiped, "the dismiss drawn for the earlier notice leaves the one on show")
        assertTrue(b.api.dismissed.isEmpty(), "nothing was asked: ${b.api.dismissed.size}")
        val ownN = dismissOf(b)
        assertNotEquals(keptA.id, ownN.id, "the two notices' dismisses tell them apart")
        assertTrue(ADDRESS !in ownN.id && ADDRESS !in keptA.id, "without the address: ${ownN.id}")

        b.tap(ownN)
        assertNull(b.api.snapshot.kitWiped, "its own dismiss takes it")
        assertEquals(1, b.api.dismissed.size, "asked once")
        assertSame(n, b.api.dismissed.single(), "for the notice on show")
        b.tap(ownN)
        assertEquals(1, b.api.dismissed.size, "a dismiss of a notice already dismissed asks nothing")
        assertTrue(noticeRows(b, b.rows()).isEmpty(), "nothing of it stands")
        b.crashes.none()
    }

    /** Attack: a touch meant for what stood there before puts the notice away unread. */
    @Test
    fun inItsFirstSecondTheDismissDoesNothing() {
        val b = WipedBed(FakeScene.VAULTS)
        val n = notice()
        b.wipe(n)
        b.tap(dismissOf(b), after = 200)
        assertSame(n, b.api.snapshot.kitWiped, "a touch 200 ms after it came up leaves it")
        b.tap(dismissOf(b), after = 800)
        assertNull(b.api.snapshot.kitWiped, "a touch a second after it came up puts it away")
        b.crashes.none()
    }

    /** Attack: the way out off the first screen, for another way than the notice's, or for an account no longer kept. */
    @Test
    fun theWayOutStandsOnTheFirstScreenWhileItsAccountIsKept() {
        val b = WipedBed(FakeScene.VAULTS, kept = true)
        b.showFirstRun()
        val mark = b.keptMark()
        assertTrue(b.ids().none { it.startsWith(FIRST) }, "the bed: nothing without a notice")

        b.wipe(notice(CopyKey.KIT_WIPED_AFTER_RECOVERY_NOT_HERE, CopyKey.KIT_NOT_HERE_WHY_ANOTHER_KEPT, KeptWayOut.SIGN_OUT_KEPT_ACCOUNT, mark))
        val signOut = b.ids().filter { it.startsWith(FIRST) }
        assertEquals(1, signOut.size, "one press of the way out: ${b.ids()}")
        assertTrue(signOut.single().endsWith(".signOut"), "the kept account's sign-out: $signOut")
        val all = b.ids()
        assertTrue(all.indexOf(signOut.single()) > all.indexOfFirst { it.startsWith(DISMISS_ROW) }, "under the notice, on the screen: $all")

        b.wipe(notice(CopyKey.KIT_WIPED_AFTER_RECOVERY_NOT_HERE, CopyKey.KIT_NOT_HERE_WHY_COPY_DAMAGED, KeptWayOut.REMOVE_THIS_COPY, mark))
        val removal = b.ids().filter { it.startsWith(FIRST) }
        assertEquals(1, removal.size, "one press of the way out: ${b.ids()}")
        assertTrue(removal.single().endsWith(".removeCopy"), "this phone's copy's removal: $removal")

        // What the first screen's own card offers, a notice that names no kept account, and none named: no press of the notice.
        for (n in listOf(
            notice(CopyKey.KIT_WIPED_AFTER_RECOVERY_NOT_HERE, CopyKey.KIT_NOT_HERE_WHY_OPERATOR_HELD, KeptWayOut.REMOVE_HELD_OPERATOR_ACCOUNT, mark),
            notice(CopyKey.KIT_WIPED_AFTER_RECOVERY_NOT_HERE, CopyKey.KIT_NOT_HERE_WHY_ANOTHER_KEPT, KeptWayOut.SIGN_OUT_KEPT_ACCOUNT, null),
            notice(CopyKey.KIT_WIPED_AFTER_RECOVERY_NOT_HERE, CopyKey.KIT_NOT_HERE_WHY_ANOTHER_KEPT, KeptWayOut.SIGN_OUT_KEPT_ACCOUNT, ""),
            notice(CopyKey.KIT_WIPED_AFTER_RECOVERY_NOT_HERE, CopyKey.KIT_NOT_HERE_WHY_IDENTITY_FAULT, null, mark),
        )) {
            b.wipe(n)
            assertTrue(b.ids().none { it.startsWith(FIRST) }, "${n.wayOut}: no press of the notice: ${b.ids()}")
            assertEquals(1, b.ids().count { it.startsWith(DISMISS_ROW) }, "the notice itself stands")
        }

        // Another account kept here in the meantime: no sign-out for it.
        b.wipe(notice(CopyKey.KIT_WIPED_AFTER_RECOVERY_NOT_HERE, CopyKey.KIT_NOT_HERE_WHY_ANOTHER_KEPT, KeptWayOut.SIGN_OUT_KEPT_ACCOUNT, mark))
        val kept = assertNotNull(b.api.snapshot.keptSignedOut)
        b.api.keptInstead = MasterPasswordPrompt(kept.email, kept.instance, kept.keptMark + "-another")
        b.api.publish()
        b.m.onSnapshot(b.api.snapshot)
        assertNotEquals(mark, b.keptMark(), "the bed: another account kept")
        assertTrue(b.ids().none { it.startsWith(FIRST) }, "no sign-out for another kept account: ${b.ids()}")
        assertTrue(b.ids().none { it.endsWith(".signOut") }, "nor any other: ${b.ids()}")
        b.api.keptInstead = null
        b.api.publish()
        b.m.onSnapshot(b.api.snapshot)

        // Another screen: the notice stands, its way out does not.
        b.show(assertNotNull(fake(FakeScene.SIGN_IN_CHOICE).snapshot.entry))
        assertEquals(1, b.ids().count { it.startsWith(DISMISS_ROW) }, "the notice stands above it: ${b.ids()}")
        assertTrue(b.ids().none { it.startsWith(FIRST) || it.endsWith(".signOut") }, "no way out of the notice there: ${b.ids()}")
        b.crashes.none()

        // Nothing kept here: nothing to sign out.
        val none = WipedBed(FakeScene.FIRST_RUN)
        assertNull(none.api.snapshot.keptSignedOut, "the bed: nothing kept")
        none.wipe(notice(CopyKey.KIT_WIPED_AFTER_RECOVERY_NOT_HERE, CopyKey.KIT_NOT_HERE_WHY_ANOTHER_KEPT, KeptWayOut.SIGN_OUT_KEPT_ACCOUNT, mark))
        assertTrue(none.ids().none { it.startsWith(FIRST) }, "nothing to sign out: ${none.ids()}")
        none.crashes.none()
    }

    /** Attack: the same way out drawn twice, under the said line and under the notice. */
    @Test
    fun aWayOutTheSaidLineAlreadyDrawsStandsOnce() {
        val b = WipedBed(FakeScene.VAULTS, kept = true)
        b.showFirstRun()
        val mark = b.keptMark()
        val r = RESULTS.first { KeptStops.wayOut(it) == KeptWayOut.SIGN_OUT_KEPT_ACCOUNT }
        b.wipe(notice(CopyKey.KIT_WIPED_AFTER_RECOVERY_NOT_HERE, CopyKey.KIT_NOT_HERE_WHY_ANOTHER_KEPT, KeptWayOut.SIGN_OUT_KEPT_ACCOUNT, mark))
        b.m.note(b.m.placeOf(b.api.snapshot), r)
        val ids = b.ids()
        assertTrue("frame.said" in ids, "the bed: the answer is said above: $ids")
        val presses = ids.filter { it.endsWith(".signOut") }
        assertEquals(1, presses.size, "the sign-out once: $ids")
        assertTrue(presses.single().startsWith("frame.wayOut."), "the said line's, as the other app keeps it: $presses")

        // The said line gone, the notice's own stands.
        b.m.clearSaid()
        val after = b.ids()
        val own = after.filter { it.endsWith(".signOut") }
        assertEquals(1, own.size, "the sign-out once: $after")
        assertTrue(own.single().startsWith(FIRST), "the notice's: $own")
        b.crashes.none()
    }

    /** Attack: the address in an id, or a row, a press or a line of the notice left behind once it is dismissed. */
    @Test
    fun theAddressIsTextOnlyAndNothingOutlivesTheDismissal() {
        val b = WipedBed(FakeScene.VAULTS, kept = true)
        b.showFirstRun()
        val n = notice(CopyKey.KIT_WIPED_AFTER_RECOVERY_NOT_HERE, CopyKey.KIT_NOT_HERE_WHY_ANOTHER_KEPT, KeptWayOut.SIGN_OUT_KEPT_ACCOUNT, b.keptMark())
        b.wipe(n)
        val l = b.rows()
        val local = ADDRESS.substringBefore('@')
        assertTrue(b.ids(l).none { local in it || ADDRESS in it }, "no id holds the address: ${b.ids(l)}")
        assertEquals(1, b.all(l).count { shownOf(it)?.contains(ADDRESS) == true }, "shown once, as text")
        val kept = dismissOf(b, l)

        b.tap(kept)
        assertNull(b.api.snapshot.kitWiped, "the bed: dismissed")
        val after = b.rows()
        assertTrue(b.ids(after).none { "kitWiped" in it }, "no row of the notice: ${b.ids(after)}")
        assertTrue(b.all(after).none { shownOf(it)?.contains(ADDRESS) == true }, "the address is gone")

        // A notice with the same words later: its own dismiss, never the dismissed one's.
        b.wipe(notice(CopyKey.KIT_WIPED_AFTER_RECOVERY_NOT_HERE, CopyKey.KIT_NOT_HERE_WHY_ANOTHER_KEPT, KeptWayOut.SIGN_OUT_KEPT_ACCOUNT, b.keptMark()))
        val again = dismissOf(b)
        assertNotEquals(kept.id, again.id, "a new dismiss for a new notice")
        b.tap(kept)
        assertEquals(1, b.api.dismissed.size, "the dismissed one's press asks nothing")
        assertNotNull(b.api.snapshot.kitWiped, "the new notice stands")
        b.crashes.none()
    }

    /** Attack: the notice moves the frame's other rows or the first screen's own out of their order. */
    @Test
    fun theOtherRowsKeepTheirOrder() {
        val b = WipedBed(FakeScene.SIGN_IN_CHOICE)
        val own = b.ids()
        b.m.fault(null)
        b.m.say(ModelLine.LOCK_OVERTOOK)
        val before = b.ids()
        b.wipe(notice(CopyKey.KIT_WIPED_AFTER_RECOVERY_NOT_HERE, CopyKey.KIT_NOT_HERE_WHY_IDENTITY_FAULT))
        val all = b.ids()
        assertEquals(before, all.filter { !it.startsWith(FRAME) }, "the other rows as they were: $all")
        assertEquals(own, all.takeLast(own.size), "the screen's own rows last: $all")
        val faultClose = all.indexOfFirst { it.startsWith("frame.wentWrong.dismiss") }
        val notice = all.indexOf(ACCOUNT_ROW)
        assertTrue(faultClose in 0 until notice, "under the fault and its close: $all")
        assertTrue(all.indexOf("frame.said") > all.indexOfFirst { it.startsWith(DISMISS_ROW) }, "above the said line: $all")
        b.crashes.none()

        val f = WipedBed(FakeScene.VAULTS, kept = true)
        f.showFirstRun()
        val firstOwn = f.ids()
        f.wipe(notice(CopyKey.KIT_WIPED_AFTER_RECOVERY_NOT_HERE, CopyKey.KIT_NOT_HERE_WHY_ANOTHER_KEPT, KeptWayOut.SIGN_OUT_KEPT_ACCOUNT, f.keptMark()))
        val withWay = f.ids()
        assertEquals(firstOwn, withWay.filter { !it.startsWith(FRAME) && !it.startsWith(FIRST) }, "the first screen's rows as they were: $withWay")
        f.crashes.none()
    }
}
