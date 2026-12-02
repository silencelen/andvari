package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CopyLine
import io.silencelen.andvari.core.app.OwnershipOfferRow
import io.silencelen.andvari.core.app.PersonName
import io.silencelen.andvari.core.app.RoleInVault
import io.silencelen.andvari.core.app.SharedVaultRow
import io.silencelen.andvari.core.app.VaultLogState
import io.silencelen.andvari.core.app.content.ItemText

/**
 * The Sharing page of the open vault, as Android's Sharing page draws its first section: a way back to the list
 * ([IphoneActions.closeSharing]), the page's title and the section's title, then each shared vault of the account
 * ([AccountSnapshot.vaults]) in the snapshot's order, with its name, its role line and its state lines, the name field
 * and the press that creates a shared vault, and one quiet line for what the page does not draw yet. That press is the
 * only one on it that acts; the vaults' rows change nothing. Every row is made from the snapshot
 * of this drawing, so a vault that leaves the account's list leaves the page. A name a person or a server chose is shown
 * as one safe line ([ItemText.label]), inside a sentence too.
 */
internal object IphoneSharingRows {
    const val BACK = "vault.sharing.back"
    const val TITLE = "vault.sharing.title"
    const val VAULTS_TITLE = "vault.sharing.vaults.title"
    const val MORE = "vault.sharing.more.notDrawn"
    const val CREATE_NAME = "vault.sharing.create.name"
    const val CREATE = "vault.sharing.create"

    /** What a row of one vault carries before the vault's id. */
    private const val VAULT = "vault.sharing.vault"

    const val NAME = "name"
    const val ROLE = "role"
    const val OWNER = "owner"
    const val NAME_ONCE_ACCEPTED = "nameOnceAccepted"
    const val LOG = "log"
    const val HISTORY_HINT = "historyHint"
    const val OUT_OF_SPACE = "outOfSpace"
    const val OUT_OF_SPACE_WHOSE = "outOfSpace.whose"
    const val DELETED = "deleted"
    const val HELD_UNTIL = "heldUntil"
    const val CHANGE_WAITING = "changeWaiting"
    const val READ_ONLY = "readOnly"
    const val OFFER = "offer"
    const val UNFINISHED_MOVE = "unfinishedMove"

    /** What stands between the parts of a vault's role line, as Android joins them. */
    private const val PARTS = " · "

    /** The id of [vaultId]'s row that says [part]: the vault's id made safe for a row id ([idPart]), so no two vaults share one. */
    internal fun vaultRowId(vaultId: String, part: String): String = "$VAULT.${idPart(vaultId)}.$part"

    fun rows(form: IphoneForm, account: AccountSnapshot, actions: IphoneActions): List<IphoneRow> {
        val rows = ArrayList<IphoneRow>()
        // Leaving the page asks nothing of the engine: the way back is never held.
        rows += form.back(BACK, IphoneSentences.placeholder(IphonePlaceholder.ITEM_BACK), true) { actions.closeSharing() }
        rows += IphoneRow.Title(TITLE, IphoneSentences.placeholder(IphonePlaceholder.SHARING), false, false)
        rows += IphoneRow.Title(VAULTS_TITLE, IphoneSentences.placeholder(IphonePlaceholder.SHARED_VAULTS), true, false)
        for (v in account.vaults) {
            rows += IphoneRow.Line(vaultRowId(v.vaultId, NAME), vaultName(v), IphoneLineLook.PLAIN)
            rows += IphoneRow.Line(vaultRowId(v.vaultId, ROLE), IphoneText.Plain(roleLine(v)), IphoneLineLook.QUIET)
            rows += stateLines(v)
        }
        rows += createRows(form, actions)
        rows += IphoneRow.Line(MORE, IphoneSentences.placeholder(IphonePlaceholder.SCREEN_NOT_DRAWN), IphoneLineLook.QUIET)
        return rows
    }

