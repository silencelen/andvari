package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.InstanceLabel
import io.silencelen.andvari.core.app.KitApi
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.KitDocument
import io.silencelen.andvari.core.app.KitReason
import io.silencelen.andvari.core.app.KitScreen
import io.silencelen.andvari.core.app.KitStep
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CompletableDeferred
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The engine's fake, counting each read of a kit's document and keeping each retry; a retry may be held open, answered in the fake's place, or fail. */
private class KitRecorder(val inner: FaultyEngine) : AppApi by inner {
    var documents = 0
    val retried = ArrayList<Pair<KitScreen, String>>()
    var hold: CompletableDeferred<Unit>? = null
    var reply: KitConfirmResult? = null
    var fault = false

    /** Each kit the model asked to go on to the confirming, in order. */
    val proceeded = ArrayList<KitScreen>()

    /** A snapshot in the engine's place while set; the engine itself does not move for it. */
    var doctored: AppSnapshot? = null

    /** A document given for any kit while set, in the engine's place. */
    var document: KitDocument? = null

    override val snapshot: AppSnapshot get() = doctored ?: inner.snapshot

    override val kit: KitApi = object : KitApi by inner.kit {
        override fun kitDocument(screen: KitScreen): KitDocument? {
            documents++
            document?.let { return it }
            return inner.kit.kitDocument(screen)
        }

        override fun proceedToConfirm(screen: KitScreen) {
            proceeded += screen
            if (doctored == null) inner.kit.proceedToConfirm(screen)
        }

        override suspend fun retryKit(screen: KitScreen, password: String): KitConfirmResult {
            retried += screen to password
            hold?.await()
            if (fault) throw IllegalStateException("the engine call failed")
            return reply ?: inner.kit.retryKit(screen, password)
        }
    }
}

/** The iPhone's model and screens over a kit, in the journey or with a vault open; the clock in the case's hand. */
private class PageBed(scene: FakeScene) {
    val crashes = Crashes()
    val clock = HandClock()
    val faulty = FaultyEngine(fake(scene))
    val api = KitRecorder(faulty)
    val m = model(api, crashes, clock.read)
    val screens = IphoneScreens(m, crashes.scope, {})

    fun seen() = m.onSnapshot(api.snapshot)

    val kit: KitScreen? get() = (api.snapshot.entry as? EntryScreen.Kit)?.kit ?: api.snapshot.account?.kit

    fun all(list: IphoneRowList = screens.rows): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }

    fun ids(list: IphoneRowList = screens.rows): List<String> = all(list).map { it.id }.filter { !it.startsWith("frame.") }

    inline fun <reified T : IphoneRow> row(id: String, list: IphoneRowList = screens.rows): T = assertIs<T>(all(list).single { it.id == id }, id)

    /** Sign in with the vault open and make a kit in Settings; [fails]: its commit fails, so it stands on its step NOT_MADE. */
    fun settingsKit(fails: Boolean) {
        faulty.fake.script.kitCommitFails = fails
        m.run({ recovery.makeKit(FakeScenes.PASSWORD) })
        seen()
        assertNotNull(api.snapshot.account?.kit, "the bed: a kit with the vault open")
    }

    /** The journey's kit stands in the engine's place on [step], with [email] and [instance], and [doc] is its document. */
    fun doctor(step: KitStep, email: String, instance: InstanceLabel, doc: KitDocument): KitScreen {
        val stood = assertIs<EntryScreen.Kit>(api.snapshot.entry, "the bed: the journey's kit")
        val k = KitScreen(KitReason.NEVER_SAVED, step, email, instance, emptyList(), 0)
        val s = api.snapshot
        api.doctored = AppSnapshot(AppPhase.ENTRY, EntryScreen.Kit(assertNotNull(stood.flow), k), null, null, s.instance, s.oldData, false)
        api.document = doc
        seen()
        return k
    }

    /** The kit's page drawn from the snapshot in the engine's place, under the screens' key. */
    fun doctoredList(): IphoneRowList {
        val key = screens.rows.screenKey
        return IphoneKitRows.entry(screens.form, m, key, { api.snapshot }, screens.actions)
    }

    /** The hold's groups as text, read for a case's own comparison. */
    fun held(): List<String> = List(m.kitHold.groupCount.coerceAtMost(64)) { m.kitHold.group(it)?.concatToString().orEmpty() }
}

/** Every text a row carries, and its id. */
private fun textsOf(r: IphoneRow): List<String> = when (r) {
    is IphoneRow.Title -> listOf(r.text.shown())
    is IphoneRow.Line -> listOf(r.text.shown())
    is IphoneRow.Moment -> listOf(r.label.shown())
    is IphoneRow.Press -> listOf(r.label.shown())
    is IphoneRow.Code -> listOf(r.label.shown()) + r.groups
    is IphoneRow.Waiting -> listOf(r.text.shown())
    is IphoneRow.Input -> listOf(r.label.shown())
    else -> emptyList()
} + r.id

