package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.OwnLinkKind
import io.silencelen.andvari.core.app.OwnLinkRow
import io.silencelen.andvari.core.app.RoleInVault
import io.silencelen.andvari.core.app.content.ItemText
import io.silencelen.andvari.core.trust.MemberRole

/**
 * The page of the engine's links screen ([io.silencelen.andvari.core.app.AccountSnapshot.links]), drawn in place of the
 * vault's pages while it stands, as Android draws its Links section: the title; each open link of this device in the
 * engine's order with its kind, the picture of the link to scan, Copy, the time it still lives and Revoke; the links
 * that were answered, each as one line; the vaults that wait to be shared, each with the role it gives and a press that
 * shares it now; and Close,
 * which closes the screen so that the page it was opened from stands again. Making a link, the share sheet and the
 * camera are not on this page.
 *
 * A link is a secret while it lives: a row's id holds the link's own id ([OwnLinkRow.linkId]) made safe for an id, never
 * its text, and the text is read from the engine only by the picture and by Copy, at each drawing or tap, and kept by
 * neither. A waiting share's rows carry the model's own number of that share, never a person's or a vault's id.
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
        form.list(key, false, false, false) { frame(rows(form, model, now(), actions)) }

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
        rows += form.press(CLOSE, IphoneSentences.placeholder(IphonePlaceholder.CLOSE), null, IphonePressStyle.QUIET, free, false, emptyList()) { _, run ->
            actions.closeLinks()
            run.done()
        }
        return rows
    }
}
