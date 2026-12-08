package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.KitApi
import io.silencelen.andvari.core.app.KitDocument
import io.silencelen.andvari.core.app.KitScreen
import io.silencelen.andvari.core.app.KitStep
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.client.CalendarDay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.datetime.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The engine's fake, counting each read of a kit's document and each ask to go on; a snapshot may stand in its place. */
private class PrintRecorder(val inner: FaultyEngine) : AppApi by inner {
    var documents = 0
    val proceeded = ArrayList<KitScreen>()

    /** A snapshot in the engine's place while set; the engine itself does not move for it. */
    var doctored: AppSnapshot? = null

    override val snapshot: AppSnapshot get() = doctored ?: inner.snapshot

    /** What the screens draw from: the snapshot as the case last handed it on ([PrintBed.seen]). */
    val shown = MutableStateFlow(inner.snapshot)

    override val snapshots: StateFlow<AppSnapshot> = shown

    override val kit: KitApi = object : KitApi by inner.kit {
        override fun kitDocument(screen: KitScreen): KitDocument? {
            documents++
            return inner.kit.kitDocument(screen)
        }

        override fun proceedToConfirm(screen: KitScreen) {
            proceeded += screen
            if (doctored == null) inner.kit.proceedToConfirm(screen)
        }
    }
}

/** The iPhone's model and screens over a kit, in the journey or with a vault open. */
private class PrintBed(scene: FakeScene) {
    val crashes = Crashes()
    val faulty = FaultyEngine(fake(scene))
    val api = PrintRecorder(faulty)
    val m = model(api, crashes)
    val screens = IphoneScreens(m, crashes.scope, {})

    fun seen() {
        api.shown.value = api.snapshot
        m.onSnapshot(api.snapshot)
    }

    val kit: KitScreen? get() = (api.snapshot.entry as? EntryScreen.Kit)?.kit ?: api.snapshot.account?.kit

    val prefix: String get() = if (api.snapshot.entry is EntryScreen.Kit) IphoneKitRows.ENTRY else IphoneKitRows.VAULT

    fun all(list: IphoneRowList = screens.rows): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }

    fun ids(list: IphoneRowList = screens.rows): List<String> = all(list).map { it.id }.filter { !it.startsWith("frame.") }

    inline fun <reified T : IphoneRow> row(id: String, list: IphoneRowList = screens.rows): T = assertIs<T>(all(list).single { it.id == id }, id)

    fun print(): IphoneRow.Press = row(prefix + "print")

    /** The document of the kit on show, read past the counting fake. */
    fun document(): KitDocument = assertNotNull(api.inner.kit.kitDocument(assertNotNull(kit, "the bed: a kit")), "the bed: a document")

    /** Sign in with the vault open and make a kit in Settings; [fails]: its commit fails, so it stands on its step NOT_MADE. */
    fun settingsKit(fails: Boolean): PrintBed {
        faulty.fake.script.kitCommitFails = fails
        m.run({ recovery.makeKit(FakeScenes.PASSWORD) })
        seen()
        assertNotNull(api.snapshot.account?.kit, "the bed: a kit with the vault open")
        return this
    }

    /** The journey's kit, as it is, with the engine busy or not. */
    fun busy(on: Boolean) {
        val stood = assertIs<EntryScreen.Kit>(faulty.snapshot.entry, "the bed: the journey's kit")
        val s = faulty.snapshot
        api.doctored = AppSnapshot(AppPhase.ENTRY, EntryScreen.Kit(assertNotNull(stood.flow), stood.kit), null, null, s.instance, s.oldData, on)
        seen()
    }
}

/** Every text a row carries, and its id. */
private fun textsOf(r: IphoneRow): List<String> = when (r) {
    is IphoneRow.Title -> listOf(r.text.shown())
    is IphoneRow.Line -> listOf(r.text.shown())
    is IphoneRow.Moment -> listOf(r.label.shown())
    is IphoneRow.Press -> listOfNotNull(r.label.shown(), r.under?.shown())
    is IphoneRow.Code -> listOf(r.label.shown()) + r.groups
    is IphoneRow.Waiting -> listOf(r.text.shown())
    is IphoneRow.Input -> listOf(r.label.shown())
    is IphoneRow.Picture -> listOfNotNull(r.label?.shown())
    else -> emptyList()
} + r.id

