package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.ForgetServerCheck
import io.silencelen.andvari.core.app.InstanceApi
import io.silencelen.andvari.core.app.InstanceCardState
import io.silencelen.andvari.core.app.InstanceSnapshot
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The engine's fake, keeping every forgetting asked of it (each answered done): its check is [standIn] where [useStandIn];
 * the content's state says busy while [contentBusy]; [over] is the snapshot read in place of the fake's where set. The
 * engine's own snapshots never reach the model: only what a case hands with [ListBed.seen] does.
 */
private class ListForgetRecorder(val inner: FaultyEngine) : AppApi by inner {
    val plain = ArrayList<InstanceSnapshot>()
    val confirmed = ArrayList<ForgetServerCheck>()
    var useStandIn = false
    var standIn: ForgetServerCheck? = null
    var over: AppSnapshot? = null
    var contentBusy = false
    private var wrapped: BusyContent? = null

    inner class BusyContent(val within: VaultContent) : VaultContent by within {
        override val state: ContentState get() = if (contentBusy) busyContentState(within.state) else within.state
    }

    /** The same content of the engine, handed as another object from now on. */
    fun newContent() {
        wrapped = null
    }

    override val content: VaultContent?
        get() {
            val c = inner.content ?: return null
            val w = wrapped
            return if (w != null && w.within === c) w else BusyContent(c).also { wrapped = it }
        }

    override val snapshot: AppSnapshot get() = over ?: inner.snapshot

    override val snapshots: StateFlow<AppSnapshot> = MutableStateFlow(inner.snapshot)

    override val instance: InstanceApi = object : InstanceApi by inner.instance {
        override suspend fun forgetServer(instance: InstanceSnapshot): PlainResult {
            plain += instance
            return PlainResult.DONE
        }

        override suspend fun forgetServerConfirmed(check: ForgetServerCheck): PlainResult {
            confirmed += check
            return PlainResult.DONE
        }

        override fun forgetServerCheck(instance: InstanceSnapshot): ForgetServerCheck? =
            if (useStandIn) standIn else inner.instance.forgetServerCheck(instance)
    }
}

/** The iPhone's model and screens over an open vault whose server's card is [scene]'s, on a clock the case sets. */
private class ListBed(scene: FakeScene) {
    val crashes = Crashes()
    val faulty = FaultyEngine(fake(scene))
    val api = ListForgetRecorder(faulty)
    var t = 5_000L
    val m = model(api, crashes, clock = { t })
    val screens = IphoneScreens(m, crashes.scope, {})
    val actions: IphoneActions get() = screens.actions

    fun seen() = m.onSnapshot(api.snapshot)

    fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }

    fun ids(): List<String> = all().map { it.id }.filter { !it.startsWith("frame.") }

    fun forgetIds(): List<String> = ids().filter { it.startsWith(F) }

    fun cardIds(): List<String> = ids().filter { it.startsWith(CARD) }

    inline fun <reified T : IphoneRow> row(id: String): T = assertIs<T>(all().single { it.id == id }, id)

    fun press(id: String) = row<IphoneRow.Press>(id).tap.press(emptyMap())

    fun asked(): Int = api.plain.size + api.confirmed.size

    fun instance(): InstanceSnapshot = assertNotNull(api.snapshot.instance, "the bed: a server on show")

    fun fakeContent(): FakeVaultContent = assertNotNull(faulty.fake.fakeContent, "the bed: the vault is open")

    fun bare(): Boolean = IphoneVaultRows.shows(m.placeOf(api.snapshot), api.snapshot) && ids().contains(IphoneVaultRows.SEARCH)

    /** An item of the open vault: the first one there, else one saved for the case. */
    fun itemId(): String {
        m.contentState.value?.items?.firstOrNull()?.let { return it.itemId }
        val saved = runBlocking { fakeContent().saveLogin(null, LoginInput("kept", "me", "", listOf("https://kept.test"), "", "", false), null) }
        assertEquals(ActionResult.Ok, saved, "the bed: an item, sent")
        return assertNotNull(m.contentState.value?.items?.firstOrNull(), "the bed: an item").itemId
    }

    /** The question opened by its press, with no snapshot handed after it. */
    fun open() {
        press(FORGET)
        assertNotNull(actions.forgetServerAsked, "the bed: the question is open")
    }

    companion object {
        const val CARD = "vault.card."
        const val CARD_NOT_DRAWN = "vault.card.notDrawn"
        const val F = "vault.card.forget."
        const val FORGET = "vault.card.forget.forget"
        const val Q_TITLE = "vault.card.forget.title"
        const val Q_NAME = "vault.card.forget.name"
        const val Q_ORIGIN = "vault.card.forget.origin"
        const val Q_LINE = "vault.card.forget.line."
        const val Q_BACKUP = "vault.card.forget.backup"
        const val YES = "vault.card.forget.yes"
        const val CANCEL = "vault.card.forget.cancel"
        const val HOLD = IphoneTrustModel.SIGN_OUT_SECOND_YES_HOLD_MS

        val ENDED = listOf(FakeScene.CARD_STOPPED, FakeScene.CARD_DAMAGED)

        /** A check that needs the person's confirmation, with no backup file to offer. */
        fun confirming() = ForgetServerCheck("https://stopped.example", true, 3, false)

        /** A check that needs the person's confirmation and offers a backup file. */
        fun offeringBackup() = ForgetServerCheck("https://stopped.example", true, 3, true)
    }
}

/** A step that puts a page over the open vault, and the step back, each with no snapshot handed after it. */
private class Over(val what: String, val away: (ListBed) -> Unit, val back: (ListBed) -> Unit)

private val overs = listOf(
    Over(
        "an item's page",
        { b ->
            val id = b.itemId()
            b.actions.openItem(id)
            assertNotNull(b.m.itemOnShow.value, "the bed: the item's page")
        },
        { b -> b.actions.closeItem() },
    ),
    Over(
        "a new item",
        { b ->
            b.actions.askAddKinds()
            b.actions.openAddingItem("login")
            assertNotNull(b.m.addingOnShow(), "the bed: the new item's editor")
        },
        { b ->
            val number = assertNotNull(b.m.addingOnShow()).number
            b.actions.askLeaveAddingItem(number)
            b.actions.leaveAddingItem(number)
        },
    ),
    Over("Settings", { b -> b.actions.openSettings(); assertTrue(b.m.settingsOnShow(), "the bed: Settings") }, { b -> b.actions.closeSettings() }),
    Over("Sharing", { b -> b.actions.openSharing(); assertTrue(b.m.sharingOnShow(), "the bed: Sharing") }, { b -> b.actions.closeSharing() }),
    Over(
        "the import's first page",
        { b -> b.actions.openImportSource(); assertTrue(b.m.importSourceOnShow(), "the bed: the import's first page") },
        { b -> b.actions.closeImportSource() },
    ),
    Over("Password health", { b -> b.actions.openHealth(); assertTrue(b.m.healthOnShow(), "the bed: Password health") }, { b -> b.actions.closeHealth() }),
    Over(
        "the Trash",
        { b ->
            b.actions.openTrash {}
            assertNotNull(b.m.contentState.value?.trash, "the bed: the Trash")
        },
        { b -> b.actions.closeTrash() },
    ),
)

/**
 * "Forget this server" on the server's card above the open vault, for a server that stopped or whose record is
 * damaged: drawn only while nothing is over the vault's own page, acting once for the server whose question was drawn.
 */