    /**
     * Android's name field and its press that creates a shared vault. The press sends the field's text
     * ([IphoneActions.createSharedVault]); a blank name holds no text the form sends, so such a press asks nothing and
     * says nothing. It is enabled while nothing is busy and no create runs, and drawn busy while one does. A done answer
     * empties the field, as on Android; any other answer, a fault or a late answer keeps the typed name.
     */
    private fun createRows(form: IphoneForm, actions: IphoneActions): List<IphoneRow> {
        val field = form.input(CREATE_NAME, IphoneSentences.placeholder(IphonePlaceholder.VAULT_NAME_FIELD), IphoneInputKind.NAME, false, false, false, false, null)
        val creating = actions.sharingCreating
        val press = form.press(
            CREATE,
            IphoneSentences.placeholder(IphonePlaceholder.VAULT_CREATE),
            null,
            IphonePressStyle.SECOND,
            !creating && actions.sharingCreateFree,
            creating,
            listOf(CREATE_NAME),
        ) { typed, run ->
            actions.createSharedVault(typed[CREATE_NAME].orEmpty()) { r -> if (r != null && r.done) run.answered(listOf(CREATE_NAME)) else run.done() }
        }
        return listOf(field, press)
    }

    /**
     * What a shared vault's row says, in Android's order and under Android's conditions: its owner, the line that its name
     * comes once it is accepted, its history's state (in the error look for a history that failed or a key that was
     * refused), the history hint, the owner's lack of space and whose space it is, its deletion, the copy this device
     * keeps, the mark of a change that waits where no line of that change is handed, the line of a vault read only here,
     * an ownership offer, and a move out of it that is not finished (in the error look).
     */
    private fun stateLines(v: SharedVaultRow): List<IphoneRow> {
        val rows = ArrayList<IphoneRow>()
        fun add(part: String, text: IphoneText, look: IphoneLineLook = IphoneLineLook.QUIET) {
            rows += IphoneRow.Line(vaultRowId(v.vaultId, part), text, look)
        }
        v.owner?.let { add(OWNER, IphoneText.ph(IphonePlaceholder.VAULT_OWNER, personLine(it))) }
        if (v.name == null && (v.log == VaultLogState.CONNECT_FIRST || v.log == VaultLogState.CONFIRM_FIRST)) {
            add(NAME_ONCE_ACCEPTED, IphoneText.ph(IphonePlaceholder.VAULT_NAME_NOT_KNOWN))
        }
        logStateLine(v)?.let {
            add(LOG, it, if (v.log == VaultLogState.FAILED || v.log == VaultLogState.KEY_REFUSED) IphoneLineLook.ERROR else IphoneLineLook.PLAIN)
        }
        if (v.historyHint) add(HISTORY_HINT, IphoneText.of(CopyKey.VAULT_HISTORY_HINT))
        if (v.ownerOutOfSpace) {
            add(OUT_OF_SPACE, IphoneText.of(CopyKey.OWNER_OUT_OF_SPACE))
            v.outOfSpaceLine?.let { add(OUT_OF_SPACE_WHOSE, line(it)) }
        }
        // A deleted vault: the day its grace ends only where the server served one, else the shared code's line with no day.
        when {
            !v.deleted -> Unit
            v.purgeAtMs > 0 -> add(DELETED, IphoneText.ph(IphonePlaceholder.VAULT_DELETED_IN_GRACE, daySlot(v.purgeAtMs)))
            else -> v.deletedNoDayLine?.let { add(DELETED, line(it)) }
        }
        if (v.heldUntilMs > 0) add(HELD_UNTIL, IphoneText.ph(IphonePlaceholder.VAULT_HELD_UNTIL, daySlot(v.heldUntilMs)))
        // The plain mark only where the shared code hands no line of the change that waits.
        if (v.changeWaiting && v.waiting == null) add(CHANGE_WAITING, IphoneText.Plain(IphoneApproved.VAULT_CHANGE_WAITING_MARK))
        v.readOnlyLine?.let { add(READ_ONLY, line(it), IphoneLineLook.PLAIN) }
        v.offer?.let { add(OFFER, offerLine(v, it)) }
        v.unfinishedMove?.let { add(UNFINISHED_MOVE, line(it), IphoneLineLook.ERROR) }
        return rows
    }

