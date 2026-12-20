package io.silencelen.andvari.app.trust

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.People
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MenuDefaults
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.app.launchOvertakable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import io.silencelen.andvari.app.andvariCardEdge
import io.silencelen.andvari.core.app.AccountSnapshot
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.MemberRow
import io.silencelen.andvari.core.app.MembersScreen
import io.silencelen.andvari.core.app.MoveEverythingScreen
import io.silencelen.andvari.core.app.MoveKept
import io.silencelen.andvari.core.app.MoveStage
import kotlinx.coroutines.Job
import io.silencelen.andvari.core.app.OwnershipOfferRow
import io.silencelen.andvari.core.app.PersonName
import io.silencelen.andvari.core.app.RoleInVault
import io.silencelen.andvari.core.app.SharedVaultRow
import io.silencelen.andvari.core.app.VaultLogState
import io.silencelen.andvari.core.trust.MemberRole
import java.text.DateFormat
import java.util.Date

/** A person as the design names them: a contact's label only where the key is the pinned one, else the server's word marked as such. */
internal fun personLine(p: PersonName): UiText = when (p) {
    is PersonName.Contact -> UiText.Plain(p.label)
    is PersonName.Unverified -> UiText.Plain(CopyKey.MEMBER_UNVERIFIED.english + (p.serverName?.let { ": $it" } ?: ""))
    is PersonName.You -> UiText.ph(Placeholder.VAULT_YOU)
}

/** Whether the server named nobody as the one who wants to share the vault of [row]. */
private fun senderUnnamed(row: SharedVaultRow): Boolean = row.sharedBy?.serverName.isNullOrBlank()

/**
 * Each log state's line: the design's sentence where it gives one, the approved words where the design gave
 * none (a fork, a key that could not be opened, a sender to confirm here), otherwise a placeholder naming the state.
 * Where the server names no sender, the lines that would name them say "someone" instead ([OutcomeWords.vaultLogState]).
 */
internal fun logStateLine(row: SharedVaultRow): UiText? = when (row.log) {
    VaultLogState.VERIFIED -> null
    VaultLogState.CONNECT_FIRST -> if (senderUnnamed(row)) OutcomeWords.vaultLogState(row.log) else row.connectFirstLine?.let { UiText.of(it) }
    VaultLogState.CONFIRM_FIRST ->
        if (senderUnnamed(row)) OutcomeWords.vaultLogState(row.log) else UiText.approved(Approved.INCOMING_CONFIRM_FIRST, row.sharedBy?.serverName.orEmpty())
    // Never named: a name beside keys andvari can no longer confirm is no one's word (Approved.INCOMING_LINK_AGAIN stays unused).
    VaultLogState.LINK_AGAIN -> OutcomeWords.vaultLogState(row.log)
    // A sender this build can't check yet: never named, no confirm button.
    VaultLogState.NEEDS_NEWER -> OutcomeWords.vaultLogState(row.log)
    VaultLogState.FROZEN -> UiText.Plain(Approved.VAULT_HISTORY_FORKED)
    VaultLogState.KEY_MISSING -> UiText.Plain(Approved.VAULT_KEY_MISSING)
    VaultLogState.REMOVED -> UiText.ph(if (row.removedByOwner) Placeholder.VAULT_REMOVED_BY_OWNER else Placeholder.VAULT_REMOVED_UNVERIFIED)
    else -> OutcomeWords.vaultLogState(row.log)
}

/**
 * The row's name: the vault's, or for a key that could not be opened (nothing decrypted) the approved title in its
 * place; any other row without a name (an offer not accepted yet, a key that was refused) says, as its name, that this
 * device doesn't know it. Never a sentence in the name's place.
 */
/**
 * The mark at the head of a shared vault's row: its name's first letter, or a neutral mark where this phone does not
 * know the name (never the first letter of the words that stand in for it).
 */
internal fun vaultRowMark(row: SharedVaultRow): String =
    row.name?.trim()?.firstOrNull()?.uppercase() ?: NAMELESS_VAULT_MARK

/** The neutral mark of a vault whose name this phone does not know. */
internal const val NAMELESS_VAULT_MARK = "•"

internal fun vaultRowName(row: SharedVaultRow): String =
    row.name ?: if (row.log == VaultLogState.KEY_MISSING) Approved.VAULT_KEY_MISSING_TITLE else UiText.ph(Placeholder.VAULT_NAME_NOT_KNOWN_TITLE).shown()

/**
 * "You'll see this vault's name once you accept it.", only under a shared vault this account has not accepted yet (it
 * must connect with the sender, or confirm them on this device, first): there the name comes once it is accepted. Not
 * for a vault already accepted whose key was refused or is missing, where accepting will not show it.
 */
internal fun nameOnceAcceptedLine(row: SharedVaultRow): UiText? =
    if (row.name == null && (row.log == VaultLogState.CONNECT_FIRST || row.log == VaultLogState.CONFIRM_FIRST || row.log == VaultLogState.LINK_AGAIN)) {
        UiText.ph(Placeholder.VAULT_NAME_NOT_KNOWN)
    } else {
        null
    }

/** Under a vault from a contact who must be connected again: what that means, with no name; null for any other row. */
internal fun linkAgainDetailLine(row: SharedVaultRow): UiText? =
    if (row.log == VaultLogState.LINK_AGAIN) UiText.Plain(Approved.LINK_AGAIN_DETAIL_NO_NAME) else null

/**
 * Under [CopyKey.OWNER_OUT_OF_SPACE]: whose space it is, the shared code's line ([SharedVaultRow.outOfSpaceLine]:
 * one line when this account owns the vault, another otherwise); null when the owner is not out of space.
 */
internal fun outOfSpaceLine(row: SharedVaultRow): UiText? = row.outOfSpaceLine?.let { UiText.of(it) }

/**
 * The note on a vault while an ownership offer is open, by who reads it: the person offered gets their own line; the
 * owner who made it the approved note ({0} the member, {1} the vault, {2} the day it ends); any
 * other member the line that names the person offered. Only the owner ever reads the owner's note.
 */
internal fun offerLine(row: SharedVaultRow, offer: OwnershipOfferRow, endsOn: String): UiText = when {
    offer.toMe -> UiText.ph(Placeholder.VAULT_OFFER_TO_YOU)
    row.role == RoleInVault.OWNER ->
        UiText.approvedNamed(Approved.OWNERSHIP_OFFER_NOTE, NameSlot.said(personLine(offer.to).shown()), vaultSlot(row.name), NameSlot.said(endsOn))
    else -> UiText.ph(Placeholder.VAULT_OFFER, personLine(offer.to).shown())
}

