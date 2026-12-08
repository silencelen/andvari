package io.silencelen.andvari.core.app.fake

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.AskChallenge
import io.silencelen.andvari.core.app.AskMethod
import io.silencelen.andvari.core.app.AskNotice
import io.silencelen.andvari.core.app.AskState
import io.silencelen.andvari.core.app.BiometricAnswer
import io.silencelen.andvari.core.app.SecretUse
import kotlin.random.Random

/**
 * The fake's ask before a secret is shown, copied or (on the phones) filled: what the engine will do, on the fake's
 * clock and its stand-in master password. The grace runs 30 seconds from the yes and is never extended by a use; it is
 * held in memory only, so a lock, a sign-out, an account switch and a restart end it. Wrong answers are counted per
 * account as the device keeps them, so a restart does not reset them; the fifth locks the vault, and a correct full
 * unlock sets the count back to 0. A biometric answer that fails is not counted.
 */
internal class FakeAskGate(private val app: FakeAppApi) {
    /** An action that waits on the ask; [dropped] is called instead of it when the ask ends without a yes. */
    private class Waiting(val itemId: String?, val use: SecretUse, var method: AskMethod, val action: () -> Unit, val dropped: () -> Unit)

    private var waiting: Waiting? = null

    /** The [Waiting.dropped] calls owed, made after the next snapshot is out ([settle]). */
    private val droppedOwed = ArrayList<() -> Unit>()
    private var graceUntilMs: Long? = null
    private var graceOf: String? = null
    private var challenge: AskChallenge? = null

    /** The device's own record: wrong answers per account, and the setting. Neither goes with a restart. */
    private val wrongTries = HashMap<String, Int>()

    /** The device's own record of the accounts the ask locked: their next unlock is by master password only. */
    private val passwordOnly = HashSet<String>()

    /** The lock screen's notice, per account the ask locked: another account's lock screen never shows it. */
    private val notices = HashMap<String, AskNotice>()
    var on: Boolean = true
        private set

    var countsFill: Boolean = app.platform == AppPlatform.ANDROID || app.platform == AppPlatform.IOS

    /**
     * When set, a biometric answer is a yes only when the key's output has the form of an ECDSA P-256 signature in DER
     * (what a platform signing key gives), as the engine will verify a signature over the challenge with the public key
     * it keeps. When not set, any output of a key that could be used is a yes.
     */
    var signatureForm: Boolean = true

    /** The notice for the lock screen of [userId]'s vault, or null. */
    fun noticeFor(userId: String?): AskNotice? = userId?.let { notices[it] }

    private fun userNow(): String? = app.session?.account?.userId

    private fun graceOpen(): Boolean {
        val until = graceUntilMs ?: return false
        return graceOf == userNow() && app.nowMs < until
    }

    private fun endGrace() {
        graceUntilMs = null
        graceOf = null
    }

    /** The ask ends without a yes: what waited on it is told so at the next [settle]. */
    private fun drop() {
        waiting?.let { droppedOwed.add(it.dropped) }
        waiting = null
        challenge = null
    }

    /** After a snapshot is out: every request the ask no longer waits on hears null, once. */
    fun settle() {
        if (droppedOwed.isEmpty()) return
        val owed = droppedOwed.toList()
        droppedOwed.clear()
        owed.forEach { it() }
    }

    /** After the ask locked [userId]'s vault, until a correct master-password unlock: no quick unlock. */
    fun masterPasswordOnly(userId: String): Boolean = userId in passwordOnly

    /** Called at every publish: what a lock, a sign-out or an account switch ends, goes. */
    fun tidy() {
        if (app.phase != AppPhase.UNLOCKED || (graceOf != null && graceOf != userNow())) {
            drop()
            endGrace()
        }
    }

    /** The ask on show, for the snapshot. */
    fun state(): AskState? {
        val w = waiting ?: return null
        if (app.phase != AppPhase.UNLOCKED) return null
        return AskState.Asking(w.itemId, w.use, w.method, wrongTries[userNow()] ?: 0, null)
    }

    fun use(itemId: String?, use: SecretUse, action: () -> Unit, dropped: () -> Unit = {}) {
        if (app.phase != AppPhase.UNLOCKED || use == SecretUse.SETTING_OFF) {
            dropped()
            return
        }
        if ((use == SecretUse.FILL && !countsFill) || !on || graceOpen()) {
            action()
            return
        }
        ask(itemId, use, action, dropped)
    }

    /** [FakeAppApi.requestSecret]: [reveal] reads the value when the use may go ahead; [onResult] is called once. */
    fun request(itemId: String, use: SecretUse, reveal: () -> String?, onResult: (String?) -> Unit) {
        use(itemId, use, { onResult(reveal()) }, { onResult(null) })
    }

