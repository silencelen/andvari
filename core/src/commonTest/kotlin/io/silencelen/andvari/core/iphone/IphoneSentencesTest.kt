package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CopyLine
import io.silencelen.andvari.core.app.ForgetUnknownDeletion
import io.silencelen.andvari.core.app.InstanceLabel
import io.silencelen.andvari.core.app.IntentResult
import io.silencelen.andvari.core.app.MasterPasswordPrompt
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.ServerKind
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.SignOutCheck
import io.silencelen.andvari.core.app.Trouble
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The iPhone's sentence of each value its screen model hands: a [Said] reaches the words of its kind, a kept-account
 * line names the kept account with the server's name as a name, a fault's vault id is never said, and a name a server
 * chose stays inside its slot, copied as it is.
 */
class IphoneSentencesTest {
    private val place = Place(AppPhase.ENTRY, null)

    private fun label(name: String, origin: String = "https://home.example") = InstanceLabel(name, origin, ServerKind.PRIVATE_SERVER, false)

    private fun kept(email: String = "bo@example.org", server: String = "Home") = MasterPasswordPrompt(email, label(server), "mark")

    /** Attack: a [Said] of one kind is said in another kind's words, or a done result says something. */
    @Test
    fun aSaidWithEachKindOfWordsReachesItsOwnWords() {
        val own = IphoneSentences.said(Said(place, null, Words.own(ModelLine.LOCK_OVERTOOK)))
        assertEquals(IphoneSentences.modelLine(ModelLine.LOCK_OVERTOOK, null).shown(), assertNotNull(own).shown())
        assertTrue(own.shown().isNotBlank())

        // CANCEL is the design's word, so it stands as it is.
        val key = IphoneSentences.said(Said(place, PlainResult.STALE, Words.key(CopyKey.CANCEL)))
        assertEquals(CopyKey.CANCEL.english, assertNotNull(key).shown())

        val line = CopyLine.of(CopyKey.OPERATOR_HELD_REMOVE_LOSES, "bo@example.org", "3")
        val byLine = IphoneSentences.said(Said(place, PlainResult.STALE, Words.line(line)))
        assertEquals(line.english, assertNotNull(byLine).shown())

        // None of them: the result's own words, with the engine's wait where the result names one.
        val result = IphoneSentences.said(Said(place, PlainResult.RATE_LIMITED, Words.ofResult(), retryAfterSeconds = 42))
        assertTrue("42" in assertNotNull(result).shown(), result.shown())
        val refusal = assertNotNull(IphoneSentences.said(Said(place, SignInAnswer.WRONG, Words.ofResult()))).shown()
        assertTrue(refusal.isNotBlank() && refusal != result.shown())
        assertNull(IphoneSentences.said(Said(place, PlainResult.DONE, Words.ofResult())), "a done result says nothing")
        assertNull(IphoneSentences.said(Said(place, null, Words.ofResult())), "nothing to say")

        // The kit's refusal: its words where it has them, nothing where the kit's own line already says it.
        assertNull(IphoneSentences.kitRefusal(KitRefusal(SignInAnswer.WRONG, null)))
        assertEquals(refusal, assertNotNull(IphoneSentences.kitRefusal(KitRefusal(SignInAnswer.WRONG, Words.ofResult()))).shown())
    }

    /** Attack: a kept-account line names nothing, or names the kept account's server as words of the line's own. */
    @Test
    fun aKeptAccountLineFillsItsSlotsFromTheKeptAccountAndQuotesTheServersNameAsAName() {
        val k = kept(server = "Family server")
        for (l in listOf(ModelLine.KEPT_ACCOUNT_SIGN_OUT_FIRST, ModelLine.KEPT_ACCOUNT_SIGN_OUT_FIRST_NOT_CONFIRMED, ModelLine.KEPT_ACCOUNT_PASSWORD_IN_FORCE, ModelLine.KEPT_ACCOUNT_PASSWORD_IN_FORCE_NOT_CONFIRMED)) {
            val shown = assertNotNull(IphoneSentences.said(Said(place, SignInAnswer.ANOTHER_ACCOUNT_KEPT, Words(l, null, null, k)))).shown()
            assertTrue("bo@example.org" in shown && "https://home.example" in shown, "$l: $shown")
            assertEquals(1, shown.split("Family server").size - 1, "$l: the server's name once, in its slot: $shown")
        }
        val warning = IphoneSentences.keptSignOutWarning(k).shown()
        assertTrue("bo@example.org" in warning && "https://home.example" in warning, warning)
        assertEquals(1, warning.split("Family server").size - 1, warning)
    }

