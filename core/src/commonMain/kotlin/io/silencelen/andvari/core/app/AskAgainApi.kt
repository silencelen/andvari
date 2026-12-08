package io.silencelen.andvari.core.app

/**
 * Asking again before a secret is shown or copied: the interface the screens draw and answer. **Not wired yet in the
 * engine**: only the fake ([io.silencelen.andvari.core.app.fake.FakeAppApi]) runs it today. An app finds it with
 * `app as? AskAgainApi`; where that is null the app behaves as it does now and asks nothing.
 *
 * The rule it will carry: a secret is opened only through the engine's one opening point, and the ask sits there.
 * When the person shows or copies a secret (and, on the phones, fills one) while no grace is open, the engine puts
 * [AskState.Asking] on [AppSnapshot.ask] and the action completes only after a yes; the engine itself then shows,
 * copies or fills. A yes opens a grace of 30 seconds for this app instance, counted from the yes on a clock the person
 * cannot set and kept in memory only; uses inside it pass with no ask and do not extend it. A lock, a sign-out, an
 * account switch or turning the setting on ends the grace at once. A lock while asking drops the action for good: it is
 * not resumed after the next unlock.
 *
 * Kept apart from [AppApi] so that every implementer of [AppApi] compiles unchanged until the engine takes it up.
 */
interface AskAgainApi {
    /**
     * The one road by which a screen gets the value of [field] of the item [itemId] for [use]. While the grace is open
     * (or the setting is off, or the use is a fill this app does not ask) [onResult] is called at once with the value.
     * Otherwise the ask goes on show ([AppSnapshot.ask]) and [onResult] is called after the yes with the value. It is
     * called with null when the ask is cancelled, when a lock (the lock after five wrong answers included), a sign-out
     * or an account switch ends it, when a later request takes its place, when the vault is not open, and when the item
     * or the field is gone. [onResult] is called once. [SecretUse.SETTING_OFF] is not a use of a secret: null at once.
     * Not wired yet in the engine.
     */
    fun requestSecret(itemId: String, field: SecretField, use: SecretUse, onResult: (String?) -> Unit)

    /**
     * The answer with the master password, checked on this device only. The engine wipes [password] after the check,
     * whatever the answer. The caller may zero [password] as soon as the call returns: the engine finishes its check,
     * or copies [password] into a buffer of its own that it wipes after the check, before it returns, and never reads
     * the caller's array later.
     * A yes opens the grace and completes the action that waits. A wrong one leaves the ask on show with
     * [AskState.Asking.wrongTries] one higher and, later, [AskState.Asking.waitUntilMs] set. Wrong answers are counted
     * per account on this device and survive a new tab, a reload and a restart; the fifth wrong answer locks the
     * vault, and [AppSnapshot.askNotice] says why on the lock screen. After that lock the next unlock is by master
     * password only (no quick unlock is offered), over a restart too. Only a correct unlock with the master password
     * sets the count back to 0 and takes the notice away. Nothing happens when no ask is on show. Not wired yet.
     */
    fun answerAskWithPassword(password: CharArray)

    /**
     * Android: a fresh challenge for the biometric prompt. The app hands it, wrapped in the crypto object of an
     * auth-per-use Android Keystore key, to the prompt; the key's successful use on it is the yes. Null when the ask
     * is by master password ([AskMethod.PASSWORD]), and when no ask is on show. Each call makes a new challenge, and a
     * challenge answers once. Not wired yet: the Keystore key is made by the Android app's own piece later, which also
     * fills [BiometricAnswer] from the authenticated key.
     */
    fun askChallenge(): AskChallenge?

    /**
     * The biometric answer: on Android the authenticated Keystore key's use on [askChallenge]'s challenge, on the
     * iPhone its own platform's outcome in the same form. The yes is the key's successful use, never a yes-or-no
     * handed in: an answer whose key cannot be used (the prompt was not confirmed), or that answers another challenge,
     * opens nothing and leaves the ask on show. A failed biometric is not counted as a wrong answer. Not wired yet.
     */
    fun answerAskWithBiometric(result: BiometricAnswer)