/**
 * A vault's name in a sentence that quotes it, or, where this phone does not know it, the words that say so, which are
 * not a name and so stand without the sentence's quotes (never a dash in quotes).
 */
internal fun vaultSlot(name: String?): NameSlot = NameSlot.of(name, UiText.ph(Placeholder.VAULT_NAME_IN_LINE_NOT_KNOWN))

/** The question before an ownership offer: its title, its body and its confirm button. */
internal class OwnershipOfferQuestion(val title: UiText, val body: UiText, val ask: UiText)

/**
 * The ownership offer's dialog for [member] and [vault]: the approved title and "Ask {0} to take over" (Cancel is the existing
 * [CopyKey.CANCEL]); the body is [ownershipOfferBody].
 */
internal fun ownershipOfferQuestion(member: String, vault: String?): OwnershipOfferQuestion = OwnershipOfferQuestion(
    UiText.approvedNamed(Approved.OWNERSHIP_OFFER_TITLE, NameSlot.said(member), vaultSlot(vault)),
    ownershipOfferBody(),
    UiText.approved(Approved.OWNERSHIP_OFFER_ASK, member),
)

/**
 * The approved body says "They have 14 days", and core's offer now lasts exactly that (`OwnershipOffer.DAYS`), so the
 * dialog shows the approved words.
 */
internal fun ownershipOfferBody(): UiText = UiText.Plain(Approved.OWNERSHIP_OFFER_BODY)

/**
 * Until when this device keeps a held vault's copy, where the shared code gives a day: none for a copy that holds changes
 * not saved elsewhere ([SharedVaultRow.heldKeepsUnsaved]), which has no end date, and none for a row that is not held.
 */
internal fun heldUntilLine(v: SharedVaultRow): UiText? =
    if (v.heldUntilMs > 0 && !v.heldKeepsUnsaved) UiText.ph(Placeholder.VAULT_HELD_UNTIL, Dates.date(v.heldUntilMs)) else null

/** A frozen, failed or withheld vault, or one in the holding area: what is copied out may have been changed. */
internal fun mustWarnBeforeCopy(row: SharedVaultRow): Boolean =
    row.log == VaultLogState.FROZEN || row.log == VaultLogState.FAILED || row.log == VaultLogState.WITHHELD || row.heldUntilMs > 0

/**
 * Shared vaults (map §3.12 to §3.14, slice 15) on Sharing: a card for each vault ([SharedVaultCard]) that holds the
 * vault's settings and its members, then "Create a shared vault" as a card of its own. "Move everything to a new vault"
 * ([MoveEverythingView]) opens in a card above the vaults' cards.
 */
@Composable
internal fun SharedVaultsSection(model: TrustModel, s: AppSnapshot, account: AccountSnapshot) {
    Say(UiText.ph(Placeholder.SHARED_VAULTS), style = sectionTitleStyle())
    account.moving?.let { SettingsCard { MoveEverythingView(model, s, it) } }
    for (v in account.vaults) SharedVaultCard(model, s, account, v)
    CreateSharedVaultCard(model, s)
}

/**
 * One shared vault's card: its head ([VaultSettingsHead]: the tile, the name, the role line and the three-dot menu of
 * the vault's settings), under it what the vault's row says and what waits for this person's answer, as on the list
 * before, then its Members row ([VaultMembersRow]) where the vault has members to show (a role in it, and a log that is
 * not purged).
 */
@Composable
private fun SharedVaultCard(model: TrustModel, s: AppSnapshot, account: AccountSnapshot, v: SharedVaultRow) {
    SettingsCard {
        VaultSettingsHead(model, s, v)
        VaultStateLines(v, moveOfferedAbove = unfinishedMoveOfferedAbove(account, v))
        VaultAnswers(model, s, v)
        if (v.role != null && v.log != VaultLogState.PURGED) {
            HorizontalDivider()
            VaultMembersRow(model, s, account, v)
        }
    }
}

/**
 * A vault's Members row: the People icon, "Members", and the expand arrow at the right (down while folded, up while
 * unfolded). A tap unfolds this vault's members in its card and so folds any other card's (the app holds one vault's
 * members at a time, [AccountSnapshot.members]); a tap on the unfolded row folds it. The arrow is never spoken: the row's
 * click label says what a tap does.
 */
@Composable
private fun VaultMembersRow(model: TrustModel, s: AppSnapshot, account: AccountSnapshot, v: SharedVaultRow) {
    val open = account.members?.vault?.vaultId == v.vaultId
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(
            enabled = !s.busy,
            onClickLabel = UiText.ph(if (open) Placeholder.VAULT_MEMBERS_HIDE else Placeholder.VAULT_MEMBERS_SHOW).shown(),
            role = Role.Button,
        ) { if (open) model.act { vaults.closeMembers() } else model.run({ vaults.openMembers(v) }) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Default.People, null)
        Spacer(Modifier.width(16.dp))
        Say(UiText.ph(Placeholder.VAULT_MEMBERS), Modifier.weight(1f))
        Icon(if (open) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null)
    }
    if (open) account.members?.let { MembersView(model, s, account, it) }
}

/** "Create a shared vault" as a card of its own under the vaults' cards: its title, the name field, then its button. */
@Composable
private fun CreateSharedVaultCard(model: TrustModel, s: AppSnapshot) {
    SettingsCard {
        Say(UiText.ph(Placeholder.VAULT_CREATE), style = sectionTitleStyle())
        var name by remember { mutableStateOf("") }
        Field(UiText.ph(Placeholder.VAULT_NAME_FIELD), name) { name = it }
        Second(UiText.ph(Placeholder.VAULT_CREATE), enabled = name.isNotBlank() && !s.busy) {
            val n = name.trim()
            model.run({ vaults.createVault(n) }) { if (it.done) name = "" }
        }
    }
}

/**
 * The uncompared share warning as a card of its own, directly above the three-row card: the app's caution look (the
 * error container, its text in onErrorContainer), 16 dp inside and 16 dp to the next card, as a settings card. It
 * stands there whichever view the rows' card shows, and is not there at all while no share waits uncompared.
 */
