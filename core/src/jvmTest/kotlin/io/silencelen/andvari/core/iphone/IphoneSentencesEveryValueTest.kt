package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.ConnectResult
import io.silencelen.andvari.core.app.DeletionOutcomeUnknownNotice
import io.silencelen.andvari.core.app.InstanceLabel
import io.silencelen.andvari.core.app.IntentResult
import io.silencelen.andvari.core.app.LinkDeviceEnd
import io.silencelen.andvari.core.app.MasterPasswordPrompt
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.SendFirstResult
import io.silencelen.andvari.core.app.ServerKind
import io.silencelen.andvari.core.app.SignOutCheck
import io.silencelen.andvari.core.app.Trouble
import io.silencelen.andvari.core.app.VaultActionResult
import io.silencelen.andvari.core.app.VaultLogState
import java.io.File
import java.util.zip.ZipFile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * No internal name on an iPhone screen. Every result an intent of the shared code can answer, every trouble, every line
 * of the model's own, every step of a sign-out's confirmation and every wait has either words (the design's sentence,
 * or the owner's approved words) or a placeholder of its own whose gloss says what happened. The results are found in
 * the shared code itself, so a new one fails here until it has words.
 */
class IphoneSentencesEveryValueTest {

    /** Every enum of the shared code's app interface that is an intent's result, read off its compiled classes. */
    private fun resultEnums(): List<Class<*>> {
        val where = File(IntentResult::class.java.protectionDomain.codeSource.location.toURI())
        val prefix = "io/silencelen/andvari/core/app/"
        val names = if (where.isDirectory) {
            where.walkTopDown().filter { it.isFile && it.name.endsWith(".class") }
                .map { it.relativeTo(where).invariantSeparatorsPath }.toList()
        } else {
            ZipFile(where).use { z -> z.entries().asSequence().map { it.name }.toList() }
        }
        return names.filter { it.startsWith(prefix) && it.endsWith(".class") && '$' !in it && "/fake/" !in it }
            .map { Class.forName(it.removeSuffix(".class").replace('/', '.'), false, IntentResult::class.java.classLoader) }
            .filter { it.isEnum && IntentResult::class.java.isAssignableFrom(it) }
            .sortedBy { it.name }
    }

    private val internalName = Regex("""\b[A-Z][A-Z0-9]*_[A-Z0-9_]+\b""")

    private fun assertNoInternalName(shown: String, what: String, vararg names: String) {
        assertTrue(shown.isNotBlank(), "$what: a blank line")
        assertTrue(internalName.find(shown) == null, "$what: an internal name shows: $shown")
        names.filter { it.length > 2 }.forEach { n ->
            assertTrue(!Regex("""\b${Regex.escape(n)}\b""").containsMatchIn(shown), "$what: the name $n shows: $shown")
        }
        assertTrue(shown.count { it == '⟦' } <= 1 && shown.count { it == '⟧' } <= 1, "$what: a placeholder nested in another: $shown")
    }

    private fun assertOwnWords(text: IphoneText?, what: String, vararg names: String) {
        assertNotNull(text, "$what shows nothing")
        if (text is IphoneText.Ph) {
            assertTrue(text.placeholder != IphonePlaceholder.REFUSAL, "$what has no placeholder of its own: ${text.shown()}")
            assertTrue((text.ownGloss ?: text.placeholder.gloss).isNotBlank(), "$what: an empty gloss")
        }
        assertNoInternalName(text.shown(), what, *names)
    }

    private fun saidOf(r: IntentResult, wait: Int = 30) = Said(Place(AppPhase.ENTRY, null), r, Words.ofResult(), retryAfterSeconds = wait)

    private val kept = MasterPasswordPrompt("bo@example.org", InstanceLabel("Home", "https://home.example", ServerKind.PRIVATE_SERVER, false), "mark")

    @Test
    fun everyResultOfTheSharedCodeHasWordsOrAPlaceholderOfItsOwnOnTheIphone() {
        val enums = resultEnums()
        // The walk finds the types (a broken walk would pass vacuously).
        assertTrue(enums.size >= 25, "found only ${enums.map { it.simpleName }}")
        assertTrue(VaultActionResult::class.java in enums && ConnectResult::class.java in enums)
        var notDone = 0
        enums.forEach { c ->
            c.enumConstants.forEach { e ->
                val r = e as IntentResult
                val shown = IphoneSentences.said(saidOf(r))
                if (r.done) {
                    assertNull(shown, "${c.simpleName}.$e is done and says nothing")
                    return@forEach
                }
                notDone++
                // The page already says it: no line of its own ([IphoneOutcomeWords.saysNothing]).
                if (r in IphoneOutcomeWords.saysNothing) {
                    assertNull(shown, "${c.simpleName}.$e is said by the page and draws nothing")
                    return@forEach
                }
                // Said by the model's own line before the result is (another account kept), or never asked on the
                // iPhone (the operator's panel): the result itself may fall to the one refusal line.
                if (keptRefusal(r) != null || c in IphoneReleaseWording.NOT_ASKED_ON_THE_IPHONE) {
                    assertNoInternalName(assertNotNull(shown, "${c.simpleName}.$e").shown(), "${c.simpleName}.$e", c.simpleName, (e as Enum<*>).name)
                    return@forEach
                }
                assertOwnWords(shown, "${c.simpleName}.$e", c.simpleName, (e as Enum<*>).name)
            }
        }
        assertTrue(notDone > 100, "the walk reached the refusals: $notDone")
    }

    @Test
    fun theTableNamesOnlyResultsThatExistAndNeedIt() {
        IphoneOutcomeWords.refusals.keys.forEach { e ->
            val r = e as IntentResult
            assertTrue(!r.done && r.sentence == null && r.trouble == null, "${e.javaClass.simpleName}.$e needs no entry")
        }
        assertTrue(IphoneOutcomeWords.refusals.values.all { it.isNotBlank() && internalName.find(it) == null })
    }

    /** Attack: a trouble drawn with the generic refusal, or two troubles drawn as one line. */
    @Test
    fun everyTroubleHasALineOfItsOwn() {
        val shown = Trouble.entries.map { t ->
            val text = IphoneOutcomeWords.trouble(t, 30)
            assertOwnWords(text, "Trouble.$t", t.name)
            text.shown()
        }
        assertEquals(Trouble.entries.size, shown.toSet().size, "each trouble its own line: $shown")
    }

    @Test
    fun everyTroubleModelLineAndStateHasItsOwnWords() {
        Trouble.entries.forEach { assertOwnWords(IphoneOutcomeWords.trouble(it, 30), "Trouble.$it", it.name) }
        assertTrue("30" in IphoneOutcomeWords.trouble(Trouble.RATE_LIMITED, 30).shown(), "the wait is said")
        ModelLine.entries.forEach { line ->
            assertOwnWords(IphoneSentences.modelLine(line, kept), "ModelLine.$line with the kept account", line.name)
            assertOwnWords(IphoneSentences.modelLine(line, null), "ModelLine.$line", line.name)
            assertOwnWords(IphoneSentences.wentWrong(WentWrong("vault-1", line)), "WentWrong with ModelLine.$line", line.name)
        }
        LinkDeviceEnd.entries.forEach { assertOwnWords(IphoneSentences.linkDeviceEnd(it, 30), "LinkDeviceEnd.$it", it.name) }
        VaultLogState.entries.filter { it != VaultLogState.VERIFIED }.forEach {
            assertOwnWords(IphoneSentences.vaultLogState(it), "VaultLogState.$it", it.name)
        }
        assertNull(IphoneSentences.vaultLogState(VaultLogState.VERIFIED))
        val notice = DeletionOutcomeUnknownNotice("bo@example.org", kept.instance)
        val deletionLines = mutableSetOf<IphonePlaceholder>()
        for (lockedUnknown in listOf(false, true)) for (n in listOf(null, notice)) for (cannotTell in listOf(false, true)) for (copyKept in listOf(false, true)) {
            val what = "a deletion nobody can tell: locked $lockedUnknown, notice ${n != null}, cannot tell $cannotTell, copy kept $copyKept"
            val line = IphoneSentences.deletionLine(lockedUnknown, n, cannotTell, copyKept)
            if (!lockedUnknown && n == null && !cannotTell) {
                assertNull(line, "$what: says nothing")
                continue
            }
            assertOwnWords(line, what)
            (line as? IphoneText.Ph)?.let { deletionLines += it.placeholder }
        }
        assertTrue(IphonePlaceholder.LOCK_DELETION_OUTCOME_UNKNOWN in deletionLines, "the walk reaches the lock screen's line: $deletionLines")
    }

    @Test
    fun everyStepOfASignOutsConfirmationSaysItsOwnWordsAndAClosedOneNothing() {
        val checks = listOf(
            SignOutCheck(null, false, "https://home.example", "u1"),
            SignOutCheck(3, true, "https://home.example", "u1"),
            SignOutCheck(0, false, "https://home.example", "u1"),
        )
        for (switching in listOf(false, true)) {
            for (step in SignOutStep.entries) {
                for (check in checks) {
                    for (answer in listOf(null) + SendFirstResult.entries) {
                        for (sending in listOf(false, true)) {
                            val what = "$step, switching $switching, ${check.unsentChanges} unsent, answer $answer, sending $sending"
                            val words = IphoneSentences.signOutAsk(SignOutAskState(step, check, answer, sending, switching))
                            if (step == SignOutStep.CLOSED) {
                                assertNull(words, "$what: a closed ask says nothing")
                                continue
                            }
                            assertNotNull(words, what)
                            assertNull(words.tryAgain, "$what: the ordinary question has one answer")
                            val texts = listOfNotNull(words.title, words.confirm) + words.lines
                            // A switch's first step is its own place, with the engine's label: with nothing waiting, the ask adds nothing there.
                            if (step == SignOutStep.SECOND || !switching) assertTrue(texts.isNotEmpty(), "$what: says something")
                            texts.forEach { assertNoInternalName(it.shown(), what, step.name, answer?.name ?: "") }
                            if (step == SignOutStep.SECOND) {
                                assertNotNull(words.title, "$what: the second step has its own title")
                                assertNotNull(words.confirm, "$what: and its own button")
                            }
                        }
                    }
                }
            }
            val first = assertNotNull(IphoneSentences.signOutAsk(SignOutAskState(SignOutStep.SECOND, checks[1], null, false, switching)))
            val other = assertNotNull(IphoneSentences.signOutAsk(SignOutAskState(SignOutStep.SECOND, checks[1], null, false, !switching)))
            assertTrue(first.confirm!!.shown() != other.confirm!!.shown(), "a switch and a sign-out are told apart")
        }

        // Over a copy that cannot be opened: at either step, its one line and its two answers, and nothing of the
        // ordinary question (no backup line, no count, no answer of a send, no title of a second step).
        val working = IphoneText.ph(IphonePlaceholder.WORKING).shown()
        for (switching in listOf(false, true)) {
            for (step in listOf(SignOutStep.FIRST, SignOutStep.SECOND)) {
                for (unsent in listOf(null, 0, 3)) {
                    for (stopped in listOf(false, true)) {
                        for (unlockTries in listOf(false, true)) {
                            val check = SignOutCheck(unsent, false, "https://home.example", "u1", stopped, true, unlockTries)
                            for (answer in listOf(null) + SendFirstResult.entries) {
                                for (sending in listOf(false, true)) {
                                    for (trying in listOf(false, true)) {
                                        val what = "unopenable, $step, switching $switching, $unsent unsent, stopped $stopped, unlock $unlockTries, answer $answer, sending $sending, trying $trying"
                                        val words = assertNotNull(IphoneSentences.signOutAsk(SignOutAskState(step, check, answer, sending, switching, trying)), what)
                                        assertNull(words.title, "$what: the place's own title")
                                        val line = IphoneText.of(assertNotNull(check.unopenableLine)).shown()
                                        assertEquals(if (trying) listOf(line, working) else listOf(line), words.lines.map { it.shown() }, "$what: its own line only")
                                        val tryAgain = assertNotNull(words.tryAgain, "$what: the first answer").shown()
                                        val delete = assertNotNull(words.confirm, "$what: the second answer").shown()
                                        assertEquals(IphoneText.of(assertNotNull(check.tryAgainLabel)).shown(), tryAgain, what)
                                        assertEquals(IphoneText.of(assertNotNull(check.deleteCopyLabel)).shown(), delete, what)
                                        (listOf(tryAgain, delete) + words.lines.map { it.shown() }).forEach { assertNoInternalName(it, what, step.name, answer?.name ?: "") }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    @Test
    fun everyWaitIsSaidRoundedUpWithNoInternalName() {
        for (seconds in (0..7_200) + listOf(59, 60, 3_599, 3_600)) {
            assertNoInternalName(IphoneSentences.waitLength(seconds).shown(), "a wait of $seconds seconds")
            assertOwnWords(IphoneSentences.said(saidOf(PlainResult.RATE_LIMITED, seconds)), "a rate limit of $seconds seconds")
        }
        // Rounded up, never shorter than the server asked: the count stands in the line, in its words or as its value.
        assertTrue("59" in IphoneSentences.waitLength(59).shown())
        assertTrue("2" in IphoneSentences.waitLength(61).shown())
        assertTrue("60" in IphoneSentences.waitLength(3_599).shown())
        assertTrue("2" in IphoneSentences.waitLength(3_601).shown())
        assertTrue(IphoneSentences.waitLength(60).shown() != IphoneSentences.waitLength(61).shown(), "one minute is not two")
        assertTrue(IphoneSentences.waitLength(3_600).shown() != IphoneSentences.waitLength(3_599).shown(), "one hour is not sixty minutes")
        assertTrue(IphoneSentences.waitLength(0).shown() != IphoneSentences.waitLength(1).shown(), "no wait named is not one second")
        val noWait = IphoneSentences.said(saidOf(PlainResult.RATE_LIMITED, 0))
        assertTrue((noWait as? IphoneText.Ph)?.placeholder == IphonePlaceholder.TROUBLE_RATE_LIMITED_NO_WAIT, "the walk reaches the line for no wait named: ${noWait?.shown()}")
    }
}
