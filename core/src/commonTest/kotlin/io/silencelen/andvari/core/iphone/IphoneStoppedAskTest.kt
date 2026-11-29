package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A copy stopped at a restore of the server: the two asks that would end the stop (a sign-out, forgetting an account
 * whose deletion got no answer) say the shared code's question about a backup file, first among their lines, and say
 * it only where the copy is stopped.
 */
class IphoneStoppedAskTest {
    private val keep = IphoneText.of(CopyKey.RESTORED_KEEP_SAVES).shown()
    private val keepForgetAccount = IphoneText.of(CopyKey.RESTORED_KEEP_SAVES_FORGET_ACCOUNT).shown()

    private fun IphoneAskWords.said(): List<String> = lines.map { it.shown() }

    @Test
    fun theSignOutOfAStoppedCopySaysTheBackupLineInBothStepsFirst() {
        val api = fake(FakeScene.VAULTS)
        val m = model(api)
        api.script.jumpStopsTheCopy()
        m.onSnapshot(api.snapshot)
        val ask = m.signOutAsk()
        ask.open()
        val check = assertNotNull(ask.check)
        assertTrue(check.restoredStop)
        assertEquals(0, check.unsentChanges, "nothing is unsent")
        val line = IphoneText.of(assertNotNull(check.restoredLine)).shown()
        assertEquals(keep, line)
        val first = assertNotNull(IphoneSentences.signOutAsk(ask.state.value))
        assertEquals(line, first.said().firstOrNull(), "the first step says it first")
        ask.confirm()
        assertEquals(SignOutStep.SECOND, ask.step)
        val second = assertNotNull(IphoneSentences.signOutAsk(ask.state.value))
        assertEquals(line, second.said().firstOrNull(), "the second step says it first")
    }

    @Test
    fun theSignOutOfAStoppedCopyWithSavesUnsentSaysTheBackupLineBeforeTheCount() {
        val api = fake(FakeScene.VAULTS)
        val m = model(api)
        api.offlineSave("Bank")
        api.script.jumpStopsTheCopy()
        m.onSnapshot(api.snapshot)
        val ask = m.signOutAsk()
        ask.open()
        val check = assertNotNull(ask.check)
        assertTrue(check.restoredStop)
        assertTrue(assertNotNull(check.unsentChanges) > 0)
        val words = assertNotNull(IphoneSentences.signOutAsk(ask.state.value))
        assertEquals(IphoneText.of(assertNotNull(check.restoredLine)).shown(), words.said().firstOrNull())
        assertTrue(IphoneText.of(assertNotNull(check.line)).shown() in words.said(), "the count is still said")
        ask.confirm()
        val second = assertNotNull(IphoneSentences.signOutAsk(ask.state.value))
        assertEquals(IphoneText.of(assertNotNull(check.restoredLine)).shown(), second.said().firstOrNull())
    }

    @Test
    fun theSignOutOfACopyThatIsNotStoppedDoesNotSayTheBackupLine() {
        val api = fake(FakeScene.VAULTS)
        val m = model(api)
        api.offlineSave("Bank")
        val ask = m.signOutAsk()
        ask.open()
        val check = assertNotNull(ask.check)
        assertFalse(check.restoredStop)
        assertNull(check.restoredLine)
        assertFalse(keep in assertNotNull(IphoneSentences.signOutAsk(ask.state.value)).said())
        ask.confirm()
        assertFalse(keep in assertNotNull(IphoneSentences.signOutAsk(ask.state.value)).said())
    }

    @Test
    fun forgettingAfterAnUnansweredDeletionOnAStoppedCopySaysTheBackupLineFirst() {
        val api = Ends(fake(FakeScene.DELETION))
        val m = model(api)
        api.fake.script.deletionAnswerLost = true
        m.deleteAccount(assertNotNull(assertNotNull(api.snapshot.account).deletion), FakeScenes.EMAIL, FakeScenes.PASSWORD, null)
        m.onSnapshot(api.snapshot)
        api.fake.script.jumpStopsTheCopy()
        m.onSnapshot(api.snapshot)
        m.askToForgetUnknownDeletion()
        val check = assertNotNull(m.forgetUnknownAsked.value).check
        assertTrue(check.restoredStop)
        val words = assertNotNull(IphoneSentences.forgetUnknownAsk(m.forgetUnknownAsked.value))
        assertEquals(IphoneText.of(assertNotNull(check.restoredLine)).shown(), words.said().firstOrNull())
        assertEquals(keepForgetAccount, words.said().firstOrNull())
        assertTrue(IphoneText.of(check.confirmLine).shown() in words.said(), "its own lines are still said")
        assertTrue(IphoneText.of(check.unsentLine).shown() in words.said(), "its own lines are still said")
    }

    @Test
    fun forgettingAfterAnUnansweredDeletionOnACopyThatIsNotStoppedDoesNotSayTheBackupLine() {
        val api = Ends(fake(FakeScene.DELETION_OUTCOME_UNKNOWN))
        val m = model(api)
        m.askToForgetUnknownDeletion()
        val check = assertNotNull(m.forgetUnknownAsked.value).check
        assertFalse(check.restoredStop)
        assertNull(check.restoredLine)
        assertFalse(keepForgetAccount in assertNotNull(IphoneSentences.forgetUnknownAsk(m.forgetUnknownAsked.value)).said())
    }
}