@Composable
internal fun ShareWarningCard(model: TrustModel, s: AppSnapshot, account: AccountSnapshot) {
    account.shareWarning?.let { w ->
        androidx.compose.material3.Card(
            Modifier.fillMaxWidth().padding(bottom = 16.dp),
            colors = androidx.compose.material3.CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer,
            ),
            border = andvariCardEdge(),
        ) {
            Column(Modifier.padding(16.dp)) { UncomparedWarningView(model, s, w) }
        }
    }
}

/**
 * People, Links and the recently deleted shared vaults as one card of three rows: an icon, the words and a chevron,
 * 56 dp each, a divider between. A tap on a row asks for that view as its link did, and the open view stands in the
 * card in place of the rows. One view is shown at a time, in this order: People, else the deleted vaults, else Links.
 * Links, once open, stays open beneath People or the deleted vaults, so it keeps reading the answers to this device's
 * links; it is drawn last, so it is not shown while another view is. No row's press closes Links: People's closes the
 * deleted vaults, Links' closes People and the deleted vaults, and Recently deleted's closes People. A view's own close
 * (Close, or Back for the deleted vaults) brings the rows back: People's Close and the deleted vaults' Back also close
 * a Links left open beneath them. The recently deleted row is there only while the vault content is open, as before,
 * with what an opening refused under it. The uncompared share warning is not in this card: it has a card of its own
 * directly above it.
 */
@Composable
internal fun SharingRowsCard(model: TrustModel, s: AppSnapshot, account: AccountSnapshot) {
    val content by model.content.collectAsState()
    val c = content
    val state = c?.states?.collectAsState()?.value
    val scope = rememberCoroutineScope()
    var answer by remember(c) { mutableStateOf<String?>(null) }
    val deleted = state?.deletedVaults
    val peopleOpen = account.contacts != null
    val linksOpen = account.links != null
    SettingsCard {
        if (peopleOpen || linksOpen || deleted != null) {
            // One view shown, never two: People, else the deleted vaults, else Links. Links goes last, so a Links left
            // open beneath another view, to keep reading answers, is not drawn while that view is.
            when {
                peopleOpen -> PeopleSection(model, s, account)
                c != null && state != null && deleted != null -> DeletedVaultsView(model, c, state, deleted)
                linksOpen -> LinksSection(model, s, account)
            }
        } else {
            val row: @Composable (ImageVector, UiText, Boolean, () -> Unit) -> Unit = { icon, words, enabled, press ->
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(enabled = enabled, role = Role.Button, onClick = press),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(icon, null)
                    Spacer(Modifier.width(16.dp))
                    Say(words, Modifier.weight(1f))
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null)
                }
            }
            // One view is shown at a time: each press closes the other views, but not Links, before it opens its own.
            // Links stays open beneath another view so it keeps reading answers, and is drawn last; a view's own close
            // brings the rows back.
            row(Icons.Default.People, UiText.ph(Placeholder.PEOPLE), !s.busy) { c?.closeDeletedVaults(); model.run({ contacts.openContacts() }) }
            HorizontalDivider()
            row(Icons.Default.Link, UiText.ph(Placeholder.LINKS), !s.busy) { c?.closeDeletedVaults(); model.run({ contacts.closeContacts(); links.openLinks() }) }
            if (c != null && state != null) {
                HorizontalDivider()
                row(Icons.Default.Restore, UiText.ph(Placeholder.RECENTLY_DELETED), !state.busy) {
                    scope.launchOvertakable { answer = actionAnswer(c.openDeletedVaults()) }
                    model.act { contacts.closeContacts() }
                }
                answer?.let { Say(UiText.Plain(it), color = MaterialTheme.colorScheme.error) }
            }
        }
    }
}

/**
 * The shared vault whose three-dot menu a drawn screen shows open, by its id, for the screen images only: read once as
 * that menu's first open state. Nothing in the app provides it, so on a phone every vault's menu starts closed.
 */
internal val LocalDrawnVaultMenu = androidx.compose.runtime.staticCompositionLocalOf<String?> { null }

/** The member whose menu a drawn screen shows open, by their user id, for the screen images only, as [LocalDrawnVaultMenu]. */
internal val LocalDrawnMemberMenu = androidx.compose.runtime.staticCompositionLocalOf<String?> { null }

/**
 * The shared vault of [vaultId] while it is still in the list: null for none, or for a vault gone from the list
 * (deleted, left or revoked on another device). Sharing no longer opens a page per vault, so no screen reads it now.
 */
internal fun sharingVaultShown(account: AccountSnapshot, vaultId: String?): SharedVaultRow? =
    vaultId?.let { id -> account.vaults.firstOrNull { it.vaultId == id } }

/** What a shared vault's row says: its owner, its log state, the history hint, space, deletion, the holding area, a change waiting, an offer. */
internal fun unfinishedMoveOfferedAbove(account: AccountSnapshot, v: SharedVaultRow): Boolean =
    account.unfinishedMoves.any { it.vault.vaultId == v.vaultId }