/**
 * The recovery kit's printed page on the iPhone: a quiet line and a press before the reveal's main press, whose tap
 * hands Swift the page made at that call from the hold, as the Android app prints it, and keeps it nowhere.
 */
class IphoneKitPrintTest {
    /** Every bed of a kit: the journey's on each step, and a vault's made and not made. */
    private fun beds(): List<Pair<String, PrintBed>> =
        listOf(FakeScene.KIT_MAKING, FakeScene.KIT_NOT_MADE, FakeScene.KIT_REVEAL, FakeScene.KIT_CONFIRM).map { it.name to PrintBed(it) } +
            listOf(true, false).map { fails -> "vault, ${if (fails) "not made" else "made"}" to PrintBed(FakeScene.VAULTS).settingsKit(fails) }

    /** The page Android prints of [doc] for [kit], in its order, as the case reads it; the picture stands after [above] lines. */
    private fun androidsPage(kit: KitScreen, doc: KitDocument): Pair<List<String>, Int> {
        val server = if (kit.instance.name.isEmpty()) kit.instance.origin else kit.instance.name + " (" + kit.instance.origin + ")"
        val day = CalendarDay.of(doc.madeAtMs, TimeZone.currentSystemDefault()).toString()
        val groups = doc.groups.withIndex().chunked(4).map { row -> row.joinToString("   ") { (i, g) -> "${i + 1}: $g" } }
        val above = listOf(
            IphoneSentences.key(CopyKey.KIT_TITLE).shown(),
            IphoneSentences.key(CopyKey.KIT_KEEP_PRIVATE).shown(),
            kit.email,
            server,
            IphoneSentences.kitMadeOn(day).shown(),
        ) + groups
        val below = listOf(IphoneSentences.line(doc.accountIdLine).shown(), IphoneSentences.key(CopyKey.KIT_HOW_TO_RECOVER).shown())
        return (above + below) to above.size
    }

    /** Attack: the two rows missing, out of place or of the wrong kind; the press on while busy; either drawn on another step or under the cover. */
    @Test
    fun theLineAndThePressStandBeforeTheMainPressOnTheRevealOnly() {
        var seenReveal = 0
        for ((what, b) in beds()) {
            val step = assertNotNull(b.kit, what).step
            val p = b.prefix
            val ids = b.ids()
            if (step == KitStep.REVEAL) {
                seenReveal++
                val at = ids.indexOf(p + "savedNext")
                assertEquals(listOf(p + "recoverGap", p + "printHandsOver", p + "print", p + "savedNext"), ids.subList(at - 3, at + 1), what)
                val line = b.row<IphoneRow.Line>(p + "printHandsOver")
                assertEquals(IphoneLineLook.QUIET, line.look, what)
                assertEquals(IphoneSentences.placeholder(IphonePlaceholder.KIT_PRINT_HANDS_OVER_IPHONE).shown(), line.text.shown(), what)
                val press = b.print()
                assertEquals(IphonePressStyle.SECOND, press.style, what)
                assertEquals(IphoneSentences.placeholder(IphonePlaceholder.KIT_PRINT).shown(), press.label.shown(), what)
                assertTrue(press.printsPage && press.enabled && !press.busy, "$what: a press that prints, on")
                assertFalse(press.givesClip || press.returnsFile || press.asksFile, "$what: no other road")
                assertTrue(press.sends.isEmpty() && press.mayBeEmpty.isEmpty(), "$what: it takes no typed text")
                b.m.wentAway()
                b.m.returnedToForeground()
                assertTrue(b.m.kitCovered.value, "$what: the bed: covered")
            }
            assertTrue(b.ids().none { it.startsWith(p + "print") }, "$what: none of them on $step or under the cover")
            assertTrue(b.all().none { it is IphoneRow.Press && it.printsPage }, "$what: no press that prints")
            b.crashes.none()
        }
        assertEquals(2, seenReveal, "the beds: the journey's reveal and the vault's")

        val v = PrintBed(FakeScene.VAULTS).settingsKit(fails = false)
        v.api.inner.kit.proceedToConfirm(assertNotNull(v.kit))
        v.seen()
        assertEquals(KitStep.CONFIRM, assertNotNull(v.kit).step, "the bed: the vault's confirming")
        assertTrue(v.all().none { it is IphoneRow.Press && it.printsPage || it.id.startsWith(IphoneKitRows.VAULT + "print") }, "the vault's confirming")
        v.crashes.none()

        val b = PrintBed(FakeScene.KIT_REVEAL)
        b.screens.rows
        b.busy(true)
        val off = b.print()
        assertFalse(off.enabled, "busy: off")
        assertNull(off.tap.page(), "busy: no page")
        b.busy(false)
        assertTrue(b.print().enabled, "not busy: on")
        assertNotNull(b.print().tap.page(), "not busy: a page")
        b.crashes.none()
    }

