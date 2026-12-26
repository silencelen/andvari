package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.InstanceLabel
import io.silencelen.andvari.core.app.MasterPasswordPrompt

/**
 * Whose vault and which server a master-password step names. [account] is the account's email, cleaned of hidden
 * characters ([cleanEmail]), or null where the screen names no account. [origin] is the full address the password is
 * sent to, exactly as the client holds it (the pinned card's origin), never the name the server gives itself.
 * [describedAccount] is the account the password field is described by: the shown one, except on the sign-in, where
 * the email is a field of its own and only the typed address describes the password field.
 */
internal class IphoneNaming(val account: String?, val origin: String, private val describedAccount: String? = account) {
    /** The account line as a screen reader says it, or null with no account line. */
    val spokenAccount: IphoneText? = account?.let { IphoneText.ph(IphonePlaceholder.NAMING_ACCOUNT_SPOKEN, it) }

    /** The server line as a screen reader says it: the whole origin, as held. */
    val spokenServer: IphoneText = IphoneText.ph(IphonePlaceholder.NAMING_SERVER_SPOKEN, origin)

    /**
     * The master-password field's spoken description: the described account and the server, or the server line alone
     * where no account describes the field.
     */
    val fieldDescription: IphoneText =
        describedAccount?.let { IphoneText.ph(IphonePlaceholder.NAMING_FIELD_DESCRIBED, it, origin) } ?: spokenServer

    /** The row of id [id] that draws both lines, or the server line alone where there is no account. */
    fun row(id: String): IphoneRow.Naming = IphoneRow.Naming(id, account, origin, spokenAccount, spokenServer)
}

/** Direction controls, zero-width characters and line breaks: an email is shown and read without them. */
private val HIDDEN_IN_AN_EMAIL: Set<Char> = buildSet {
    addAll(Char(0x202A)..Char(0x202E))
    addAll(Char(0x2066)..Char(0x2069))
    add(Char(0x200E))
    add(Char(0x200F))
    add(Char(0x061C))
    addAll(Char(0x200B)..Char(0x200D))
    add(Char(0x2060))
    add(Char(0xFEFF))
    add(Char(0x000A))
    add(Char(0x000D))
    add(Char(0x2028))
    add(Char(0x2029))
    add(Char(0x0085))
}

/** [email] as it is shown and read: every direction control, zero-width character and line break taken out. */
internal fun cleanEmail(email: String): String = email.filterNot { it in HIDDEN_IN_AN_EMAIL }

/** The account a line names: [email] cleaned, or null when there is none or nothing but blanks is left of it. */
private fun accountOf(email: String?): String? = email?.let(::cleanEmail)?.takeIf { it.isNotBlank() }

/** The lines of [email] on [label]'s server; a missing or blank email leaves the server line alone. */
internal fun naming(email: String?, label: InstanceLabel): IphoneNaming = IphoneNaming(accountOf(email), label.origin)

/** A password step that knows its account (the lock, the device link's password step): that account and its server. */
internal fun promptNaming(prompt: MasterPasswordPrompt): IphoneNaming = naming(prompt.email, prompt.instance)

/**
 * The sign-in, whose email is a field of its own on the same screen: only the server line is drawn, since an account
 * line would repeat the field and change as the person types, and the password field is described by [typedEmail],
 * cleaned.
 */
internal fun signInNaming(screen: EntryScreen.SignIn, typedEmail: String): IphoneNaming =
    IphoneNaming(null, screen.prompt.instance.origin, accountOf(typedEmail))