@Composable
private fun VaultStateLines(v: SharedVaultRow, moveOfferedAbove: Boolean = false) {
    v.owner?.let { Quiet(UiText.ph(Placeholder.VAULT_OWNER, personLine(it).shown())) }
    nameOnceAcceptedLine(v)?.let { Quiet(it) }
    logStateLine(v)?.let { Say(it, color = if (v.log == VaultLogState.FAILED || v.log == VaultLogState.KEY_REFUSED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface) }
    linkAgainDetailLine(v)?.let { Quiet(it) }
    if (v.historyHint) Quiet(UiText.of(CopyKey.VAULT_HISTORY_HINT))
    if (v.ownerOutOfSpace) {
        Quiet(UiText.of(CopyKey.OWNER_OUT_OF_SPACE))
        outOfSpaceLine(v)?.let { Quiet(it) }
    }
    // A deleted vault: the day its grace ends only where the server served one, else the shared code's line with no day.
    deletedLine(v)?.let { Quiet(it) }
    heldUntilLine(v)?.let { Quiet(it) }
    // The plain mark only where the shared code hands no line of the change that waits (a move's own steps): a change it
    // draws ([SharedVaultRow.waiting]) is said by its own lines ([WaitingChangeView]).
    if (v.changeWaiting && v.waiting == null) Quiet(UiText.Plain(Approved.VAULT_CHANGE_WAITING_MARK))
    // Read-only here while its deletion by "Move everything" is signed and waiting: the shared code's line, as information.
    v.readOnlyLine?.let { Say(UiText.of(it)) }
    v.offer?.let { o -> Quiet(offerLine(v, o, Dates.date(o.expiresAtMs))) }
    // A move out of this vault that is not finished (kept across a lock and a restart): the shared code's line.
    if (!moveOfferedAbove) v.unfinishedMove?.let { Say(UiText.of(it), color = MaterialTheme.colorScheme.error) }
}

/**
 * What waits for this person's answer on a shared vault, on its row as on its page (the current app put an incoming
 * offer where it is seen at once): a change of theirs that waits to be sent, with the acts its row offers; a move stopped
 * on a frozen old vault, with "close this move"; confirm the sender on this device, accept an ownership offered to this
 * account.
 */
@Composable
private fun VaultAnswers(model: TrustModel, s: AppSnapshot, v: SharedVaultRow) {
    WaitingChangeView(model, s, v)
    FrozenMoveCloseView(model, s, v)
    v.senderToConfirm?.let { c -> Second(UiText.of(CopyKey.CONFIRM_ON_THIS_DEVICE), enabled = !s.busy) { model.run({ contacts.confirmOnThisDevice(c) }) } }
    if (v.offer?.toMe == true) {
        Second(UiText.ph(Placeholder.VAULT_ACCEPT_OWNERSHIP), enabled = !s.busy) { model.run({ vaults.acceptOwnership(v) }) }
    }
}

/**
 * The row's second line: "shared vault", and the account's role in it where it has one (the role's own name). The dot
 * is joined to the role by a no-break space, so a line that breaks there breaks before the dot and the dot goes down
 * with the role.
 */
internal fun sharedVaultRoleLine(v: SharedVaultRow): String =
    listOfNotNull(UiText.ph(Placeholder.LIST_SHARED_VAULT).shown(), v.role?.let { roleWord(it) }).joinToString(" ·" + kotlin.text.Typography.nbsp)

/**
 * The question before leaving a shared vault: [press] only opens it; [cancel] (its Cancel, or a dismiss) closes it with
 * nothing done; [yes] closes it and leaves, once, and only while it is open.
 */
internal class LeaveAsk {
    var open by mutableStateOf(false)
        private set

    fun press() {
        open = true
    }

    fun cancel() {
        open = false
    }

    fun yes(leave: () -> Unit) {
        if (!open) return
        open = false
        leave()
    }
}

/**
 * The leave question: it names the vault where it has a name, else (no name, or one that is empty or only spaces, as
 * the vault rows treat it) asks about "this vault" with no quotes.
 */
internal fun leaveQuestion(name: String?): UiText =
    if (name.isNullOrBlank()) UiText.ph(Placeholder.VAULT_LEAVE_QUESTION_UNNAMED) else UiText.ph(Placeholder.VAULT_LEAVE_QUESTION, name)

/**
 * The leave question as a dialog: the question, the line under it, Cancel (also a dismiss) and "Leave vault" in the
 * danger look, which is held while the app is busy.
 */
@Composable
internal fun LeaveQuestionDialog(name: String?, busy: Boolean, onCancel: () -> Unit, onYes: () -> Unit) {
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Say(leaveQuestion(name)) },
        text = { Say(Placeholder.VAULT_LEAVE_LINE) },
        confirmButton = {
            TextButton(onClick = onYes, enabled = !busy, colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) { Say(Placeholder.VAULT_LEAVE_YES) }
        },
        dismissButton = { TextButton(onClick = onCancel) { Say(CopyKey.CANCEL) } },
    )
}

/**
 * The question before "Remove from this device", on a shared vault's row and on a held copy's: with [lost] changes made
 * on this device that have not reached the server and go with the copy, it names them (one, or how many); with none, it
 * is the plain question.
 */
internal fun removeQuestion(lost: Int): UiText =
    if (lost <= 0) UiText.ph(Placeholder.HELD_REMOVE_CONFIRM) else counted(lost.toLong(), Placeholder.HELD_REMOVE_CONFIRM_WAITING, Placeholder.HELD_REMOVE_CONFIRM_WAITING_ONE)

/**
 * A shared vault's card head, as the current app's vault row: the tile with the name's first letter, the name, then
 * "shared vault · role", and at the right the three-dot menu of the vault's settings, spoken as the settings button
 * was. The menu holds what the vault's own page offered, under the same conditions and in the same order, each held
 * while the app is busy (Members aside: that is the card's own row): Rename first (an owner's, while the vault is
 * writable and open), Cancel the offer, Restore, Move everything, Save elsewhere; then, after a divider, the ways out
 * in the error colour: Remove from this device, then Delete this vault or Leave this vault. Their questions and
 * warnings are the page's. With nothing to offer there is no menu.
 *
 * Rename opens the rename field in the head's place. The call is the vault content's
 * ([VaultContent.renameSharedVault]: the name is encrypted and syncs to every member), the canonical call (the vault
 * content's, since 2026-11-15); the app API's `renameVault` is not used. The content checks the name, the role and the
 * vault itself; what it refuses is said in its own words. Offered only while the vault is open (a content instance
 * exists).
 */