/** A document with a run-time [mark] in each of its fields: the groups, the QR's content and the account's ID. */
private fun marked(mark: String, instance: InstanceLabel): KitDocument =
    KitDocument("one@example.org", instance, 1_700_000_000_000L, List(11) { "G" + mark + it }, "Q" + mark + "q", "A" + mark + "a")

/** The recovery kit's page on the iPhone in its first form: what stands above every step, making and not made. */
class IphoneKitPageTest {
    private val typed = "  a typed master password  "
    private val entryScenes = listOf(FakeScene.KIT_MAKING, FakeScene.KIT_NOT_MADE, FakeScene.KIT_REVEAL, FakeScene.KIT_CONFIRM)

    private fun prefixOf(b: PageBed) = if (b.api.snapshot.entry is EntryScreen.Kit) IphoneKitRows.ENTRY else IphoneKitRows.VAULT

    /** Every bed of a kit: the journey's on each step, and a vault's on its steps NOT_MADE and REVEAL. */
    private fun beds(): List<Pair<String, PageBed>> = entryScenes.map { it.name to PageBed(it) } +
        listOf(true, false).map { fails -> "vault, ${if (fails) "not made" else "made"}" to PageBed(FakeScene.VAULTS).also { it.settingsKit(fails) } }

    /** Attack: a kit still falls to the not-drawn line, the vault's list or a device link stands over it, an id of another page or twice. */
    @Test
    fun aKitInTheJourneyAndWithAVaultOpenDrawsItsOwnRows() {
        for ((what, b) in beds()) {
            val ids = b.ids()
            val prefix = prefixOf(b)
            assertTrue(ids.isNotEmpty() && ids.all { it.startsWith(prefix) }, "$what: the kit's own ids: $ids")
            assertTrue(ids.none { it.startsWith("notDrawn.") }, "$what: not the dispatcher's line")
            assertEquals(ids.size, ids.toSet().size, "$what: no id twice: $ids")
            b.crashes.none()
        }
        // The vault's kit stands in front of the vault's list, an open Settings card and a device link.
        val b = PageBed(FakeScene.VAULTS)
        b.screens.actions.openSettings()
        b.seen()
        b.settingsKit(fails = true)
        assertTrue(b.ids().all { it.startsWith(IphoneKitRows.VAULT) }, "over Settings: ${b.ids()}")
        val l = PageBed(FakeScene.VAULTS)
        l.screens.actions.openSettings()
        l.seen()
        l.screens.actions.startDeviceLink {}
        l.seen()
        l.settingsKit(fails = true)
        assertTrue(l.ids().all { it.startsWith(IphoneKitRows.VAULT) }, "over a device link: ${l.ids()}")
        b.crashes.none()
        l.crashes.none()
    }

    /** Attack: the waiting step has a press, the confirm draws anything but one quiet line, or a build reads the kit. */
    @Test
    fun makingWaitsAndTheConfirmDrawsOneQuietLineAndReadsNothing() {
        val making = PageBed(FakeScene.KIT_MAKING)
        assertEquals(KitStep.MAKING, assertNotNull(making.kit).step, "the bed: making")
        val wait = making.row<IphoneRow.Waiting>(IphoneKitRows.ENTRY + "making")
        assertEquals(IphoneSentences.placeholder(IphonePlaceholder.KIT_MAKING).shown(), wait.text.shown())
        assertTrue(wait.spinner, "a spinner")
        assertTrue(making.all().none { it is IphoneRow.Press && it.id.startsWith(IphoneKitRows.ENTRY) }, "nothing to press")
        for ((what, b) in beds()) {
            val step = assertNotNull(b.kit, what).step
            if (step != KitStep.CONFIRM) continue
            val prefix = prefixOf(b)
            for (n in 0 until 3) b.screens.rows
            assertEquals(listOf(prefix + "notDrawn"), b.ids(), what)
            val line = b.row<IphoneRow.Line>(prefix + "notDrawn")
            assertEquals(IphoneLineLook.QUIET, line.look, what)
            assertEquals(IphoneSentences.placeholder(IphonePlaceholder.SCREEN_NOT_DRAWN).shown(), line.text.shown(), what)
            assertEquals(0, b.api.documents, "$what: the kit's document is never asked")
            b.crashes.none()
        }
    }