    /** Attack: a group missing or out of order, the account's ID or the picture not the kit's, a line out of Android's order. */
    @Test
    fun thePageIsTheKitOnShowInAndroidsOrder() {
        var seenReveal = 0
        for ((what, b) in beds()) {
            val kit = assertNotNull(b.kit, what)
            if (kit.step != KitStep.REVEAL) continue
            seenReveal++
            val doc = b.document()
            val page = assertNotNull(b.print().tap.page(), "$what: a page")
            val (lines, above) = androidsPage(kit, doc)
            assertEquals(IphoneSentences.key(CopyKey.KIT_TITLE).shown(), page.title, "$what: the job's name")
            assertEquals(lines, page.lines, "$what: every line in Android's order")
            assertEquals(above, page.linesAbove, "$what: the picture after the groups")
            assertEquals(11, doc.groups.size, "$what: the bed: eleven groups")
            assertTrue(doc.groups.all { g -> page.lines.count { it.contains(g) } == 1 }, "$what: every group once")
            assertTrue(page.lines.any { it.contains(doc.accountId) }, "$what: the account's ID")
            val picture = assertNotNull(page.picture, "$what: the picture")
            assertTrue(doc.qrPayload.encodeToByteArray().contentEquals(picture), "$what: the document's content")
            assertTrue(picture.contentEquals(b.row<IphoneRow.Picture>(b.prefix + "picture").read()), "$what: as the picture row reads it")
            b.crashes.none()
        }
        assertEquals(2, seenReveal, "the beds: the journey's reveal and the vault's")
    }

    /** Attack: a tap kept from the reveal answers a page once the reveal was left, or answers the kit that came after it. */
    @Test
    fun aKeptTapAnswersNothingOnceTheRevealIsLeft() {
        for (road in listOf("saved", "a lock", "another account", "a newer kit", "away", "the engine untold")) {
            val b = PrintBed(FakeScene.KIT_REVEAL)
            val kit = assertNotNull(b.kit)
            val kept = b.print().tap
            assertNotNull(kept.page(), "$road: the bed: a page before")
            when (road) {
                "saved" -> {
                    b.row<IphoneRow.Press>(IphoneKitRows.ENTRY + "savedNext").tap.press(emptyMap())
                    b.seen()
                }
                "a lock" -> {
                    b.m.act { lock() }
                    b.seen()
                }
                "another account" -> {
                    val stood = assertIs<EntryScreen.Kit>(b.api.snapshot.entry)
                    val other = KitScreen(kit.reason, kit.step, "another@example.org", kit.instance, kit.groupsToType, kit.failedTries)
                    val s = b.api.snapshot
                    b.api.doctored = AppSnapshot(AppPhase.ENTRY, EntryScreen.Kit(assertNotNull(stood.flow), other), null, null, s.instance, s.oldData, false)
                    b.seen()
                }
                "a newer kit" -> {
                    b.faulty.kit.proceedToConfirm(kit)
                    b.seen()
                    // Three wrong entries void the kit; the master password makes a newer one on its reveal.
                    for (n in 1..3) {
                        val c = assertNotNull(b.kit)
                        if (c.step != KitStep.CONFIRM) break
                        b.m.run({ this.kit.confirmKit(c, c.groupsToType.map { "Pz" + n + "q" + it }) })
                        b.seen()
                    }
                    b.m.run({ this.kit.retryKit(assertNotNull(b.kit), FakeScenes.PASSWORD) })
                    b.seen()
                    val now = assertNotNull(b.kit)
                    assertTrue(now !== kit && now.step == KitStep.REVEAL, "the bed: a newer kit on its reveal")
                }
                "away" -> b.m.wentAway()
                else -> b.faulty.kit.proceedToConfirm(kit)
            }
            assertNull(kept.page(), "$road: the kept tap")
            assertNull(kept.page(), "$road: the kept tap again")
            b.crashes.none()
        }
    }