@Composable
private fun VaultSettingsHead(model: TrustModel, s: AppSnapshot, v: SharedVaultRow) {
    val content by model.content.collectAsState()
    val c = content
    val scope = rememberCoroutineScope()
    var editing by remember(v.vaultId) { mutableStateOf(false) }
    var name by remember(v.vaultId) { mutableStateOf(v.name ?: "") }
    var said by remember(v.vaultId) { mutableStateOf<String?>(null) }
    var busy by remember(v.vaultId) { mutableStateOf(false) }
    // The screen images may draw this vault's menu open; on a phone it starts closed.
    val drawnMenu = LocalDrawnVaultMenu.current
    var menu by remember(v.vaultId) { mutableStateOf(drawnMenu == v.vaultId) }
    var confirmCopy by remember(v.vaultId) { mutableStateOf(false) }
    var confirmRemove by remember(v.vaultId) { mutableStateOf(false) }
    val leaving = remember(v.vaultId) { LeaveAsk() }
    val owner = v.role == RoleInVault.OWNER
    val canRename = c != null && v.role == RoleInVault.OWNER && v.writable && !v.deleted
    val canCancelOffer = v.offer?.let { o -> !o.toMe && owner } == true
    val canDelete = owner && !v.deleted && v.writable
    val canLeave = v.role != null && !owner && v.log != VaultLogState.REMOVED && v.log != VaultLogState.PURGED
    val others = canRename || canCancelOffer || (owner && v.deleted) || moveEverythingOffered(v) || v.canSaveElsewhere
    val givingUp = v.canRemoveFromDevice || canDelete || canLeave
    if (editing && c != null && canRename) {
        Field(UiText.ph(Placeholder.VAULT_NAME_FIELD), name) { name = it }
        said?.let { Say(UiText.Plain(it), color = MaterialTheme.colorScheme.error) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Quieter(UiText.of(CopyKey.CANCEL), enabled = !busy) { editing = false }
            Quieter(UiText.ph(Placeholder.VAULT_RENAME_SAVE), enabled = !busy && !s.busy && name.isNotBlank()) {
                busy = true
                scope.launchOvertakable {
                    val r = try {
                        c.renameSharedVault(v.vaultId, name)
                    } finally {
                        busy = false
                    }
                    said = renameSentence(r)
                    if (said == null) editing = false
                }
            }
        }
    } else {
        Row(Modifier.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            // The item's tile with the name's first letter; screen readers read the name itself.
            ItemTile(TileMark.Letter(vaultRowMark(v)))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(vaultRowName(v), style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                Text(sharedVaultRoleLine(v), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (others || givingUp) Box {
                IconButton(onClick = { menu = true }) {
                    Icon(Icons.Default.MoreVert, UiText.ph(Placeholder.VAULT_SETTINGS, vaultRowName(v)).shown())
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    if (canRename) {
                        DropdownMenuItem(text = { Say(UiText.ph(Placeholder.VAULT_RENAME)) }, enabled = !s.busy, onClick = {
                            menu = false
                            name = v.name ?: ""
                            said = null
                            editing = true
                        })
                    }
                    if (canCancelOffer) {
                        DropdownMenuItem(text = { Say(UiText.ph(Placeholder.VAULT_CANCEL_OFFER)) }, enabled = !s.busy, onClick = { menu = false; model.run({ vaults.cancelOffer(v) }) })
                    }
                    if (owner && v.deleted) {
                        DropdownMenuItem(text = { Say(UiText.ph(Placeholder.VAULT_RESTORE)) }, enabled = !s.busy, onClick = { menu = false; model.run({ vaults.restoreVault(v) }) })
                    }
                    if (moveEverythingOffered(v)) {
                        DropdownMenuItem(text = { Say(UiText.of(CopyKey.MOVE_EVERYTHING)) }, enabled = !s.busy, onClick = { menu = false; model.run({ vaults.openMoveEverything(v) }) })
                    }
                    if (v.canSaveElsewhere) {
                        DropdownMenuItem(text = { Say(UiText.ph(Placeholder.VAULT_SAVE_ELSEWHERE)) }, enabled = !s.busy, onClick = {
                            menu = false
                            if (mustWarnBeforeCopy(v)) confirmCopy = true else model.run({ vaults.saveItemsElsewhere(v, null) })
                        })
                    }
                    // The ways out of the vault last, after a divider, in the error colour.
                    if (others && givingUp) HorizontalDivider()
                    if (v.canRemoveFromDevice) {
                        DropdownMenuItem(text = { Say(UiText.of(CopyKey.REMOVE_FROM_THIS_DEVICE)) }, enabled = !s.busy, colors = MenuDefaults.itemColors(textColor = MaterialTheme.colorScheme.error), onClick = { menu = false; confirmRemove = true })
                    }
                    if (canDelete) {
                        DropdownMenuItem(text = { Say(UiText.ph(Placeholder.VAULT_DELETE)) }, enabled = !s.busy, colors = MenuDefaults.itemColors(textColor = MaterialTheme.colorScheme.error), onClick = { menu = false; model.run({ vaults.deleteVault(v) }) })
                    } else if (canLeave) {
                        DropdownMenuItem(text = { Say(UiText.ph(Placeholder.VAULT_LEAVE)) }, enabled = !s.busy, colors = MenuDefaults.itemColors(textColor = MaterialTheme.colorScheme.error), onClick = { menu = false; leaving.press() })
                    }
                }
            }
        }
    }
    // Leaving is asked first, as other acts that cannot be undone here: only the question's yes leaves.
    if (leaving.open) LeaveQuestionDialog(v.name, s.busy, onCancel = { leaving.cancel() }) { leaving.yes { model.run({ vaults.leaveVault(v) }) } }
    if (confirmCopy) {
        AlertDialog(
            onDismissRequest = { confirmCopy = false },
            text = { Say(CopyKey.CHECK_WHAT_YOU_COPY) },
            confirmButton = { TextButton(onClick = { confirmCopy = false; model.run({ vaults.saveItemsElsewhere(v, null) }) }) { Say(Placeholder.VAULT_SAVE_ELSEWHERE) } },
            dismissButton = { TextButton(onClick = { confirmCopy = false }) { Say(CopyKey.CANCEL) } },
        )
    }
    // The copy that goes can be the only one left: the question the held copies' screen asks, before anything is dropped.
    if (confirmRemove && v.canRemoveFromDevice) {
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            text = { Say(removeQuestion(v.lostWithCopy)) },
            confirmButton = { TextButton(onClick = { confirmRemove = false; model.act { vaults.removeFromThisDevice(v) } }) { Say(CopyKey.REMOVE_FROM_THIS_DEVICE) } },
            dismissButton = { TextButton(onClick = { confirmRemove = false }) { Say(CopyKey.CANCEL) } },
        )
    }
}

/** What a rename answered, in the content's words; null when it was done. */
internal fun renameSentence(r: ActionResult): String? = when (r) {
    is ActionResult.Failed -> r.message
    is ActionResult.NotDone -> r.message ?: UiText.ph(Placeholder.VAULT_RENAME_NOT_DONE).shown()
    else -> null
}

/**
 * Members (§3.13): each member as the design names them; "may be incomplete"; an account the operator deleted, with
 * "Remove from the list"; for the owner, role changes, remove (behind the warning, which offers "Move everything to a
 * new vault"), offer ownership, and adding a contact with a role.
 */
@Composable
private fun MembersView(model: TrustModel, s: AppSnapshot, account: AccountSnapshot, screen: MembersScreen) {
    var removing by remember(screen.vault.vaultId) { mutableStateOf<MemberRow?>(null) }
    var offering by remember(screen.vault.vaultId) { mutableStateOf<MemberRow?>(null) }
    var changingRole by remember(screen.vault.vaultId) { mutableStateOf<Pair<MemberRow, MemberRole>?>(null) }
    changingRole?.let { (m, next) ->
        val q = roleChangeQuestion(m, next)
        AlertDialog(
            onDismissRequest = { changingRole = null },
            text = { androidx.compose.foundation.layout.Column { Say(q.first); Quiet(q.second) } },
            confirmButton = { TextButton(onClick = { changingRole = null; confirmRoleChange(model, m, next) }) { Say(Placeholder.ROLE_CHANGE_CONFIRM) } },
            dismissButton = { TextButton(onClick = { changingRole = null }) { Say(CopyKey.CANCEL) } },
        )
    }
    offering?.let { m ->
        val q = ownershipOfferQuestion(personLine(m.who).shown(), screen.vault.name)
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { offering = null },
            title = { Say(q.title) },
            text = { Say(q.body) },
            confirmButton = { androidx.compose.material3.TextButton(onClick = { offering = null; model.run({ vaults.offerOwnership(m) }) }) { Say(q.ask) } },
            dismissButton = { androidx.compose.material3.TextButton(onClick = { offering = null }) { Say(CopyKey.CANCEL) } },
        )
    }
    // While the list may be incomplete, the design's "may be incomplete" goes in brackets after the heading and the
    // approved line under the list.
    Row(verticalAlignment = Alignment.CenterVertically) {
        Say(UiText.phNamed(Placeholder.VAULT_MEMBERS_OF, vaultSlot(screen.vault.name)), style = MaterialTheme.typography.titleSmall)
        if (screen.mayBeIncomplete) Say(UiText.Plain(" (" + CopyKey.MEMBERS_MAY_BE_INCOMPLETE.english + ")"), style = MaterialTheme.typography.titleSmall)
    }
    // The screen images may draw one member's menu open; on a phone every menu starts closed.
    val drawnMember = LocalDrawnMemberMenu.current
    for (m in screen.members) {
        // A tap opens the member's menu only where the owner's three links stood: an owner viewing another member the
        // operator has not deleted. Any other row opens nothing, so it is no press at all.
        val manage = screen.canManage && m.who !is PersonName.You && !m.deletedByOperator
        var menu by remember(screen.vault.vaultId, m.userId) { mutableStateOf(manage && drawnMember == m.userId) }
        val press = if (manage) {
            Modifier.clickable(enabled = !s.busy, onClickLabel = UiText.ph(Placeholder.VAULT_MEMBER_MANAGE, personLine(m.who).shown()).shown(), role = Role.Button) { menu = true }
        } else {
            Modifier
        }
        Box {
            // The name at the left, the role at the right, both by their first baseline: a wrapped name's role stands
            // level with its first line, as on a one-line row, not centred against its lines. The box keeps a one-line
            // row in the middle of its 48 dp.
            Box(Modifier.fillMaxWidth().then(press).heightIn(min = 48.dp), contentAlignment = Alignment.CenterStart) {
                Row(Modifier.fillMaxWidth()) {
                    Text(personLine(m.who).shown(), Modifier.weight(1f).alignByBaseline())
                    Text(roleWord(m.role), Modifier.alignByBaseline(), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (manage) {
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    val next = if (m.role == RoleInVault.READER) MemberRole.WRITER else MemberRole.READER
                    // A role change is asked first (as the web's walk of 2026-11-16), and so is the offer: each item only
                    // opens its question.
                    DropdownMenuItem(text = { Say(UiText.ph(Placeholder.LINK_ROLE_SWITCH)) }, enabled = !s.busy && m.role != RoleInVault.OWNER, onClick = { menu = false; changingRole = m to next })
                    DropdownMenuItem(text = { Say(UiText.ph(Placeholder.VAULT_OFFER_OWNERSHIP)) }, enabled = !s.busy && m.role != RoleInVault.OWNER, onClick = { menu = false; offering = m })
                    DropdownMenuItem(text = { Say(UiText.ph(Placeholder.VAULT_REMOVE_MEMBER)) }, enabled = !s.busy, colors = MenuDefaults.itemColors(textColor = MaterialTheme.colorScheme.error), onClick = { menu = false; removing = m })
                }
            }
        }
        m.deletedLine?.let { line ->
            Say(line)
            Quieter(UiText.of(CopyKey.REMOVE_FROM_THE_LIST), enabled = !s.busy) { model.run({ vaults.removeMember(m) }) }
        }
    }
    if (screen.mayBeIncomplete) Quiet(UiText.Plain(Approved.MEMBERS_MAY_BE_INCOMPLETE_WHY))
    if (screen.canManage) {
        val inVault = screen.members.map { it.userId }.toSet()
        val contacts = account.contacts?.contacts
        if (contacts == null) {
            TextButton(onClick = { model.run({ this.contacts.openContacts() }) }, enabled = !s.busy) {
                Icon(Icons.Default.PersonAdd, null)
                Spacer(Modifier.width(8.dp))
                Say(UiText.ph(Placeholder.VAULT_ADD_MEMBER))
            }
        } else {
            for (c in contacts.filter { it.userId !in inVault }) {
                Quieter(UiText.ph(Placeholder.VAULT_ADD_THIS_PERSON, c.label), enabled = !s.busy) { model.addMember(screen, c, MemberRole.READER) }
            }
        }
    }
    // The warning Add raised for a contact whose codes were never compared, here where it was asked for.
    model.membersWarning.collectAsState().value
    model.membersWarningOn(screen)?.let { MembersWarningView(model, s, it) }
    removing?.let { m ->
        RemoveMemberDialog(m, onCancel = { removing = null }, onMove = { removing = null; moveEverythingRemoving(model, m) }) { removing = null; model.run({ vaults.removeMember(m) }) }
    }
}

/**
 * The question before removing a member: its title names the person, the warning is the line under it, and Cancel
 * comes first (a dismiss is Cancel), then moving everything, then the remove itself.
 */
@Composable
internal fun RemoveMemberDialog(member: MemberRow, onCancel: () -> Unit, onMove: () -> Unit, onRemove: () -> Unit) {
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Say(UiText.ph(Placeholder.VAULT_REMOVE_MEMBER_ASK, personLine(member.who).shown())) },
        text = { Say(CopyKey.REMOVE_MEMBER_WARNING) },
        // Three answers do not fit one line on a phone: they stand one under another in one slot, the way out on top,
        // so that none is cut off and the dialog's own button row does not put Remove above Cancel.
        confirmButton = {
            Column(horizontalAlignment = Alignment.End) {
                TextButton(onClick = onCancel) { Say(CopyKey.CANCEL) }
                TextButton(onClick = onMove) { Say(CopyKey.MOVE_EVERYTHING) }
                TextButton(onClick = onRemove) { Say(Placeholder.VAULT_REMOVE_MEMBER) }
            }
        },
    )
}

