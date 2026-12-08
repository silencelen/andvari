package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.KitScreen
import io.silencelen.andvari.core.app.KitStep
import io.silencelen.andvari.core.app.RecoveryChangeResult
import io.silencelen.andvari.core.app.engine.RestoredStopRig
import io.silencelen.andvari.core.app.engine.RestoredStopRig.STRONG
import io.silencelen.andvari.core.app.engine.RestoredStopRig.signUp
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Make a new kit on Settings' card Recovery over the real engine: the kit's page says why a kit was not made. */
class IphoneNewKitRealEngineTest {
    private val crypto = createCryptoProvider()

    private class RealBed(crypto: CryptoProvider) {
        val e = RestoredStopRig.env(crypto)
        val crashes = Crashes()
        val m: IphoneTrustModel
        val screens: IphoneScreens

        init {
            runBlocking { e.signUp() }
            m = model(e.app, crashes)
            screens = IphoneScreens(m, crashes.scope, {})
            seen()
        }

        fun seen() = m.onSnapshot(e.app.snapshot)
        fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        fun ids(): List<String> = all().map { it.id }
        fun row(id: String): IphoneRow = all().single { it.id == id }
        fun tap(id: String, typed: Map<String, String> = emptyMap()) {
            assertIs<IphoneRow.Press>(row(id), id).tap.press(typed)
            seen()
        }
        fun server() = e.instance.accounts.values.last()

        fun openCard() {
            if (SETTINGS in ids()) tap(SETTINGS)
            if (OPEN in ids()) tap(OPEN)
            assertTrue(MAKE_KIT in ids(), "the bed: the card is open: ${ids()}")
        }

        fun confirmVaultKit() = runBlocking {
            val kit = assertNotNull(e.app.snapshot.account?.kit)
            val doc = assertNotNull(e.app.kit.kitDocument(kit))
            e.app.kit.proceedToConfirm(kit)
            val confirm = assertNotNull(e.app.snapshot.account?.kit)
            assertEquals(KitConfirmResult.DONE, e.app.kit.confirmKit(confirm, confirm.groupsToType.map { doc.groups[it - 1] }))
            seen()
        }

        /** The text the card would draw for what is said in the recovery section now; null when nothing is. */
        fun recoverySaid(): String? = m.saidIn(e.app.snapshot, SaidSection.RECOVERY)?.let { IphoneSentences.said(it) }?.shown()

        fun nothingSaidOfTheKit(where: String) {
            assertTrue(ids().none { it == LINE || it == ENTRY_LINE || it == CARD_SAID }, "$where: ${ids()}")
        }

        /** A kit made in Settings taken to its check, then a lock and an unlock: the same check, back in the journey. */
        fun checkBackAfterALock(): KitScreen {
            openCard()
            tap(MAKE_KIT, mapOf(CARD_FIELD to STRONG))
            val kit = assertNotNull(e.app.snapshot.account?.kit, "the bed: a kit in Settings")
            assertEquals(KitStep.REVEAL, kit.step, "the bed: its reveal")
            e.app.kit.proceedToConfirm(kit)
            seen()
            assertEquals(KitStep.CONFIRM, e.app.snapshot.account?.kit?.step, "the bed: its check")
            screens.actions.lock()
            seen()
            assertEquals(AppPhase.LOCKED, e.app.snapshot.phase, "the bed: locked")
            m.run({ unlock(assertNotNull(snapshot.locked), STRONG) })
            seen()
            val back = assertIs<EntryScreen.Kit>(e.app.snapshot.entry, "the bed: the check before the vault").kit
            assertEquals(KitStep.CONFIRM, back.step, "the bed: the check")
            assertNotNull(back.resumedLine, "the bed: the engine says the check came back")
            return back
        }
    }

    private companion object {
        const val SETTINGS = "vault.settings"
        const val OPEN = "vault.settings.recovery.open"
        const val MAKE_KIT = "vault.settings.recovery.makeKit"
        const val CARD_FIELD = "vault.settings.recovery.password"
        const val CARD_SAID = "vault.settings.recovery.said"
        const val NOT_MADE = "vault.kit.notMade"
        const val LINE = "vault.kit.notMadeSaid"
        const val ENTRY_LINE = "kit.notMadeSaid"
        const val RETRY = "vault.kit.retry"
        const val KIT_FIELD = "vault.kit.password"
        const val WRONG_WORD = "wrong word 7"
    }

    /** Attack: a wrong password that leaves the kit's page with no word of why, or says it apart from the sentence it explains. */
    @Test
    fun aWrongPasswordIsSaidDirectlyUnderTheNotMadeSentence() {
        val b = RealBed(crypto)
        b.openCard()
        val piece = b.server().pieceId
        b.tap(MAKE_KIT, mapOf(CARD_FIELD to WRONG_WORD))
        assertEquals(KitStep.NOT_MADE, b.e.app.snapshot.account?.kit?.step, "the bed: the kit's page at not made")
        val said = assertNotNull(b.m.saidIn(b.e.app.snapshot, SaidSection.RECOVERY), "held for the recovery section")
        assertEquals(RecoveryChangeResult.WRONG_PASSWORD, said.result)
        val ids = b.ids()
        val at = ids.indexOf(NOT_MADE)
        assertTrue(at >= 0, "the not-made sentence: $ids")
        assertEquals(LINE, ids.getOrNull(at + 1), "directly after the sentence: $ids")
        assertEquals(1, ids.count { it == LINE }, "one line")
        val line = assertIs<IphoneRow.Line>(b.row(LINE))
        assertEquals(IphoneLineLook.ERROR, line.look)
        assertEquals(assertNotNull(IphoneSentences.said(said)).shown(), line.text.shown())
        assertEquals(piece, b.server().pieceId, "the old kit still stands on the server")
        b.crashes.none()
    }

