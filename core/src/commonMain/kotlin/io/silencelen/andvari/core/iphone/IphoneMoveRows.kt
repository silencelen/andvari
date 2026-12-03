package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CopyLine
import io.silencelen.andvari.core.app.MoveEverythingScreen
import io.silencelen.andvari.core.app.MoveKept
import io.silencelen.andvari.core.app.MoveStage
import io.silencelen.andvari.core.app.RoleInVault
import io.silencelen.andvari.core.app.content.ItemText
import io.silencelen.andvari.core.app.content.SpaceVerdict
import io.silencelen.andvari.core.trust.MemberRole

/**
 * The page of moving everything in a shared vault to a new vault (the engine's
 * [io.silencelen.andvari.core.app.AccountSnapshot.moving]), in Android's order: the title; the member being removed;
 * once finished with the old vault kept, only what came of it and Close. Otherwise the warning of a vault that stays, the
 * lines before the start, where it stopped, the space it lacks, the name field (not after a stop: moving again carries on
 * into the vault it made), the members (with a tick each only where the engine offers ticks), the progress while it
 * runs, the main way on and Close. Every id carries the model's number of this opening of the page
 * ([IphoneTrustModel.moveNumber]), a member's its own id: a press kept from an earlier opening meets no row.
 */
internal object IphoneMoveRows {
    const val ROOT = "vault.move"
    const val TITLE = "title"
    const val REMOVING = "removing"
    const val CHECK = "check"
    const val BEFORE = "before"
    const val STOP = "stop"
    const val SPACE = "space"
    const val SHORT = "outOfSpace"
    const val NAME = "name"
    const val MEMBER = "member"
    const val MEMBER_LINE = "line"
    const val MEMBER_TICK = "tick"
    const val CONNECT_FIRST = "connectFirst"
    const val PROGRESS = "progress"
    const val FINISHED = "finished"
    const val MAIN = "main"
    const val CLOSE = "close"

    /** What a key of this page carries before the number of the opening on show. */
    private const val MARK = "+move"

    private const val PARTS = "  ·  "

    /** The id of the row [part] of the opening [number]. */
    fun id(number: Long, part: String): String = "$ROOT.$number.$part"

    /** The id of the row [part] of the member [userId] in the opening [number]: the member's own id, never a place. */
    fun memberId(number: Long, userId: String, part: String): String = "$ROOT.$number.$MEMBER.${IphoneSharingRows.idPart(userId)}.$part"

    /**
     * The page is drawn: the vault is open on an account (the place and the snapshot unlocked, no entry screen) and a
     * move stands. A device link's page, a recovery kit's page and an opened link's page are drawn in front of it.
     */
    fun shows(place: Place, snapshot: AppSnapshot): Boolean =
        place.phase == AppPhase.UNLOCKED && snapshot.phase == AppPhase.UNLOCKED && place.screen == null &&
            snapshot.account?.moving != null && !IphoneDeviceLinkRows.shows(place, snapshot) &&
            !IphoneKitRows.showsInVault(place, snapshot) && !IphoneOpenedRows.shows(place, snapshot)

    /** The mark of the opening on show for a key of this page, as [model] numbers openings. */
    fun keyMark(model: IphoneTrustModel): String = MARK + (model.moveNumber()?.toString() ?: "-")

    fun page(form: IphoneForm, model: IphoneTrustModel, key: String, now: () -> AppSnapshot, actions: IphoneActions, frame: (List<IphoneRow>) -> List<IphoneRow>): IphoneRowList =
        form.list(key, false, false, false) { frame(rows(form, model, now(), actions)) }