/**
 * §6.7 step 8 on the members page: the warning the Links page shows, in the same words (the line, the vault, the
 * person, the role), Cancel, then Share now. Both buttons act on the model's held warning only.
 */
@Composable
private fun MembersWarningView(model: TrustModel, s: AppSnapshot, held: TrustModel.MembersWarning) {
    val w = held.warning
    Say(CopyKey.UNCOMPARED_WARNING, color = MaterialTheme.colorScheme.error)
    Text(w.vaultName + "  ·  " + w.label + "  ·  " + roleWord(w.role))
    Quieter(UiText.of(CopyKey.CANCEL), enabled = !s.busy) { model.cancelMembersWarning(held) }
    Second(UiText.ph(Placeholder.LINK_RELEASE_SHARE), enabled = !s.busy) { model.shareMembersWarning(held) }
    HorizontalDivider()
}

/**
 * A role change's question (no approved words: placeholders): who, the role they would hold, and what that role
 * allows. Nothing is signed until [confirmRoleChange].
 */
internal fun roleChangeQuestion(member: MemberRow, next: MemberRole): Pair<UiText, UiText> =
    UiText.ph(Placeholder.ROLE_CHANGE_ASK, personLine(member.who).shown(), roleWord(next)) to
        UiText.ph(if (next == MemberRole.WRITER) Placeholder.ROLE_WRITER_ALLOWS else Placeholder.ROLE_READER_ALLOWS)

