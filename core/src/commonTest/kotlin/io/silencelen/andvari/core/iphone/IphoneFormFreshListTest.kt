package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.EntryApi
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.crypto.KeysGoneException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The engine's fake, recording each call the two entry screens make. */
private class EntryCalls(val fake: FakeAppApi) : AppApi by fake {
    val calls = ArrayList<String>()

    override val entry: EntryApi = object : EntryApi by fake.entry {
        override fun back(): Boolean = run { calls += "back"; fake.entry.back() }
        override fun openLinkDevice(screen: EntryScreen.SignInChoice) = run { calls += "openLinkDevice"; fake.entry.openLinkDevice(screen) }
        override fun openPasswordSignIn(screen: EntryScreen.SignInChoice) = run { calls += "openPasswordSignIn"; fake.entry.openPasswordSignIn(screen) }
        override fun openForgot(screen: EntryScreen.SignInChoice) = run { calls += "openForgot"; fake.entry.openForgot(screen) }
        override fun openKitEntry(screen: EntryScreen.Forgot) = run { calls += "openKitEntry"; fake.entry.openKitEntry(screen) }
        override fun openAskOperator(screen: EntryScreen.Forgot) = run { calls += "openAskOperator"; fake.entry.openAskOperator(screen) }
    }
}

/**
 * A tap, a file request and a scan read act only while the list the form would build now still draws them enabled at
 * the same place, exactly once, and then through the row of that fresh list; a tap kept from a list read before the
 * state changed does nothing, and tells the view once that the list changed.
 */
class IphoneFormFreshListTest {
    private fun t(s: String) = IphoneText.Plain(s)

    /** A plain input for each of [ids]: a press gets only the texts of inputs its list draws. */
    private fun plainInputs(f: IphoneForm, vararg ids: String): List<IphoneRow> =
        ids.map { f.input(it, t(it), IphoneInputKind.PLAIN, false, false, false, false, null) }

