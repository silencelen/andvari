package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.AskNotice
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
import kotlin.test.assertNull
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

        override fun showKitAgain(screen: KitScreen) {
            shownAgain += screen
            if (doctored == null) inner.kit.showKitAgain(screen)
        }

        override suspend fun confirmKit(screen: KitScreen, typedGroups: List<String>): KitConfirmResult {
            confirmed += screen to typedGroups.toList()
            hold?.await()
            if (fault) throw IllegalStateException("the engine call failed")
            return reply ?: inner.kit.confirmKit(screen, typedGroups)
        }
    }

    /** Each kit the model asked to show again, in order. */
    val shownAgain = ArrayList<KitScreen>()

    /** Each confirm asked, with the groups as the engine got them. */
    val confirmed = ArrayList<Pair<KitScreen, List<String>>>()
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

    /** The kit on show taken by the engine from its reveal to its confirming; its groups, read past the counting fake. */
    fun confirmFromReveal(): List<String> {
        val k = assertNotNull(kit, "the bed: a kit")
        val groups = assertNotNull(api.inner.kit.kitDocument(k), "the bed: a document").groups
        faulty.kit.proceedToConfirm(k)
        seen()
        assertEquals(KitStep.CONFIRM, assertNotNull(kit).step, "the bed: the confirming")
        return groups
    }

    /** From the confirm: three wrong entries void the kit, and the master password makes a new kit on its reveal. */
    fun newKitAfterThreeWrong(): KitScreen {
        for (round in 1..3) {
            val f = fields(IphoneKitRows.ENTRY)
            screens.rows
            row<IphoneRow.Press>(IphoneKitRows.ENTRY + "confirm").tap.press(f.mapIndexed { i, id -> id to "Nw" + round + "k" + i + "z" }.toMap())
            seen()
            if (assertNotNull(kit).step != KitStep.CONFIRM) break
        }
        val void = assertNotNull(kit)
        assertTrue(void.step == KitStep.NOT_MADE && void.checkFailed, "the bed: the third wrong entry voids the kit")
        screens.actions.retryKit(void, FakeScenes.PASSWORD) {}
        seen()
        val now = assertNotNull(kit)
        assertEquals(KitStep.REVEAL, now.step, "the bed: a new kit on its reveal")
        // The bed's own calls are not the case's.
        api.confirmed.clear()
        api.retried.clear()
        return now
    }

    /** The ids of the confirm's fields under [p], one per group to type. */
    fun fields(p: String): List<String> = List(assertNotNull(kit).groupsToType.size.coerceAtMost(11)) { p + "group" + it }

    /** The hold holds nothing typed: every field of it is null or zeroed. */
    fun holdsNoTypedGroup(): Boolean = (0 until 11).all { i -> m.kitHold.typed(i)?.all { it == 0.toChar() } ?: true }
}

/** The ids of the confirm under [p] for [kit], in their order. */
private fun confirmIds(p: String, kit: KitScreen): List<String> =
    listOf(p + "title") + listOfNotNull((p + "tries").takeIf { kit.failedTries > 0 }) + List(kit.groupsToType.size) { p + "group" + it } + listOf(p + "confirm")