    /** Attack: rows missing or out of order, the line not by the reason, a name that leaves its line or reaches an id. */
    @Test
    fun notMadeDrawsAndroidsRowsAndKeepsHostileNamesInTheirLine() {
        for ((what, b) in beds()) {
            val kit = assertNotNull(b.kit, what)
            if (kit.step != KitStep.NOT_MADE) continue
            val p = prefixOf(b)
            assertEquals(listOf(p + "notMade", p + "notMadeGap", p + "account", p + "password", p + "retry"), b.ids(), what)
            assertEquals(IphoneSentences.placeholder(IphonePlaceholder.KIT_NOT_MADE).shown(), b.row<IphoneRow.Line>(p + "notMade").text.shown(), what)
            val field = b.row<IphoneRow.Input>(p + "password")
            assertEquals(IphoneSentences.placeholder(IphonePlaceholder.PASSWORD_FIELD).shown(), field.label.shown(), what)
            assertTrue(field.kind.secret, what)
            assertFalse(field.echo, what)
            assertEquals(p + "retry", field.returnKey, "$what: the return key is the press")
            val retry = b.row<IphoneRow.Press>(p + "retry")
            assertEquals(IphonePressStyle.MAIN, retry.style, what)
            assertEquals(IphoneSentences.placeholder(IphonePlaceholder.KIT_RETRY).shown(), retry.label.shown(), what)
            assertEquals(IphoneText.of(CopyKey.MASTER_PASSWORD_FOR, kit.email, kit.instance.name, kit.instance.origin).shown(), b.row<IphoneRow.Line>(p + "account").text.shown(), what)
            b.crashes.none()
        }
        val b = PageBed(FakeScene.KIT_NOT_MADE)
        val stood = assertIs<EntryScreen.Kit>(b.api.snapshot.entry)
        val hostile = "Ann\nkit.account\u202E" + IphoneSentences.placeholder(IphonePlaceholder.KIT_RETRY).shown() + "\r\u2028{0}"
        for (reason in listOf(KitReason.REPLACED_ELSEWHERE, KitReason.NEVER_SAVED)) {
            val k = KitScreen(reason, KitStep.NOT_MADE, hostile, InstanceLabel(hostile, "https://$hostile", stood.kit.instance.kind, false), emptyList(), 0)
            val s = b.api.snapshot
            val snap = AppSnapshot(AppPhase.ENTRY, EntryScreen.Kit(assertNotNull(stood.flow), k), null, null, s.instance, s.oldData, false)
            val list = IphoneKitRows.entry(b.screens.form, b.m, b.screens.rows.screenKey, { snap }, b.screens.actions)
            val want = if (reason == KitReason.REPLACED_ELSEWHERE) IphonePlaceholder.KIT_REPLACED_ELSEWHERE else IphonePlaceholder.KIT_NOT_MADE
            assertEquals(IphoneSentences.placeholder(want).shown(), b.row<IphoneRow.Line>(IphoneKitRows.ENTRY + "notMade", list).text.shown(), "$reason: the line by the reason")
            val all = b.all(list)
            assertEquals(listOf("notMade", "notMadeGap", "account", "password", "retry").map { IphoneKitRows.ENTRY + it }, all.map { it.id }.filter { it.startsWith(IphoneKitRows.ENTRY) })
            assertTrue(all.none { it.id.contains("Ann") || it.id.contains('\n') || it.id.contains('\u202E') }, "$reason: no name in an id")
            val account = b.row<IphoneRow.Line>(IphoneKitRows.ENTRY + "account", list).text.shown()
            assertTrue(account.contains(hostile), "$reason: the name stays whole in its line")
            assertEquals(1, all.count { it is IphoneRow.Line && it.text.shown().contains(hostile) }, "$reason: in that line only")
        }
        b.crashes.none()
    }

