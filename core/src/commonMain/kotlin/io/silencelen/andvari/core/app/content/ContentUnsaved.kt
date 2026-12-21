package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.FillSnapshotStore
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int

/** What [ContentState.notice] is about, so an app can tell its notices apart without reading the sentence. */
enum class ContentNoticeKind {
    /** Something the person asked for went well ("Synced.", moved, copied, restored, deleted for good). */
    DONE,

    /** The change waits on this device and is sent when the server can be reached. */
    QUEUED,

    /** A refusal or failure of an intent whose screen had already gone. */
    REFUSED,

    /** A save with files that was cut short: finished now, finished in part, or not yet. */
    KEPT_SAVE,

    /** What this device keeps for later (kept saves, unfinished moves, the automatic saves) could not be read or carried over. */
    RECORDS,

    /**
     * What a lock cut short before it finished, said at the next unlock, and the end of a weak-password offer's save that
     * no screen that stood was told ([LockCutKind.OFFER_SAVED], [LockCutKind.OFFER_NOT_SAVED]), said at the next
     * opening or where the person is: [ContentState.lockCut] lists each.
     */
    LOCK,

    /**
     * A restore from the trash or a delete for good that the server answered as done and did not perform: the next read
     * of the trash still lists the item. Said once; a warning, not a success.
     */
    NOT_DONE_ON_SERVER,

    /**
     * An item restored or deleted for good on this device is in the trash again, after a later deletion by another
     * device or member: said as what is so, once, accusing nobody.
     */
    IN_TRASH_AGAIN,
}

/** What a lock cut short ([LockCut.kind]). */
enum class LockCutKind {
    /** A save not kept on this device ([io.silencelen.andvari.core.client.items.LockedBeforeKept]). [LockCut.name]: the item. */
    SAVE,

    /** An import the lock stopped: [LockCut.done] items saved of [LockCut.total]. */
    CSV_IMPORT,

    /** A copy of a held vault's items into a vault ([VaultContent.bringHeldItemsInto]): at least [LockCut.done] of [LockCut.total] copied, from [LockCut.name] into [LockCut.target]. */
    VAULT_COPY,

    /** A move of the item [LockCut.name] into [LockCut.target] that may not have finished. */
    MOVE,

    /** A copy of the one item [LockCut.name] into [LockCut.target] that may not have finished. */
    ITEM_COPY,

    /** A delete of the item [LockCut.name] that may not have finished. */
    ITEM_DELETE,

    /** The file [LockCut.name] was being added to an editor's item and was not. */
    FILE,

    /** A restore of [LockCut.name] from the trash that may not have finished. */
    RESTORE,

    /** Putting back an earlier version of [LockCut.name], not done. */
    VERSION,

    /**
     * A copy of a vault's items into the personal vault ([VaultContent.saveVaultItemsToPersonal]): at least [LockCut.done]
     * of [LockCut.total] copied, from [LockCut.name] into [LockCut.target]. Copying again copies every item again, the
     * ones already copied too, so its line never says that a second run makes no duplicates.
     */
    PERSONAL_COPY,

    /**
     * An editor of the existing item [LockCut.name] that held work not saved yet ([VaultContent.editorUnsaved]) when a
     * lock closed it: the work was not kept. Told from the record at rest ([LockCut.named] false) it names no item and
     * stands for [LockCut.total] such editors.
     */
    EDIT,

    /**
     * An editor of a new item, never saved, that held something ([VaultContent.editorUnsaved]) when a lock closed it: the
     * item was not saved. It has no name; [LockCut.total] is how many such editors, named or told from the record at rest.
     */
    ADDING,

    /**
     * The weak-password offer's save of the login [LockCut.name] (its stored name) ended with the server taking the made
     * password (applied, or the conflict answer that keeps it), and no screen that stood was told.
     */
    OFFER_SAVED,

    /**
     * The weak-password offer's save of the login [LockCut.name] (its stored name) ended with nothing stored: stopped
     * before its put went, a put whose request never left this device, or a change the server refused; no screen that
     * stood was told.
     */
    OFFER_NOT_SAVED,

