package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountPrompt
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CopyLine
import io.silencelen.andvari.core.app.ForgetUnknownDeletion
import io.silencelen.andvari.core.app.IntentResult
import io.silencelen.andvari.core.app.MasterPasswordPrompt
import io.silencelen.andvari.core.app.OpenedInvite
import io.silencelen.andvari.core.app.SendFirstResult
import io.silencelen.andvari.core.app.ShareChoice
import io.silencelen.andvari.core.app.SignOutCheck
import kotlin.reflect.KClass

// The values the iPhone's screen model ([IphoneTrustModel]) hands its screens. Each is a plain value the Swift screens
// read field by field: an enum, an engine value, or a class whose fields are those. None holds a sentence: where the
// Android app's model hands its words, this model hands which line to say, and the iPhone app's words for each line are
// put to them in their own place. So nothing a server sends can become a line here.

/**
 * The lines that are the model's own, not the engine's: what a screen says where the model, not an intent's result,
 * decides what happened. The same lines the Android app's model says; the words for each are the iPhone app's.
 */
enum class ModelLine {
    /** A lock overtook the work: it was not done; do it again once unlocked. */
    LOCK_OVERTOOK,

    /** The person's own end of the session (a sign-out, the deletion, "Forget this server", a switch) overtook the work. */
    PERSON_ENDED_OVERTOOK,

    /** The server ended the session while the work ran: it was not done. */
    SESSION_ENDED_OVERTOOK,

    /** Something went wrong and andvari stopped it; nothing names a vault. */
    WENT_WRONG,

    /** Something went wrong with this vault; the other vaults and the rest of andvari still work. */
    VAULT_WENT_WRONG,

    /** A verified recovery was left unattended on its new-password screen and was dropped (the lock clock's). */
    RECOVERY_IDLE_DROPPED,

    /** Another account is kept on this phone: sign it out first, then try again ([Words.kept] names it). */
    KEPT_ACCOUNT_SIGN_OUT_FIRST,

    /** As [KEPT_ACCOUNT_SIGN_OUT_FIRST], for a kept session this phone could not confirm with its server. */
    KEPT_ACCOUNT_SIGN_OUT_FIRST_NOT_CONFIRMED,

    /** A recovery's new master password is in force; sign the kept account out, then sign in with it. */
    KEPT_ACCOUNT_PASSWORD_IN_FORCE,

    /** As [KEPT_ACCOUNT_PASSWORD_IN_FORCE], for a kept session this phone could not confirm with its server. */
    KEPT_ACCOUNT_PASSWORD_IN_FORCE_NOT_CONFIRMED,

    /** The two new master passwords typed on the new account's form are not the same: nothing was asked. */
    PASSWORDS_DIFFER,
}

/** The part of a screen that shows an answer in place, beside its own fields, rather than under the screen's top. */
enum class SaidSection {
    DEVICE_LINK,
    TWO_STEP,
    PASSWORD_CHANGE,
    RECOVERY,
    QUICK_UNLOCK,
    DELETION,

    /** The quick-unlock question in front of the vault's list: what its Turn on answered is said where it stood. */
    QUICK_UNLOCK_FRONT,

    /** The check of a recovery kit: what its Confirm answered is said under its tries line. */
    KIT_CHECK,
}

/**
 * Which biometric the phone unlocks with, as the phone says it: the quick-unlock question in front of the vault names it.
 * [UNKNOWN] while the phone said nothing, or has neither: the question then names no kind.
 */
enum class IphoneBiometryKind {
    UNKNOWN,
    FACE_ID,
    TOUCH_ID,
}

/**
 * The place a snapshot shows: its phase and the kind of screen, by its Kotlin class, not the screen object (a refusal
 * may publish the same screen again as a new object).
 */
class Place internal constructor(val phase: AppPhase, val screen: KClass<*>?) {
    override fun equals(other: Any?): Boolean = other is Place && other.phase == phase && other.screen == screen

    override fun hashCode(): Int = phase.hashCode() * 31 + (screen?.hashCode() ?: 0)
}

/**
 * What is said. At most one of [own], [placeholder], [key] and [line] is set; with none of them, the result it goes
 * with is said in its own words (a trouble, or the intent's own refusal). [kept] is the account this phone keeps that a
 * kept-account line names ([ModelLine.KEPT_ACCOUNT_SIGN_OUT_FIRST] and its kin); null otherwise. [placeholder] is an
 * answer the phone says in an entry of its own, as Android's screen says it.
 */
class Words internal constructor(
    val own: ModelLine?,
    val key: CopyKey?,
    val line: CopyLine?,
    val kept: MasterPasswordPrompt? = null,
    val placeholder: IphonePlaceholder? = null,
) {
    companion object {
        /** One of the model's own lines. */
        fun own(line: ModelLine): Words = Words(line, null, null)

        /** An answer said in the phone's own entry. */
        fun ph(placeholder: IphonePlaceholder): Words = Words(null, null, null, null, placeholder)

        /** An engine key's sentence. */
        fun key(key: CopyKey): Words = Words(null, key, null)

        /** An engine line, its slots filled by the engine. */
        fun line(line: CopyLine): Words = Words(null, null, line)

        /** The result's own words. */
        fun ofResult(): Words = Words(null, null, null)
    }
}