    /** Attack: an empty field asks, a password changed, asked twice while awaited, or left in the field after any end. */
    @Test
    fun retryAsksOnceWithTheKitAtTheTapAndTheFieldForgetsItsText() {
        for (via in listOf("tap", "return key", "direct call")) {
            val b = PageBed(FakeScene.KIT_NOT_MADE)
            val kit = assertNotNull(b.kit)
            when (via) {
                "tap" -> b.row<IphoneRow.Press>(IphoneKitRows.ENTRY + "retry").tap.press(mapOf(IphoneKitRows.ENTRY + "password" to ""))
                "return key" -> b.row<IphoneRow.Press>(assertNotNull(b.row<IphoneRow.Input>(IphoneKitRows.ENTRY + "password").returnKey)).tap.press(mapOf(IphoneKitRows.ENTRY + "password" to ""))
                else -> b.screens.actions.retryKit(kit, "") {}
            }
            b.seen()
            assertTrue(b.api.retried.isEmpty(), "$via: an empty field asks nothing")
            b.crashes.none()
        }
        val b = PageBed(FakeScene.KIT_NOT_MADE)
        val at = assertNotNull(b.kit)
        b.api.hold = CompletableDeferred()
        b.api.reply = KitConfirmResult.WRONG_PASSWORD
        val press = b.row<IphoneRow.Press>(IphoneKitRows.ENTRY + "retry")
        press.tap.press(mapOf(IphoneKitRows.ENTRY + "password" to typed))
        press.tap.press(mapOf(IphoneKitRows.ENTRY + "password" to typed))
        var answered = false
        b.screens.actions.retryKit(at, typed) { answered = it == null }
        assertTrue(answered, "a direct call while one is awaited is answered with nothing asked")
        assertNotNull(b.api.hold).complete(Unit)
        b.seen()
        val one = b.api.retried.single()
        assertSame(at, one.first, "the kit at the tap")
        assertEquals(typed, one.second, "the password as typed")
        b.crashes.none()

        val ends: List<Pair<String, (PageBed) -> Unit>> = listOf(
            "done" to { _ -> },
            "a wrong password" to { it.api.reply = KitConfirmResult.WRONG_PASSWORD },
            "a fault" to { it.api.fault = true },
            "stale" to { it.api.reply = KitConfirmResult.STALE },
            // A retry already awaited: the press launches nothing.
            "nothing launched" to { e ->
                e.api.hold = CompletableDeferred()
                e.screens.actions.retryKit(assertNotNull(e.kit), typed) {}
            },
        )
        for ((what, arm) in ends) {
            val e = PageBed(FakeScene.KIT_NOT_MADE)
            val word = if (what == "done") FakeScenes.PASSWORD else typed
            val field = IphoneKitRows.ENTRY + "password"
            e.screens.rows
            e.screens.typed(field, word)
            val reset = e.screens.form.resetOf(field)
            arm(e)
            e.row<IphoneRow.Press>(IphoneKitRows.ENTRY + "retry").tap.press(mapOf(field to word))
            e.api.hold?.complete(Unit)
            e.seen()
            if (what == "done") assertEquals(KitStep.REVEAL, assertNotNull(e.kit).step, "the bed: made")
            assertEquals(reset + 1, e.screens.form.resetOf(field), "$what: the field forgets its text")
            assertTrue(e.screens.form.keptTexts.values.none { it.contains(word.trim()) }, "$what: kept nowhere")
            e.crashes.none()
        }
    }

