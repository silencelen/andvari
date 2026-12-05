package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.InviteResult
import io.silencelen.andvari.core.app.LinkLifetimes
import io.silencelen.andvari.core.app.LinksScreen
import io.silencelen.andvari.core.app.OwnLinkKind
import io.silencelen.andvari.core.app.OwnLinkRow
import io.silencelen.andvari.core.app.PayloadSource
import io.silencelen.andvari.core.app.RoleInVault
import io.silencelen.andvari.core.app.content.ItemText
import io.silencelen.andvari.core.trust.MemberRole

/**
 * The page of the engine's links screen ([io.silencelen.andvari.core.app.AccountSnapshot.links]), drawn in place of the
 * vault's pages while it stands, as Android draws its Links section: the title; the rows that open a link someone sent,
 * scanned or pasted ([openRows]); the rows that make a link ([makeRows]); each open link of this device in the engine's
 * order with its kind, the picture of the link to scan, Copy, the time it still lives and Revoke; the links that were
 * answered, each as one line; the vaults that wait to be shared, each with the role it gives and a press that shares it
 * now; and Close, which closes the screen so that the page it was opened from stands again. The share sheet is not on
 * this page.
 *
 * A link is a secret while it lives: a row's id holds the link's own id ([OwnLinkRow.linkId]) made safe for an id, never
 * its text, and the text is read from the engine only by the picture and by Copy, at each drawing or tap, and kept by
 * neither. A link someone sent is a secret too: its text is the form's alone, in the field, and goes with the page; the
 * rows that take it carry the model's number of the page's opening, never anything of the text. A waiting share's rows
 * carry the model's own number of that share, and a vault's rows the model's own number of that vault on this page,
 * never a person's or a vault's id.
 */
internal object IphoneLinksRows {
    const val TITLE = "vault.links.title"
    const val CLOSE = "vault.links.close"

    /** What a row of one open link carries before its id; its parts. */
    private const val LINK = "vault.links.link"
    const val KIND = "kind"
    const val PICTURE = "picture"
    const val COPY = "copy"
    const val TIME_LEFT = "timeLeft"
    const val REVOKE = "revoke"

    /** What the line of an answered link carries before its link's id. */
    const val ANSWERED = "vault.links.answered"

    /** What the rows of a waiting share carry before its number; the part of its line; the part of the line of its role. */
    const val SHARE = "vault.links.share"
    const val SHARE_LINE = "line"
    const val SHARE_ROLE = "role"

    /** What the rows that open a link someone sent carry before the page's opening number; their parts. */
    const val OPEN = "vault.links.open"
    const val OPEN_SCAN = "scan"
    const val OPEN_FIELD = "field"
    const val OPEN_CONTINUE = "continue"

    /** What the rows that make a link carry: the lifetime's line, each lifetime after it by its minutes, the vaults, Make, the invitation. */
    const val MAKE = "vault.links.make"
    const val LIFETIME = "$MAKE.lifetime"
    const val VAULT = "$MAKE.vault"
    const val VAULT_ROLE = "role"
    const val VAULT_SWITCH = "switch"
    const val CREATE = "$MAKE.create"
    const val INVITATION = "$MAKE.invitation"

    /** The lifetimes offered for a connect link, as Android offers them: in person, a day, the longest the design allows. */
    internal val lifetimes: List<Int> = listOf(LinkLifetimes.IN_PERSON_MINUTES, 24 * 60, LinkLifetimes.CONNECT_LONGEST_MINUTES)