/** Every text a row carries, and its id. */
private fun textsOf(r: IphoneRow): List<String> = when (r) {
    is IphoneRow.Title -> listOf(r.text.shown())
    is IphoneRow.Line -> listOf(r.text.shown())
    is IphoneRow.Moment -> listOf(r.label.shown())
    is IphoneRow.Press -> listOf(r.label.shown())
    is IphoneRow.Code -> listOf(r.label.shown()) + r.groups
    is IphoneRow.Waiting -> listOf(r.text.shown())
    is IphoneRow.Input -> listOfNotNull(r.label.shown(), r.described?.shown())
    is IphoneRow.Picture -> listOfNotNull(r.label?.shown())
    is IphoneRow.Naming -> listOfNotNull(r.account, r.origin, r.spokenAccount?.shown(), r.spokenServer.shown())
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

    /** Attack: the waiting step has a press, the confirm draws anything but its own rows, or a build reads the kit. */
    @Test
    fun makingWaitsAndTheConfirmDrawsItsRowsAndReadsNothing() {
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
            assertEquals(confirmIds(prefix, assertNotNull(b.kit)), b.ids(), what)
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
            assertEquals(listOf(p + "notMade", p + "notMadeGap", p + "naming", p + "password", p + "retry"), b.ids(), what)
            assertEquals(IphoneSentences.placeholder(IphonePlaceholder.KIT_NOT_MADE).shown(), b.row<IphoneRow.Line>(p + "notMade").text.shown(), what)
            val field = b.row<IphoneRow.Input>(p + "password")
            assertEquals(IphoneSentences.placeholder(IphonePlaceholder.PASSWORD_FIELD).shown(), field.label.shown(), what)
            assertTrue(field.kind.secret, what)
            assertFalse(field.echo, what)
            assertEquals(p + "retry", field.returnKey, "$what: the return key is the press")
            val retry = b.row<IphoneRow.Press>(p + "retry")
            assertEquals(IphonePressStyle.MAIN, retry.style, what)
            assertEquals(IphoneSentences.placeholder(IphonePlaceholder.KIT_RETRY).shown(), retry.label.shown(), what)
            val lines = b.row<IphoneRow.Naming>(p + "naming")
            assertEquals(kit.email, lines.account, "$what: the kit's account")
            assertEquals(kit.instance.origin, lines.origin, "$what: the kit's server, exactly as held")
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
            assertEquals(listOf("notMade", "notMadeGap", "naming", "password", "retry").map { IphoneKitRows.ENTRY + it }, all.map { it.id }.filter { it.startsWith(IphoneKitRows.ENTRY) })
            assertTrue(all.none { it.id.contains("Ann") || it.id.contains('\n') || it.id.contains('\u202E') }, "$reason: no name in an id")
            val lines = b.row<IphoneRow.Naming>(IphoneKitRows.ENTRY + "naming", list)
            val cleaned = "Annkit.account" + IphoneSentences.placeholder(IphonePlaceholder.KIT_RETRY).shown() + "{0}"
            assertEquals(cleaned, lines.account, "$reason: the email stays whole in its line, its hidden characters taken out")
            assertEquals("https://$hostile", lines.origin, "$reason: the address stays whole in its line, exactly as held")
            // The password field's description speaks the line's own account and address by design: they are taken out of
            // that one text before the check, and every other text is read whole.
            val spoken = b.row<IphoneRow.Input>(IphoneKitRows.ENTRY + "password", list).described?.shown()
            val besideLine = { t: String -> if (t == spoken) t.replace(lines.origin, "").replace(cleaned, "") else t }
            assertTrue(all.none { r -> r !is IphoneRow.Naming && textsOf(r).map(besideLine).any { it.contains(hostile) || it.contains(cleaned) } }, "$reason: in that line only")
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
            if (scene == FakeScene.KIT_CONFIRM) {
                // The confirm shows no kit: a leave covers nothing, and the step stands as it was.
                assertFalse(b.m.kitCovered.value, "$scene: not covered")
                assertEquals(confirmIds(IphoneKitRows.ENTRY, assertNotNull(b.kit)), b.ids(), "$scene: the step")
                assertEquals(0, b.api.documents, "$scene: nothing read")
            } else {
                assertTrue(b.m.kitCovered.value, "$scene: the bed: covered")
                assertEquals(listOf(IphoneKitRows.ENTRY + "covered", IphoneKitRows.ENTRY + "showAgain"), b.ids(), "$scene: only the cover")
                assertEquals(assertNotNull(IphoneSentences.kitCovered(true, false)).shown(), b.row<IphoneRow.Line>(IphoneKitRows.ENTRY + "covered").text.shown())
                val again = b.row<IphoneRow.Press>(IphoneKitRows.ENTRY + "showAgain")
                assertEquals(IphoneSentences.placeholder(IphonePlaceholder.KIT_SHOW_AGAIN).shown(), again.label.shown())
                again.tap.press(emptyMap())
                assertFalse(b.m.kitCovered.value, "$scene: shown again")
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
            listOf("madeOn", "dateGap", "groups", "groupsGap", "picture", "pictureGap", "accountId","howToRecover", "recoverGap", "printHandsOver", "print", "savedNext").map { p + it }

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
            // A caution the person must read, not a failure: plain ink, semibold, never red.
            assertEquals(IphoneLineLook.CAUTION, keep.look, what)
            assertEquals(kit.email, b.row<IphoneRow.Line>(p + "email").text.shown(), what)
            val date = b.row<IphoneRow.Moment>(p + "madeOn")
            assertEquals(doc.madeAtMs, date.atMs, what)
            assertEquals(IphoneSentences.kitMadeOn("").shown(), date.label.shown(), what)
            val code = b.row<IphoneRow.Code>(p + "groups")
            assertEquals(doc.groups, code.groups, "$what: the document's groups in order")
            assertTrue(code.numbered && code.large, what)
            assertEquals(null, b.row<IphoneRow.Picture>(p + "picture").label, what)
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

        // A tap and a call kept from an older kit, after a new one stands on its reveal.
        val o = PageBed(FakeScene.KIT_REVEAL)
        val old = assertNotNull(o.kit)
        val kept = o.row<IphoneRow.Press>(IphoneKitRows.ENTRY + "savedNext")
        o.faulty.kit.proceedToConfirm(old)
        o.seen()
        val now = o.newKitAfterThreeWrong()
        assertTrue(now !== old, "the bed: a new object")
        o.screens.rows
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

    /** Typed groups that differ by spaces and case only where a person could slip. */
    private val asTyped = listOf(" aB-1", "Cd 2 ", "eF3")

    /** Attack: rows missing or out of order, the tries line at zero, a field not per group or learned, the quiet line left, the kit read. */
    @Test
    fun theConfirmDrawsAndroidsRowsOnBothHomesOfAKit() {
        val journey = PageBed(FakeScene.KIT_CONFIRM)
        val vault = PageBed(FakeScene.VAULTS)
        vault.settingsKit(fails = false)
        vault.confirmFromReveal()
        for ((p, b) in listOf(IphoneKitRows.ENTRY to journey, IphoneKitRows.VAULT to vault)) {
            val kit = assertNotNull(b.kit)
            val before = b.api.documents
            for (n in 0 until 3) b.screens.rows
            assertEquals(confirmIds(p, kit), b.ids(), p)
            assertEquals(before, b.api.documents, "$p: the kit's document is never asked")
            assertEquals(IphoneSentences.line(assertNotNull(kit.confirmLine)).shown(), b.row<IphoneRow.Title>(p + "title").text.shown(), p)
            b.fields(p).forEachIndexed { i, id ->
                val field = b.row<IphoneRow.Input>(id)
                assertEquals(IphoneText.ph(IphonePlaceholder.KIT_GROUP_FIELD, kit.groupsToType[i].toString()).shown(), field.label.shown(), "$p: the group's number")
                assertEquals(IphoneInputKind.NO_LEARN, field.kind, p)
                assertTrue(field.mono, p)
                assertFalse(field.eye, "$p: visible, with no eye")
                assertFalse(field.echo, p)
                assertEquals(null, field.returnKey, p)
            }
            val confirm = b.row<IphoneRow.Press>(p + "confirm")
            assertEquals(IphonePressStyle.MAIN, confirm.style, p)
            assertEquals(IphoneText.ph(IphonePlaceholder.KIT_CONFIRM).shown(), confirm.label.shown(), p)
            assertEquals(b.fields(p), confirm.sends, "$p: it sends every field")
            assertTrue(confirm.enabled, p)
            assertEquals(listOf(p + "confirm"), b.all().filterIsInstance<IphoneRow.Press>().map { it.id }.filter { !it.startsWith("frame.") }, "$p: no press back to the kit")
            b.crashes.none()
        }
        // A wrong entry: the tries line, quiet, after the title.
        val f = journey.fields(IphoneKitRows.ENTRY)
        journey.row<IphoneRow.Press>(IphoneKitRows.ENTRY + "confirm").tap.press(f.associateWith { "x" })
        journey.seen()
        val kit = assertNotNull(journey.kit)
        assertEquals(1, kit.failedTries, "the bed: one wrong entry")
        assertEquals(confirmIds(IphoneKitRows.ENTRY, kit).let { it.take(2) + (IphoneKitRows.ENTRY + "checkSaid") + it.drop(2) }, journey.ids())
        val tries = journey.row<IphoneRow.Line>(IphoneKitRows.ENTRY + "tries")
        assertEquals(IphoneLineLook.QUIET, tries.look)
        assertEquals(IphoneText.ph(IphonePlaceholder.KIT_FAILED_TRIES, "1").shown(), tries.text.shown())
        journey.crashes.none()
    }

    /** Attack: an empty or blank field asks, the groups change or move, a second tap or Show the kit again asks while one is awaited. */
    @Test
    fun theConfirmAsksOnceWithTheGroupsExactlyAsTyped() {
        for (via in listOf("tap", "direct call")) {
            val b = PageBed(FakeScene.KIT_CONFIRM)
            val kit = assertNotNull(b.kit)
            val f = b.fields(IphoneKitRows.ENTRY)
            for (gap in f.indices) {
                for (blank in listOf("", "  ")) {
                    val texts = f.mapIndexed { i, id -> id to if (i == gap) blank else asTyped[i] }.toMap()
                    if (via == "tap") b.row<IphoneRow.Press>(IphoneKitRows.ENTRY + "confirm").tap.press(texts) else b.screens.actions.confirmKit(kit, f.map { texts.getValue(it) })
                }
            }
            b.seen()
            assertTrue(b.api.confirmed.isEmpty(), "$via: an empty field asks nothing")
            assertTrue(f.all { b.row<IphoneRow.Input>(it).returnKey == null }, "$via: no return key to ask by")
            b.crashes.none()
        }
        val b = PageBed(FakeScene.KIT_CONFIRM)
        val kit = assertNotNull(b.kit)
        val f = b.fields(IphoneKitRows.ENTRY)
        val texts = f.mapIndexed { i, id -> id to asTyped[i] }.toMap()
        val press = b.row<IphoneRow.Press>(IphoneKitRows.ENTRY + "confirm")
        b.faulty.fake.script.holdNext()
        press.tap.press(texts)
        assertTrue(b.api.snapshot.busy, "the bed: awaited")
        press.tap.press(texts)
        b.screens.actions.confirmKit(kit, asTyped)
        b.screens.actions.showKitAgain(kit)
        b.faulty.fake.script.releaseHold()
        b.seen()
        val one = b.api.confirmed.single()
        assertSame(kit, one.first, "the kit at the tap")
        assertEquals(asTyped, one.second, "the groups exactly as typed, in the order of the groups to type")
        assertTrue(b.api.shownAgain.isEmpty(), "Show the kit again asked nothing meanwhile")
        b.crashes.none()
    }

    /** Attack: a field or the hold keeps a typed group after any end. */
    @Test
    fun everyEndOfTheConfirmLeavesTheFieldsAndTheHoldEmpty() {
        val ends: List<Pair<String, (PageBed) -> Unit>> = listOf(
            "saved" to { _ -> },
            "wrong groups" to { _ -> },
            "replaced" to { it.api.reply = KitConfirmResult.REPLACED },
            "a fault" to { it.api.fault = true },
            "stale" to { it.api.reply = KitConfirmResult.STALE },
            "nothing launched" to { _ -> },
        )
        for ((what, arm) in ends) {
            val e = PageBed(FakeScene.KIT_REVEAL)
            val groups = e.confirmFromReveal()
            val kit = assertNotNull(e.kit)
            val f = e.fields(IphoneKitRows.ENTRY)
            val words = when (what) {
                "saved" -> kit.groupsToType.map { groups[it - 1] }
                "nothing launched" -> listOf("Wq1t", "   ", "Wq3t")
                else -> listOf("Wq1t", "Wq2t", "Wq3t")
            }
            e.screens.rows
            f.forEachIndexed { i, id -> e.screens.typed(id, words[i]) }
            val resets = f.map { e.screens.form.resetOf(it) }
            arm(e)
            e.row<IphoneRow.Press>(IphoneKitRows.ENTRY + "confirm").tap.press(f.mapIndexed { i, id -> id to words[i] }.toMap())
            e.seen()
            if (what == "saved") assertTrue(e.kit == null || e.kit?.step != KitStep.CONFIRM, "the bed: saved")
            assertEquals(resets.map { it + 1 }, f.map { e.screens.form.resetOf(it) }, "$what: every field forgets its text")
            assertTrue(e.screens.form.keptTexts.values.none { t -> words.any { it.isNotBlank() && t.contains(it) } }, "$what: kept nowhere")
            if (what == "nothing launched") assertTrue(e.api.confirmed.isEmpty(), "a blank field asks nothing")
            assertTrue(e.holdsNoTypedGroup(), "$what: the hold holds no typed group")
            e.crashes.none()
        }
    }

    /** Attack: a typed group reaches a row's text, an id or a said line, on the confirm or on the reveal it falls back to. */
    @Test
    fun aGroupTypedStandsInNoRowNoIdAndNoSaidLine() {
        val b = PageBed(FakeScene.KIT_CONFIRM)
        for (round in 1..3) {
            val f = b.fields(IphoneKitRows.ENTRY)
            val marks = f.indices.map { "Hv" + round + "k" + it + "z" }
            b.screens.rows
            f.forEachIndexed { i, id -> b.screens.typed(id, marks[i]) }
            b.row<IphoneRow.Press>(IphoneKitRows.ENTRY + "confirm").tap.press(f.mapIndexed { i, id -> id to marks[i] }.toMap())
            b.seen()
            val rows = b.all()
            assertTrue(rows.none { r -> textsOf(r).any { t -> marks.any { t.contains(it) } } }, "round $round: in no row and no id")
            val said = b.m.said.value?.toString().orEmpty()
            assertTrue(marks.none { said.contains(it) }, "round $round: in no said line")
            b.crashes.none()
            if (assertNotNull(b.kit).step != KitStep.CONFIRM) break
        }
        assertEquals(KitStep.NOT_MADE, assertNotNull(b.kit).step, "the bed: the third wrong entry voids the kit")
    }

    /** Attack: a press or a call kept from an older kit, made under the cover or on another step, asks the engine. */
    @Test
    fun aConfirmOrShowAgainKeptFromBeforeCoveredOrOnAnotherStepAsksNothing() {
        // Under the cover: on the confirm only the fault's, as a leave covers no confirm.
        val c = PageBed(FakeScene.KIT_CONFIRM)
        val ck = assertNotNull(c.kit)
        val f = c.fields(IphoneKitRows.ENTRY)
        val confirm = c.row<IphoneRow.Press>(IphoneKitRows.ENTRY + "confirm")
        c.faulty.failing = 1
        c.m.tick()
        assertTrue(c.m.kitCovered.value, "the bed: covered")
        confirm.tap.press(f.mapIndexed { i, id -> id to asTyped[i] }.toMap())
        c.screens.actions.confirmKit(ck, asTyped)
        c.screens.actions.showKitAgain(ck)
        c.seen()
        assertTrue(c.api.confirmed.isEmpty() && c.api.shownAgain.isEmpty(), "covered: nothing asked")
        assertTrue(c.holdsNoTypedGroup(), "covered: nothing typed held")
        c.crashes.none()

        // An older kit, after a new one stands on its confirm.
        val o = PageBed(FakeScene.KIT_CONFIRM)
        val old = assertNotNull(o.kit)
        o.faulty.kit.proceedToConfirm(o.newKitAfterThreeWrong())
        o.seen()
        assertTrue(assertNotNull(o.kit) !== old && o.kit?.step == KitStep.CONFIRM, "the bed: a new object on the confirm")
        o.screens.actions.confirmKit(old, asTyped)
        o.screens.actions.showKitAgain(old)
        o.seen()
        assertTrue(o.api.confirmed.isEmpty() && o.api.shownAgain.isEmpty(), "an older kit asks nothing")
        o.crashes.none()

        // Another step.
        for (scene in listOf(FakeScene.KIT_REVEAL, FakeScene.KIT_NOT_MADE, FakeScene.KIT_MAKING)) {
            val b = PageBed(scene)
            b.screens.actions.confirmKit(assertNotNull(b.kit), asTyped)
            b.screens.actions.showKitAgain(assertNotNull(b.kit))
            b.seen()
            assertTrue(b.api.confirmed.isEmpty() && b.api.shownAgain.isEmpty(), "$scene: a direct call on another step asks nothing")
            b.crashes.none()
        }
    }

    /** Attack: a call to show the kit again, made at the check, puts the kit back on its reveal, reads it or draws a group of it. */
    @Test
    fun showAgainAtTheCheckLeavesTheCheckReadsNothingAndDrawsNoGroup() {
        val b = PageBed(FakeScene.KIT_REVEAL)
        val groups = b.confirmFromReveal()
        val kit = assertNotNull(b.kit)
        val f = b.fields(IphoneKitRows.ENTRY)
        b.screens.rows
        f.forEachIndexed { i, id -> b.screens.typed(id, asTyped[i]) }
        val before = b.api.documents
        // The step offers no press back to the kit: the actions' function is called directly.
        b.screens.actions.showKitAgain(kit)
        b.screens.actions.showKitAgain(kit)
        b.seen()
        assertSame(kit, b.api.shownAgain.single(), "once, the kit of the call")
        assertEquals(KitStep.CONFIRM, assertNotNull(b.kit).step, "the engine leaves the kit at its check")
        for (n in 0 until 5) b.screens.rows
        assertEquals(before, b.api.documents, "nothing of the kit is read")
        assertTrue(b.all().none { r -> r is IphoneRow.Code || textsOf(r).any { t -> groups.any { t.contains(it) } } }, "no group is drawn")
        assertTrue(b.screens.form.keptTexts.values.none { t -> asTyped.any { t.contains(it.trim()) } }, "the fields are empty")
        assertTrue(b.holdsNoTypedGroup(), "the hold holds nothing typed")
        b.crashes.none()
    }

    /** Attack: a lock keeps the mark of an awaited retry, so a new kit's press is held by an engine call of the old one. */
    @Test
    fun aLockLetsAnAwaitedRetryGoSoANewKitsPressAsks() {
        val b = PageBed(FakeScene.VAULTS)
        b.settingsKit(fails = true)
        b.api.hold = CompletableDeferred()
        b.row<IphoneRow.Press>(IphoneKitRows.VAULT + "retry").tap.press(mapOf(IphoneKitRows.VAULT + "password" to typed))
        assertEquals(1, b.api.retried.size, "the bed: a retry awaited")
        b.m.lock()
        b.seen()
        b.m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        b.seen()
        b.settingsKit(fails = true)
        val fresh = assertNotNull(b.kit)
        assertEquals(KitStep.NOT_MADE, fresh.step, "the bed: a new kit not made")
        b.row<IphoneRow.Press>(IphoneKitRows.VAULT + "retry").tap.press(mapOf(IphoneKitRows.VAULT + "password" to typed))
        assertEquals(2, b.api.retried.size, "the new kit's press asks")
        assertSame(fresh, b.api.retried.last().first)
        assertNotNull(b.api.hold).complete(Unit)
        b.seen()
        b.crashes.none()
    }

    /** Attack: the open vault's kit keeps one key across a lock and an unlock, so a press kept from before still acts. */
    @Test
    fun theOpenVaultsKitHasTheOpeningsMarkInItsKey() {
        val b = PageBed(FakeScene.VAULTS)
        b.settingsKit(fails = true)
        val first = b.screens.rows.screenKey
        assertTrue(b.ids().all { it.startsWith(IphoneKitRows.VAULT) }, "the bed: the vault's kit")
        val kept = b.row<IphoneRow.Press>(IphoneKitRows.VAULT + "retry")
        b.m.lock()
        b.seen()
        b.m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        b.seen()
        b.settingsKit(fails = true)
        val second = b.screens.rows.screenKey
        assertTrue(first != second, "two openings, two keys: $first, $second")
        kept.tap.press(mapOf(IphoneKitRows.VAULT + "password" to typed))
        b.seen()
        assertTrue(b.api.retried.isEmpty(), "a press kept across a lock and an unlock is dropped")
        b.crashes.none()
    }

    /** Attack: the open vault's retry press asks nothing, asks for another kit or with another password; the vault's kit is drawn under its cover. */
    @Test
    fun theOpenVaultsKitRetriesAndIsCovered() {
        val b = PageBed(FakeScene.VAULTS)
        b.settingsKit(fails = true)
        val kit = assertNotNull(b.kit)
        b.faulty.fake.script.kitCommitFails = false
        b.row<IphoneRow.Press>(IphoneKitRows.VAULT + "retry").tap.press(mapOf(IphoneKitRows.VAULT + "password" to FakeScenes.PASSWORD))
        b.seen()
        val one = b.api.retried.single()
        assertSame(kit, one.first, "the kit at the tap")
        assertEquals(FakeScenes.PASSWORD, one.second)
        assertEquals(KitStep.REVEAL, assertNotNull(b.kit).step, "made")
        b.crashes.none()

        val c = PageBed(FakeScene.VAULTS)
        c.settingsKit(fails = false)
        assertEquals(KitStep.REVEAL, assertNotNull(c.kit).step, "the bed: the vault's reveal")
        c.screens.rows
        c.m.wentAway()
        c.m.returnedToForeground()
        assertTrue(c.m.kitCovered.value, "the bed: covered")
        assertEquals(listOf(IphoneKitRows.VAULT + "covered", IphoneKitRows.VAULT + "showAgain"), c.ids(), "only the cover")
        assertTrue(c.held().isEmpty(), "covered: the hold let go")
        c.crashes.none()
    }

    /** The picture row of the reveal under [p] drawn now. */
    private fun picture(b: PageBed, p: String = IphoneKitRows.ENTRY, list: IphoneRowList = b.screens.rows): IphoneRow.Picture =
        b.row<IphoneRow.Picture>(p + "picture", list)

    /** Attack: the row keeps the bytes past the hold's wipe, or the array it handed out keeps them. */
    @Test
    fun thePictureRowKeepsNothingPastTheHoldsWipe() {
        for (road in listOf("a lock", "the cover", "the kit's end", "the confirming")) {
            val b = PageBed(FakeScene.KIT_REVEAL)
            val kit = assertNotNull(b.kit)
            val pic = picture(b)
            val before = assertNotNull(pic.read(), "$road: the bed: bytes to draw")
            assertTrue(before.any { it != 0.toByte() }, "$road: the bed: not zeros")
            when (road) {
                "a lock" -> b.m.act { lock() }
                "the cover" -> {
                    b.m.wentAway()
                    b.m.returnedToForeground()
                    assertTrue(b.m.kitCovered.value, "the bed: covered")
                }
                "the kit's end" -> {
                    b.clock.now = assertNotNull(kit.idleLockAfterMs, "the bed: a limit")
                    b.m.tick()
                }
                else -> b.faulty.kit.proceedToConfirm(kit)
            }
            b.seen()
            b.screens.rows
            assertEquals(null, pic.read(), "$road: nothing to draw")
            assertTrue(before.all { it == 0.toByte() }, "$road: the array handed out is zeros")
            b.crashes.none()
        }
    }

    /** Attack: a row kept from an earlier kit draws the kit on show, or a row draws while the app is away or the kit covered. */
    @Test
    fun thePictureRowDrawsOnlyTheKitOnShow() {
        val o = PageBed(FakeScene.KIT_REVEAL)
        val old = assertNotNull(o.kit)
        val kept = picture(o)
        assertNotNull(kept.read(), "the bed: the earlier kit draws")
        o.faulty.kit.proceedToConfirm(old)
        o.seen()
        val now = o.newKitAfterThreeWrong()
        assertTrue(now !== old && now.step == KitStep.REVEAL, "the bed: a new kit on its reveal")
        val fresh = picture(o)
        assertNotNull(fresh.read(), "the bed: the kit on show draws")
        assertEquals(null, kept.read(), "a row of the earlier kit")
        o.crashes.none()

        val a = PageBed(FakeScene.KIT_REVEAL)
        val pic = picture(a)
        assertNotNull(pic.read(), "the bed: drawn")
        a.m.wentAway()
        assertEquals(null, pic.read(), "away")
        a.m.returnedToForeground()
        assertTrue(a.m.kitCovered.value, "the bed: covered")
        assertEquals(null, pic.read(), "covered")
        a.crashes.none()
    }

    /** Attack: the bytes are not the document's content, or a drawing or a read asks the engine again. */
    @Test
    fun thePictureRowAnswersTheDocumentsContentReadOnce() {
        var seenReveal = 0
        for ((what, b) in beds()) {
            val kit = assertNotNull(b.kit, what)
            if (kit.step != KitStep.REVEAL) continue
            seenReveal++
            val p = prefixOf(b)
            val doc = assertNotNull(b.api.inner.kit.kitDocument(kit), "$what: the bed: a document")
            val want = doc.qrPayload.encodeToByteArray()
            for (n in 0 until 5) {
                val pic = picture(b, p)
                for (k in 0 until 3) assertTrue(want.contentEquals(pic.read()), "$what: the document's content")
            }
            assertEquals(1, b.api.documents, "$what: the engine is read once")
            b.crashes.none()
        }
        assertEquals(2, seenReveal, "the beds: the journey's reveal and the vault's")
    }

    /** Attack: the content or a part of it reaches an id, a label or a row's text. */
    @Test
    fun noRowOfTheRevealSpellsThePicturesContent() {
        val b = PageBed(FakeScene.KIT_REVEAL)
        val stood = assertNotNull(b.kit)
        val mark = "Yr4w"
        val doc = marked(mark, stood.instance)
        b.doctor(KitStep.REVEAL, stood.email, stood.instance, doc)
        val content = doc.qrPayload
        val rows = b.all(b.doctoredList())
        val pic = assertIs<IphoneRow.Picture>(rows.single { it is IphoneRow.Picture })
        assertTrue(content.encodeToByteArray().contentEquals(pic.read()), "the bed: the content")
        assertEquals(null, pic.label, "not announced")
        assertTrue(textsOf(pic) == listOf(pic.id), "the picture row carries no text")
        assertTrue(rows.none { it.id.contains(mark) }, "in no id")
        assertTrue(rows.none { r -> textsOf(r).any { it.contains(content) || it.contains("Q$mark") || it.contains(mark + "q") } }, "in no text")
        assertTrue(rows.none { it.toString().contains(mark) }, "in no row's toString")
        b.crashes.none()
    }

    /** Attack: a picture row stands on another step, under the cover, or on either home of a kit off its reveal. */
    @Test
    fun aPictureRowStandsOnlyOnTheReveal() {
        for ((what, b) in beds()) {
            val step = assertNotNull(b.kit, what).step
            val pictures = b.all().filter { it is IphoneRow.Picture }
            if (step == KitStep.REVEAL) {
                assertEquals(1, pictures.size, "$what: one on the reveal")
                b.m.wentAway()
                b.m.returnedToForeground()
                assertTrue(b.m.kitCovered.value, "$what: the bed: covered")
                assertTrue(b.all().none { it is IphoneRow.Picture }, "$what: covered")
            } else {
                assertTrue(pictures.isEmpty(), "$what: none on $step")
            }
            b.crashes.none()
        }
        val v = PageBed(FakeScene.VAULTS)
        v.settingsKit(fails = false)
        v.confirmFromReveal()
        assertTrue(v.all().none { it is IphoneRow.Picture }, "the vault's confirming")
        v.crashes.none()
    }

    /** Attack: the not-drawn line is left on the reveal, or the picture stands out of its place. */
    @Test
    fun thePictureStandsWhereTheNotDrawnLineStood() {
        for ((what, b) in beds()) {
            val kit = assertNotNull(b.kit, what)
            if (kit.step != KitStep.REVEAL) continue
            val p = prefixOf(b)
            val ids = b.ids()
            assertEquals(revealIds(p, kit.instance), ids, what)
            val at = ids.indexOf(p + "picture")
            assertEquals(listOf(p + "groupsGap", p + "picture", p + "pictureGap"), ids.subList(at - 1, at + 2), what)
            assertTrue(ids.none { it.endsWith("notDrawn") }, "$what: no not-drawn line")
            b.crashes.none()
        }
    }

    /** Attack: the press goes on to the confirming while the app is busy. */
    @Test
    fun theRevealsPressAsksNothingWhileTheAppIsBusy() {
        val b = PageBed(FakeScene.KIT_REVEAL)
        val kit = assertNotNull(b.kit)
        val stood = assertIs<EntryScreen.Kit>(b.api.snapshot.entry)
        val s = b.api.snapshot
        b.screens.rows
        b.api.doctored = AppSnapshot(AppPhase.ENTRY, EntryScreen.Kit(assertNotNull(stood.flow), kit), null, null, s.instance, s.oldData, true)
        b.seen()
        b.screens.actions.proceedKitToConfirm(kit)
        b.row<IphoneRow.Press>(IphoneKitRows.ENTRY + "savedNext").tap.press(emptyMap())
        assertTrue(b.api.proceeded.isEmpty(), "busy: nothing asked")
        b.api.doctored = AppSnapshot(AppPhase.ENTRY, EntryScreen.Kit(assertNotNull(stood.flow), kit), null, null, s.instance, s.oldData, false)
        b.seen()
        b.row<IphoneRow.Press>(IphoneKitRows.ENTRY + "savedNext").tap.press(emptyMap())
        assertSame(kit, b.api.proceeded.single(), "not busy: asked once")
        b.crashes.none()
    }

    /** Attack: after the third wrong entry the old kit is drawn again, from an older read or a fresh one. */
    @Test
    fun theThirdWrongEntryVoidsTheKitAndNothingOfItIsReadOrDrawnAgain() {
        val b = PageBed(FakeScene.KIT_CONFIRM)
        for (round in 1..3) {
            val f = b.fields(IphoneKitRows.ENTRY)
            val marks = f.indices.map { "Jw" + round + "k" + it + "z" }
            b.screens.rows
            f.forEachIndexed { i, id -> b.screens.typed(id, marks[i]) }
            b.row<IphoneRow.Press>(IphoneKitRows.ENTRY + "confirm").tap.press(f.mapIndexed { i, id -> id to marks[i] }.toMap())
            b.seen()
            if (assertNotNull(b.kit).step != KitStep.CONFIRM) break
        }
        val kit = assertNotNull(b.kit)
        assertEquals(KitStep.NOT_MADE, kit.step, "the bed: the third wrong entry voids the kit")
        assertTrue(kit.checkFailed)
        val before = b.api.documents
        for (n in 0 until 5) b.screens.rows
        assertEquals(before, b.api.documents, "no read of the void kit over several drawings")
        assertNull(b.api.inner.kit.kitDocument(kit), "the engine gives nothing of it")
        assertTrue(b.all().none { it is IphoneRow.Code }, "no group of it is drawn")
        b.crashes.none()
    }

    /** Attack: the code row's label carries a group or the account's ID. */
    @Test
    fun theCodeRowsLabelCarriesNoGroupAndNoAccountId() {
        val b = PageBed(FakeScene.KIT_REVEAL)
        val stood = assertNotNull(b.kit)
        val doc = marked("Ux8n", stood.instance)
        b.doctor(KitStep.REVEAL, stood.email, stood.instance, doc)
        val label = b.row<IphoneRow.Code>(IphoneKitRows.ENTRY + "groups", b.doctoredList()).label.shown()
        assertTrue(doc.groups.none { label.contains(it) }, "no group")
        assertFalse(label.contains(doc.accountId), "not the account's ID")
        assertFalse(label.contains("Ux8n"), "nothing of the kit")
        b.crashes.none()
    }

    /** Attack: a row kept from the reveal answers the bytes once the engine left the reveal, before the model was told. */
    @Test
    fun aKeptPictureRowAnswersNothingOnceTheEngineLeftTheRevealUntold() {
        val b = PageBed(FakeScene.KIT_REVEAL)
        val kit = assertNotNull(b.kit)
        val kept = picture(b)
        val before = assertNotNull(kept.read(), "the bed: bytes to draw")
        b.faulty.kit.proceedToConfirm(kit)
        assertEquals(null, kept.read(), "the engine moved on, the model not yet told")
        b.seen()
        assertEquals(null, kept.read(), "the model told")
        assertTrue(before.all { it == 0.toByte() }, "the array handed out is zeros once the model was told")
        b.crashes.none()
    }

    /** The rows of a not-made kit under the journey's prefix, in their order. */
    private val notMadeIds = listOf("notMade", "notMadeGap", "naming", "password", "retry").map { IphoneKitRows.ENTRY + it }

    /** Attack: after the third wrong entry the page says the kit could not be saved, which is untrue there. */
    @Test
    fun afterTheThirdWrongEntryThePageAsksForTheMasterPasswordToMakeANewKit() {
        val b = PageBed(FakeScene.KIT_CONFIRM)
        for (round in 1..3) {
            val f = b.fields(IphoneKitRows.ENTRY)
            b.screens.rows
            b.row<IphoneRow.Press>(IphoneKitRows.ENTRY + "confirm").tap.press(f.mapIndexed { i, id -> id to "Tw" + round + "k" + i + "z" }.toMap())
            b.seen()
            if (assertNotNull(b.kit).step != KitStep.CONFIRM) break
        }
        val kit = assertNotNull(b.kit)
        assertTrue(kit.step == KitStep.NOT_MADE && kit.checkFailed, "the bed: the third wrong entry voids the kit")
        val line = b.row<IphoneRow.Line>(IphoneKitRows.ENTRY + "notMade")
        assertEquals(IphoneSentences.key(CopyKey.KIT_THREE_WRONG_ENTER_PASSWORD).shown(), line.text.shown())
        assertEquals(IphoneLineLook.PLAIN, line.look)
        assertEquals(notMadeIds, b.ids(), "the not-made step's rows, as on every not-made kit")
        val untrue = listOf(IphonePlaceholder.KIT_NOT_MADE, IphonePlaceholder.KIT_REPLACED_ELSEWHERE).map { IphoneSentences.placeholder(it).shown() }
        assertTrue(b.all().none { r -> textsOf(r).any { t -> untrue.any { t.contains(it) } } }, "no sentence that the kit could not be saved")
        b.crashes.none()
    }

    /** Attack: a kit voided by three wrong entries is said by its reason, here that a newer kit replaced it elsewhere. */
    @Test
    fun threeWrongEntriesAreSaidWhateverTheReasonOfTheKit() {
        val b = PageBed(FakeScene.KIT_NOT_MADE)
        val stood = assertIs<EntryScreen.Kit>(b.api.snapshot.entry)
        val k = KitScreen(KitReason.REPLACED_ELSEWHERE, KitStep.NOT_MADE, stood.kit.email, stood.kit.instance, emptyList(), 0, checkFailed = true)
        val s = b.api.snapshot
        val snap = AppSnapshot(AppPhase.ENTRY, EntryScreen.Kit(assertNotNull(stood.flow), k), null, null, s.instance, s.oldData, false)
        val list = IphoneKitRows.entry(b.screens.form, b.m, b.screens.rows.screenKey, { snap }, b.screens.actions)
        assertEquals(IphoneSentences.key(CopyKey.KIT_THREE_WRONG_ENTER_PASSWORD).shown(), b.row<IphoneRow.Line>(IphoneKitRows.ENTRY + "notMade", list).text.shown())
        val replaced = IphoneSentences.placeholder(IphonePlaceholder.KIT_REPLACED_ELSEWHERE).shown()
        assertTrue(b.all(list).none { r -> textsOf(r).any { it.contains(replaced) } }, "not the replaced-elsewhere sentence")
        assertEquals(notMadeIds, b.ids(list))
        b.crashes.none()
    }

    /** Attack: an ordinary check says that it came back after a lock, or its rows move for a line it does not have. */
    @Test
    fun anOrdinaryCheckHasNoLineOfACheckComeBack() {
        val journey = PageBed(FakeScene.KIT_CONFIRM)
        val vault = PageBed(FakeScene.VAULTS)
        vault.settingsKit(fails = false)
        vault.confirmFromReveal()
        for ((p, b) in listOf(IphoneKitRows.ENTRY to journey, IphoneKitRows.VAULT to vault)) {
            val kit = assertNotNull(b.kit)
            assertNull(kit.resumedLine, "$p: the bed: an ordinary check")
            val ids = b.ids()
            assertTrue(p + "resumed" !in ids && p + "titleLine" !in ids, "$p: $ids")
            assertEquals(confirmIds(p, kit), ids, p)
            b.crashes.none()
        }
    }

    /** Attack: the line above the check names a sentence of its own instead of the key the engine gives. */
    @Test
    fun theLineAboveACheckComeBackIsTheEnginesKey() {
        val b = PageBed(FakeScene.KIT_CONFIRM)
        val kit = assertNotNull(b.kit)
        assertEquals(KitStep.CONFIRM, kit.step, "the bed: the check")
        val stood = assertIs<EntryScreen.Kit>(b.api.snapshot.entry)
        val other = KitScreen(kit.reason, kit.step, kit.email, kit.instance, kit.groupsToType, kit.failedTries, resumedLine = CopyKey.KIT_EARLIER_NOT_CONFIRMED_VOID)
        val s = b.api.snapshot
        val snap = AppSnapshot(AppPhase.ENTRY, EntryScreen.Kit(assertNotNull(stood.flow), other), null, null, s.instance, s.oldData, false)
        val list = IphoneKitRows.entry(b.screens.form, b.m, b.screens.rows.screenKey, { snap }, b.screens.actions)
        val title = b.row<IphoneRow.Title>(IphoneKitRows.ENTRY + "resumed", list)
        assertEquals(IphoneSentences.key(CopyKey.KIT_EARLIER_NOT_CONFIRMED_VOID).shown(), title.text.shown())
        val ids = listOf(IphoneKitRows.ENTRY + "resumed", IphoneKitRows.ENTRY + "titleLine") + confirmIds(IphoneKitRows.ENTRY, other).drop(1)
        assertEquals(ids, b.ids(list))
        b.crashes.none()
    }

    /**
     * Attack: the new kit made after three wrong entries is drawn in another form than the lock screen's notice after
     * five wrong answers (a framed notice with a symbol or a tone's border, a line in red), or loses its words or its gap.
     */
    @Test
    fun theNewKitAfterThreeWrongEntriesTakesTheFormOfTheLockScreensNotice() {
        val b = PageBed(FakeScene.KIT_CONFIRM)
        val now = b.newKitAfterThreeWrong()
        assertEquals(CopyKey.KIT_NEW_AFTER_THREE_WRONG, now.earlierKitVoidLine, "the bed: the engine's key")
        val kitNotice = b.all().single { it.id == IphoneKitRows.ENTRY + "void" }
        val lock = PageBed(FakeScene.VAULTS)
        lock.faulty.fake.lock()
        lock.seen()
        val s = lock.api.snapshot
        val locked = assertNotNull(s.locked, "the bed: the lock screen")
        val snap = AppSnapshot(AppPhase.LOCKED, null, locked, null, s.instance, s.oldData, false, askNotice = AskNotice.ASK_LOCKED_AFTER_WRONG_ANSWERS)
        val lockList = IphoneLockRows.locked(lock.screens.form, lock.m, lock.screens.rows.screenKey, { snap }, lock.screens.actions)
        val lockNotice = lock.all(lockList).single { it.id == "lock.askLocked" }
        assertEquals(formOf(lockNotice), formOf(kitNotice), "the lock screen's form")
        val line = assertIs<IphoneRow.Line>(kitNotice)
        assertEquals(IphoneLineLook.PLAIN, line.look, "plain ink")
        assertNull(line.tile, "no tile")
        assertEquals(IphoneSentences.key(CopyKey.KIT_NEW_AFTER_THREE_WRONG).shown(), line.text.shown())
        val ids = b.ids()
        assertEquals(IphoneKitRows.ENTRY + "void", ids.firstOrNull(), "first, above the kit: $ids")
        assertEquals(IphoneKitRows.ENTRY + "voidGap", ids.getOrNull(ids.indexOf(IphoneKitRows.ENTRY + "void") + 1), "$ids")
        b.crashes.none()
        lock.crashes.none()
    }

    /**
     * Attack: the line above a new kit made after three wrong entries is not a status line, its key changes when the page
     * is drawn again (a screen reader would say it again), another line of the page is one, or the line of an earlier
     * kit that was never confirmed, which follows no entry of the person's, is one.
     */
    @Test
    fun theNewKitLineIsTheOnlyStatusLineOfThePageAndKeepsItsKey() {
        val b = PageBed(FakeScene.KIT_CONFIRM)
        b.newKitAfterThreeWrong()
        val void = IphoneKitRows.ENTRY + "void"
        val first = assertNotNull(b.row<IphoneRow.Line>(void).announceKey, "a status line")
        assertEquals(listOf(void), b.all().filter { it is IphoneRow.Line && it.announceKey != null }.map { it.id }, "the only one")
        b.seen()
        assertEquals(first, b.row<IphoneRow.Line>(void).announceKey, "the same key at the next drawing")

        val other = PageBed(FakeScene.KIT_CONFIRM)
        val kit = assertNotNull(other.kit)
        val stood = assertIs<EntryScreen.Kit>(other.api.snapshot.entry)
        val earlier = KitScreen(kit.reason, kit.step, kit.email, kit.instance, kit.groupsToType, kit.failedTries, earlierKitVoidLine = CopyKey.KIT_EARLIER_NOT_CONFIRMED_VOID)
        val s = other.api.snapshot
        val snap = AppSnapshot(AppPhase.ENTRY, EntryScreen.Kit(assertNotNull(stood.flow), earlier), null, null, s.instance, s.oldData, false)
        val list = IphoneKitRows.entry(other.screens.form, other.m, other.screens.rows.screenKey, { snap }, other.screens.actions)
        val line = other.row<IphoneRow.Line>(void, list)
        assertEquals(IphoneLineLook.ERROR, line.look, "the bed: the earlier kit's line")
        assertNull(line.announceKey, "the earlier kit's line is no status line")
        assertTrue(other.all(list).none { it is IphoneRow.Line && it.announceKey != null }, "no status line on its page")
        b.crashes.none()
        other.crashes.none()
    }

    /** How [r] is drawn: its kind, with its look, or its tone and what its frame holds. */
    private fun formOf(r: IphoneRow): String = when (r) {
        is IphoneRow.Line -> "line ${r.look} tile=${r.tile != null} status=${r.announceKey != null}"
        is IphoneRow.Notice -> "notice ${r.tone} announce=${r.announce} close=${r.dismiss != null} control=${r.action != null}"
        else -> "another kind of row"
    }
}