    /** The weak-password offer's save of the login [LockCut.name] (its stored name) whose end the server's word cannot settle. */
    OFFER_UNKNOWN,

    /**
     * Not an end. The offer's save of the login [LockCut.name] (its stored name) was sent and its answer was lost.
     * Said once, by the content, while the vault stays open. Never at rest, never told from the record at rest.
     */
    OFFER_WAITING,
}

/**
 * One thing a lock cut short, as the next unlock's content says it ([ContentState.lockCut], with
 * [ContentNoticeKind.LOCK]). Names are labels (an item's name cut to a line, a file's safe name, a vault's name as this
 * device knows it), never a secret.
 */
class LockCut internal constructor(
    val kind: LockCutKind,
    val name: String,
    /** The vault written into, for COPY, MOVE and COPY_ITEM; "" otherwise. */
    val target: String,
    /** COPY and IMPORT: how many were done (at least), of [total]; 0 otherwise. EDIT and ADDING: [total] editors. */
    val done: Int,
    val total: Int,
    /**
     * False for one told from the record at rest alone ([UnsavedAtLock]): an earlier run of the app noted it and kept
     * its kind and counts, never its name, so [name] and [target] are "" and the line says it without one. A SAVE of
     * this kind stands for [total] saves.
     */
    internal val named: Boolean = true,
) {
    /** The sentence for this one ([ContentState.notice] joins them). */
    val line: String get() = ContentCopy.lockCut(this)
}

/**
 * Changes the person made that a lock overtook before this device kept them
 * ([io.silencelen.andvari.core.client.items.LockedBeforeKept]): a plain save (no files) not yet sealed, and the batches
 * of an import a lock stopped; and work a lock cut short before it finished (a copy into a vault with its counts, a move,
 * a delete, a file being added, a restore, an editor's work not saved yet). Keeping them would need a seal the lock has taken away, and the screen that
 * would have been told has gone, so the next unlock's content says it instead ([ContentState.notice], of kind
 * [ContentNoticeKind.LOCK], each in [ContentState.lockCut]).
 *
 * Held in this process's memory with its names: an item's name (never a secret of it), a file's or a vault's name, and
 * counts. One per account at one server ([ContentStores]), so another account never sees it; said until the app
 * reports its notice shown, and dropped with the account's other kept records when the person forgets the server or
 * the account, or the account is deleted ([ContentStores.drop]); a sign-out or a policy's removal of the copy keeps it.
 *
 * Beside it, [rest] keeps kinds and numbers only, so that an app the system ends while it is locked still tells it at
 * the next opening: how many saves were not kept, an import's kept and lost, for each piece of other work cut short
 * its kind, done and total, and the mark of unshown lines ([markUnshown]): how many lines of loss and copy notices an
 * opening whose record of them is not at rest, or could not be read, still had to show. No name of an item, a file or
 * a vault, no item's id,
 * and no text of a line; and the mark of an open editor holding work not saved ([editorOpen]), 1 or 0. It is written
 * before the
 * call that notes something returns, and holds everything this holder still has to tell and everything [taken] gave
 * out that is neither reported shown ([shown]) nor given back ([giveBack]). A holder made in a new process starts
 * from it: what it holds is told from the counts alone, and since this process never held their names, nothing is
 * counted twice. A record that cannot be read counts as holding nothing; nothing throws.
 */