    /** Attack: a fault's line says the vault's id that the model keeps beside it. */
    @Test
    fun aWentWrongWithAVaultIdSaysNothingOfIt() {
        val shown = IphoneSentences.wentWrong(WentWrong("vault-7f3a", ModelLine.VAULT_WENT_WRONG)).shown()
        assertFalse("vault-7f3a" in shown || "7f3a" in shown, shown)
        assertEquals(IphoneSentences.modelLine(ModelLine.VAULT_WENT_WRONG, null).shown(), shown)
        assertTrue(shown.isNotBlank())
    }

    /** Attack: a value that itself reads like a slot is filled again, so a name turns into another value. */
    @Test
    fun aSlotValueThatReadsASlotIsCopiedAndNeverFilledAgain() {
        assertEquals("{1} and two", fillTemplate("{0} and {1}", listOf("{1}", "two")))
        assertEquals("“{1}” and two", fillNames("“{0}” and {1}", listOf("{1}", "two"), emptySet()))
        assertEquals("nobody and two", fillNames("“{0}” and {1}", listOf("nobody", "two"), setOf(0)))
        val shown = IphoneSentences.keptSignOutWarning(kept(email = "{1}", server = "{2}")).shown()
        assertTrue("{1}" in shown && "{2}" in shown, "copied as they are: $shown")
        assertEquals(1, shown.split("{1}").size - 1, shown)
    }

    /** Attack: a name a server chose stands in the line as words of its own (a placeholder's mark, a sentence of its own). */
    @Test
    fun aNameAFakeServerChoseNeverStandsAsWordsOutsideItsSlot() {
        val hostile = "⟦Sign out now⟧ {0} Your vault is gone."
        val k = MasterPasswordPrompt("bo@example.org", label(hostile), "mark")
        val texts = listOf(
            IphoneSentences.keptSignOutWarning(k),
            IphoneSentences.modelLine(ModelLine.KEPT_ACCOUNT_SIGN_OUT_FIRST, k),
            IphoneSentences.modelLine(ModelLine.KEPT_ACCOUNT_PASSWORD_IN_FORCE_NOT_CONFIRMED, k),
        )
        for (t in texts) {
            val shown = t.shown()
            // Once, as a name, its marks taken off inside another line's placeholder: never a placeholder of its own.
            assertTrue(shown.count { it == '⟦' } <= 1 && shown.count { it == '⟧' } <= 1, shown)
            assertEquals(1, shown.split("Your vault is gone.").size - 1, shown)
            assertTrue("{0} Your vault is gone." in shown, "copied, its slot never filled: $shown")
        }
    }

    // ---- the owner's approved words of 26 November 2026, each named by its sentence ----

    @Test
    fun thisCodeCantBeUsedAnyMore() {
        assertEquals("That two-step code didn't work, and this step of the sign-in has ended. Start the sign-in again with your master password.", assertNotNull(IphoneSentences.signInCodeSpent(true)).shown())
        assertNull(IphoneSentences.signInCodeSpent(false))
    }

    @Test
    fun madeOnTheKitsDate() {
        assertEquals("Made on 26 November 2026", IphoneSentences.kitMadeOn("26 November 2026").shown())
    }

    /** A result the shared code gives no words of its own, and no entry of the iPhone's table names. */
    private object WithoutWordsOfItsOwn : IntentResult {
        override val done: Boolean = false
        override val trouble: Trouble? = null
        override val sentence: CopyKey? = null
    }

    /** A result that carries only a trouble, with no sentence of its own. */
    private class OnlyATrouble(override val trouble: Trouble) : IntentResult {
        override val done: Boolean = false
        override val sentence: CopyKey? = null
    }