    private fun ask(itemId: String?, use: SecretUse, action: () -> Unit, dropped: () -> Unit = {}) {
        val phone = app.platform == AppPlatform.ANDROID || app.platform == AppPlatform.IOS
        val method = if (phone && app.script.quickUnlock && app.script.biometricAvailable) AskMethod.BIOMETRIC else AskMethod.PASSWORD
        // A request that still waited is replaced: it hears null.
        drop()
        waiting = Waiting(itemId, use, method, action, dropped)
        app.publish()
    }

    private fun yes() {
        val w = waiting ?: return
        waiting = null
        challenge = null
        graceUntilMs = app.nowMs + GRACE_MS
        graceOf = userNow()
        w.action()
        app.publish()
    }

    fun answerWithPassword(password: CharArray) {
        try {
            val w = waiting ?: return
            val account = app.session?.account ?: return
            if (w.method != AskMethod.PASSWORD) return
            if (sameChars(password, app.previousPasswordHere ?: account.password)) {
                yes()
                return
            }
            val tries = (wrongTries[account.userId] ?: 0) + 1
            wrongTries[account.userId] = tries
            if (tries >= LOCK_AFTER) {
                drop()
                notices[account.userId] = AskNotice.ASK_LOCKED_AFTER_WRONG_ANSWERS
                passwordOnly.add(account.userId)
                app.lock()
            } else {
                app.publish()
            }
        } finally {
            password.fill(Char(0))
        }
    }

    fun freshChallenge(): AskChallenge? {
        val w = waiting ?: return null
        if (w.method != AskMethod.BIOMETRIC) return null
        val made = AskChallenge(Random.nextBytes(CHALLENGE_BYTES))
        challenge = made
        return made
    }

    fun answerWithBiometric(result: BiometricAnswer) {
        val w = waiting ?: return
        val current = challenge ?: return
        if (w.method != AskMethod.BIOMETRIC || result.challenge !== current) return
        challenge = null
        val sent = current.bytes()
        val out = try {
            result.useKey(sent)
        } catch (e: Exception) {
            // The key could not be used: the prompt was not confirmed. Nothing opens and nothing is counted.
            null
        }
        if (out == null || out.isEmpty() || (signatureForm && !derSignatureShape(out))) {
            app.publish()
            return
        }
        yes()
    }

    fun passwordInstead() {
        val w = waiting ?: return
        if (w.method == AskMethod.PASSWORD) return
        w.method = AskMethod.PASSWORD
        challenge = null
        app.publish()
    }

    fun cancel() {
        if (waiting == null) return
        drop()
        app.publish()
    }

    fun setOn(wanted: Boolean) {
        if (app.phase != AppPhase.UNLOCKED) return
        if (wanted) {
            // Only the ask to turn the setting off goes; a show, copy or fill that waits keeps its ask.
            if (waiting?.use == SecretUse.SETTING_OFF) drop()
            endGrace()
            on = true
            app.publish()
            return
        }
        if (!on) return
        ask(null, SecretUse.SETTING_OFF, action = { on = false })
    }

    /**
     * A correct unlock with the master password (and only that: a quick unlock never calls it): the count of the
     * account goes back to 0, the notice goes, and quick unlock may be offered again.
     */
    fun fullUnlock(userId: String) {
        wrongTries.remove(userId)
        passwordOnly.remove(userId)
        notices.remove(userId)
    }

    companion object {
        /**
         * Whether [sig] has the form of an ECDSA P-256 signature in DER: a sequence (short length, exactly the rest)
         * of two integers, each of 1 to 33 bytes, positive and minimal (a leading zero only before a high bit).
         */
        private fun derSignatureShape(sig: ByteArray): Boolean {
            if (sig.size < 8 || sig.size > 72) return false
            if (sig[0] != 0x30.toByte() || (sig[1].toInt() and 0xff) != sig.size - 2) return false
            var at = 2
            repeat(2) {
                if (at + 2 > sig.size || sig[at] != 0x02.toByte()) return false
                val len = sig[at + 1].toInt() and 0xff
                val start = at + 2
                if (len < 1 || len > 33 || start + len > sig.size) return false
                val first = sig[start].toInt() and 0xff
                if (first and 0x80 != 0) return false
                if (first == 0 && (len == 1 || (sig[start + 1].toInt() and 0x80) == 0)) return false
                if (len == 33 && first != 0) return false
                at = start + len
            }
            return at == sig.size
        }

        private const val CHALLENGE_BYTES = 32

        /**
         * Whether [typed] holds exactly the characters of [expected], compared character by character with no text made
         * of [typed], and looking at every character of the longer one whatever the first difference.
         */
        private fun sameChars(typed: CharArray, expected: String): Boolean {
            var diff = typed.size xor expected.length
            val n = maxOf(typed.size, expected.length)
            for (i in 0 until n) {
                val a = if (i < typed.size) typed[i].code else 0
                val b = if (i < expected.length) expected[i].code else 0
                diff = diff or (a xor b)
            }
            return diff == 0
        }

        const val GRACE_MS: Long = 30_000L
        const val LOCK_AFTER: Int = 5
    }
}