class IphoneListCardForgetTest {
    /** Attack: no way to forget, the check's lines missing or after the yes, a yes before its hold, twice, or a dead cancel. */
    @Test
    fun aStoppedOrDamagedCardOffersForgetThisServer() {
        for (scene in ListBed.ENDED) {
            val b = ListBed(scene)
            assertTrue(b.bare(), "$scene: the bed: the vault open")
            val check = ListBed.confirming()
            b.api.useStandIn = true
            b.api.standIn = check
            assertFalse(b.ids().contains(ListBed.CARD_NOT_DRAWN), "$scene: no quiet line in the press's place")
            val opening = b.row<IphoneRow.Press>(ListBed.FORGET)
            assertTrue(opening.enabled, "$scene: the press is drawn on")
            assertEquals(IphonePressStyle.SECOND, opening.style, "$scene")
            assertEquals(listOf(ListBed.FORGET), b.forgetIds(), "$scene: closed")
            assertEquals(ListBed.FORGET, b.cardIds().last(), "$scene: the press closes the card")
            b.open()
            val lineIds = listOf(ListBed.Q_LINE + 1, ListBed.Q_LINE + 2)
            assertEquals(listOf(ListBed.Q_TITLE, ListBed.Q_NAME, ListBed.Q_ORIGIN) + lineIds + ListBed.YES + ListBed.CANCEL, b.forgetIds(), "$scene: the question")
            val keptYes = b.row<IphoneRow.Press>(ListBed.YES)
            assertEquals(IphonePressStyle.DANGER, keptYes.style, "$scene")
            keptYes.tap.press(emptyMap())
            assertEquals(0, b.asked(), "$scene: no yes before its hold")
            b.t += ListBed.HOLD
            b.press(ListBed.YES)
            assertSame(check, b.api.confirmed.single(), "$scene: that check confirmed once")
            assertTrue(b.api.plain.isEmpty(), "$scene: not the plain road")
            val ask = b.actions.forgetServerAsked
            keptYes.tap.press(emptyMap())
            if (ask != null) b.actions.forgetServer(ask) {}
            assertEquals(1, b.asked(), "$scene: a second yes asks nothing")
            b.crashes.none()

            val c = ListBed(scene)
            c.open()
            c.press(ListBed.CANCEL)
            assertNull(c.actions.forgetServerAsked, "$scene: cancel closes it")
            assertEquals(listOf(ListBed.FORGET), c.forgetIds(), "$scene: closed again")
            assertEquals(0, c.asked(), "$scene: nothing forgotten")
            c.crashes.none()
        }
    }

    /** Attack: a page over the vault leaves the question standing undrawn, and it comes back with its hold spent. */
    @Test
    fun aPageOverTheVaultWithNoSnapshotBetweenClosesTheQuestion() {
        for (scene in ListBed.ENDED) {
            for (o in overs) {
                val b = ListBed(scene)
                b.open()
                b.t += ListBed.HOLD
                val keptYes = b.row<IphoneRow.Press>(ListBed.YES)
                val ask = assertNotNull(b.actions.forgetServerAsked)
                o.away(b)
                assertNull(b.actions.forgetServerAsked, "$scene ${o.what}: no question stands")
                assertTrue(b.forgetIds().isEmpty(), "$scene ${o.what}: nothing of it drawn: ${b.ids()}")
                b.t += 10 * ListBed.HOLD
                o.back(b)
                assertTrue(b.bare(), "$scene ${o.what}: the bed: back")
                assertNull(b.actions.forgetServerAsked, "$scene ${o.what}: back: no question")
                assertEquals(listOf(ListBed.FORGET), b.forgetIds(), "$scene ${o.what}: back: the closed press")
                keptYes.tap.press(emptyMap())
                b.actions.forgetServer(ask) {}
                assertEquals(0, b.asked(), "$scene ${o.what}: a kept yes forgets nothing")
                assertEquals(AppPhase.UNLOCKED, b.api.snapshot.phase, "$scene ${o.what}: still open")
                b.crashes.none()
            }
        }
    }