    /** A link's lifetime in words, as Android words it: minutes under an hour, hours under a day, days from there. */
    internal fun lifetimeWords(minutes: Int): IphoneText = when {
        minutes == LinkLifetimes.IN_PERSON_MINUTES -> IphoneText.ph(IphonePlaceholder.LINK_LIFETIME_IN_PERSON, minutes.toString())
        minutes < 60 -> IphoneText.ph(IphonePlaceholder.LINK_LIFETIME_MINUTES, minutes.toString())
        minutes % (24 * 60) == 0 && minutes / (24 * 60) == 1 -> IphoneText.ph(IphonePlaceholder.LINK_LIFETIME_A_DAY)
        minutes % (24 * 60) == 0 -> IphoneText.ph(IphonePlaceholder.LINK_LIFETIME_DAYS, (minutes / (24 * 60)).toString())
        else -> IphoneText.ph(IphonePlaceholder.LINK_LIFETIME_HOURS, (minutes / 60).toString())
    }

    /** The id of the row of link [linkId] that says [part]. */
    internal fun linkRowId(linkId: String, part: String): String = "$LINK.${IphoneSharingRows.idPart(linkId)}.$part"

    /**
     * Whether the rows draw this page for [snapshot]: the vault is open and the links stand, with none of the account's
     * screens that are drawn in front of them (the recovery kit, an opened link, comparing codes, a move, a device link).
     * Contacts open with no members list are drawn under this page, and the model closes them
     * ([IphoneTrustModel.onSnapshot]).
     */
    fun shows(place: Place, snapshot: AppSnapshot): Boolean {
        if (place.phase != AppPhase.UNLOCKED || snapshot.phase != AppPhase.UNLOCKED || place.screen != null) return false
        val a = snapshot.account ?: return false
        return a.links != null && a.kit == null && a.opened == null && a.comparing == null && a.moving == null &&
            a.deviceLink == null
    }

    fun page(form: IphoneForm, model: IphoneTrustModel, key: String, now: () -> AppSnapshot, actions: IphoneActions, frame: (List<IphoneRow>) -> List<IphoneRow>): IphoneRowList =
        form.list(key, false, false, false) {
            // The key is the vault list's: the page names itself.
            form.page("links")
            frame(rows(form, model, now(), actions))
        }

    /** The time left as Android writes it on a link: whole minutes, a colon, two digits of seconds, rounded up. */
    internal fun minutesSeconds(ms: Long): String {
        val s = IphoneDeviceLinkRows.secondsLeft(ms)
        return "${s / 60}:${(s % 60).toString().padStart(2, '0')}"
    }

    /** A link's kind and how many vaults it shares, with a line of its own for one, as Android words it. */
    private fun kindLine(link: OwnLinkRow): IphoneText = if (link.kind == OwnLinkKind.CONNECT) {
        counted(link.shares.size.toLong(), IphonePlaceholder.LINK_KIND_CONNECT, IphonePlaceholder.LINK_KIND_CONNECT_ONE)
    } else {
        counted(link.shares.size.toLong(), IphonePlaceholder.LINK_KIND_INVITATION, IphonePlaceholder.LINK_KIND_INVITATION_ONE)
    }