class UnsavedAtLock internal constructor(
    /** The record at rest of this holder ([ContentStores.UNSAVED]); null: none, this holder alone. */
    private var rest: FillSnapshotStore? = null,
) {
    private val lock = SynchronizedObject()
    /** The items whose save was not kept, by item ([save]'s key), each with its label: items are counted, not names. */
    private val names = LinkedHashMap<String, String>()
    private var unkeyed = 0
    private var importKept = 0
    private var importLost = 0
    private val cuts = ArrayList<LockCut>()

    /** Saves an earlier run of the app noted, read from [rest]: a number, with no name and no item. */
    private var restSaves = 0

    /** What [taken] gave out that is neither reported shown ([shown]) nor given back ([giveBack]): kept in [rest] until then. */
    private val out = ArrayList<Taken>()

    /**
     * The mark of unshown lines, kept in [rest]: a count, and nothing else (no name, no id, no text). It counts the lines
     * of loss and the copy notices an opening still had to show when its own record of them ([ContentKeeping.unshown])
     * was not at rest, or lay at rest and could not be read, so that the next opening, in this process or a later one,
     * says one plain line that earlier
     * messages could not be shown. It goes when that opening keeps them at rest or they are shown ([markUnshown] 0), when
     * the next opening takes it ([takeUnshownMark]), and with [dropNotices] and [clear]. Declared before [load] runs.
     */
    private var unshown = 0

    /**
     * Notices said once of conflict copies that an opening held, not put away and not shown, when it closed: the next
     * opening of the account says them again ([takeNotices]). In this process's memory only, never in [rest]: a process
     * that ends drops them. They go with [clear] and [dropNotices].
     */
    private val notices = ArrayList<io.silencelen.andvari.core.client.items.ItemNotice>()

    /**
     * The mark of an open editor that holds work not saved yet, set by this process ([editorOpen]): 1 or 0, and nothing
     * else (no name, no id, no text). Kept in [rest] as the key `"editorOpen":1`, so that when the process ends with no
     * lock first (the app's own close, or the system ending it), the next process's opening still says, once and with no
     * name, that the work was not kept. It goes with [editorOpen] false, with a lock's note of that editor ([editor]),
     * and with [dropEditors], [dropNotices] and [clear]. Declared before [load] runs.
     */
    private var editorMark = 0

    /**
     * The same mark as an earlier process left it in [rest], read by [load] and kept apart from [editorMark]: an opening
     * says only a mark an earlier process left, never one this process set. Given out once ([takeEditorFromRest]); every
     * write of [rest] keeps it until then. Declared before [load] runs.
     */
    private var restEditor = 0

    init {
        synchronized(lock) { load() }
    }

    /**
     * A save of the item named [name] was not kept. [item] tells items apart (its id, or a new item's minted id): two
     * items with the same name, or two with no name, are two changes; a second save of the same item is one. Null: an
     * item this content cannot name by id, counted on its own.
     */
    internal fun save(name: String, item: String? = null) = synchronized(lock) {
        names[item ?: "unkeyed|${unkeyed++}"] = ItemText.label(name)
        persist()
    }

    /** An import kept [kept] of its items and not [lost] more. */
    internal fun import(kept: Int, lost: Int) = synchronized(lock) {
        importKept += kept
        importLost += lost
        persist()
    }

    /** Work of [kind] a lock cut short ([LockCut]). The offer's waiting line ([LockCutKind.OFFER_WAITING]) is ignored. */
    internal fun cut(kind: LockCutKind, name: String, target: String = "", done: Int = 0, total: Int = 0) = synchronized(lock) {
        // The waiting line lives in the content's memory alone: noted here it would reach rest and be said at an unlock.
        // It is ignored, never thrown at (this holder never throws).
        if (kind == LockCutKind.OFFER_WAITING) return@synchronized
        val label = if (kind == LockCutKind.FILE) name else ItemText.label(name)
        cuts += LockCut(kind, label, target, done, total)
        persist()
    }

    /**
     * What to tell the person, once, and each thing in it: null when nothing was lost or cut short. It stays in [rest]
     * until it is reported shown ([shown]) or given back ([giveBack]).
     */
    internal fun taken(): Taken? = synchronized(lock) {
        if (names.isEmpty() && restSaves == 0 && importLost == 0 && cuts.isEmpty()) return@synchronized null
        val all = ArrayList<LockCut>()
        names.values.forEach { all += LockCut(LockCutKind.SAVE, it, "", 0, 0) }
        if (restSaves > 0) all += LockCut(LockCutKind.SAVE, "", "", 0, restSaves, named = false)
        if (importLost > 0) all += LockCut(LockCutKind.CSV_IMPORT, "", "", importKept, importKept + importLost)
        val told = counted(cuts)
        all += told
        val saves = listOf(
            ContentCopy.unsavedAtLock(names.values.toList(), 0, 0),
            if (restSaves > 0) ContentCopy.unsavedAtRest(restSaves) else "",
            ContentCopy.unsavedAtLock(emptyList(), importKept, importLost),
        )
        val said = saves.filter { it.isNotEmpty() } + told.map { it.line }
        val t = Taken(said.joinToString(" "), all, LinkedHashMap(names), importKept, importLost, cuts.toList(), restSaves)
        names.clear()
        importKept = 0
        importLost = 0
        cuts.clear()
        restSaves = 0
        out += t
        t
    }

    /**
     * An editor a lock closed with work not saved yet ([LockCutKind.EDIT] of the item named [name], [LockCutKind.ADDING]
     * with no name), noted as [cut] notes work: the entry itself, so that a Save pressed as the lock came can take it
     * back ([forget]) and be told alone.
     */
    internal fun editor(kind: LockCutKind, name: String): LockCut = synchronized(lock) {
        LockCut(kind, ItemText.label(name), "", 0, 1).also {
            // As at [cut]: the waiting line is never noted, so never at rest; the entry is handed back unkept, no throw.
            if (kind == LockCutKind.OFFER_WAITING) return@also
            cuts += it
            // The lock tells this editor itself: this process's mark of an open editor goes in the same write.
            editorMark = 0
            persist()
        }
    }

    /** The entry [cut] ([editor]) goes, here and at rest, unless it was taken to be said already. */
    internal fun forget(cut: LockCut) = synchronized(lock) {
        if (cuts.removeAll { it === cut }) persist()
    }

    /**
     * The account signed out: the editors a lock closed ([LockCutKind.EDIT], [LockCutKind.ADDING]) and the ends of the
     * offer's saves ([LockCutKind.OFFER_SAVED], [LockCutKind.OFFER_NOT_SAVED], [LockCutKind.OFFER_UNKNOWN]) go, here
     * and at rest, since the person ended that session themselves. Everything else this holder holds stays, as before.
     * What a notice took and no report marked was given back by the vault's close before the sign-out, so it is among them.
     * The marks of an open editor ([editorMark], [restEditor]) go too.
     */
    internal fun dropEditors() = synchronized(lock) {
        val editors = cuts.removeAll { it.kind == LockCutKind.EDIT || it.kind == LockCutKind.ADDING || it.kind in OFFER_ENDS }
        if (dropEditorMarks() || editors) persist()
    }

    /** Both marks of an open editor cleared in memory; true when either was set. The caller writes [rest]. */
    private fun dropEditorMarks(): Boolean {
        val had = editorMark != 0 || restEditor != 0
        editorMark = 0
        restEditor = 0
        return had
    }

    /**
     * [cuts] as they are said: the editors of new items ([LockCutKind.ADDING]) are one entry with their count, and so
     * are the editors told from the record at rest ([LockCutKind.EDIT], named false), each where its first stood. An edit
     * with its item's name stays one entry of its own. What is kept and given back is [cuts] as noted.
     */
    private fun counted(cuts: List<LockCut>): List<LockCut> {
        val out = ArrayList<LockCut>()
        for (c in cuts) {
            val together = c.kind == LockCutKind.ADDING || (c.kind == LockCutKind.EDIT && !c.named)
            val i = if (together) out.indexOfFirst { it.kind == c.kind && (c.kind == LockCutKind.ADDING || it.named == c.named) } else -1
            if (i < 0) out += c else out[i] = LockCut(c.kind, "", "", 0, out[i].total + c.total, out[i].named && c.named)
        }
        return out
    }

    /**
     * [t], taken by an opening that closed before the person was shown it, waits again for the next opening, with
     * nothing counted twice: a save of an item noted again since is one change, under its newer label.
     */
    internal fun giveBack(t: Taken) = synchronized(lock) {
        out.removeAll { it === t }
        t.names.forEach { (item, label) -> if (item !in names) names[item] = label }
        importKept += t.importKept
        importLost += t.importLost
        restSaves += t.restSaves
        cuts.addAll(0, t.rawCuts)
        persist()
    }

    /**
     * The notice that said [t] was reported shown: exactly what [t] held leaves [rest]; anything noted after [t] was
     * built stays, to be told by the next notice.
     */
    internal fun shown(t: Taken) = synchronized(lock) {
        if (out.removeAll { it === t }) persist()
    }

    /** [taken]'s sentence alone. */
    internal fun take(): String? = taken()?.text

    internal fun clear() = synchronized(lock) {
        names.clear()
        importKept = 0
        importLost = 0
        cuts.clear()
        restSaves = 0
        out.clear()
        notices.clear()
        lines.clear()
        linesKind = null
        unshown = 0
        dropEditorMarks()
        persist()
    }

    /** [said] waits for the next opening; a notice held already (by its id) is not held twice. */
    internal fun carryNotices(said: List<io.silencelen.andvari.core.client.items.ItemNotice>) = synchronized(lock) {
        for (n in said) if (notices.none { it.id == n.id }) notices += n
    }

    /** What [carryNotices] holds, given out once, for the opening that says it. */
    internal fun takeNotices(): List<io.silencelen.andvari.core.client.items.ItemNotice> = synchronized(lock) {
        notices.toList().also { notices.clear() }
    }

    /**
     * Lines of loss an opening said and no report or dismiss covered when it closed ([ContentController.giveBackUnseen]),
     * in the order said, with the kind of the last of them: the next opening of the account tells them once
     * ([takeLines]). Like [notices], in this process's memory only, never in [rest]: a process that ends drops them. They
     * go with [clear] and [dropNotices].
     */
    private val lines = ArrayList<String>()
    private var linesKind: ContentNoticeKind? = null

    /** [said] waits for the next opening, under [kind]; a line held already is not held twice. */
    internal fun carryLines(said: List<String>, kind: ContentNoticeKind) = synchronized(lock) {
        if (said.isEmpty()) return@synchronized
        for (l in said) if (l !in lines) lines += l
        linesKind = kind
    }

    /** What [carryLines] holds and its kind, given out once, for the opening that tells it; null when it holds none. */
    internal fun takeLines(): Pair<List<String>, ContentNoticeKind>? = synchronized(lock) {
        val kind = linesKind
        val out = if (lines.isEmpty() || kind == null) null else lines.toList() to kind
        lines.clear()
        linesKind = null
        out
    }

    /**
     * The account signed out, or a policy removed its copy: what [carryNotices] and [carryLines] hold goes, and so do
     * the mark of unshown lines and the marks of an open editor, here and at rest.
     */
    internal fun dropNotices() = synchronized(lock) {
        notices.clear()
        lines.clear()
        linesKind = null
        val editor = dropEditorMarks()
        if (unshown != 0 || editor) {
            unshown = 0
            persist()
        }
    }

    /**
     * The mark of unshown lines is [n] (none below 1: 0 clears it), here and at rest: set by an opening whose record of
     * them is not at rest, or could not be read, to how many it still has to show, and to 0 by one that keeps them at
     * rest.
     */
    internal fun markUnshown(n: Int) = synchronized(lock) {
        val v = if (n > 0) n else 0
        if (v != unshown) {
            unshown = v
            persist()
        }
    }

    /** The mark of unshown lines, given out once to the opening that reads it, and cleared here and at rest; 0: none. */
    internal fun takeUnshownMark(): Int = synchronized(lock) {
        val n = unshown
        if (n != 0) {
            unshown = 0
            persist()
        }
        n
    }

    /** The mark of unshown lines as it stands, only read: nothing is cleared or written; 0: none. */
    internal fun unshownMark(): Int = synchronized(lock) { unshown }

    /**
     * A yes deleted the lines the mark of unshown lines counts: the mark is 0, here and at rest ([markAtRestDropped]).
     * Nothing else this holder holds changes, and its record at rest is never removed.
     */
    internal fun dropUnshownMark() = synchronized(lock) {
        unshown = 0
        markAtRestDropped(rest)
    }

    /**
     * [n] more unshown lines on the mark, here and at rest, in one write: the mark of a record that the account's records
     * moved onto ([ContentStores.carry]) and wrote over. Nothing below 1 changes it.
     */
    internal fun addUnshown(n: Int) = synchronized(lock) {
        if (n > 0) {
            unshown = if (unshown > Int.MAX_VALUE - n) Int.MAX_VALUE else unshown + n
            persist()
        }
    }

    /**
     * An open editor holds work not saved yet ([open] true), or no longer does: this process's mark of it
     * ([editorMark]), here and at rest, written only when it changes. The mark an earlier process left ([restEditor])
     * is not touched.
     */
    internal fun editorOpen(open: Boolean) = synchronized(lock) {
        val v = if (open) 1 else 0
        if (v != editorMark) {
            editorMark = v
            persist()
        }
    }

    /**
     * The mark of an open editor that an earlier process left at rest ([restEditor]), given out once to the opening that
     * says it, and cleared here and at rest; this process's own mark ([editorMark]) stays. False: none.
     */
    internal fun takeEditorFromRest(): Boolean = synchronized(lock) {
        val had = restEditor != 0
        if (had) {
            restEditor = 0
            persist()
        }
        had
    }

    /** This process's mark of an open editor and the one read from rest, as they stand: nothing cleared or written. */
    internal fun editorMarks(): Pair<Int, Int> = synchronized(lock) { editorMark to restEditor }

    /**
     * The marks of an open editor ([editorMarks]) of a holder or record that the account's records moved onto or from
     * ([ContentStores.carry]), joined to this holder's, each with its own kind: this process's with this process's, and
     * one read from rest with the one read from rest. One write, only when either changes.
     */
    internal fun joinEditor(marks: Pair<Int, Int>) = synchronized(lock) {
        val own = if (marks.first > 0) 1 else editorMark
        val fromRest = if (marks.second > 0) 1 else restEditor
        if (own != editorMark || fromRest != restEditor) {
            editorMark = own
            restEditor = fromRest
            persist()
        }
    }

    /** True when this holder has anything to tell or anything told and not yet reported. Neither mark counts. */
    internal fun holdsAny(): Boolean = synchronized(lock) {
        names.isNotEmpty() || restSaves > 0 || importKept > 0 || importLost > 0 || cuts.isNotEmpty() || out.isNotEmpty()
    }

    /**
     * The account's records moved to another name ([ContentStores.carry]): the record at rest is written at [to] and
     * then removed from where it was.
     */
    internal fun refile(to: FillSnapshotStore) = synchronized(lock) {
        val from = rest
        rest = to
        persist()
        if (from != null && from !== to) runCatching { from.delete() }
    }

    /** [rest] read into this holder; a record that is not there, or cannot be read, holds nothing. */
    private fun load() {
        val held = runCatching { rest?.read()?.let { decode(it) } }.getOrNull() ?: return
        restSaves = held.saves
        importKept = held.importKept
        importLost = held.importLost
        // A waiting line never lies at rest; one found there (a stray or damaged record) is skipped, so an unlock never says it.
        held.cuts.forEach { (kind, done, total) -> if (kind != LockCutKind.OFFER_WAITING) cuts += LockCut(kind, "", "", done, total, named = false) }
        unshown = held.unshown
        restEditor = if (held.editorOpen > 0) 1 else 0
    }

    /**
     * [rest] made to say what this holder holds, in kinds and numbers: every item noted once (one noted again since its
     * notice was taken is one change, as [giveBack] counts it), the saves of an earlier run, the import's counts and
     * each cut, the mark of unshown lines, and the mark of an open editor (this process's, or else the one read from rest
     * and not yet taken: every write keeps it). Nothing to say removes it. A write that fails is not thrown: the holder in
     * memory still tells it.
     */
    private fun persist() {
        val store = rest ?: return
        val items = LinkedHashSet<String>()
        out.forEach { items += it.names.keys }
        items += names.keys
        val saves = items.size + restSaves + out.sumOf { it.restSaves }
        val kept = importKept + out.sumOf { it.importKept }
        val lost = importLost + out.sumOf { it.importLost }
        val all = out.flatMap { it.rawCuts } + cuts
        val editor = if (editorMark > 0 || restEditor > 0) 1 else 0
        if (saves == 0 && kept == 0 && lost == 0 && all.isEmpty() && unshown == 0 && editor == 0) {
            runCatching { store.delete() }
            return
        }
        runCatching { store.write(encode(AtRest(saves, kept, lost, all.map { Triple(it.kind, it.done, it.total) }, unshown, editor))) }
    }

    /** [text] and [cuts] are what is said; the rest is what [giveBack] puts back as it was. */
    internal class Taken(
        val text: String,
        val cuts: List<LockCut>,
        val names: Map<String, String>,
        val importKept: Int,
        val importLost: Int,
        val rawCuts: List<LockCut>,
        /** Saves of an earlier run, told by their number alone. */
        val restSaves: Int = 0,
    )

    /**
     * The record at rest: kinds and numbers only. [unshown]: the mark of unshown lines, a count with nothing else.
     * [editorOpen]: the mark of an open editor holding work not saved, 1 or 0, with nothing else.
     */
    internal class AtRest(
        val saves: Int,
        val importKept: Int,
        val importLost: Int,
        val cuts: List<Triple<LockCutKind, Int, Int>>,
        val unshown: Int = 0,
        val editorOpen: Int = 0,
    )

    internal companion object {
        /** The ends of the weak-password offer's saves, noted for whoever is shown next. */
        val OFFER_ENDS = setOf(LockCutKind.OFFER_SAVED, LockCutKind.OFFER_NOT_SAVED, LockCutKind.OFFER_UNKNOWN)

        /**
         * `{"saves":n,"importKept":n,"importLost":n,"cuts":[["KIND",done,total],…]}`, with `,"unshown":n` only when the
         * mark of unshown lines is above 0, and after it `,"editorOpen":n` only when the mark of an open editor is above 0:
         * a record with neither mark is written byte for byte as before them.
         */
        fun encode(r: AtRest): ByteArray = JsonObject(
            buildMap<String, JsonElement> {
                put("saves", JsonPrimitive(r.saves))
                put("importKept", JsonPrimitive(r.importKept))
                put("importLost", JsonPrimitive(r.importLost))
                put("cuts", JsonArray(r.cuts.map { (k, d, t) -> JsonArray(listOf(JsonPrimitive(k.name), JsonPrimitive(d), JsonPrimitive(t))) }))
                if (r.unshown > 0) put("unshown", JsonPrimitive(r.unshown))
                if (r.editorOpen > 0) put("editorOpen", JsonPrimitive(r.editorOpen))
            },
        ).toString().encodeToByteArray()

        /**
         * [bytes] as a record, or null where anything in it is not as [encode] writes it. Each mark is optional: absent is
         * 0; present, it is a number of at least 0, never a string.
         */
        fun decode(bytes: ByteArray): AtRest? = runCatching {
            val o = Json.parseToJsonElement(bytes.decodeToString()) as JsonObject
            fun count(e: JsonElement?): Int = (e as JsonPrimitive).also { require(!it.isString) }.int.also { require(it >= 0) }
            val cuts = (o["cuts"] as JsonArray).map { e ->
                val a = e as JsonArray
                require(a.size == 3)
                val kind = (a[0] as JsonPrimitive).also { require(it.isString) }.content
                Triple(LockCutKind.entries.first { it.name == kind }, count(a[1]), count(a[2]))
            }
            val unshown = if (o.containsKey("unshown")) count(o["unshown"]) else 0
            val editorOpen = if (o.containsKey("editorOpen")) count(o["editorOpen"]) else 0
            AtRest(count(o["saves"]), count(o["importKept"]), count(o["importLost"]), cuts, unshown, editorOpen)
        }.getOrNull()

        /**
         * The record at rest [store] written again with its mark of unshown lines at 0 and every other count as it
         * lies. Never removed, even where the mark was all it held; nothing is written where the mark is 0 already or
         * the record is not there or cannot be read. Nothing throws.
         */
        fun markAtRestDropped(store: FillSnapshotStore?) {
            val held = runCatching { store?.read()?.let { decode(it) } }.getOrNull() ?: return
            if (held.unshown == 0) return
            runCatching { store?.write(encode(AtRest(held.saves, held.importKept, held.importLost, held.cuts, 0, held.editorOpen))) }
        }
    }
}