    /** Attack: a line about a refusal left standing once the kit was made, or on the card after the kit was confirmed. */
    @Test
    fun theLineGoesOnceTheKitIsMadeAndTheCardSaysNothingAfterItIsConfirmed() {
        val b = RealBed(crypto)
        b.openCard()
        b.tap(MAKE_KIT, mapOf(CARD_FIELD to WRONG_WORD))
        assertTrue(LINE in b.ids(), "the bed: the line stands")
        b.tap(RETRY, mapOf(KIT_FIELD to STRONG))
        assertEquals(KitStep.REVEAL, b.e.app.snapshot.account?.kit?.step, "the kit is made")
        assertTrue(b.ids().isNotEmpty(), "the kit is shown")
        b.nothingSaidOfTheKit("at the reveal")
        assertNull(b.recoverySaid(), "nothing held for the card")
        b.confirmVaultKit()
        assertNull(b.e.app.snapshot.account?.kit, "the bed: the kit is confirmed")
        b.nothingSaidOfTheKit("back on Settings")
        b.openCard()
        b.nothingSaidOfTheKit("the card open again")
        b.crashes.none()
    }

    /**
     * Attack: a refusal drawn again after a lock and an unlock. The model holds what was said through its own lock and
     * shows it nowhere on the lock screen; the unlock is an ask of the model, and every ask lets go of what was said.
     */
    @Test
    fun aLockAndAnUnlockLeaveNothingStale() {
        val b = RealBed(crypto)
        b.openCard()
        val piece = b.server().pieceId
        b.tap(MAKE_KIT, mapOf(CARD_FIELD to WRONG_WORD))
        val text = assertNotNull(b.recoverySaid(), "the bed: a refusal held")
        b.screens.actions.lock()
        b.seen()
        assertEquals(AppPhase.LOCKED, b.e.app.snapshot.phase, "the bed: locked")
        assertEquals(SaidSection.RECOVERY, b.m.said.value?.section, "held through the model's own lock")
        b.nothingSaidOfTheKit("on the lock screen")
        assertTrue(b.all().none { r -> r is IphoneRow.Line && r.text.shown() == text }, "not drawn on the lock screen")
        b.m.run({ unlock(assertNotNull(snapshot.locked), STRONG) })
        b.seen()
        assertTrue(b.e.app.snapshot.phase != AppPhase.LOCKED, "the bed: unlocked")
        assertNull(b.m.said.value, "the unlock let it go")
        b.nothingSaidOfTheKit("after the unlock")
        assertTrue(b.all().none { r -> r is IphoneRow.Line && r.text.shown() == text }, "not drawn after the unlock")
        assertEquals(piece, b.server().pieceId, "the old kit still works")
        b.crashes.none()
    }

    /** Attack: a check come back after a lock looks like any check, or the groups sentence is lost under its title. */
    @Test
    fun aCheckBackAfterALockSaysSoInItsTitle() {
        val b = RealBed(crypto)
        val back = b.checkBackAfterALock()
        val p = IphoneKitRows.ENTRY
        val want = listOf("resumed", "titleLine") + listOfNotNull("tries".takeIf { back.failedTries > 0 }) +
            List(back.groupsToType.size) { "group$it" } + listOf("confirm")
        assertEquals(want.map { p + it }, b.ids().filter { !it.startsWith("frame.") })
        val title = assertIs<IphoneRow.Title>(b.row(p + "resumed"))
        assertEquals(IphoneSentences.key(CopyKey.KIT_CHECK_RESUMED).shown(), title.text.shown())
        val line = assertIs<IphoneRow.Line>(b.row(p + "titleLine"))
        assertEquals(IphoneSentences.line(assertNotNull(back.confirmLine)).shown(), line.text.shown())
        assertEquals(IphoneLineLook.PLAIN, line.look)
        val fields = List(back.groupsToType.size) { p + "group$it" }
        for (id in fields) assertEquals(IphoneInputKind.NO_LEARN, assertIs<IphoneRow.Input>(b.row(id)).kind, id)
        val confirm = assertIs<IphoneRow.Press>(b.row(p + "confirm"))
        assertEquals(IphonePressStyle.MAIN, confirm.style)
        assertEquals(fields, confirm.sends)
        b.crashes.none()
    }

    /** Attack: a check come back after a lock draws the kit, or a way back to it. */
    @Test
    fun aCheckBackAfterALockDrawsNothingOfTheKitAndNoWayToIt() {
        val b = RealBed(crypto)
        b.checkBackAfterALock()
        val rows = b.all().filter { !it.id.startsWith("frame.") }
        assertTrue(rows.none { it is IphoneRow.Code }, "no group of the kit")
        assertTrue(rows.none { it is IphoneRow.Picture }, "no picture of the kit")
        assertEquals(listOf(IphoneKitRows.ENTRY + "confirm"), rows.filterIsInstance<IphoneRow.Press>().map { it.id }, "no press but the confirm")
        assertTrue(b.all().none { it.id.endsWith("showAgain") }, "no way to show the kit again")
        b.crashes.none()
    }
}