    /**
     * A history state's line: the row's own line where it carries more (the sender to connect with or to confirm, who
     * removed this account), else the state's sentence ([IphoneSentences.vaultLogState]).
     */
    private fun logStateLine(v: SharedVaultRow): IphoneText? = when (v.log) {
        VaultLogState.VERIFIED -> null
        VaultLogState.CONNECT_FIRST -> v.connectFirstLine?.let { line(it) }
        VaultLogState.CONFIRM_FIRST -> IphoneText.approved(IphoneApproved.INCOMING_CONFIRM_FIRST, label(v.sharedBy?.serverName.orEmpty()))
        VaultLogState.FROZEN -> IphoneText.Plain(IphoneApproved.VAULT_HISTORY_FORKED)
        VaultLogState.KEY_MISSING -> IphoneText.Plain(IphoneApproved.VAULT_KEY_MISSING)
        VaultLogState.REMOVED -> IphoneText.ph(if (v.removedByOwner) IphonePlaceholder.VAULT_REMOVED_BY_OWNER else IphonePlaceholder.VAULT_REMOVED_UNVERIFIED)
        else -> IphoneSentences.vaultLogState(v.log)
    }

    /**
     * The note of an open ownership offer, by who reads it: the person offered their own line; the owner who made it the
     * approved note naming the member, the vault and the day it ends; any other member the line naming the person offered.
     */
    private fun offerLine(v: SharedVaultRow, offer: OwnershipOfferRow): IphoneText = when {
        offer.toMe -> IphoneText.ph(IphonePlaceholder.VAULT_OFFER_TO_YOU)
        v.role == RoleInVault.OWNER -> IphoneText.approvedNamed(
            IphoneApproved.OWNERSHIP_OFFER_NOTE,
            NameSlot.said(personLine(offer.to)),
            NameSlot.of(v.name?.let { label(it) }, IphoneText.ph(IphonePlaceholder.VAULT_NAME_IN_LINE_NOT_KNOWN)),
            NameSlot.said(daySlot(offer.expiresAtMs)),
        )
        else -> IphoneText.ph(IphonePlaceholder.VAULT_OFFER, personLine(offer.to))
    }

    /** A person as Android names them: a contact's label, the server's word marked as such, or this account. */
    private fun personLine(p: PersonName): String = when (p) {
        is PersonName.Contact -> label(p.label)
        is PersonName.Unverified -> CopyKey.MEMBER_UNVERIFIED.english + (p.serverName?.let { ": " + label(it) } ?: "")
        is PersonName.You -> IphoneText.ph(IphonePlaceholder.VAULT_YOU).shown()
    }

    /**
     * The vault's name; for a key that could not be opened the approved words in its place; any other row without a name
     * says, as its name, that this device does not know it.
     */
    private fun vaultName(v: SharedVaultRow): IphoneText = v.name?.let { IphoneText.Plain(label(it)) }
        ?: if (v.log == VaultLogState.KEY_MISSING) IphoneText.Plain(IphoneApproved.VAULT_KEY_MISSING_TITLE) else IphoneText.ph(IphonePlaceholder.VAULT_NAME_NOT_KNOWN_TITLE)

    /** The row's second line: "shared vault", and the account's role in it where it has one, as Android words a role. */
    private fun roleLine(v: SharedVaultRow): String =
        listOfNotNull(IphoneText.ph(IphonePlaceholder.LIST_SHARED_VAULT).shown(), v.role?.let { roleWord(it) }).joinToString(PARTS)

    private fun roleWord(role: RoleInVault): String = when (role) {
        RoleInVault.OWNER -> "owner"
        RoleInVault.WRITER -> "writer"
        RoleInVault.READER -> "reader"
    }

    /** A line of the shared code with every value shown as one safe line, as a name is. */
    private fun line(l: CopyLine): IphoneText = IphoneText.of(CopyLine(l.key, l.values.map { label(it) }))

    private fun label(text: String): String = ItemText.label(text)

    /**
     * A vault's id as part of a row's id, as the import's page makes it: letters, digits and the dash as they are, every
     * other character as an underscore, its code in hex and an underscore, so two ids never give the same part.
     */
    private fun idPart(id: String): String = buildString {
        for (c in id) {
            if (c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '-') append(c) else append('_').append(c.code.toString(16)).append('_')
        }
    }
}
