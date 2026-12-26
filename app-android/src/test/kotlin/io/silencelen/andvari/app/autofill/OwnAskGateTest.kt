package io.silencelen.andvari.app.autofill

import io.silencelen.andvari.core.app.AskAgainApi
import io.silencelen.andvari.core.app.AskChallenge
import io.silencelen.andvari.core.app.BiometricAnswer
import io.silencelen.andvari.core.app.OneTimeCodeAnswer
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.SecretUse
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

/**
 * The ask gate a fill window hands its fingerprint prompt ([OwnAskGate]): "Use master password" and the cancel reach the
 * real gate only while the ask on show is this window's own, read at each call; every other member reaches it unchanged.
 */
class OwnAskGateTest {
    /** A gate that forwards everything: the control the "not this window's ask" case must fail against. */
    private class ForwardingControl(real: AskAgainApi) : AskAgainApi by real

    /** The gate under test. */
    private fun gate(real: AskAgainApi, isThisWindowsAsk: () -> Boolean): AskAgainApi = OwnAskGate(real, isThisWindowsAsk)

    /** The real gate's stand-in: it records every call that reaches it, in order. */
    private class Recording : AskAgainApi {
        val calls = mutableListOf<String>()
        var password: CharArray? = null
        var biometric: BiometricAnswer? = null
        val challenge: AskChallenge = AskChallenge::class.java.getDeclaredConstructor(ByteArray::class.java)
            .apply { isAccessible = true }
            .newInstance(byteArrayOf(7))

        override fun requestSecret(itemId: String, field: SecretField, use: SecretUse, onResult: (String?) -> Unit) {
            calls += "requestSecret $itemId $field $use"
            onResult("value-1")
        }

        override fun requestOneTimeCode(itemId: String, use: SecretUse, onResult: (OneTimeCodeAnswer?) -> Unit) {
            calls += "requestOneTimeCode $itemId $use"
            onResult(OneTimeCodeAnswer.Unreadable)
        }

        override fun requestHistoryPassword(itemId: String, rev: Long, use: SecretUse, onResult: (String?) -> Unit) {
            calls += "requestHistoryPassword $itemId $rev $use"
            onResult("value-2")
        }

        override fun requestPendingSavePassword(saveId: String, use: SecretUse, onResult: (String?) -> Unit) {
            calls += "requestPendingSavePassword $saveId $use"
            onResult("value-3")
        }

        override fun answerAskWithPassword(password: CharArray) {
            calls += "answerAskWithPassword"
            this.password = password
        }

        override fun askChallenge(): AskChallenge? {
            calls += "askChallenge"
            return challenge
        }

        override fun answerAskWithBiometric(result: BiometricAnswer) {
            calls += "answerAskWithBiometric"
            biometric = result
        }

        override fun useMasterPasswordForAsk() {
            calls += "useMasterPasswordForAsk"
        }

        override fun cancelAsk() {
            calls += "cancelAsk"
        }

        override fun setAskAgain(on: Boolean) {
            calls += "setAskAgain $on"
        }
    }

    /** A biometric answer with no body: only its identity is checked. */
    private fun biometricAnswer(): BiometricAnswer =
        java.lang.reflect.Proxy.newProxyInstance(
            BiometricAnswer::class.java.classLoader,
            arrayOf(BiometricAnswer::class.java),
        ) { proxy, method, args ->
            when (method.name) {
                "hashCode" -> System.identityHashCode(proxy)
                "equals" -> proxy === args?.get(0)
                "toString" -> "BiometricAnswer"
                else -> throw UnsupportedOperationException(method.name)
            }
        } as BiometricAnswer

    @Test
    fun notThisWindowsAsk_useMasterPasswordAndCancelDoNotReachTheRealGate() {
        val real = Recording()
        var own = true
        val g = gate(real) { own }
        own = false
        g.useMasterPasswordForAsk()
        g.cancelAsk()
        assertEquals(emptyList(), real.calls, "with the ask on show not this window's own, neither reaches the real gate")
    }