    /** Attack: a new content leaves the question standing over it with its hold spent. */
    @Test
    fun aNewContentClosesTheQuestion() {
        for (scene in ListBed.ENDED) {
            val b = ListBed(scene)
            b.open()
            b.t += ListBed.HOLD
            val keptYes = b.row<IphoneRow.Press>(ListBed.YES)
            val ask = assertNotNull(b.actions.forgetServerAsked)
            b.api.newContent()
            b.seen()
            assertNull(b.actions.forgetServerAsked, "$scene: no question stands")
            assertEquals(listOf(ListBed.FORGET), b.forgetIds(), "$scene: the closed press")
            keptYes.tap.press(emptyMap())
            b.actions.forgetServer(ask) {}
            assertEquals(0, b.asked(), "$scene: a kept yes forgets nothing")
            b.crashes.none()
        }
    }

    /** Attack: a page over the vault draws the press, or a direct call opens the question there. */
    @Test
    fun underAPageTheCardKeepsItsQuietLine() {
        val pages = overs.filter { it.what == "Settings" || it.what == "Sharing" || it.what == "an item's page" }
        assertEquals(3, pages.size, "the bed: three pages")
        for (scene in ListBed.ENDED) {
            for (o in pages) {
                val b = ListBed(scene)
                o.away(b)
                assertTrue(b.ids().contains(ListBed.CARD_NOT_DRAWN), "$scene ${o.what}: the quiet line: ${b.ids()}")
                assertTrue(b.forgetIds().isEmpty(), "$scene ${o.what}: no press")
                assertTrue(b.ids().none { it.startsWith(IphoneVaultRows.SETTINGS_SERVER_FORGET) }, "$scene ${o.what}: no Forget in Settings")
                b.actions.askToForgetServer(b.instance())
                assertNull(b.actions.forgetServerAsked, "$scene ${o.what}: a direct call opens nothing")
                assertEquals(0, b.asked(), "$scene ${o.what}: nothing forgotten")
                b.crashes.none()
            }
        }
    }

    /** Attack: the question survives a changed card, and its kept yes forgets the server of another card. */
    @Test
    fun anotherCardClosesTheQuestion() {
        for (scene in ListBed.ENDED) {
            val b = ListBed(scene)
            b.open()
            b.t += ListBed.HOLD
            val keptYes = b.row<IphoneRow.Press>(ListBed.YES)
            val ask = assertNotNull(b.actions.forgetServerAsked)
            val s = b.api.snapshot
            val on = b.instance()
            b.api.over = AppSnapshot(AppPhase.UNLOCKED, null, null, s.account, InstanceSnapshot(on.label, on.card, on.details), s.oldData, false)
            b.seen()
            assertNull(b.actions.forgetServerAsked, "$scene: no question stands")
            keptYes.tap.press(emptyMap())
            b.actions.forgetServer(ask) {}
            b.t += ListBed.HOLD
            b.actions.forgetServer(ask) {}
            assertEquals(0, b.asked(), "$scene: a kept yes forgets nothing")
            b.crashes.none()
        }
    }

    /** Attack: while the content is busy the presses act, or the question is left with no way out once it is free. */
    @Test
    fun aBusyContentHoldsThePressesUntilItIsFree() {
        for (scene in ListBed.ENDED) {
            val b = ListBed(scene)
            b.api.contentBusy = true
            assertFalse(b.row<IphoneRow.Press>(ListBed.FORGET).enabled, "$scene: busy: the press is drawn off")
            b.press(ListBed.FORGET)
            b.actions.askToForgetServer(b.instance())
            assertNull(b.actions.forgetServerAsked, "$scene: busy: the question does not open")
            b.api.contentBusy = false
            assertTrue(b.row<IphoneRow.Press>(ListBed.FORGET).enabled, "$scene: free: the press is drawn on")
            b.open()
            b.t += ListBed.HOLD
            val ask = assertNotNull(b.actions.forgetServerAsked)
            b.api.contentBusy = true
            assertFalse(b.row<IphoneRow.Press>(ListBed.YES).enabled, "$scene: busy: the yes is drawn off")
            assertFalse(b.row<IphoneRow.Press>(ListBed.CANCEL).enabled, "$scene: busy: cancel is drawn off")
            b.press(ListBed.YES)
            b.actions.forgetServer(ask) {}
            assertEquals(0, b.asked(), "$scene: busy: the yes forgets nothing")
            assertSame(ask, b.actions.forgetServerAsked, "$scene: busy: the question stays")
            b.api.contentBusy = false
            assertTrue(b.row<IphoneRow.Press>(ListBed.YES).enabled, "$scene: free: the yes is drawn on")
            assertTrue(b.row<IphoneRow.Press>(ListBed.CANCEL).enabled, "$scene: free: cancel is drawn on")
            b.press(ListBed.YES)
            assertEquals(1, b.asked(), "$scene: free: the yes forgets once")
            b.crashes.none()

            val c = ListBed(scene)
            c.open()
            c.api.contentBusy = true
            c.api.contentBusy = false
            c.press(ListBed.CANCEL)
            assertNull(c.actions.forgetServerAsked, "$scene: free: cancel closes it")
            c.crashes.none()
        }
    }