/**
 * What the last intent answered, and where: said in place on the screen [place] names. [section] names the part of the
 * screen that shows it ([IphoneTrustModel.runIn]); null for the line under the screen's top. [retryAfterSeconds] is the
 * engine's wait at the moment of the answer, for a result whose own words name it.
 *
 * [journey] is the journey ([io.silencelen.andvari.core.app.EntryScreen.journey]) of the screen the work was asked on,
 * compared by identity: the line is shown only while a screen of that same journey is on show, and is let go once
 * another journey, or none, is shown. Null for a line said on a screen of no journey: then [place] alone decides.
 */
class Said internal constructor(
    val place: Place,
    val result: IntentResult?,
    val words: Words,
    val section: SaidSection? = null,
    val retryAfterSeconds: Int = 0,
    internal val journey: Any? = null,
)

/** A contained fault with no answer shown in place: which vault, if known (an id, never shown), and the line. */
class WentWrong internal constructor(val vaultId: String?, val line: ModelLine)

// ---- the asks' states: declared now, their behaviour comes with the lock clock and the person's ends ----

/**
 * The result of a recovery's commit or of a registration that the server took while this phone refused the session,
 * kept beside the new kit while it is on show. [words] null where the kit's own line already is the result's sentence.
 */
class KitRefusal internal constructor(val result: IntentResult, val words: Words?)

/** Which act sends the account's name in a link ([LinkAct]). */
enum class LinkActKind {
    MAKE_CONNECT_LINK,
    MAKE_INVITATION,
    CONNECT,
    RETRY_CONNECTION,
}

/**
 * What the person asked for that sends the account's name in a link, waiting for the name when this phone keeps none.
 * [kind] says which; the fields of the other kinds are empty: [shares] and [minutes] for making a link or an invitation,
 * [opened] for "Connect" on an opened link, [prompt] for sending again the answer a sign-in still owes.
 */
class LinkAct internal constructor(
    val kind: LinkActKind,
    val shares: List<ShareChoice> = emptyList(),
    val minutes: Int = 0,
    val opened: OpenedInvite.Connect? = null,
    val prompt: AccountPrompt.ConnectionNotMade? = null,
) {
    companion object {
        /** Make a connect link that shares [shares], open for [minutes]. */
        fun makeConnectLink(shares: List<ShareChoice>, minutes: Int): LinkAct = LinkAct(LinkActKind.MAKE_CONNECT_LINK, shares = shares, minutes = minutes)

        /** Make an invitation, open for [minutes]. */
        fun makeInvitation(minutes: Int): LinkAct = LinkAct(LinkActKind.MAKE_INVITATION, minutes = minutes)

        /** "Connect" on the link [opened] that the snapshot shows. */
        fun connect(opened: OpenedInvite.Connect): LinkAct = LinkAct(LinkActKind.CONNECT, opened = opened)

        /** Send again the answer a sign-in still owes, the one [prompt] names. */
        fun retryConnection(prompt: AccountPrompt.ConnectionNotMade): LinkAct = LinkAct(LinkActKind.RETRY_CONNECTION, prompt = prompt)
    }
}

/**
 * The question for the name ([CopyKey.LINK_NAME_NEEDED]) and the act that waits for it. [refused] is the engine's key
 * for a name it did not keep. [typed] is what the person typed into the field, kept for it: only ever the person's own
 * text, never a line of the model's or the server's.
 */
class NameAsk internal constructor(val act: LinkAct, val refused: CopyKey?, val typed: String = "")

/** The steps of a sign-out's confirmation. */
enum class SignOutStep {
    /** Not asking. */
    CLOSED,

    /**
     * The confirmation: the engine's lines, "try sending them first", and the sign-out button. Over this phone's copy
     * that cannot be opened ([SignOutCheck.unopenableCopy]) it is the only step: the engine's line, the first answer
     * that tries the opening again ([SignOutCheck.tryAgainLabel]) and the second that deletes the copy
     * ([SignOutCheck.deleteCopyLabel]).
     */
    FIRST,

    /** The second confirmation, over a check that needs one ([SignOutCheck.needsConfirmation]). */
    SECOND,
}

/**
 * Where one sign-out confirmation stands: its [step], the engine's [check] as it shows it, what the last "try sending
 * them first" answered ([sendAnswer]), whether that is running ([sending]), whether it is the switch to another
 * server's invitation ([switching]) rather than a plain sign-out, whether the first answer over a copy that cannot be
 * opened, the opening tried again, is running ([trying]), and how many logins autofill caught for the check's account
 * would go with the sign-out, read with the check ([caught]; null: this phone cannot tell).
 */
class SignOutAskState internal constructor(
    val step: SignOutStep,
    val check: SignOutCheck?,
    val sendAnswer: SendFirstResult?,
    val sending: Boolean,
    val switching: Boolean,
    val trying: Boolean = false,
    caught: Int? = 0,
) {
    /** [caught], held as a plain number as every value here is: below 0 where this phone cannot tell. */
    private val caughtOrUnknown: Int = caught ?: -1

    val caught: Int? get() = caughtOrUnknown.takeIf { it >= 0 }
}

/** The second step of forgetting an account whose deletion got no answer, open for the engine's [check]. */
class ForgetUnknownAsk internal constructor(val check: ForgetUnknownDeletion)
