package io.silencelen.andvari.app.trust

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.ForgetUnknownDeletion
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The forgetting after a deletion whose outcome is not known, over a copy stopped at a jump of the server's counter:
 * its confirmation asks about the backup file first, with the way to the backup screen while the vault is open.
 */
class RestoredStopForgetUnknownTest {
    private fun at(stopped: Boolean): Pair<FakeAppApi, TrustModel> {
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.DELETION_OUTCOME_UNKNOWN)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L })
        m.onSnapshot(api.snapshot)
        if (stopped) {
            api.script.jumpStopsTheCopy()
            m.onSnapshot(api.snapshot)
        }
        return api to m
    }

    private fun keys(lines: List<UiText>): List<String> = lines.map { it.shown() }

    private fun shownOf(vararg lines: io.silencelen.andvari.core.app.CopyLine): List<String> = lines.map { UiText.of(it).shown() }

    private fun src(name: String) = File("src/main/kotlin/io/silencelen/andvari/app/trust/$name").readText()

    @Test
    fun confirmingOverAStoppedCopyAsksAboutTheBackupFileFirstThenConfirmsThenCountsTheUnsent() {
        val (_, m) = at(stopped = true)
        val check = assertNotNull(m.forgetUnknownCheck())
        assertTrue(check.restoredStop)
        assertEquals(CopyKey.RESTORED_KEEP_SAVES_FORGET_ACCOUNT, check.restoredLine?.key)
        assertEquals(CopyKey.DELETION_UNKNOWN_FORGET_CONFIRM, check.confirmLine.key)
        assertEquals(CopyKey.DELETION_UNKNOWN_FORGET_ALL_SENT, check.unsentLine.key)
        val restored = assertNotNull(check.restoredLine)
        assertEquals(shownOf(restored, check.confirmLine, check.unsentLine), keys(forgetUnknownLines(check, confirming = true)))
    }

    @Test
    fun confirmingOverACopyNotStoppedIsAsItWas() {
        val (_, m) = at(stopped = false)
        val check = assertNotNull(m.forgetUnknownCheck())
        assertFalse(check.restoredStop)
        assertNull(check.restoredLine)
        assertEquals(shownOf(check.confirmLine, check.unsentLine), keys(forgetUnknownLines(check, confirming = true)))
    }

    @Test
    fun notConfirmingSaysNothingStoppedOrNot() {
        for (stopped in listOf(true, false)) {
            val (_, m) = at(stopped)
            val check = assertNotNull(m.forgetUnknownCheck())
            assertEquals(emptyList(), forgetUnknownLines(check, confirming = false))
        }
    }

    @Test
    fun theBackupIsOfferedOnlyWhereTheCheckCarriesTheStopAndTheVaultIsOpen() {
        // Open: the deletion's section.
        val (api, m) = at(stopped = true)
        val open = assertNotNull(m.forgetUnknownCheck())
        assertNotNull(m.content.value, "the vault is open")
        assertTrue(forgetUnknownOffersBackup(open, m.content.value != null))

        // Not stopped: nothing to ask about.
        val (_, twin) = at(stopped = false)
        assertFalse(forgetUnknownOffersBackup(twin.forgetUnknownCheck(), twin.content.value != null))

        // Locked: the copy is not open.
        m.act { lock() }
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.LOCKED, api.snapshot.phase)
        val locked = assertNotNull(m.forgetUnknownCheck())
        assertTrue(locked.restoredStop)
        assertNull(m.content.value, "the vault is closed")
        assertFalse(forgetUnknownOffersBackup(locked, m.content.value != null))

        // The first screen: the account is gone, so is the check.
        m.askToForgetUnknownDeletion()
        assertEquals(PlainResult.DONE, runBlocking { api.forgetAfterUnknownDeletion(locked) })
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.ENTRY, api.snapshot.phase)
        val none = m.forgetUnknownCheck()
        assertNull(none)
        assertFalse(forgetUnknownOffersBackup(none, m.content.value != null))
    }

    @Test
    fun theOfferDrawsTheBackupRightUnderTheRestoredLineAndItsButtonForgetsAndClosesNothing() {
        val fn = src("EarlierAccountScreens.kt").substringAfter("internal fun ForgetUnknownDeletionOffer(").substringBefore("\n}\n")
        val lines = fn.indexOf("forgetUnknownLines(check, confirming = asked === check)")
        val button = fn.indexOf("Placeholder.EXPORT_BACKUP")
        assertTrue(lines >= 0 && lines < button, "after the lines' start, the backup button")
        assertTrue(button < fn.indexOf("Placeholder.FORGET_UNKNOWN_DELETION_CONFIRM"), "before the forgetting's own buttons")
        val offered = fn.substringAfter("forgetUnknownOffersBackup(").substringBefore("\n")
        assertTrue(offered.isNotEmpty() && "asked === check" in fn.substring(0, button), "only at the second step")
        val export = fn.substring(button).substringBefore("}")
        assertTrue("export(ExportKind.BACKUP)" in export)
        assertFalse("forgetUnknownDeletion" in export || "keepUnknownDeletion" in export || "askToForget" in export, "the backup button forgets and closes nothing")
    }

    @Test
    fun theOfferAsksTheFunctionWithTheRealStateOfTheVaultNeverWithALiteral() {
        val fn = src("EarlierAccountScreens.kt").substringAfter("internal fun ForgetUnknownDeletionOffer(").substringBefore("\n}\n")
        val call = fn.substringAfter("forgetUnknownOffersBackup(").substringBefore(")")
        assertEquals("check, backup != null", call, "the function is given whether the vault is open")
        assertFalse("forgetUnknownOffersBackup(check, true)" in fn, "never a literal true")
    }
}