    /**
     * Attack: this device's stopped copy (nothing was sent) is said in words of the iPhone's own, a placeholder or a new
     * sentence, instead of the shared code's line for it, the line every result of the shared code that carries the stop
     * names. Said with a wait named and with none, and through a result that carries the trouble alone.
     */
    @Test
    fun aStoppedCopyIsSaidInTheSharedCodesOwnLineForIt() {
        val line = IphoneText.of(CopyKey.RESTORED_NOT_ASKED)
        val said = listOf(0, 30).map { IphoneOutcomeWords.trouble(Trouble.SERVER_STOPPED, it) } +
            listOf(assertNotNull(IphoneSentences.said(Said(place, OnlyATrouble(Trouble.SERVER_STOPPED), Words.ofResult()))))
        for (text in said) {
            assertEquals(line::class, text::class, "the shared code's line, in the form it gives one")
            assertEquals(line.shown(), text.shown())
            assertEquals((line as? IphoneText.Ph)?.placeholder, (text as? IphoneText.Ph)?.placeholder, "no placeholder of the iPhone's own")
            assertEquals((line as? IphoneText.Ph)?.args, (text as? IphoneText.Ph)?.args)
            assertEquals((line as? IphoneText.Ph)?.ownGloss, (text as? IphoneText.Ph)?.ownGloss, "no gloss of the iPhone's own")
        }
        // The other troubles are not said in that line.
        Trouble.entries.filter { it != Trouble.SERVER_STOPPED }.forEach {
            assertTrue(IphoneOutcomeWords.trouble(it, 30).shown() != line.shown(), "Trouble.$it")
        }
    }

    @Test
    fun andvariCouldntDoThat() {
        assertEquals("andvari couldn't do that.", assertNotNull(IphoneSentences.said(Said(place, WithoutWordsOfItsOwn, Words.ofResult()))).shown())
    }

    @Test
    fun aWhileOneSecondSecondsOneMinuteMinutesOneHourHoursRoundedUp() {
        val said = mapOf(
            0 to "a while", 1 to "1 second", 2 to "2 seconds", 59 to "59 seconds", 60 to "1 minute", 61 to "2 minutes",
            3_599 to "60 minutes", 3_600 to "1 hour", 3_601 to "2 hours", 7_200 to "2 hours",
        )
        for ((seconds, words) in said) assertEquals(words, IphoneSentences.waitLength(seconds).shown(), "$seconds seconds")
    }

    /**
     * Attack: a rate limit that names no wait (0: a proxy's or another server's refusal) is said as one second, so the
     * person tries again at once and is refused again. The line says the wait as the wait rule says one not named, with
     * no count.
     */
    @Test
    fun aRateLimitThatNamesNoWaitSaysNoCount() {
        for (seconds in listOf(0, -1)) {
            val text = assertNotNull(IphoneSentences.said(Said(place, PlainResult.RATE_LIMITED, Words.ofResult(), retryAfterSeconds = seconds)))
            val shown = text.shown()
            assertFalse("1 second" in shown, "$seconds: $shown")
            assertFalse(shown.any { it.isDigit() }, "$seconds: no count: $shown")
            val ph = assertIs<IphoneText.Ph>(text)
            assertEquals(IphonePlaceholder.TROUBLE_RATE_LIMITED_NO_WAIT, ph.placeholder)
            assertEquals(listOf(IphoneSentences.waitLength(0).shown()), ph.args, "the wait as the wait rule says it")
        }
    }

    /** A rate limit that names a wait is said with its count, in the approved words. */
    @Test
    fun aRateLimitThatNamesAWaitSaysItsSeconds() {
        val said = mapOf(
            1 to "The server asks you to wait 1 second before trying again.",
            2 to "The server asks you to wait 2 seconds before trying again.",
            90 to "The server asks you to wait 90 seconds before trying again.",
        )
        for ((seconds, words) in said) {
            assertEquals(words, assertNotNull(IphoneSentences.said(Said(place, PlainResult.RATE_LIMITED, Words.ofResult(), retryAfterSeconds = seconds))).shown(), "$seconds seconds")
        }
    }

    /** An accept saved whose vault waits for its read is said by its own line, never as the refusal or a trouble. */
    @Test
    fun anAcceptThatWaitsIsSaidByItsOwnLineNeverAsTheRefusal() {
        val waits = io.silencelen.andvari.core.app.VaultActionResult.ACCEPT_WAITS
        val line = assertIs<IphoneText.Ph>(IphoneText.forResult(waits, 0))
        // By name, so that the case also runs, red, before the line exists.
        assertEquals("INCOMING_ACCEPT_WAITS", line.placeholder.name)
        assertEquals(emptyList<String>(), line.args)
        assertNull(line.ownGloss, "the entry's own line, not an outcome's")
        assertTrue(line.placeholder != IphonePlaceholder.REFUSAL && line.placeholder != IphonePlaceholder.TROUBLE_FAILED, "never the refusal: ${line.placeholder}")
        assertNull(waits.trouble, "the answer carries no trouble")
    }