/**
 * A role as every screen names it: the current app's words ("shared vault · writer", a member's "· reader"), from this
 * one place, so no screen shows a role by the word the server's records use for it.
 */
internal fun roleWord(role: RoleInVault): String = when (role) {
    RoleInVault.OWNER -> "owner"
    RoleInVault.WRITER -> "writer"
    RoleInVault.READER -> "reader"
}

/** [roleWord] for a role a person can be given (a writer or a reader). */
internal fun roleWord(role: MemberRole): String = roleWord(if (role == MemberRole.WRITER) RoleInVault.WRITER else RoleInVault.READER)

/** The confirmed role change: the one place the members screen signs a `role` entry. */
internal fun confirmRoleChange(model: TrustModel, member: MemberRow, next: MemberRole): Job =
    model.run({ vaults.changeRole(member, next) })

/**
 * A deleted vault's line ([SharedVaultRow.deleted], never read from the day): the day its grace ends where the server
 * served one ([SharedVaultRow.purgeAtMs]), else the shared code's line that names no day, as handed. Null for a vault
 * that is not deleted.
 */
internal fun deletedLine(v: SharedVaultRow): UiText? = when {
    !v.deleted -> null
    v.purgeAtMs > 0 -> UiText.ph(Placeholder.VAULT_DELETED_IN_GRACE, Dates.date(v.purgeAtMs))
    else -> v.deletedNoDayLine?.let { UiText.of(it) }
}

/**
 * "Move everything" is offered on this row (§3.13): to the vault's owner, on a vault whose
 * history is verified, frozen or failed, that is not deleted, and whose key this device holds (never on a withheld one).
 * On a frozen or failed vault it is the way out (T2-R-k), so it is offered although the vault is not writable.
 */
internal fun moveEverythingOffered(v: SharedVaultRow): Boolean =
    v.role == RoleInVault.OWNER && !v.deleted && v.canSaveElsewhere &&
        (v.log == VaultLogState.VERIFIED || v.log == VaultLogState.FROZEN || v.log == VaultLogState.FAILED)

/**
 * The remove dialog's "Move everything" for [member] (§3.13): the move removes them on the old log first and never adds
 * them to the new vault ([MoveEverythingScreen.removing]).
 */
internal fun moveEverythingRemoving(model: TrustModel, member: MemberRow): Job =
    model.run({ vaults.openMoveEverythingRemoving(member) })

/**
 * Start the move, or after a stop carry on into the new vault it made (under the name it was made with). A stop is said
 * by the screen's own lines ([moveStopLines], which carry its result), so it is not said a second time at the top.
 */
internal fun startMove(model: TrustModel, screen: MoveEverythingScreen, typed: String): Job =
    model.runSaying({ vaults.moveEverything(screen, screen.stopped?.toVaultName ?: typed.trim()) }, { r ->
        if (model.api.snapshot.account?.moving?.stopped != null) null else model.wordsFor(r)
    })

/**
 * Said before the person starts (§3.13): what moves (only the items in the vault now), and, when the old vault will be
 * kept, why: a frozen or failed vault stays; the remaining members who cannot be added from this phone, named; the
 * items this phone cannot read, counted. Each reason that holds is said, not only the one core leads with.
 */
internal fun moveBeforeStartLines(screen: MoveEverythingScreen): List<UiText> {
    val out = ArrayList<UiText>()
    out += UiText.of(screen.whatMoves)
    if (screen.sourceStays || screen.oldVaultKept == MoveKept.SOURCE_STAYS) out += UiText.of(CopyKey.MOVE_KEPT_SOURCE_STAYS)
    // With ticks (a frozen or failed vault) a member who cannot be added has their own mark in the list.
    val cannot = if (screen.ticksOffered) emptyList() else screen.members.filter { !it.canBeAdded }
    if (cannot.isNotEmpty() || screen.oldVaultKept == MoveKept.MEMBER_CANNOT_BE_ADDED) {
        out += UiText.of(CopyKey.MOVE_KEPT_NOT_ADDED)
        cannot.forEach { out += personLine(it.who) }
    }
    if (screen.unreadable > 0 || screen.oldVaultKept == MoveKept.UNREADABLE_ITEMS) out += UiText.of(CopyKey.MOVE_KEPT_UNREADABLE, screen.unreadable.toString())
    // A stopped run whose half-made vault holds someone this plan does not add starts fresh: the
    // shared code's own sentence.
    screen.startsFresh?.let { out += UiText.of(it) }
    return out
}

/**
 * Where a move stopped, as a sentence of its own per step (the design names the steps; no approved words exist for
 * them yet), so each can be given its words without a phrase of the code inside another sentence.
 */