    /** Attack: a group or the account's ID in an id, a label or a said line; the wrong call answers or runs the engine. */
    @Test
    fun nothingOfTheKitLeavesByThisRoadAndTheWrongCallsDoNothing() {
        val b = PrintBed(FakeScene.KIT_REVEAL)
        val doc = b.document()
        val secrets = doc.groups + doc.accountId + doc.qrPayload
        val press = b.print()
        val line = b.row<IphoneRow.Line>(IphoneKitRows.ENTRY + "printHandsOver")
        assertTrue(listOf(press, line).none { r -> textsOf(r).any { t -> secrets.any { t.contains(it) } } }, "the two rows hold nothing of the kit")
        val page = assertNotNull(press.tap.page())
        assertTrue(secrets.none { page.toString().contains(it) }, "the printed page object spells nothing")
        assertTrue(b.all().none { r -> secrets.any { r.id.contains(it) } }, "in no id")
        assertNull(b.m.saidOn(b.api.snapshot), "no said line")
        assertNull(b.m.wentWrong.value, "no fault said")

        val documents = b.api.documents
        val result = runCatching { press.tap.press(emptyMap()) }
        assertTrue(result.isSuccess, "press on the print tap throws nothing")
        assertTrue(b.api.proceeded.isEmpty(), "press on the print tap asks nothing of the engine")
        assertFalse(b.screens.form.running(IphoneKitRows.ENTRY + "print"), "no run started")
        assertNull(press.tap.file(emptyMap()), "no file")
        assertNull(press.tap.clip(), "no clip")
        assertEquals(documents, b.api.documents, "the engine's document is not read again")
        assertNull(b.row<IphoneRow.Press>(IphoneKitRows.ENTRY + "savedNext").tap.page(), "the main press prints nothing")
        assertTrue(b.api.proceeded.isEmpty(), "page on the main press asks nothing")
        val g = RowsBed()
        val others = g.pages().flatMap { l -> g.all(l).filterIsInstance<IphoneRow.Press>() }
        assertTrue(others.isNotEmpty(), "the bed: the gallery's presses")
        for (o in others) {
            assertFalse(o.printsPage, "${o.id}: prints nothing")
            assertNull(o.tap.page(), "${o.id}: no page")
        }
        b.crashes.none()
        g.crashes.none()
    }

    /** Attack: the page is kept in the form or the model, so a second call answers the first, or its picture outlives the reveal. */
    @Test
    fun eachCallMakesANewPageAndNoneOutlivesTheReveal() {
        val b = PrintBed(FakeScene.KIT_REVEAL)
        val tap = b.print().tap
        val first = assertNotNull(tap.page())
        val second = assertNotNull(tap.page())
        assertNotSame(first, second, "a second call makes a new one")
        assertEquals(first.lines, second.lines, "of the same kit")
        val picture = assertNotNull(first.picture)
        assertTrue(picture.any { it != 0.toByte() }, "the bed: not zeros")
        b.m.act { lock() }
        b.seen()
        b.screens.rows
        assertNull(tap.page(), "after the reveal: none")
        assertTrue(picture.all { it == 0.toByte() }, "the picture handed out is zeros once the hold let go")
        b.crashes.none()
    }