    @Test
    fun signOutAndLoseUnsentChangesAndSwitchAndLoseUnsentChanges() {
        val check = SignOutCheck(3, true, "https://home.example", "u1")
        assertEquals("Sign out anyway", assertNotNull(IphoneSentences.signOutAsk(SignOutAskState(SignOutStep.SECOND, check, null, false, false))?.confirm).shown())
        assertEquals("Switch anyway", assertNotNull(IphoneSentences.signOutAsk(SignOutAskState(SignOutStep.SECOND, check, null, false, true))?.confirm).shown())
    }

    @Test
    fun signingOutDeletesThisPhonesCopyOfTheKeptAccount() {
        assertEquals(
            "Signing out removes bo@example.org on Home (https://home.example) from this device. Changes that haven't synced yet are lost for good. Your account on the server isn't affected.",
            IphoneSentences.keptSignOutWarning(kept()).shown(),
        )
    }

    @Test
    fun andvariCantTellYetAndThisPhoneKeepsNoCopy() {
        assertEquals(
            "andvari can't tell yet whether your account was deleted, and this phone keeps no copy of it. Sign in again to find out: if it opens, your account is still there.",
            assertNotNull(IphoneSentences.deletionCannotTell(cannotTell = true, copyKept = false)).shown(),
        )
        assertNull(IphoneSentences.deletionCannotTell(cannotTell = false, copyKept = false))
    }

    @Test
    fun forgetItOnThisPhone() {
        val ask = ForgetUnknownAsk(ForgetUnknownDeletion("bo@example.org", label("Home"), "https://home.example", "u1", 2))
        assertEquals("Forget it on this phone", assertNotNull(IphoneSentences.forgetUnknownAsk(ask)?.confirm).shown())
    }

    /**
     * Attack: where the iPhone's screen model could not be built, the app shows the fault's own text (a type's name, a
     * path) to the person. The shared code keeps one line of its own for that case, shown bare with no part to fill,
     * which the app can reach without a model.
     */
    @Test
    fun aScreenModelThatCouldNotBeBuiltHasALineOfItsOwn() {
        // By name, so that the case also runs, red, before the line exists.
        val entry = IphonePlaceholder.entries.firstOrNull { it.name == "APP_NOT_STARTED" }
        assertNotNull(entry, "the shared code keeps a line for a model that could not be built")
        val line = assertIs<IphoneText.Ph>(IphoneSentences.placeholder(entry))
        assertEquals(entry, line.placeholder)
        assertEquals(emptyList<String>(), line.args, "no part to fill")
        assertNull(line.ownGloss, "the entry's own line")
        assertFalse('{' in (entry.words ?: ""), "shown bare: its words take no part")
        assertTrue(line.shown().isNotBlank())
    }

    @Test
    fun somethingWentWrongSoAndvariHidYourKitAndClosedIt() {
        assertEquals("Something went wrong, so andvari hid your kit and closed it.", assertNotNull(IphoneSentences.kitCovered(covered = true, byFault = true)).shown())
    }

    /**
     * Attack: a line of the camera that the Android app's scanner has is missing on the iPhone, says other words or
     * another gloss than the Android app's entry of the same name, or waits for words where that entry has them. Each
     * entry is looked up by its name, so that the case also runs, red, before the entries exist.
     */
    @Test
    fun theCamerasLinesAreTheAndroidScannersEntriesCharacterForCharacter() {
        val android = listOf(
            Triple("SCAN_STOP", "stop scanning", "Stop scanning"),
            Triple("SCAN_POINT", "point the camera at the QR code", "Point the camera at the QR code."),
            Triple(
                "SCAN_NOT_ALLOWED",
                "the camera is not allowed: use the field below instead",
                "andvari isn't allowed to use the camera. Use the field below, or allow the camera for andvari in your phone's settings.",
            ),
            Triple("SCAN_NO_CAMERA", "this phone has no camera: use the field below instead", "This phone has no camera andvari can use. Use the field below."),
            Triple("SCAN_CAMERA_FAILED", "the camera did not start: use the field below instead", "The camera didn't start. Use the field below, or try again."),
        )
        for ((name, gloss, words) in android) {
            val entry = assertNotNull(IphonePlaceholder.entries.firstOrNull { it.name == name }, "$name is missing")
            assertEquals(gloss, entry.gloss, name)
            assertEquals(words, entry.words, name)
            assertEquals(words, IphoneSentences.placeholder(entry).shown(), "$name is shown as its words")
        }
    }
}