internal fun moveStoppedAt(stage: MoveStage): Placeholder = when (stage) {
    MoveStage.REMOVE_MEMBER -> Placeholder.MOVE_STOPPED_REMOVING_MEMBER
    MoveStage.CREATE_VAULT -> Placeholder.MOVE_STOPPED_MAKING_VAULT
    MoveStage.TRANSFER_ITEMS -> Placeholder.MOVE_STOPPED_COPYING
    MoveStage.ADD_MEMBERS -> Placeholder.MOVE_STOPPED_ADDING_MEMBERS
    MoveStage.DELETE_OLD_VAULT -> Placeholder.MOVE_STOPPED_DELETING_OLD
}

/**
 * A move that stopped part-way (§3.13, "a stop says where"): at which step, the shared code's line ({0} the new vault,
 * {1} the old one, {2} of {3} items copied, and that moving again carries on from there), and what the step came to.
 */
internal fun moveStopLines(screen: MoveEverythingScreen, retryAfterSeconds: Int = 0): List<UiText> {
    val st = screen.stopped ?: return emptyList()
    return listOfNotNull(
        UiText.ph(moveStoppedAt(st.stage)),
        UiText.ofNamed(st.line, vaultSlot(st.toVaultName), vaultSlot(screen.vault.name), NameSlot.said(st.copied.toString()), NameSlot.said(st.total.toString())),
        UiText.forResult(st.result, retryAfterSeconds),
    )
}

/**
 * The space check's own line for the move (which limit, by how much), while the check says the copies do not fit, or
 * fit only by the sizes their files state; null when it fits, or when no check could be made.
 */
internal fun moveSpaceLine(screen: MoveEverythingScreen): UiText? {
    val space = screen.space ?: return null
    if (space.verdict != io.silencelen.andvari.core.app.content.SpaceVerdict.NOT_ENOUGH &&
        space.verdict != io.silencelen.andvari.core.app.content.SpaceVerdict.NOT_ENOUGH_ON_DECLARED_SIZES
    ) {
        return null
    }
    return space.line?.let { UiText.of(it) }
}

/**
 * The first screen's offer after an unlock for a "Move everything" that is not finished: the shared code's line (the
 * deletion signed and waiting, or a move that stopped part-way), "finish the move", which opens the move's screen on
 * that vault, and "later", which puts the offer off until the next unlock.
 */
@Composable
internal fun UnfinishedMoveOffer(model: TrustModel, s: AppSnapshot, move: io.silencelen.andvari.core.app.UnfinishedVaultMove) {
    Say(UiText.of(move.line), color = MaterialTheme.colorScheme.error)
    Second(UiText.ph(Placeholder.MOVE_FINISH), enabled = !s.busy) { model.run({ vaults.openMoveEverything(move.vault) }) }
    Quieter(UiText.ph(Placeholder.LATER), enabled = !s.busy) { model.act { vaults.unfinishedMoveLater(move) } }
}

/** A finished move that kept the old vault: into which new vault, how many items, the shared code's line why, and who was not added. */
internal fun moveFinishedLines(screen: MoveEverythingScreen): List<UiText> {
    val f = screen.finished ?: return emptyList()
    return listOf(counted(f.copied.toLong(), Placeholder.MOVE_FINISHED_INTO, Placeholder.MOVE_FINISHED_INTO_ONE, f.toVaultName), UiText.of(f.line, screen.unreadable.toString())) +
        f.notAdded.map(::personLine)
}

/**
 * Move everything to a new vault (§3.13): who is being removed; before the start, what moves and why the old vault will
 * be kept; the new name (after a stop, the stop's line instead: it carries on into the vault it made); the remaining
 * members, as a plain list on a vault in good standing (all of them are added again) and with tick boxes, none ticked,
 * only where core offers ticks (a frozen or failed vault, with the warning); progress; a finished move that kept the old
 * vault, with its line and a Close.
 */
@Composable
private fun MoveEverythingView(model: TrustModel, s: AppSnapshot, screen: MoveEverythingScreen) {
    var name by remember(screen.vault.vaultId) { mutableStateOf("") }
    Say(CopyKey.MOVE_EVERYTHING, style = MaterialTheme.typography.titleSmall)
    screen.removing?.let { r -> Say(UiText.ph(Placeholder.MOVE_REMOVING, personLine(r.who).shown())) }
    if (screen.finished != null) {
        for (line in moveFinishedLines(screen)) Say(line)
        Quieter(UiText.ph(Placeholder.CLOSE), enabled = !s.busy) { model.act { vaults.closeMoveEverything() } }
        HorizontalDivider()
        return
    }
    if (screen.sourceStays) {
        Say(CopyKey.CHECK_WHAT_YOU_COPY, color = MaterialTheme.colorScheme.error)
    }
    for (line in moveBeforeStartLines(screen)) Quiet(line)
    val stop = screen.stopped
    for (line in moveStopLines(screen, model.api.retryAfterSeconds())) Say(line, color = MaterialTheme.colorScheme.error)
    moveSpaceLine(screen)?.let { Say(it, color = MaterialTheme.colorScheme.error) }
    if (stop == null && screen.shortOfSpace) Quiet(UiText.of(CopyKey.OWNER_OUT_OF_SPACE))
    if (stop == null) Field(UiText.ph(Placeholder.VAULT_NAME_FIELD), name) { name = it }
    if (screen.ticksOffered) {
        for (m in screen.members) {
            // The row is the one tick, the box drawn inside it, so the member is read with it as one stop.
            val tickable = m.canBeAdded && !screen.running
            Row(Modifier.fillMaxWidth().toggleable(value = m.ticked, enabled = tickable, role = Role.Checkbox, onValueChange = { model.act { vaults.tickMember(screen, m, it) } }), verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = m.ticked, enabled = tickable, onCheckedChange = null, modifier = Modifier.minimumInteractiveComponentSize())
                Text(personLine(m.who).shown() + "  ·  " + roleWord(m.role))
            }
            if (!m.canBeAdded) Quiet(UiText.ph(Placeholder.MOVE_CONNECT_FIRST))
        }
    } else {
        for (m in screen.members) Text(personLine(m.who).shown() + "  ·  " + roleWord(m.role))
    }
    if (screen.running) Quiet(UiText.ph(Placeholder.MOVE_PROGRESS, screen.copied.toString(), screen.total.toString()))
    Main(UiText.of(CopyKey.MOVE_EVERYTHING), enabled = (stop != null || name.isNotBlank()) && !screen.running && !s.busy, busy = screen.running) {
        startMove(model, screen, name)
    }
    Quieter(UiText.ph(Placeholder.CLOSE), enabled = !screen.running && !s.busy) { model.act { vaults.closeMoveEverything() } }
    HorizontalDivider()
}