    /** "Use master password" on a biometric ask: the ask stays, its method becomes [AskMethod.PASSWORD]. Not wired yet. */
    fun useMasterPasswordForAsk()

    /** The person turned the ask away: it goes, the action is dropped, and no line is shown. Not wired yet. */
    fun cancelAsk()

    /**
     * The Settings switch ([AppSnapshot.askAgainOn]). Turning it off is asked first ([SecretUse.SETTING_OFF]) and
     * takes effect only after a yes. Turning it on takes effect at once and ends any grace; a show, copy or fill that
     * waits on its ask keeps it, and only a waiting ask to turn the setting off goes. The setting is kept on
     * this device only, is never synced, and nothing remote can turn it off. Not wired yet.
     */
    fun setAskAgain(on: Boolean)
}

/** What an ask is for. */
enum class SecretUse {
    SHOW,

    /**
     * Copying it. Not named with `COPY` first: Swift and Objective-C treat a member whose name starts so as a copying
     * method and rename it.
     */
    CLIPBOARD_COPY,

    /** Filling into another app or a page: asked on the phones only. */
    FILL,

    /** Turning the ask-again setting off. */
    SETTING_OFF,
}

/** How the ask is answered. */
enum class AskMethod {
    /** On the phones with quick unlock on: the platform's biometric, with a way to the master password. */
    BIOMETRIC,

    /** The master password: everywhere else, and after "Use master password". */
    PASSWORD,
}

/** An ask on show ([AppSnapshot.ask]); null there when none is. */
sealed interface AskState {
    /**
     * The person is asked before [use] of the secret of [itemId] (null for [SecretUse.SETTING_OFF]).
     * [wrongTries] is the count of wrong master-password answers of this account on this device. [waitUntilMs], when
     * set, is when the next answer may be given (unix milliseconds): the screen shows the wait and takes no answer
     * before it. It is for showing only: the engine itself enforces the wait on a monotonic clock, so an answer given
     * early, or after the wall clock was set forward, is refused whatever this value says.
     */
    class Asking internal constructor(
        val itemId: String?,
        val use: SecretUse,
        val method: AskMethod,
        val wrongTries: Int,
        val waitUntilMs: Long?,
    ) : AskState
}

/** A notice about the ask, on the lock screen. It has no words yet; a screen shows its own placeholder for it. */
enum class AskNotice {
    /** The vault was locked after five wrong master-password answers to an ask. */
    ASK_LOCKED_AFTER_WRONG_ANSWERS,
}

/**
 * A fresh challenge for one biometric answer ([AskAgainApi.askChallenge]): at least 16 random bytes, made anew at each
 * call. On Android the app has the auth-per-use Keystore key act on [bytes] behind the prompt; the key's output goes
 * back in [BiometricAnswer].
 */
class AskChallenge internal constructor(private val held: ByteArray) {
    /** The challenge's bytes (a copy). */
    fun bytes(): ByteArray = held.copyOf()
}

/**
 * The biometric answer to one [AskChallenge]. On Android it is implemented over the crypto object the prompt
 * authenticated: [useKey] runs the Keystore key on its input and throws when the key was not authenticated for this
 * use. The engine calls [useKey] itself with what it checks, so the yes is the key's successful use.
 */
interface BiometricAnswer {
    /** The challenge this answer was made for. */
    val challenge: AskChallenge

    /**
     * The authenticated key's use on [input]; it throws when the key cannot be used. On Android the key is an
     * auth-per-use EC P-256 signing key, and the output is its ECDSA signature over [input] in DER (SHA256withECDSA);
     * the engine verifies it with the public key it kept when the key was made before it counts a yes.
     */
    fun useKey(input: ByteArray): ByteArray
}