    private fun all(l: IphoneRowList) = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(l.rows) { out += it } }

    private fun tapOf(l: IphoneRowList, id: String): IphoneTap = when (val r = all(l).single { it.id == id }) {
        is IphoneRow.Press -> r.tap
        is IphoneRow.Back -> r.tap
        is IphoneRow.Pick -> r.tap
        else -> error("$id is no tap")
    }

    private fun scanOf(l: IphoneRowList, id: String): IphoneScanRead = assertIs<IphoneRow.Scan>(all(l).single { it.id == id }).read

    // ---- a press drawn enabled, then disabled by the state, the list not read again ----

    @Test
    fun aKeptPressThatTheStateNowDrawsDisabledCallsNothing() {
        val b = RowsBed()
        val f = b.form
        var enabled = true
        var pressed = 0
        val l = f.list("fresh:disabled", false, false, false) {
            listOf(f.press("p", t("p"), null, IphonePressStyle.MAIN, enabled, false, emptyList()) { _, r -> pressed++; r.done() })
        }
        val kept = tapOf(l, "p")
        enabled = false
        kept.press(emptyMap())
        assertEquals(0, pressed, "drawn disabled by a build now: not called")
        b.crashes.none()
    }

    @Test
    fun aKeptPressOfAnEntryScreenWhileTheEngineIsBusyCallsNothingBeforeTheListIsReadAgain() {
        val ids = listOf(
            false to "signInChoice.link", false to "signInChoice.password", false to "signInChoice.forgot", false to "signInChoice.back",
            true to "forgot.kit", true to "forgot.operator", true to "forgot.back",
        )
        for ((forgot, id) in ids) {
            val crashes = Crashes()
            val api = EntryCalls(fake(FakeScene.FIRST_RUN))
            val m = model(api, crashes)
            val screens = IphoneScreens(m, crashes.scope, {})
            screens.actions.openSignIn(assertIs<EntryScreen.FirstRun>(api.fake.snapshot.entry))
            m.onSnapshot(api.fake.snapshot)
            if (forgot) {
                screens.actions.openForgot(assertIs(api.fake.snapshot.entry))
                m.onSnapshot(api.fake.snapshot)
                assertIs<EntryScreen.Forgot>(api.fake.snapshot.entry)
            } else {
                assertIs<EntryScreen.SignInChoice>(api.fake.snapshot.entry)
            }
            api.calls.clear()
            val kept = tapOf(screens.rows, id)
            api.fake.script.holdNext()
            crashes.scope.launch { api.fake.openAppLink("andvari://held") }
            assertTrue(api.fake.snapshot.busy, "$id: the engine is busy")
            kept.press(emptyMap())
            assertEquals(emptyList(), api.calls, "$id: nothing called while busy, the list not read again")
            crashes.none()
        }
    }

    // ---- the same for a pick, a way back, a file request and a scan read ----

    @Test
    fun aKeptPickBackFileOrScanThatTheStateNowDrawsDisabledCallsNothing() {
        val b = RowsBed()
        val f = b.form
        var enabled = true
        var backs = 0
        var files = 0
        var scans = 0
        val l = f.list("fresh:others", false, false, false) {
            listOf(
                f.pick("x", "g", t("x"), null, enabled),
                f.back("back", t("back"), enabled) { backs++ },
                f.filePress("file", t("file"), IphonePressStyle.SECOND, enabled, emptyList()) { _ -> files++; IphoneFile(byteArrayOf(1), "f") },
                f.scan("scan", t("scan"), enabled) { _ -> scans++ },
            )
        }
        val pick = tapOf(l, "x")
        val back = tapOf(l, "back")
        val file = tapOf(l, "file")
        val scan = scanOf(l, "scan")
        enabled = false
        pick.press(emptyMap())
        back.press(emptyMap())
        assertNull(file.file(emptyMap()), "no file")
        scan.read("code")
        assertNull(f.chosen("g"), "the pick chose nothing")
        assertEquals(0, backs, "the way back was not called")
        assertEquals(0, files, "no file was made")
        assertEquals(0, scans, "the code was handed to nobody")
        b.crashes.none()
    }

    // ---- the fresh build no longer holds the row ----

    @Test
    fun aKeptTapWhoseRowTheFreshBuildNoLongerHoldsCallsNothing() {
        val b = RowsBed()
        val f = b.form
        var drawn = true
        var pressed = 0
        var files = 0
        var backs = 0
        var scans = 0
        val l = f.list("fresh:gone", false, false, false) {
            if (!drawn) {
                emptyList()
            } else {
                listOf(
                    f.press("p", t("p"), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, r -> pressed++; r.done() },
                    f.pick("x", "g", t("x"), null, true),
                    f.back("back", t("back"), true) { backs++ },
                    f.filePress("file", t("file"), IphonePressStyle.SECOND, true, emptyList()) { _ -> files++; IphoneFile(byteArrayOf(1), "f") },
                    f.scan("scan", t("scan"), true) { _ -> scans++ },
                )
            }
        }
        val p = tapOf(l, "p")
        val pick = tapOf(l, "x")
        val back = tapOf(l, "back")
        val file = tapOf(l, "file")
        val scan = scanOf(l, "scan")
        drawn = false
        p.press(emptyMap())
        pick.press(emptyMap())
        back.press(emptyMap())
        assertNull(file.file(emptyMap()), "no file")
        scan.read("code")
        assertEquals(0, pressed, "the press was not called")
        assertNull(f.chosen("g"), "the pick chose nothing")
        assertEquals(0, backs, "the way back was not called")
        assertEquals(0, files, "no file was made")
        assertEquals(0, scans, "the code was handed to nobody")
        b.crashes.none()
    }

    // ---- the fresh build offers the press at another place, or twice at one place ----

    @Test
    fun aKeptPressThatTheFreshBuildDrawsElsewhereOrTwiceCallsNothing() {
        val b = RowsBed()
        val f = b.form
        var shape = 0
        var pressed = 0
        fun p() = f.press("p", t("p"), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, r -> pressed++; r.done() }
        fun s() = f.scan("scan", t("scan"), true) { _ -> pressed++ }
        val l = f.list("fresh:moved", false, false, false) {
            when (shape) {
                0 -> listOf(p(), s())
                1 -> listOf(IphoneRow.Notice("n", t("n"), IphoneTone.PLAIN, false, p(), null), IphoneRow.Ask("a", t("a"), listOf(s()), p(), p(), true))
                else -> listOf(p(), p(), s(), s())
            }
        }
        val kept = tapOf(l, "p")
        val scan = scanOf(l, "scan")
        for (n in listOf(1, 2)) {
            shape = n
            kept.press(emptyMap())
            scan.read("code")
            assertEquals(0, pressed, "shape $n: nothing called")
        }
        shape = 0
        kept.press(emptyMap())
        assertEquals(1, pressed, "drawn at its own place once again: called")
        b.crashes.none()
    }

    // ---- the fresh build unchanged: the press acts once, through the fresh row ----

    @Test
    fun anUnchangedBuildActsOnceThroughTheFreshRowWithItsSendsAndIsBuiltOnceForTheTap() {
        val b = RowsBed()
        val f = b.form
        var builds = 0
        var sends = listOf("a")
        val got = ArrayList<Pair<Int, Map<String, String>>>()
        val l = f.list("fresh:same", false, false, false) {
            val n = ++builds
            plainInputs(f, "a", "b") +
                f.press("p", t("p"), null, IphonePressStyle.MAIN, true, false, sends) { given, r -> got += n to given; r.done() }
        }
        assertEquals(1, builds, "built once by the read")
        val kept = tapOf(l, "p")
        sends = listOf("b")
        kept.press(mapOf("a" to "1", "b" to "2"))
        assertEquals(2, builds, "built once more for the tap, and only once")
        assertEquals(listOf(2 to mapOf("b" to "2")), got, "once, through the fresh row's action, with the fresh row's sends")
        b.crashes.none()
    }

    @Test
    fun anUnchangedEntryScreenPressActsOnceWithTheScreenOnShow() {
        val crashes = Crashes()
        val api = EntryCalls(fake(FakeScene.FIRST_RUN))
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})
        screens.actions.openSignIn(assertIs<EntryScreen.FirstRun>(api.fake.snapshot.entry))
        m.onSnapshot(api.fake.snapshot)
        api.calls.clear()
        val kept = tapOf(screens.rows, "signInChoice.password")
        kept.press(emptyMap())
        kept.press(emptyMap())
        assertEquals(listOf("openPasswordSignIn"), api.calls, "called once")
        crashes.none()
    }

    // ---- what the view is told ----

    @Test
    fun aTapThatTheListMovedOnFromTellsOneChangeAndATapThatActsTellsAsBefore() {
        val b = RowsBed()
        val f = b.form
        var enabled = true
        var pressed = 0
        val l = f.list("fresh:told", false, false, false) {
            listOf(
                f.press("p", t("p"), null, IphonePressStyle.MAIN, enabled, false, emptyList()) { _, r -> pressed++; r.done() },
                f.scan("scan", t("scan"), enabled) { _ -> pressed++ },
            )
        }
        val kept = tapOf(l, "p")
        val scan = scanOf(l, "scan")
        b.calls = 0
        kept.press(emptyMap())
        assertEquals(1, pressed)
        assertEquals(2, b.calls, "a press that acts: its start and its end")
        enabled = false
        b.calls = 0
        kept.press(emptyMap())
        assertEquals(1, pressed, "not called")
        assertEquals(1, b.calls, "the change is told once")
        b.calls = 0
        scan.read("code")
        assertEquals(1, pressed, "not handed")
        assertEquals(1, b.calls, "the change is told once for a scan too")
        b.crashes.none()
    }

    // ---- the build throws when the tap arrives ----

    @Test
    fun aBuildThatThrowsAtTheTapCallsNothingAndIsSaidAsAFault() {
        val b = RowsBed()
        val f = b.form
        var throwing = false
        var pressed = 0
        val l = f.list("fresh:throws", false, false, false) {
            if (throwing) throw IllegalStateException("the build failed")
            listOf(
                f.press("p", t("p"), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, r -> pressed++; r.done() },
                f.filePress("file", t("file"), IphonePressStyle.SECOND, true, emptyList()) { _ -> pressed++; IphoneFile(byteArrayOf(1), "f") },
                f.scan("scan", t("scan"), true) { _ -> pressed++ },
            )
        }
        val kept = tapOf(l, "p")
        val file = tapOf(l, "file")
        val scan = scanOf(l, "scan")
        assertNull(b.m.wentWrong.value)
        throwing = true
        kept.press(emptyMap())
        assertNotNull(b.m.wentWrong.value, "said above the screen as a fault")
        assertNull(file.file(emptyMap()), "no file")
        scan.read("code")
        assertEquals(0, pressed, "nothing called")
        assertTrue(!f.running("p"), "no run was started")
        b.crashes.none()
    }

    @Test
    fun aCancellationFromTheBuildAtATapLeavesTheLockIsSaidAsTheLockAndTheFormStaysUsable() {
        val b = RowsBed()
        val f = b.form
        var throwing: Throwable? = null
        var pressed = 0
        val l = f.list("fresh:cancel", false, false, false) {
            throwing?.let { throw it }
            listOf(f.press("p", t("p"), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, r -> pressed++; r.done() })
        }
        val kept = tapOf(l, "p")
        throwing = CancellationException("cancelled")
        assertIs<CancellationException>(runCatching { kept.press(emptyMap()) }.exceptionOrNull(), "thrown on")
        assertEquals(0, pressed)
        assertFalse(f.running("p"))
        assertNull(b.m.wentWrong.value, "a cancellation is no fault")

        val plain = RowsBed()
        plain.api.fault = { KeysGoneException() }
        plain.api.failing = 1
        plain.screens.actions.back()
        val expected = assertNotNull(ownSaid(plain.api, plain.m))
        throwing = KeysGoneException()
        kept.press(emptyMap())
        assertEquals(expected, ownSaid(b.api, b.m), "said as the lock")
        assertNull(b.m.wentWrong.value, "the lock is no fault")
        assertEquals(0, pressed)

        throwing = null
        kept.press(emptyMap())
        assertEquals(1, pressed, "the form is usable afterwards")
        plain.crashes.none()
        b.crashes.none()
    }

    // ---- picks, ways back and file requests at another place, twice, or in another group ----

    @Test
    fun aKeptPickBackOrFileThatTheFreshBuildDrawsElsewhereTwiceOrInAnotherGroupDoesNothing() {
        val b = RowsBed()
        val f = b.form
        var shape = 0
        var backs = 0
        var files = 0
        fun pick(g: String = "g") = f.pick("x", g, t("x"), null, true)
        fun back() = f.back("back", t("back"), true) { backs++ }
        fun file() = f.filePress("file", t("file"), IphonePressStyle.SECOND, true, emptyList()) { _ -> files++; IphoneFile(byteArrayOf(1), "f") }
        val l = f.list("fresh:elsewhere", false, false, false) {
            when (shape) {
                0 -> listOf(pick(), back(), file())
                1 -> listOf(IphoneRow.Ask("a", t("a"), listOf(pick(), back(), file()), yes(f), no(f), true))
                2 -> listOf(pick(), pick(), back(), back(), file(), file())
                3 -> listOf(IphoneRow.Notice("n", t("n"), IphoneTone.PLAIN, false, file(), null), pick("g2"))
                else -> listOf(IphoneRow.Notice("n", t("n"), IphoneTone.PLAIN, false, null, file()), pick("g2"))
            }
        }
        val pk = tapOf(l, "x")
        val bk = tapOf(l, "back")
        val fl = tapOf(l, "file")
        for (n in 1..4) {
            shape = n
            pk.press(emptyMap())
            bk.press(emptyMap())
            assertNull(fl.file(emptyMap()), "shape $n: no file")
            assertNull(f.chosen("g"), "shape $n: nothing chosen in g")
            assertNull(f.chosen("g2"), "shape $n: nothing chosen in g2")
            assertEquals(0, backs, "shape $n: no back")
            assertEquals(0, files, "shape $n: no file made")
        }
        shape = 0
        pk.press(emptyMap())
        assertEquals("x", f.chosen("g"), "at its place again: chosen")
        b.crashes.none()
    }

    // ---- file, scan and way back act through the fresh row, one build for each ----

    @Test
    fun aFileScanOrBackActsThroughTheFreshRowWithOneBuildForEachAndNoBuildForATapNotOffered() {
        val b = RowsBed()
        val f = b.form
        var builds = 0
        var sends = listOf("a")
        val got = ArrayList<String>()
        val l = f.list("fresh:through", false, false, false) {
            val n = ++builds
            plainInputs(f, "a", "b") + listOf(
                f.filePress("file", t("file"), IphonePressStyle.SECOND, true, sends) { given -> got += "file$n:$given"; IphoneFile(byteArrayOf(n.toByte()), "f$n") },
                f.scan("scan", t("scan"), true) { code -> got += "scan$n:$code" },
                f.back("back", t("back"), true) { got += "back$n" },
                f.press("off", t("off"), null, IphonePressStyle.MAIN, false, false, emptyList()) { _, r -> got += "off$n"; r.done() },
                f.scan("offscan", t("offscan"), false) { _ -> got += "offscan$n" },
            )
        }
        val file = tapOf(l, "file")
        val scan = scanOf(l, "scan")
        val back = tapOf(l, "back")
        val off = tapOf(l, "off")
        val offScan = scanOf(l, "offscan")
        sends = listOf("b")
        val made = assertNotNull(file.file(mapOf("a" to "1", "b" to "2")))
        assertEquals("f2", made.name, "the fresh maker")
        assertEquals(2, builds)
        scan.read("c")
        assertEquals(3, builds)
        back.press(emptyMap())
        assertEquals(4, builds)
        assertEquals(listOf("file2:{b=2}", "scan3:c", "back4"), got)
        off.press(emptyMap())
        offScan.read("c")
        assertEquals(4, builds, "no build for a tap the read refused")
        val never = f.press("never", t("never"), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, r -> got += "never"; r.done() }
        never.tap.press(emptyMap())
        assertEquals(4, builds, "no build for a tap never read")
        assertEquals(3, got.size)
        b.crashes.none()
    }

    // ---- a dropped form, a screen moved on ----

    @Test
    fun aTapOfADroppedFormRunsNoBuildOfTheOldList() {
        val b = RowsBed()
        val f = b.form
        var builds = 0
        var pressed = 0
        val l = f.list("fresh:dropA", false, false, false) {
            builds++
            listOf(f.press("p", t("p"), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, r -> pressed++; r.done() })
        }
        val kept = tapOf(l, "p")
        f.list("fresh:dropB", false, false, false) { listOf(f.press("p", t("p"), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, r -> pressed += 10; r.done() }) }
        kept.press(emptyMap())
        assertEquals(1, builds, "the old build is not run")
        assertEquals(0, pressed)
        b.crashes.none()
    }

    @Test
    fun aKeptSignInChoiceTapAfterTheScreenMovedOnCallsNothing() {
        for (id in listOf("signInChoice.link", "signInChoice.password", "signInChoice.forgot", "signInChoice.back")) {
            val crashes = Crashes()
            val api = EntryCalls(fake(FakeScene.FIRST_RUN))
            val m = model(api, crashes)
            val screens = IphoneScreens(m, crashes.scope, {})
            screens.actions.openSignIn(assertIs<EntryScreen.FirstRun>(api.fake.snapshot.entry))
            m.onSnapshot(api.fake.snapshot)
            val kept = tapOf(screens.rows, id)
            screens.actions.openForgot(assertIs(api.fake.snapshot.entry))
            m.onSnapshot(api.fake.snapshot)
            assertIs<EntryScreen.Forgot>(api.fake.snapshot.entry)
            api.calls.clear()
            kept.press(emptyMap())
            assertEquals(emptyList(), api.calls, "$id: nothing called after the screen moved on")
            crashes.none()
        }
    }

    private fun yes(f: IphoneForm) = f.press("y", t("y"), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, r -> r.done() }

    private fun no(f: IphoneForm) = f.press("n", t("n"), null, IphonePressStyle.MAIN, true, false, emptyList()) { _, r -> r.done() }
}