    private fun rows(form: IphoneForm, model: IphoneTrustModel, s: AppSnapshot, actions: IphoneActions): List<IphoneRow> {
        val screen = s.account?.moving ?: return emptyList()
        val n = model.moveNumber() ?: return emptyList()
        val asking = model.moveAsking()
        val rows = ArrayList<IphoneRow>()
        rows += IphoneRow.Title(id(n, TITLE), IphoneText.of(CopyKey.MOVE_EVERYTHING), true, false)
        screen.removing?.let { r ->
            rows += IphoneRow.Line(id(n, REMOVING), IphoneText.ph(IphonePlaceholder.MOVE_REMOVING, IphoneSharingRows.personLine(r.who)), IphoneLineLook.PLAIN)
        }
        val finished = screen.finished
        if (finished != null) {
            val lines = ArrayList<IphoneText>()
            lines += counted(finished.copied.toLong(), IphonePlaceholder.MOVE_FINISHED_INTO, IphonePlaceholder.MOVE_FINISHED_INTO_ONE, label(finished.toVaultName))
            lines += IphoneText.of(finished.line, screen.unreadable.toString())
            finished.notAdded.forEach { lines += IphoneText.Plain(IphoneSharingRows.personLine(it)) }
            lines.forEachIndexed { i, t -> rows += IphoneRow.Line(id(n, "$FINISHED.$i"), t, IphoneLineLook.PLAIN) }
            rows += close(form, n, !s.busy && !asking, actions)
            return rows
        }
        if (screen.sourceStays) rows += IphoneRow.Line(id(n, CHECK), IphoneText.of(CopyKey.CHECK_WHAT_YOU_COPY), IphoneLineLook.ERROR)
        beforeStart(screen).forEachIndexed { i, t -> rows += IphoneRow.Line(id(n, "$BEFORE.$i"), t, IphoneLineLook.QUIET) }
        val stop = screen.stopped
        stopLines(screen, model.api.retryAfterSeconds()).forEachIndexed { i, t -> rows += IphoneRow.Line(id(n, "$STOP.$i"), t, IphoneLineLook.ERROR) }
        spaceLine(screen)?.let { rows += IphoneRow.Line(id(n, SPACE), it, IphoneLineLook.ERROR) }
        if (stop == null && screen.shortOfSpace) rows += IphoneRow.Line(id(n, SHORT), IphoneText.of(CopyKey.OWNER_OUT_OF_SPACE), IphoneLineLook.QUIET)
        val field = id(n, NAME)
        if (stop == null) {
            rows += form.input(field, IphoneSentences.placeholder(IphonePlaceholder.VAULT_NAME_FIELD), IphoneInputKind.NAME, false, false, false, true, null)
        }
        for (m in screen.members) {
            val who = IphoneText.Plain(IphoneSharingRows.personLine(m.who) + PARTS + roleWord(m.role))
            if (screen.ticksOffered) {
                val tick = form.tickRow(memberId(n, m.userId, MEMBER_TICK), who, m.canBeAdded && !screen.running, first = m.ticked)
                // A member who cannot be added is not moved: the row is drawn off and unticked, whatever the form holds.
                rows += if (m.canBeAdded) tick else IphoneRow.Tick(tick.id, tick.label, false, tick.enabled, tick.tap)
                if (!m.canBeAdded) {
                    rows += IphoneRow.Line(memberId(n, m.userId, CONNECT_FIRST), IphoneSentences.placeholder(IphonePlaceholder.MOVE_CONNECT_FIRST), IphoneLineLook.QUIET)
                }
            } else {
                rows += IphoneRow.Line(memberId(n, m.userId, MEMBER_LINE), who, IphoneLineLook.PLAIN)
            }
        }
        if (screen.running) {
            rows += IphoneRow.Line(id(n, PROGRESS), IphoneText.ph(IphonePlaceholder.MOVE_PROGRESS, screen.copied.toString(), screen.total.toString()), IphoneLineLook.QUIET)
        }
        val named = stop != null || form.echoed(field).isNotBlank()
        val enabled = named && !screen.running && !s.busy && !asking
        val sends = if (stop == null) listOf(field) else emptyList()
        rows += form.press(id(n, MAIN), IphoneText.of(CopyKey.MOVE_EVERYTHING), null, IphonePressStyle.MAIN, enabled, screen.running || asking, sends) { typed, run ->
            // The ticks as the form holds them at the tap, by the member's own id; only those of rows that are on count,
            // so a tick left on a member who can no longer be added is not sent.
            val ticked = if (screen.ticksOffered) {
                screen.members.filter { it.canBeAdded && form.ticked(memberId(n, it.userId, MEMBER_TICK)) }.mapTo(LinkedHashSet()) { it.userId }
            } else {
                emptySet()
            }
            actions.moveEverything(n, typed[field].orEmpty(), ticked) { run.done() }
        }
        rows += close(form, n, !screen.running && !s.busy && !asking, actions)
        return rows
    }