    /** Attack: a press or a call kept from a kit that is gone, or made on another step, asks the engine. */
    @Test
    fun aRetryKeptFromAKitThatIsGoneOrMadeOnAnotherStepAsksNothing() {
        val gone: List<Pair<String, (PageBed) -> Unit>> = listOf(
            "the step moved on" to { b -> b.m.run({ kit.retryKit(assertNotNull((snapshot.entry as? EntryScreen.Kit)?.kit), FakeScenes.PASSWORD) }); b.seen() },
            "a lock" to { b -> b.m.act { lock() }; b.seen() },
            "another journey's kit" to { b -> b.m.act { lock() }; b.seen(); b.m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) }); b.seen() },
        )
        for ((what, road) in gone) {
            val b = PageBed(FakeScene.KIT_NOT_MADE)
            val kept = assertNotNull(b.kit)
            val press = b.row<IphoneRow.Press>(IphoneKitRows.ENTRY + "retry")
            road(b)
            val before = b.api.retried.size
            press.tap.press(mapOf(IphoneKitRows.ENTRY + "password" to typed))
            b.screens.actions.retryKit(kept, typed) {}
            b.seen()
            assertEquals(before, b.api.retried.size, "$what: nothing asked")
            b.crashes.none()
        }
        for (scene in listOf(FakeScene.KIT_REVEAL, FakeScene.KIT_CONFIRM, FakeScene.KIT_MAKING)) {
            val b = PageBed(scene)
            b.screens.actions.retryKit(assertNotNull(b.kit), typed) {}
            b.seen()
            assertTrue(b.api.retried.isEmpty(), "$scene: a direct call on another step asks nothing")
            b.crashes.none()
        }
    }

    /** Attack: the kit's rows drawn under a cover, the fault's cover offering to show the kit, a cover on a step that shows no kit, the lines above out of order. */
    @Test
    fun theCoverAndTheLinesAboveTheStep() {
        for (scene in listOf(FakeScene.KIT_REVEAL, FakeScene.KIT_CONFIRM)) {
            val b = PageBed(scene)
            b.m.wentAway()
            b.m.returnedToForeground()
            assertTrue(b.m.kitCovered.value, "$scene: the bed: covered")
            assertEquals(listOf(IphoneKitRows.ENTRY + "covered", IphoneKitRows.ENTRY + "showAgain"), b.ids(), "$scene: only the cover")
            assertEquals(assertNotNull(IphoneSentences.kitCovered(true, false)).shown(), b.row<IphoneRow.Line>(IphoneKitRows.ENTRY + "covered").text.shown())
            val again = b.row<IphoneRow.Press>(IphoneKitRows.ENTRY + "showAgain")
            assertEquals(IphoneSentences.placeholder(IphonePlaceholder.KIT_SHOW_AGAIN).shown(), again.label.shown())
            again.tap.press(emptyMap())
            assertFalse(b.m.kitCovered.value, "$scene: shown again")
            if (scene == FakeScene.KIT_CONFIRM) {
                assertEquals(listOf(IphoneKitRows.ENTRY + "notDrawn"), b.ids(), "$scene: the step again")
                assertEquals(0, b.api.documents, "$scene: nothing read")
            } else {
                assertTrue(IphoneKitRows.ENTRY + "groups" in b.ids(), "$scene: the kit again")
                assertEquals(1, b.api.documents, "$scene: read once, after the cover")
            }
            b.crashes.none()

            val f = PageBed(scene)
            f.faulty.failing = 1
            f.m.tick()
            assertTrue(f.m.kitCoveredByFault.value, "$scene: the bed: the fault's cover")
            assertEquals(listOf(IphoneKitRows.ENTRY + "covered"), f.ids(), "$scene: the fault's line and no press")
            assertEquals(assertNotNull(IphoneSentences.kitCovered(true, true)).shown(), f.row<IphoneRow.Line>(IphoneKitRows.ENTRY + "covered").text.shown())
            f.crashes.none()
        }
        for (scene in listOf(FakeScene.KIT_MAKING, FakeScene.KIT_NOT_MADE)) {
            val b = PageBed(scene)
            b.m.wentAway()
            b.m.returnedToForeground()
            assertTrue(b.ids().none { it.endsWith("covered") || it.endsWith("showAgain") }, "$scene: no cover drawn")
            b.crashes.none()
        }

        // The void line, the refusal's lines and the idle warning, above the step in Android's order.
        val b = PageBed(FakeScene.REPLACE_PASSWORD)
        b.faulty.fake.script.anotherAccountTakenDuringCommit = true
        b.m.run({ entry.chooseReplacementPassword(assertIs(snapshot.entry), NEW_PASSWORD) })
        b.seen()
        val kit = assertNotNull(b.kit)
        assertNotNull(kit.notKeptLine, "the bed: a kit with a refusal")
        b.clock.now = assertNotNull(kit.idleLockAfterMs) - assertNotNull(kit.idleWarnBeforeMs)
        b.m.tick()
        assertNotNull(b.m.kitIdleWarning.value, "the bed: the idle warning")
        val stood = assertIs<EntryScreen.Kit>(b.api.snapshot.entry)
        val voided = KitScreen(kit.reason, kit.step, kit.email, kit.instance, kit.groupsToType, kit.failedTries, kit.notKeptLine, kit.idleLockAfterMs, kit.idleWarnBeforeMs, kit.idleWarningLine, CopyKey.KIT_EARLIER_NOT_CONFIRMED_VOID)
        val s = b.api.snapshot
        val snap = AppSnapshot(AppPhase.ENTRY, EntryScreen.Kit(assertNotNull(stood.flow), voided), null, null, s.instance, s.oldData, false)
        val list = IphoneKitRows.entry(b.screens.form, b.m, b.screens.rows.screenKey, { snap }, b.screens.actions)
        val refusal = b.m.kitRefusal.value?.let { IphoneSentences.kitRefusal(it) }
        // A copy of the kit is not the kit under the clock: on the reveal, nothing of the kit follows the lines above.
        val step = "notDrawn".takeIf { voided.step == KitStep.CONFIRM }
        val want = listOfNotNull("void", "voidGap", "notKept", refusal?.let { "refusal" }, "holds", "notKeptGap", "idle", step).map { IphoneKitRows.ENTRY + it }
        assertEquals(want, b.ids(list), "Android's order")
        for (id in listOfNotNull("void", "notKept", refusal?.let { "refusal" }, "holds", "idle")) {
            assertEquals(IphoneLineLook.ERROR, b.row<IphoneRow.Line>(IphoneKitRows.ENTRY + id, list).look, "$id: the error look")
        }
        assertEquals(IphoneSentences.key(CopyKey.KIT_EARLIER_NOT_CONFIRMED_VOID).shown(), b.row<IphoneRow.Line>(IphoneKitRows.ENTRY + "void", list).text.shown())
        assertEquals(assertNotNull(IphoneSentences.kitIdleWarning(b.m.kitIdleWarning.value)).shown(), b.row<IphoneRow.Line>(IphoneKitRows.ENTRY + "idle", list).text.shown())
        b.crashes.none()
    }

    /** The ids of the reveal under [p], for a kit of [instance], in Android's order. */
    private fun revealIds(p: String, instance: InstanceLabel): List<String> =
        listOf("title", "keepPrivate", "privateGap", "email").map { p + it } +
            IphoneEntryRows.instanceRows(p + "server", instance).map { it.id } +
            listOf("madeOn", "dateGap", "groups", "groupsGap", "notDrawn", "pictureGap", "accountId", "howToRecover", "recoverGap", "savedNext").map { p + it }

    /** Attack: rows missing or out of order, groups not the document's or out of order, a build that reads the engine again. */
    @Test
    fun theRevealDrawsAndroidsRowsFromTheHoldAndReadsTheEngineOnce() {
        var seenReveal = 0
        for ((what, b) in beds()) {
            val kit = assertNotNull(b.kit, what)
            if (kit.step != KitStep.REVEAL) continue
            seenReveal++
            val p = prefixOf(b)
            val doc = assertNotNull(b.api.inner.kit.kitDocument(kit), "$what: the bed: a document")
            for (n in 0 until 20) b.screens.rows
            assertEquals(revealIds(p, kit.instance), b.ids(), what)
            assertEquals(1, b.api.documents, "$what: the engine is read once")
            assertEquals(IphoneSentences.key(CopyKey.KIT_TITLE).shown(), b.row<IphoneRow.Title>(p + "title").text.shown(), what)
            val keep = b.row<IphoneRow.Line>(p + "keepPrivate")
            assertEquals(IphoneSentences.key(CopyKey.KIT_KEEP_PRIVATE).shown(), keep.text.shown(), what)
            assertEquals(IphoneLineLook.ERROR, keep.look, what)
            assertEquals(kit.email, b.row<IphoneRow.Line>(p + "email").text.shown(), what)
            val date = b.row<IphoneRow.Moment>(p + "madeOn")
            assertEquals(doc.madeAtMs, date.atMs, what)
            assertEquals(IphoneSentences.kitMadeOn("").shown(), date.label.shown(), what)
            val code = b.row<IphoneRow.Code>(p + "groups")
            assertEquals(doc.groups, code.groups, "$what: the document's groups in order")
            assertTrue(code.numbered && code.large, what)
            assertEquals(IphoneLineLook.QUIET, b.row<IphoneRow.Line>(p + "notDrawn").look, what)
            assertEquals(IphoneSentences.line(doc.accountIdLine).shown(), b.row<IphoneRow.Line>(p + "accountId").text.shown(), what)
            assertEquals(IphoneSentences.key(CopyKey.KIT_HOW_TO_RECOVER).shown(), b.row<IphoneRow.Line>(p + "howToRecover").text.shown(), what)
            val next = b.row<IphoneRow.Press>(p + "savedNext")
            assertEquals(IphonePressStyle.MAIN, next.style, what)
            assertEquals(IphoneSentences.placeholder(IphonePlaceholder.KIT_SAVED_NEXT).shown(), next.label.shown(), what)
            b.crashes.none()
        }
        assertEquals(2, seenReveal, "the beds: the journey's reveal and the vault's")
    }

    /** Attack: a field of the kit drawn under the cover, in another row or in an id, on any step; the QR's content drawn anywhere. */
    @Test
    fun theKitsFieldsStandOnlyInTheirOwnRowsOnTheRevealAndNowhereElse() {
        var n = 0
        for (step in KitStep.entries) {
            n++
            val b = PageBed(FakeScene.KIT_REVEAL)
            val stood = assertNotNull(b.kit)
            val mark = "Zq" + (n * 7) + "x"
            val doc = marked(mark, stood.instance)
            b.doctor(step, stood.email, stood.instance, doc)
            val rows = b.all(b.doctoredList())
            assertTrue(rows.none { r -> textsOf(r).any { it.contains("Q$mark") } }, "$step: the QR's content stands nowhere")
            assertTrue(rows.none { it.id.contains(mark) }, "$step: in no id")
            if (step == KitStep.REVEAL) {
                val p = IphoneKitRows.ENTRY
                val holding = rows.filter { r -> textsOf(r).any { it.contains(mark) } }.map { it.id }
                assertTrue(holding.all { it == p + "groups" || it == p + "accountId" }, "$step: only the groups and the account's ID line: $holding")
                assertEquals(doc.groups, b.row<IphoneRow.Code>(p + "groups", b.doctoredList()).groups, step.name)
                assertTrue(rows.none { r -> r.id != p + "groups" && textsOf(r).any { it.contains("G$mark") } }, "$step: the groups in their row only")
                // Covered: nothing of the kit; shown again: the groups once more.
                b.m.wentAway()
                b.m.returnedToForeground()
                assertTrue(b.m.kitCovered.value, "the bed: covered")
                val cover = b.doctoredList()
                assertTrue(b.all(cover).none { r -> textsOf(r).any { it.contains(mark) } }, "covered: nothing of the kit")
                assertTrue(b.held().isEmpty(), "covered: the hold let go")
                b.row<IphoneRow.Press>(p + "showAgain", cover).tap.press(emptyMap())
                assertEquals(doc.groups, b.row<IphoneRow.Code>(p + "groups", b.doctoredList()).groups, "shown again")
            } else {
                assertTrue(rows.none { r -> textsOf(r).any { it.contains(mark) } }, "$step: nothing of the kit")
            }
            b.crashes.none()
        }
    }

    /** Attack: an older object of the kit, or the journey's kit while the vault's is under the clock, draws the kit or its press. */
    @Test
    fun aKitThatIsNotTheOneUnderTheClockDrawsNothingOfTheKit() {
        val b = PageBed(FakeScene.KIT_REVEAL)
        val kit = assertNotNull(b.kit)
        val groups = assertNotNull(b.api.inner.kit.kitDocument(kit)).groups
        val stood = assertIs<EntryScreen.Kit>(b.api.snapshot.entry)
        val copy = KitScreen(kit.reason, kit.step, kit.email, kit.instance, kit.groupsToType, kit.failedTries)
        val s = b.api.snapshot
        val snap = AppSnapshot(AppPhase.ENTRY, EntryScreen.Kit(assertNotNull(stood.flow), copy), null, null, s.instance, s.oldData, false)
        val older = b.all(IphoneKitRows.entry(b.screens.form, b.m, b.screens.rows.screenKey, { snap }, b.screens.actions))
        assertTrue(older.none { r -> r is IphoneRow.Press || r is IphoneRow.Code || textsOf(r).any { t -> groups.any { t.contains(it) } } }, "an older object: ${older.map { it.id }}")
        b.crashes.none()

        val v = PageBed(FakeScene.VAULTS)
        v.settingsKit(fails = false)
        assertEquals(KitStep.REVEAL, assertNotNull(v.kit).step, "the bed: the vault's reveal")
        val journey = PageBed(FakeScene.KIT_REVEAL)
        val other = v.all(IphoneKitRows.entry(v.screens.form, v.m, v.screens.rows.screenKey, { journey.api.snapshot }, v.screens.actions))
        assertTrue(other.none { it is IphoneRow.Press || it is IphoneRow.Code }, "the journey's kit: ${other.map { it.id }}")
        assertEquals(0, journey.api.documents, "nothing read for a kit not under the clock")
        v.crashes.none()
        journey.crashes.none()
    }

    /** Attack: the press asks twice, for a kit kept from before, under the cover, on another step or by a direct call; the groups outlive the reveal. */
    @Test
    fun thePressAsksOnceForTheKitAtTheTapAndTheGroupsGo() {
        val b = PageBed(FakeScene.KIT_REVEAL)
        val kit = assertNotNull(b.kit)
        val groups = assertNotNull(b.api.inner.kit.kitDocument(kit)).groups
        val press = b.row<IphoneRow.Press>(IphoneKitRows.ENTRY + "savedNext")
        assertTrue(press.enabled, "the bed: enabled")
        press.tap.press(emptyMap())
        press.tap.press(emptyMap())
        b.screens.actions.proceedKitToConfirm(kit)
        b.seen()
        assertSame(kit, b.api.proceeded.single(), "once, the kit at the tap")
        assertEquals(KitStep.CONFIRM, assertNotNull(b.kit).step)
        assertTrue(b.all().none { r -> r is IphoneRow.Code || textsOf(r).any { t -> groups.any { t.contains(it) } } }, "no group on the confirm")
        assertEquals(null, b.m.kitHold.group(0), "the hold let go")
        b.crashes.none()

        // A tap and a call kept from an older object of the kit, which stands again on its reveal as a new one.
        val o = PageBed(FakeScene.KIT_REVEAL)
        val old = assertNotNull(o.kit)
        val kept = o.row<IphoneRow.Press>(IphoneKitRows.ENTRY + "savedNext")
        o.faulty.kit.proceedToConfirm(old)
        o.seen()
        o.faulty.kit.showKitAgain(assertNotNull(o.kit))
        o.seen()
        val now = assertNotNull(o.kit)
        assertEquals(KitStep.REVEAL, now.step, "the bed: the reveal again")
        assertTrue(now !== old, "the bed: a new object")
        o.screens.actions.proceedKitToConfirm(old)
        assertTrue(o.api.proceeded.isEmpty(), "an older kit asks nothing")
        // The press acts on the list built at the tap: the kit at the tap, never the one it was drawn for.
        kept.tap.press(emptyMap())
        assertSame(now, o.api.proceeded.single(), "the kit at the tap")
        o.crashes.none()

        // Under the cover, away, and on another step.
        val c = PageBed(FakeScene.KIT_REVEAL)
        val ck = assertNotNull(c.kit)
        val cp = c.row<IphoneRow.Press>(IphoneKitRows.ENTRY + "savedNext")
        c.m.wentAway()
        c.screens.actions.proceedKitToConfirm(ck)
        c.m.returnedToForeground()
        cp.tap.press(emptyMap())
        c.screens.actions.proceedKitToConfirm(ck)
        assertTrue(c.api.proceeded.isEmpty(), "away or covered: nothing asked")
        c.crashes.none()
        val confirm = PageBed(FakeScene.KIT_CONFIRM)
        confirm.screens.actions.proceedKitToConfirm(assertNotNull(confirm.kit))
        assertTrue(confirm.api.proceeded.isEmpty(), "another step: nothing asked")
        confirm.crashes.none()

        // An engine that does not move on: the same kit is asked for once.
        val d = PageBed(FakeScene.KIT_REVEAL)
        val dk = d.doctor(KitStep.REVEAL, assertNotNull(d.kit).email, assertNotNull(d.kit).instance, marked("Wv5y", assertNotNull(d.kit).instance))
        val dp = d.row<IphoneRow.Press>(IphoneKitRows.ENTRY + "savedNext", d.doctoredList())
        dp.tap.press(emptyMap())
        dp.tap.press(emptyMap())
        d.screens.actions.proceedKitToConfirm(dk)
        assertSame(dk, d.api.proceeded.single(), "once per kit object")
        d.crashes.none()
    }

    /** Attack: a line break, a direction mark or a text like the page's own line leaves its line, reaches an id, or an id repeats. */
    @Test
    fun hostileNamesOnTheRevealStayInTheirLine() {
        val b = PageBed(FakeScene.KIT_REVEAL)
        val stood = assertNotNull(b.kit)
        val hostile = "Ann\nkit.email" + Char(0x202E) + IphoneSentences.placeholder(IphonePlaceholder.KIT_SAVED_NEXT).shown() + "\r" + Char(0x2028) + "{0}"
        val instance = InstanceLabel(hostile, "https://example.org", stood.instance.kind, false)
        b.doctor(KitStep.REVEAL, hostile, instance, marked("Kp3m", instance))
        val rows = b.all(b.doctoredList())
        val ids = rows.map { it.id }
        assertEquals(revealIds(IphoneKitRows.ENTRY, instance), ids)
        assertTrue(ids.all { it.startsWith(IphoneKitRows.ENTRY) }, "the kit's own ids: $ids")
        assertEquals(ids.size, ids.toSet().size, "no id twice")
        assertTrue(ids.none { it.contains("Ann") || it.contains('\n') || it.contains(Char(0x202E)) }, "no name in an id")
        assertEquals(hostile, assertIs<IphoneRow.Line>(rows.single { it.id == IphoneKitRows.ENTRY + "email" }).text.shown(), "the email whole in its line")
        val holding = rows.filter { r -> textsOf(r).any { it.contains(hostile) } }.map { it.id }
        assertEquals(listOf(IphoneKitRows.ENTRY + "email", IphoneKitRows.ENTRY + "server.instance"), holding, "each in its own line")
        val v = PageBed(FakeScene.VAULTS)
        v.settingsKit(fails = false)
        val vids = v.ids()
        assertTrue(vids.all { it.startsWith(IphoneKitRows.VAULT) } && vids.size == vids.toSet().size, "the vault's ids: $vids")
        b.crashes.none()
        v.crashes.none()
    }

    /** Attack: a lock or the kit's end leaves a group in a row or in the hold. */
    @Test
    fun aLockAndTheKitsEndLetTheGroupsGo() {
        for (road in listOf("a lock", "the kit's end")) {
            val b = PageBed(FakeScene.KIT_REVEAL)
            val kit = assertNotNull(b.kit)
            b.screens.rows
            val groups = b.held()
            assertEquals(11, groups.size, "$road: the bed: held")
            if (road == "a lock") {
                b.m.act { lock() }
            } else {
                b.clock.now = assertNotNull(kit.idleLockAfterMs, "the bed: a limit")
                b.m.tick()
            }
            b.seen()
            assertTrue(b.all().none { r -> r is IphoneRow.Code || textsOf(r).any { t -> groups.any { t.contains(it) } } }, "$road: no group drawn")
            assertEquals(null, b.m.kitHold.group(0), "$road: the hold let go")
            b.crashes.none()
        }
    }
}