    private fun rows(form: IphoneForm, model: IphoneTrustModel, s: AppSnapshot, actions: IphoneActions): List<IphoneRow> {
        val screen = s.account?.links ?: return emptyList()
        val free = actions.linksFree
        val rows = ArrayList<IphoneRow>()
        rows += IphoneRow.Title(TITLE, IphoneSentences.placeholder(IphonePlaceholder.LINKS), true, false)
        rows += openRows(form, actions)
        rows += makeRows(form, s, screen, actions)
        val seen = HashSet<String>()
        for (link in screen.links) {
            val linkId = link.linkId
            // One row set per link: a second row of the same id would share every id with the first.
            if (!seen.add(linkId)) continue
            rows += IphoneRow.Line(linkRowId(linkId, KIND), kindLine(link), IphoneLineLook.PLAIN)
            if (model.ownLinkText(linkId) != null) {
                // The picture asks the engine at each drawing, for the link of that id that stands then, and keeps no copy.
                rows += IphoneRow.Picture(linkRowId(linkId, PICTURE), null) { model.ownLinkText(linkId)?.encodeToByteArray() }
                rows += form.clipPress(linkRowId(linkId, COPY), IphoneSentences.placeholder(IphonePlaceholder.LINK_COPY), null, IphonePressStyle.QUIET, true, { model.clipboardClearMs() }) {
                    model.ownLinkText(linkId)
                }
            }
            rows += IphoneRow.Line(linkRowId(linkId, TIME_LEFT), IphoneText.ph(IphonePlaceholder.LINK_TIME_LEFT, minutesSeconds(model.ownLinkTimeLeftMs(link))), IphoneLineLook.QUIET)
            rows += form.press(linkRowId(linkId, REVOKE), IphoneSentences.placeholder(IphonePlaceholder.LINK_REVOKE), null, IphonePressStyle.QUIET, free, false, emptyList()) { _, run ->
                actions.revokeLink(linkId) { run.done() }
            }
        }
        val answered = HashSet<String>()
        for (a in screen.answered) {
            if (!answered.add(a.linkId)) continue
            val placeholder = if (a.keyChanged) IphonePlaceholder.LINK_ANSWERED_KEY_CHANGED else IphonePlaceholder.LINK_ANSWERED
            rows += IphoneRow.Line("$ANSWERED.${IphoneSharingRows.idPart(a.linkId)}", IphoneText.ph(placeholder, ItemText.label(a.contact.label)), IphoneLineLook.PLAIN)
        }
        val shares = HashSet<Long>()
        for (w in screen.waitingShares) {
            val n = actions.linksShareNumber(w)
            if (!shares.add(n)) continue
            rows += IphoneRow.Line("$SHARE.$n.$SHARE_LINE", IphoneSharingRows.line(w.line), IphoneLineLook.PLAIN)
            // The role, read from the same share as the number, by the words the warning before a share uses: two shares of
            // one vault for one person in two roles never draw alike.
            val role = if (w.role == MemberRole.WRITER) RoleInVault.WRITER else RoleInVault.READER
            rows += IphoneRow.Line("$SHARE.$n.$SHARE_ROLE", IphoneText.Plain(IphoneSharingRows.roleWord(role)), IphoneLineLook.QUIET)
            rows += form.press("$SHARE.$n", IphoneSentences.placeholder(IphonePlaceholder.LINK_RELEASE_SHARE), null, IphonePressStyle.QUIET, free, false, emptyList()) { _, run ->
                actions.releaseShare(n) { run.done() }
            }
        }
        rows += form.press(CLOSE, IphoneSentences.placeholder(IphonePlaceholder.CLOSE), null, IphonePressStyle.QUIET, actions.linksClosable, false, emptyList()) { _, run ->
            actions.closeLinks()
            run.done()
        }
        return rows
    }

    /**
     * The rows that open a link someone sent, in Android's order: the scan, whose read text is handed on once, as read and
     * as scanned; the link field (a web address, monospaced, echoed); and the press, which hands the field's text trimmed,
     * as pasted. Both ask through [IphoneActions.openSentLink] and are enabled only while the page's presses may be pressed
     * ([IphoneActions.linksFree]), the press only while the field is not blank. Once the engine opened the link the field
     * forgets its text; after any other answer it keeps it. Every id carries the page's opening number
     * ([IphoneActions.linksOpening]), so that a press or a read kept from an earlier drawing finds no row and asks nothing.
     */
    private fun openRows(form: IphoneForm, actions: IphoneActions): List<IphoneRow> {
        val free = actions.linksFree
        val at = "$OPEN.${actions.linksOpening}"
        val field = "$at.$OPEN_FIELD"
        return listOf(
            form.scan("$at.$OPEN_SCAN", IphoneText.ph(IphonePlaceholder.SCAN_OPEN), free) { text ->
                actions.openSentLink(text, PayloadSource.SCANNED) {}
            },
            form.input(field, IphoneText.ph(IphonePlaceholder.LINK_FIELD), IphoneInputKind.ADDRESS, true, false, false, true, null),
            form.press("$at.$OPEN_CONTINUE", IphoneText.ph(IphonePlaceholder.CONTINUE), null, IphonePressStyle.SECOND, free && form.echoed(field).isNotBlank(), false, listOf(field)) { typed, run ->
                val link = typed[field].orEmpty().trim()
                if (link.isEmpty()) {
                    run.done()
                } else {
                    actions.openSentLink(link, PayloadSource.PASTED) { r -> if (r == InviteResult.DONE) run.answered(listOf(field)) else run.done() }
                }
            },
        )
    }

