package io.silencelen.andvari.core.ios

import io.silencelen.andvari.core.app.AutofillVault
import io.silencelen.andvari.core.app.ExtensionAvailability
import io.silencelen.andvari.core.app.ExtensionGate
import io.silencelen.andvari.core.app.ExtensionUnlock
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class IosExtensionWordsTest {
    private fun expected(gate: ExtensionGate): String = when (gate) {
        ExtensionGate.NOTHING_TO_FILL -> AutofillVault.NO_SNAPSHOT
        ExtensionGate.NO_BIOMETRIC -> AutofillVault.NO_BIOMETRIC
        ExtensionGate.POLICY_FORBIDS -> AutofillVault.FORBIDDEN
        ExtensionGate.POLICY_STALE -> AutofillVault.POLICY_UNSEEN
        ExtensionGate.PASSWORD_DUE -> AutofillVault.EXPIRED
    }

    @Test
    fun everyGateHasItsOwnOldSentence() {
        val seen = mutableSetOf<String>()
        var walked = 0
        for (gate in ExtensionGate.entries) {
            walked++
            assertTrue(walked <= 50, "gate walk bound")
            assertEquals(expected(gate), IosExtensionWords.of(gate), "gate $gate")
            assertTrue(seen.add(IosExtensionWords.of(gate)), "gate $gate shares a sentence")
        }
        assertEquals(ExtensionGate.entries.size, seen.size)
    }

    @Test
    fun everyUnlockAnswerHasItsSentence() {
        assertNull(IosExtensionWords.of(ExtensionUnlock.Unlocked))
        assertNull(IosExtensionWords.of(ExtensionUnlock.Cancelled))
        assertNull(IosExtensionWords.of(ExtensionUnlock.Closed))
        assertEquals(AutofillVault.USE_APP, IosExtensionWords.of(ExtensionUnlock.UseApp))
        assertEquals(AutofillVault.USE_APP, IosExtensionWords.of(ExtensionUnlock.FillCopyUnreadable))
        assertEquals(AutofillVault.NOT_ENROLLED, IosExtensionWords.of(ExtensionUnlock.KeyGone))
        assertEquals(AutofillVault.NO_SNAPSHOT, IosExtensionWords.of(ExtensionUnlock.FillCopyAbsent))
    }

    @Test
    fun aRefusedUnlockAnswersItsGatesSentence() {
        var walked = 0
        for (gate in ExtensionGate.entries) {
            walked++
            assertTrue(walked <= 50, "gate walk bound")
            assertEquals(expected(gate), IosExtensionWords.of(ExtensionUnlock.Refused(gate)), "gate $gate")
        }
    }

    @Test
    fun availabilityReadyHasNoSentence() {
        assertNull(IosExtensionWords.of(ExtensionAvailability.Ready("someone@example.test")))
    }

    @Test
    fun aRefusedAvailabilityAnswersItsGatesSentence() {
        var walked = 0
        for (gate in ExtensionGate.entries) {
            walked++
            assertTrue(walked <= 50, "gate walk bound")
            assertEquals(expected(gate), IosExtensionWords.of(ExtensionAvailability.Refused(gate)), "gate $gate")
        }
    }

    @Test
    fun anEmptyListHasOneSentenceSaveForCodesWhereLoginsStand() {
        val plain = IosExtensionWords.nothingToList(oneTimeCodes = false, anyLogin = false)
        assertTrue(plain.isNotEmpty())
        assertEquals(plain, IosExtensionWords.nothingToList(oneTimeCodes = false, anyLogin = true))
        assertEquals(plain, IosExtensionWords.nothingToList(oneTimeCodes = true, anyLogin = false))
        val codes = IosExtensionWords.nothingToList(oneTimeCodes = true, anyLogin = true)
        assertTrue(codes.isNotEmpty())
        assertNotEquals(plain, codes)
    }

    @Test
    fun theChosenProviderSentenceStandsApart() {
        val chosen = IosExtensionWords.providerChosen()
        assertTrue(chosen.isNotEmpty())
        assertNotEquals(IosExtensionWords.nothingToList(oneTimeCodes = false, anyLogin = false), chosen)
        assertNotEquals(IosExtensionWords.nothingToList(oneTimeCodes = true, anyLogin = true), chosen)
    }

    @Test
    fun noNewSentenceIsAGatesSentence() {
        val news = listOf(
            IosExtensionWords.providerChosen(),
            IosExtensionWords.nothingToList(oneTimeCodes = false, anyLogin = false),
            IosExtensionWords.nothingToList(oneTimeCodes = true, anyLogin = true),
        )
        var walked = 0
        for (gate in ExtensionGate.entries) {
            walked++
            assertTrue(walked <= 50, "gate walk bound")
            val said = IosExtensionWords.of(gate)
            assertFalse(said in news, "gate $gate")
        }
    }
}