    /** Attack: a backup offered leaves no press to it, no yes, or the question standing over the export. */
    @Test
    fun aBackupOfferedOpensTheExportAndClosesTheQuestion() {
        for (scene in ListBed.ENDED) {
            val b = ListBed(scene)
            b.api.useStandIn = true
            b.api.standIn = ListBed.offeringBackup()
            b.open()
            assertEquals(
                listOf(ListBed.Q_TITLE, ListBed.Q_NAME, ListBed.Q_ORIGIN, ListBed.Q_LINE + 1, ListBed.Q_BACKUP, ListBed.Q_LINE + 2, ListBed.YES, ListBed.CANCEL),
                b.forgetIds(), "$scene: the backup press under the first line, and the yes",
            )
            b.t += ListBed.HOLD
            val keptYes = b.row<IphoneRow.Press>(ListBed.YES)
            val ask = assertNotNull(b.actions.forgetServerAsked)
            b.press(ListBed.Q_BACKUP)
            assertNotNull(b.m.contentState.value?.exporting, "$scene: the export opens")
            assertNull(b.actions.forgetServerAsked, "$scene: no question over the export")
            keptYes.tap.press(emptyMap())
            assertEquals(0, b.asked(), "$scene: under the export a kept yes forgets nothing")
            b.actions.closeExport()
            assertTrue(b.bare(), "$scene: the bed: back")
            assertNull(b.actions.forgetServerAsked, "$scene: back: no question")
            assertEquals(listOf(ListBed.FORGET), b.forgetIds(), "$scene: back: the closed press")
            b.t += 10 * ListBed.HOLD
            keptYes.tap.press(emptyMap())
            b.actions.forgetServer(ask) {}
            assertEquals(0, b.asked(), "$scene: a kept yes forgets nothing")
            b.crashes.none()
        }
    }

    /** Attack: a moved card or a changed kind gains a press here before its own is drawn. */
    @Test
    fun aMovedOrKindChangedCardKeepsItsQuietLine() {
        for (scene in listOf(FakeScene.CARD_MOVED, FakeScene.CARD_MOVE_ALREADY_PINNED, FakeScene.CARD_KIND_CHANGED, FakeScene.CARD_KIND_CHANGE_PUT_OFF)) {
            val b = ListBed(scene)
            assertTrue(b.bare(), "$scene: the bed: the vault open")
            val card = b.instance().card
            assertTrue(card is InstanceCardState.Moved || card is InstanceCardState.KindChanged, "$scene: the bed: the card")
            assertEquals(ListBed.CARD_NOT_DRAWN, b.cardIds().last(), "$scene: the quiet line")
            assertTrue(b.forgetIds().isEmpty(), "$scene: no press")
            b.actions.askToForgetServer(b.instance())
            assertNull(b.actions.forgetServerAsked, "$scene: a direct call opens nothing")
            b.crashes.none()
        }
    }
}