    private fun close(form: IphoneForm, n: Long, enabled: Boolean, actions: IphoneActions): IphoneRow =
        form.press(id(n, CLOSE), IphoneSentences.placeholder(IphonePlaceholder.CLOSE), null, IphonePressStyle.QUIET, enabled, false, emptyList()) { _, run ->
            actions.closeMoveEverything(n)
            run.done()
        }

    /**
     * Said before the start, as Android says it: what moves, and each reason that holds for keeping the old vault (a
     * vault that stays; the members who cannot be added, named, where no ticks are offered; the items this phone cannot
     * read, counted); and the engine's line that a stopped run starts afresh.
     */
    private fun beforeStart(screen: MoveEverythingScreen): List<IphoneText> {
        val out = ArrayList<IphoneText>()
        out += IphoneText.of(screen.whatMoves)
        if (screen.sourceStays || screen.oldVaultKept == MoveKept.SOURCE_STAYS) out += IphoneText.of(CopyKey.MOVE_KEPT_SOURCE_STAYS)
        val cannot = if (screen.ticksOffered) emptyList() else screen.members.filter { !it.canBeAdded }
        if (cannot.isNotEmpty() || screen.oldVaultKept == MoveKept.MEMBER_CANNOT_BE_ADDED) {
            out += IphoneText.of(CopyKey.MOVE_KEPT_NOT_ADDED)
            cannot.forEach { out += IphoneText.Plain(IphoneSharingRows.personLine(it.who)) }
        }
        if (screen.unreadable > 0 || screen.oldVaultKept == MoveKept.UNREADABLE_ITEMS) out += IphoneText.of(CopyKey.MOVE_KEPT_UNREADABLE, screen.unreadable.toString())
        screen.startsFresh?.let { out += IphoneText.of(it) }
        return out
    }

    /**
     * Where a move stopped: the step, the engine's line with the two vaults' names and the counts, and what the step came
     * to, with the seconds to wait the engine gives now ([retryAfterSeconds]).
     */
    private fun stopLines(screen: MoveEverythingScreen, retryAfterSeconds: Int): List<IphoneText> {
        val st = screen.stopped ?: return emptyList()
        val step = when (st.stage) {
            MoveStage.REMOVE_MEMBER -> IphonePlaceholder.MOVE_STOPPED_REMOVING_MEMBER
            MoveStage.CREATE_VAULT -> IphonePlaceholder.MOVE_STOPPED_MAKING_VAULT
            MoveStage.TRANSFER_ITEMS -> IphonePlaceholder.MOVE_STOPPED_COPYING
            MoveStage.ADD_MEMBERS -> IphonePlaceholder.MOVE_STOPPED_ADDING_MEMBERS
            MoveStage.DELETE_OLD_VAULT -> IphonePlaceholder.MOVE_STOPPED_DELETING_OLD
        }
        val line = IphoneText.of(CopyLine(st.line, listOf(label(st.toVaultName), label(screen.vault.name.orEmpty()), st.copied.toString(), st.total.toString())))
        return listOfNotNull(IphoneSentences.placeholder(step), line, IphoneText.forResult(st.result, retryAfterSeconds))
    }

    /** The space check's own line while it says the copies do not fit, or fit only by the sizes their files state. */
    private fun spaceLine(screen: MoveEverythingScreen): IphoneText? {
        val space = screen.space ?: return null
        if (space.verdict != SpaceVerdict.NOT_ENOUGH && space.verdict != SpaceVerdict.NOT_ENOUGH_ON_DECLARED_SIZES) return null
        return space.line?.let { IphoneText.of(it) }
    }

    private fun roleWord(role: MemberRole): String =
        IphoneSharingRows.roleWord(if (role == MemberRole.WRITER) RoleInVault.WRITER else RoleInVault.READER)

    private fun label(text: String): String = ItemText.label(text)
}