    @Test
    fun thisWindowsAsk_useMasterPasswordAndCancelReachTheRealGate() {
        val real = Recording()
        var own = false
        val g = gate(real) { own }
        own = true
        g.useMasterPasswordForAsk()
        g.cancelAsk()
        assertEquals(listOf("useMasterPasswordForAsk", "cancelAsk"), real.calls, "with this window's own ask on show, both reach the real gate")
    }

    @Test
    fun everyOtherMemberDelegatesUnchanged() {
        for (own in listOf(false, true)) {
            val real = Recording()
            val g = gate(real) { own }
            val heard = mutableListOf<Any?>()
            g.requestSecret("item-1", SecretField.PASSWORD, SecretUse.FILL) { heard += it }
            g.requestOneTimeCode("item-2", SecretUse.SHOW) { heard += it }
            g.requestHistoryPassword("item-3", 4L, SecretUse.CLIPBOARD_COPY) { heard += it }
            g.requestPendingSavePassword("save-5", SecretUse.SHOW) { heard += it }
            val typed = charArrayOf('x', 'y')
            g.answerAskWithPassword(typed)
            val challenge = g.askChallenge()
            val bio = biometricAnswer()
            g.answerAskWithBiometric(bio)
            g.setAskAgain(false)
            assertEquals(
                listOf(
                    "requestSecret item-1 PASSWORD FILL",
                    "requestOneTimeCode item-2 SHOW",
                    "requestHistoryPassword item-3 4 CLIPBOARD_COPY",
                    "requestPendingSavePassword save-5 SHOW",
                    "answerAskWithPassword",
                    "askChallenge",
                    "answerAskWithBiometric",
                    "setAskAgain false",
                ),
                real.calls,
                "own=$own: every other member reaches the real gate once, in order, with its arguments",
            )
            assertEquals(listOf<Any?>("value-1", OneTimeCodeAnswer.Unreadable, "value-2", "value-3"), heard, "own=$own: each result is the real gate's")
            assertSame(typed, real.password, "own=$own: the typed array itself reaches the real gate")
            assertSame(real.challenge, challenge, "own=$own: the challenge is the real gate's")
            assertSame(bio, real.biometric, "own=$own: the biometric answer itself reaches the real gate")
        }
    }

    /**
     * The fill ask's dialog hands its only copy of the typed master password to its confirm, which must be
     * FillAsk.answerIfOurs: it answers only this window's own ask, and zeroes the copy in a finally on every road. A
     * pin on the source text, so no other confirm can bypass it.
     */
    @Test
    fun theFillDialogsConfirmIsAnswerIfOursWhichZeroesTheTypedCopyInAFinally() {
        val src = java.io.File("src/main/kotlin/io/silencelen/andvari/app/autofill/FillAsk.kt").readText()
        assertEquals(1, Regex("""onConfirm\s*=""").findAll(src).count(), "FillAsk names one dialog confirm")
        assertEquals(1, Regex("""onConfirm\s*=\s*::answerIfOurs\s*,""").findAll(src).count(), "the dialog's confirm is ::answerIfOurs")
        assertEquals(0, Regex("""\)\s*\{\s*if\s*\(isThisWindowsAsk\(\)\)\s*model\.answerAsk""").findAll(src).count(), "no trailing confirm lambda answers the model directly")
        val body = src.substringAfter("internal fun answerIfOurs(typed: CharArray) {").substringBefore("\n    }\n")
        assertEquals(
            listOf("try {", "if (isThisWindowsAsk()) model.answerAsk(typed)", "} finally {", "typed.fill(Char(0))", "}"),
            body.lines().map { it.trim() }.filter { it.isNotEmpty() },
            "answerIfOurs answers only this window's ask and zeroes the typed copy in a finally",
        )
    }
}
