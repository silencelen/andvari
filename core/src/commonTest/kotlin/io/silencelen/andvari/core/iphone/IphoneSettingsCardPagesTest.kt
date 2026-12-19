package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountSettingsApi
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.DeletionResult
import io.silencelen.andvari.core.app.DeletionScreen
import io.silencelen.andvari.core.app.PasswordChangeResult
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CompletableDeferred
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Settings' four cards (Two-step sign-in, Your devices, Change master password and Recovery) drawn as pages of Settings:
 * an open card is its own page, marked `settings.<card>`, that begins with a Back row and the card's inline title, draws
 * neither the card's Close nor Settings' own rows, and whose Back closes the card so that Settings stands again.
 */
class IphoneSettingsCardPagesTest {
    /** The engine's account settings, able to hold a change of the master password, or the account's deletion, unanswered. */
    private class HeldChange(val inner: AccountSettingsApi) : AccountSettingsApi by inner {
        var gate: CompletableDeferred<PasswordChangeResult>? = null

        override suspend fun changeMasterPassword(current: String, replacement: String): PasswordChangeResult {
            gate?.let { return it.await() }
            return inner.changeMasterPassword(current, replacement)
        }

        /** Where set, the account's deletion waits on it, so that a case can hold the deletion under way. */
        var deletionGate: CompletableDeferred<DeletionResult>? = null

        override suspend fun deleteAccount(screen: DeletionScreen, typedEmail: String, password: String, code: String?): DeletionResult {
            deletionGate?.let { return it.await() }
            return inner.deleteAccount(screen, typedEmail, password, code)
        }
    }

    /** The fake, whose account settings can hold the change. */
    private class Api(val fake: FakeAppApi) : AppApi by fake {
        val held = HeldChange(fake.settings)

        override val settings: AccountSettingsApi get() = held
    }

    /** One of Settings' four cards, named by the word its ids and its page carry. */
    private enum class Card(val word: String) {
        TWO_STEP("twoStep"),
        DEVICES("devices"),
        PASS_CHANGE("passChange"),
        RECOVERY("recovery");

        val root: String get() = "vault.settings.$word"
        val open: String get() = "$root.open"
        val back: String get() = "$root.back"
        val title: String get() = "$root.title"
        val close: String get() = "$root.close"
        val page: String get() = "$SETTINGS_PAGE.$word"
    }

    /** What a case found missing, gathered over every card so that one run names them all. */
    private class Misses {
        val said = ArrayList<String>()

        fun check(ok: Boolean, what: () -> String) {
            if (!ok) said += what()
        }

        fun miss(what: String) {
            said += what
        }

        fun none() {
            if (said.isNotEmpty()) fail(said.joinToString("\n"))
        }
    }