    /** Attack: a fault while the page is made reaches the caller, or a page is made of a hold that refuses. */
    @Test
    fun aFaultWhileThePageIsMadeIsContained() {
        val g = RowsBed()
        val f = g.form
        val l = f.list("print:throw", false, false, false) {
            listOf(f.pagePress("pg", IphoneText.Plain("pg"), null, IphonePressStyle.SECOND, true) { throw IllegalStateException("a fault") })
        }
        val made = runCatching { g.row<IphoneRow.Press>(l, "pg").tap.page() }
        assertTrue(made.isSuccess, "nothing thrown to the caller")
        assertNull(made.getOrNull(), "no page")
        g.crashes.none()

        val b = PrintBed(FakeScene.KIT_REVEAL)
        val tap = b.print().tap
        b.faulty.failing = -1
        val refused = runCatching { tap.page() }
        assertTrue(refused.isSuccess, "a snapshot that cannot be read throws nothing")
        assertNull(refused.getOrNull(), "the hold refuses: no page")
        b.faulty.heal()
        b.crashes.none()
    }

    /**
     * Attack: after the press that prints met the press that opens an address, a mark stands in the other's place (a
     * press that prints opens an address, an address press prints, a press that asks a file or a plain press does either),
     * or one press's tap answers the other's call.
     */
    @Test
    fun eachPressTakesOnlyItsOwnRoadBesideTheOthers() {
        val g = RowsBed()
        val f = g.form
        var pages = 0
        var addresses = 0
        var runs = 0
        val l = f.list("print:beside", false, false, false) {
            listOf(
                f.pagePress("pg", IphoneText.Plain("pg"), null, IphonePressStyle.SECOND, true) {
                    pages++
                    IphonePrintPage("t", listOf("a line"), null, 1)
                },
                f.addressPress("ad", IphoneText.Plain("ad"), null, IphonePressStyle.SECOND, true) {
                    addresses++
                    "https://example.org/login"
                },
                f.fileAskPress("ask", IphoneText.Plain("ask"), null, IphonePressStyle.SECOND, true, { 1024L }) { _, run ->
                    runs++
                    run.done()
                },
                f.press("plain", IphoneText.Plain("plain"), null, IphonePressStyle.SECOND, true, false, emptyList()) { _, run ->
                    runs++
                    run.done()
                },
            )
        }
        fun marks(id: String): List<Boolean> {
            val p = g.row<IphoneRow.Press>(l, id)
            return listOf(p.printsPage, p.opensAddress, p.asksFile, p.returnsFile, p.givesClip)
        }
        assertEquals(listOf(true, false, false, false, false), marks("pg"), "the press that prints: printsPage only")
        assertEquals(listOf(false, true, false, false, false), marks("ad"), "the press that opens an address: opensAddress only")
        assertEquals(listOf(false, false, true, false, false), marks("ask"), "the press that asks a file: asksFile only")
        assertEquals(listOf(false, false, false, false, false), marks("plain"), "the plain press: no mark")

        for (id in listOf("ad", "ask", "plain")) {
            assertNull(g.row<IphoneRow.Press>(l, id).tap.page(), "$id: no page")
        }
        assertEquals(0, pages, "no other tap reached the page's maker")
        for (id in listOf("pg", "ask", "plain")) {
            assertNull(g.row<IphoneRow.Press>(l, id).tap.address(), "$id: no address")
        }
        assertEquals(0, addresses, "no other tap reached the address's maker")

        val page = assertNotNull(g.row<IphoneRow.Press>(l, "pg").tap.page(), "the press that prints: a page")
        assertEquals(listOf("a line"), page.lines, "its own page")
        assertEquals(1, pages, "its maker once")
        assertEquals("https://example.org/login", g.row<IphoneRow.Press>(l, "ad").tap.address(), "the press that opens an address: its address")
        assertEquals(1, addresses, "its maker once")
        assertEquals(0, runs, "neither call ran a press")
        g.crashes.none()
    }
}
