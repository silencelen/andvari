package io.silencelen.andvari.core.app.content

/**
 * Content states whose notice of kind [ContentNoticeKind.LOCK] holds the ends of editors a close other than a lock ended
 * ([ContentState.editorEnds]), with or without what a lock cut short ([ContentState.lockCut]), as the content says them:
 * [ContentState.notice] is their lines, the cuts' first, joined with one space, under a token of its own. For the apps'
 * tests of the notice's lines: a [LockCut] and an [EditorEnd] are made only inside the shared code, and the fake content
 * raises no end. Every other field is the fake content's own.
 */
object LockNoticeEndsStates {
    /** What a lock cut short (the item "Bank" was not deleted) and one editor the server's end closed (the item "Mail"). */
    fun cutAndEnd(): ContentState = lockNotice(listOf(bankNotDeleted()), listOf(EditorEnd(CloseRoad.SERVER_END, "Mail")))

    /** Nothing a lock cut short; two editors the server's end closed: the item "Mail"'s, then a new item's. */
    fun twoEnds(): ContentState =
        lockNotice(emptyList(), listOf(EditorEnd(CloseRoad.SERVER_END, "Mail"), EditorEnd(CloseRoad.SERVER_END, null)))

    /**
     * What a lock cut short, an end on a road with no line ([CloseRoad.LOCK]'s, whose [EditorEnd.line] is ""), then an
     * end the server's end made (the item "Mail").
     */
    fun cutLinelessEndAndEnd(): ContentState = lockNotice(
        listOf(bankNotDeleted()),
        listOf(EditorEnd(CloseRoad.LOCK, "Notes"), EditorEnd(CloseRoad.SERVER_END, "Mail")),
    )

    private fun bankNotDeleted() = LockCut(LockCutKind.ITEM_DELETE, "Bank", "", 0, 0)

    private fun lockNotice(cuts: List<LockCut>, ends: List<EditorEnd>): ContentState {
        val s = FakeVaultContent().state
        val text = (cuts.map { it.line } + ends.map { it.line }).filter { it.isNotEmpty() }.joinToString(" ")
        return ContentState(
            revision = s.revision, items = s.items, query = s.query, vaults = s.vaults, vaultNotices = s.vaultNotices,
            sync = s.sync, queued = s.queued, serverStopped = s.serverStopped, syncing = s.syncing, busy = s.busy,
            error = s.error, notice = text, trash = s.trash, history = s.history, attachmentDraft = s.attachmentDraft,
            upload = s.upload, held = s.held, copying = s.copying, csvImport = s.csvImport, exporting = s.exporting,
            health = s.health, pendingSaves = s.pendingSaves, appliedSaves = s.appliedSaves, deletedVaults = s.deletedVaults,
            space = s.space, storage = s.storage, noticeKind = ContentNoticeKind.LOCK, lockCut = cuts, noticeToken = 41L,
            removingLine = s.removingLine, editorEnds = ends,
        )
    }
}