    private class Bed {
        val crashes = Crashes()
        val api = Api(fake(FakeScene.VAULTS))
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})

        init {
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun mark(): String = screens.rows.pageMark
        fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        fun ids(): List<String> = all().map { it.id }.filter { !it.startsWith("frame.") }
        fun row(id: String): IphoneRow? = all().singleOrNull { it.id == id }

        fun tap(id: String, typed: Map<String, String> = emptyMap()) {
            val press = row(id) as? IphoneRow.Press ?: fail("the bed: no press $id in ${ids()}")
            press.tap.press(typed)
            seen()
        }

        /** Settings from the list, its own page drawn with its email line. */
        fun openSettings() {
            tap(SETTINGS)
            assertTrue(m.settingsOnShow(), "the bed: Settings is on show")
            assertTrue(mark().endsWith(SETTINGS_PAGE), "the bed: Settings' own mark, seen ${mark()}")
            assertTrue(EMAIL in ids(), "the bed: Settings draws $EMAIL, seen ${ids()}")
        }

        /** Whether [card] is open: the engine's screen for three of them, the model's flag for Change password. */
        fun isOpen(card: Card): Boolean {
            val account = api.snapshot.account
            return when (card) {
                Card.TWO_STEP -> account?.twoStep != null
                Card.DEVICES -> account?.devices != null
                Card.PASS_CHANGE -> m.passwordChangeOpen
                Card.RECOVERY -> account?.recovery != null
            }
        }

        /** [card] opened by its press in Settings, the engine answering at once. */
        fun openCard(card: Card) {
            tap(card.open)
            assertTrue(isOpen(card), "the bed: ${card.word} is open after ${card.open}, seen ${ids()}")
        }

        /**
         * The account's deletion asked from Settings' card Delete account, held under way by [gate]; Settings is on show
         * with no card open.
         */
        fun deletionUnderWay(gate: CompletableDeferred<DeletionResult>) {
            val session = assertNotNull(api.fake.session, "the bed: a session")
            // The scene's shared vaults stand in the way; marked as going, they no longer do.
            for (v in session.account.vaults) v.purgeAtMs = 1L
            session.account.isOperator = false
            api.fake.publish()
            seen()
            tap(DELETION_OPEN)
            val screen = assertNotNull(api.snapshot.account?.deletion, "the bed: the deletion screen")
            assertTrue(assertNotNull(screen.plan, "the bed: the plan").canProceed, "the bed: no blocker")
            api.held.deletionGate = gate
            screens.actions.deleteAccount(screen.email, DELETION_WORD, null) {}
            seen()
            assertTrue(m.deletionUnderWay, "the bed: the deletion under way")
            assertTrue(mark().endsWith(SETTINGS_PAGE), "the bed: Settings' own mark during the deletion, seen ${mark()}")
        }

        /** The ids of the deletion's own rows drawn now. */
        fun deletionIds(): List<String> = ids().filter { it.startsWith(DELETION_ROOT) }
    }

    private companion object {
        const val SETTINGS = "vault.settings"
        const val SETTINGS_PAGE = "/page:settings"
        const val EMAIL = "vault.settings.email"
        const val GO = "vault.settings.passChange.change"
        const val CURRENT = "vault.settings.passChange.current"
        const val NEW = "vault.settings.passChange.new"
        const val AGAIN = "vault.settings.passChange.again"
        const val NEW_WORD = "amber-orbit-quill-58"
        const val CARDS_GAP = "vault.settings.cards.gap"
        const val DELETION_ROOT = "vault.settings.deletion."
        const val DELETION_OPEN = "vault.settings.deletion.open"
        const val DELETION_WORD = "word-sample-c"

        /** The cards in Settings' order. */
        val ORDER = listOf(Card.TWO_STEP, Card.DEVICES, Card.PASS_CHANGE, Card.RECOVERY)
    }

    /** A row as a message names it: its id, its kind, and the flag a case reads of it. */
    private fun seenOf(r: IphoneRow?): String = when (r) {
        null -> "no row"
        is IphoneRow.Title -> "${r.id} (Title, small=${r.small})"
        is IphoneRow.Back -> "${r.id} (Back, enabled=${r.enabled})"
        else -> "${r.id} (${r::class.simpleName})"
    }

    /** Attack: an open card drawn among Settings' rows, with no page of its own, no way back, a small title or its old Close. */
    @Test
    fun eachOpenCardIsDrawnAsItsOwnPageOfSettings() {
        val misses = Misses()
        for (card in ORDER) {
            val b = Bed()
            b.openSettings()
            b.openCard(card)
            val w = card.word
            val mark = b.mark()
            val rows = b.all()
            val ids = b.ids()
            misses.check(mark.endsWith(card.page)) { "$w: the page mark ends with ${card.page}, seen $mark" }
            val backs = rows.filter { it.id == card.back }
            misses.check(backs.size == 1) { "$w: exactly one row ${card.back}, seen ${backs.size} in $ids" }
            val back = backs.singleOrNull()
            if (back != null) {
                misses.check(back is IphoneRow.Back) { "$w: ${card.back} is a Back row, seen ${seenOf(back)}" }
                val next = rows.getOrNull(rows.indexOfFirst { it.id == card.back } + 1)
                misses.check(next is IphoneRow.Title && next.id == card.title && !next.small) {
                    "$w: the row after ${card.back} is the title ${card.title}, not small, seen ${seenOf(next)}"
                }
            }
            misses.check(card.close !in ids) { "$w: no row ${card.close} on the card's page, seen $ids" }
            misses.check(EMAIL !in ids) { "$w: no row $EMAIL on the card's page, seen $ids" }
            b.crashes.none()
        }
        misses.none()
    }

    /** Attack: a Back that leaves the card open, its page standing, or Settings' own rows undrawn after it. */
    @Test
    fun backClosesTheCardsPageAndSettingsStandsAgain() {
        val misses = Misses()
        for (card in ORDER) {
            val b = Bed()
            b.openSettings()
            b.openCard(card)
            val w = card.word
            val back = b.row(card.back) as? IphoneRow.Back
            if (back == null) {
                misses.miss("$w: no Back row ${card.back} on the card's page, seen ${seenOf(b.row(card.back))} in ${b.ids()}")
                continue
            }
            back.tap.press(emptyMap())
            b.seen()
            misses.check(!b.isOpen(card)) { "$w: closed by ${card.back}, seen it still open" }
            misses.check(b.mark().endsWith(SETTINGS_PAGE)) { "$w: the page mark ends with $SETTINGS_PAGE after ${card.back}, seen ${b.mark()}" }
            misses.check(card.open in b.ids()) { "$w: ${card.open} drawn after ${card.back}, seen ${b.ids()}" }
            b.crashes.none()
        }
        misses.none()
    }

    /** Attack: with two cards open, the later one in Settings' order drawn, or a Back that skips the other open card. */
    @Test
    fun twoOpenCardsDrawTheFirstInSettingsOrder() {
        val b = Bed()
        b.openSettings()
        b.openCard(Card.DEVICES)
        b.screens.actions.openTwoStep {}
        b.seen()
        assertTrue(b.isOpen(Card.TWO_STEP) && b.isOpen(Card.DEVICES), "the bed: twoStep and devices both open, seen ${b.ids()}")
        val misses = Misses()
        misses.check(b.mark().endsWith(Card.TWO_STEP.page)) { "twoStep over devices: the page mark ends with ${Card.TWO_STEP.page}, seen ${b.mark()}" }
        val back = b.row(Card.TWO_STEP.back) as? IphoneRow.Back
        if (back == null) {
            misses.miss("twoStep over devices: no Back row ${Card.TWO_STEP.back}, seen ${seenOf(b.row(Card.TWO_STEP.back))} in ${b.ids()}")
        } else {
            back.tap.press(emptyMap())
            b.seen()
            misses.check(b.mark().endsWith(Card.DEVICES.page)) { "devices after twoStep's Back: the page mark ends with ${Card.DEVICES.page}, seen ${b.mark()}" }
        }
        b.crashes.none()
        misses.none()
    }

    /** Attack: a way back off Change password while its change is awaited, so that the change runs out of sight. */
    @Test
    fun changePasswordsBackIsHeldWhileAChangeIsAwaited() {
        val b = Bed()
        b.openSettings()
        b.openCard(Card.PASS_CHANGE)
        val gate = CompletableDeferred<PasswordChangeResult>()
        b.api.held.gate = gate
        b.tap(GO, mapOf(CURRENT to FakeScenes.PASSWORD, NEW to NEW_WORD, AGAIN to NEW_WORD))
        assertTrue(b.m.passwordChangeUnderWay, "the bed: passChange's change is awaited")
        val back = b.row(Card.PASS_CHANGE.back)
        val held = assertIs<IphoneRow.Back>(back, "passChange: ${Card.PASS_CHANGE.back} is a Back row while the change is awaited, seen ${seenOf(back)}")
        assertFalse(held.enabled, "passChange: ${Card.PASS_CHANGE.back} is not enabled while the change is awaited, seen ${seenOf(held)}")
        gate.complete(PasswordChangeResult.WRONG_PASSWORD)
        b.seen()
        b.crashes.none()
    }

    /**
     * Attack: Settings' own page that still draws Two-step's small header, parts the four card rows, or draws no gap
     * before them, so that they fall into the section above them.
     */
    @Test
    fun theFourCardRowsStandTogetherAfterAGapInSettings() {
        val b = Bed()
        b.openSettings()
        val ids = b.ids()
        for (card in ORDER) {
            assertFalse(b.isOpen(card), "the bed: ${card.word} is closed, seen it open")
            assertTrue(card.open in ids, "the bed: Settings offers ${card.word}, seen no ${card.open} in $ids")
        }
        val misses = Misses()
        val rows = b.all().filter { !it.id.startsWith("frame.") }
        val wanted = ORDER.map { it.open }
        val first = rows.indexOfFirst { it.id == wanted.first() }
        val seenRun = if (first < 0) emptyList() else rows.drop(first).take(wanted.size).map { it.id }
        misses.check(seenRun == wanted) { "the four card rows stand next to each other in Settings' order $wanted, seen $seenRun" }
        val before = rows.getOrNull(first - 1)
        misses.check(before is IphoneRow.Gap && before.id == CARDS_GAP) {
            "the row right before ${wanted.first()} is the gap $CARDS_GAP (Gap), seen ${seenOf(before)}"
        }
        misses.check(Card.TWO_STEP.title !in ids) {
            "no row ${Card.TWO_STEP.title} while Settings' own page is drawn, seen ${seenOf(b.row(Card.TWO_STEP.title))}"
        }
        b.crashes.none()
        misses.none()
    }

    /** Attack: Two-step's row in Settings that reads as the words that show the card, not as its page's name. */
    @Test
    fun twoStepsRowNamesItsPage() {
        val b = Bed()
        b.openSettings()
        val row = b.row(Card.TWO_STEP.open)
        val press = assertIs<IphoneRow.Press>(row, "twoStep: ${Card.TWO_STEP.open} is a press in Settings, seen ${seenOf(row)}")
        val label = assertIs<IphoneText.Ph>(press.label, "twoStep: the label of ${Card.TWO_STEP.open} is a placeholder")
        assertEquals(
            IphonePlaceholder.TWO_STEP_TITLE,
            label.placeholder,
            "twoStep: the press ${Card.TWO_STEP.open} carries the words of TWO_STEP_TITLE, its page's name, not TWO_STEP_OPEN",
        )
        b.crashes.none()
    }

    /**
     * Attack: a card opened while the account's deletion is under way, by its press or by a direct call of the model's
     * open, so that the card's page stands over Settings' own and the running deletion and its rows go out of sight.
     */
    @Test
    fun noCardOpensOverADeletionUnderWay() {
        val misses = Misses()
        for (card in ORDER) {
            val b = Bed()
            b.openSettings()
            val gate = CompletableDeferred<DeletionResult>()
            b.deletionUnderWay(gate)
            val w = card.word
            val deletion = b.deletionIds()
            assertTrue(deletion.isNotEmpty(), "the bed: the deletion's rows drawn while it is under way, seen ${b.ids()}")
            assertFalse(b.isOpen(card), "the bed: $w is closed as the deletion runs")
            val row = b.row(card.open)
            if (row !is IphoneRow.Press) {
                misses.miss("$w: the press ${card.open} drawn while a deletion is under way, seen ${seenOf(row)}")
            } else {
                misses.check(!row.enabled) { "$w: the press ${card.open} not enabled while a deletion is under way, seen it enabled" }
            }
            // The call the card's press makes, made directly, so that a hold on the press alone does not keep it out.
            val call = when (card) {
                Card.TWO_STEP -> {
                    b.screens.actions.openTwoStep {}
                    "openTwoStep"
                }
                Card.DEVICES -> {
                    b.screens.actions.openDevices {}
                    "openDevices"
                }
                Card.PASS_CHANGE -> {
                    b.screens.actions.openPasswordChange()
                    "openPasswordChange"
                }
                Card.RECOVERY -> {
                    b.screens.actions.openRecovery {}
                    "openRecovery"
                }
            }
            b.seen()
            misses.check(!b.isOpen(card)) { "$w: $call leaves the card closed while a deletion is under way, seen it open" }
            misses.check(b.mark().endsWith(SETTINGS_PAGE)) { "$w: the page mark stays $SETTINGS_PAGE after $call during a deletion, seen ${b.mark()}" }
            val gone = deletion.filter { it !in b.ids() }
            misses.check(gone.isEmpty()) { "$w: the deletion's own rows stay drawn on Settings' page after $call, seen $gone no longer drawn" }
            misses.check(b.m.deletionUnderWay) { "$w: the deletion still under way after $call, seen it ended" }
            gate.complete(DeletionResult.WRONG_PASSWORD)
            b.seen()
            b.crashes.none()
        }
        misses.none()
    }
}