    /**
     * The rows that make a link, in Android's order: the lifetime's line and its three choices, one chosen; each vault of
     * the account, once, as a tick row (several may be ticked) and, while ticked, the role it would give by the Sharing
     * page's word for a role and the press that switches it; Make; and, where the links screen allows invitations, the
     * quiet press that makes an invitation instead. Whether a vault is ticked is this form's own, under an id that holds
     * the model's number of the vault; the lifetime, the roles and the numbers are kept by the model, which lets them go
     * when the page closes, at a lock and when the account on show changes ([IphoneActions.linksVaultNumber]), and gives
     * every vault a new number once a link is made, so that no tick of an earlier number is read again. Every choice,
     * tick and press here is enabled while the page's presses may be pressed ([IphoneActions.linksFree]), which they are
     * not while an act of the page waits for the name; Make and the invitation ask through
     * [IphoneActions.makeConnectLink] and [IphoneActions.makeInvitation], which read the choices as they stand at the tap.
     */
    private fun makeRows(form: IphoneForm, s: AppSnapshot, screen: LinksScreen, actions: IphoneActions): List<IphoneRow> {
        val free = actions.linksFree
        val rows = ArrayList<IphoneRow>()
        rows += IphoneRow.Line(LIFETIME, IphoneSentences.placeholder(IphonePlaceholder.LINK_LIFETIME), IphoneLineLook.PLAIN)
        val chosen = actions.linksMinutes
        for (m in lifetimes) {
            rows += form.choice("$LIFETIME.$m", lifetimeWords(m), null, chosen == m, free) { actions.chooseLinksMinutes(m) }
        }
        val seen = HashSet<String>()
        for (v in s.account?.vaults.orEmpty()) {
            if (!seen.add(v.vaultId)) continue
            val n = actions.linksVaultNumber(v.vaultId)
            val tick = form.tickRow("$VAULT.$n", IphoneSharingRows.vaultName(v), free)
            rows += tick
            val role = actions.linksVaultRole(n, tick.on)
            if (role != null) {
                val word = IphoneSharingRows.roleWord(if (role == MemberRole.WRITER) RoleInVault.WRITER else RoleInVault.READER)
                rows += IphoneRow.Line("$VAULT.$n.$VAULT_ROLE", IphoneText.Plain(word), IphoneLineLook.QUIET)
                rows += form.press("$VAULT.$n.$VAULT_SWITCH", IphoneSentences.placeholder(IphonePlaceholder.LINK_ROLE_SWITCH), null, IphonePressStyle.QUIET, free, false, emptyList()) { _, run ->
                    actions.switchLinksVaultRole(n)
                    run.done()
                }
            }
        }
        rows += form.press(CREATE, IphoneSentences.placeholder(IphonePlaceholder.LINK_CREATE), null, IphonePressStyle.SECOND, free, false, emptyList()) { _, run ->
            actions.makeConnectLink({ number -> form.ticked("$VAULT.$number") }) { run.done() }
        }
        if (screen.invitationsAllowed) {
            rows += form.press(INVITATION, IphoneText.of(CopyKey.SEND_INVITATION_INSTEAD), null, IphonePressStyle.QUIET, free, false, emptyList()) { _, run ->
                actions.makeInvitation { run.done() }
            }
        }
        return rows
    }
}
