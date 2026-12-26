package io.silencelen.andvari.core.app.content

/**
 * The ask in force at a switch of "Keep me signed in": which yes was given, so which work its words name. The locked
 * and the open question's lines name the loss lines ([ContentStores.UNSHOWN_LINES]) as "messages": their yes deletes
 * them. Every other ask names none: they stay wherever they lie unless the run read them.
 */
enum class SwitchAsk {
    /** No ask, or one that names no work: "Don't keep me signed in", a switch-off with no question, a start. */
    NONE,

    /** The locked question's yes: the kept account's kept saves, moves, files, restores, offer sends with their marks, and its copy's queue. */
    LOCKED_WORK,

    /** The open question's yes: the open account's records that could not be read (every readable one is read). */
    OPEN_WORK,

    /** The stopped line's yes: the copy and every record kept by its key. */
    STOPPED_COPY,

    /** "Remove it from this computer"'s yes: every copy kept here and every record kept by each copy's key. */
    EVERY_COPY,
}

/**
 * The one place that decides what a switch of "Keep me signed in" may delete ([mayDelete]). Both deleters (the
 * desktop's switch-off and start, and core's stopped road) delete exactly the names it returns, never a folder or a
 * wildcard. Work goes only where the run READ it or a yes ASKED for it; everything else stays at rest until its
 * account's next opening reads it.
 */
object KeptSwitch {
    private const val KEPT = "kept-"
    private const val VAULT = "vault-"
    private const val DB = ".db"

    /** The hex characters of a copy's key in its names ([io.silencelen.andvari.core.client.items.ItemCacheNames]). */
    private const val KEY_LENGTH = 32
    private val JOURNALS = listOf("-wal", "-shm", "-journal")

    /** [name] without the journal suffix SQLite gives the files beside a database. */
    private fun base(name: String): String = JOURNALS.firstOrNull { name.endsWith(it) }?.let { name.removeSuffix(it) } ?: name

    private fun isCopy(name: String): Boolean = base(name).let { it.startsWith(VAULT) && it.endsWith(DB) }

    /** The account key a record (`kept-<key>...`) or a copy (`vault-<key>.db`, and its journals) is named by; null for any other name. */
    fun keyOf(name: String): String? {
        val b = base(name)
        val key = when {
            isCopy(b) -> b.removePrefix(VAULT).removeSuffix(DB)
            b.startsWith(KEPT) && b.length >= KEPT.length + KEY_LENGTH -> b.substring(KEPT.length, KEPT.length + KEY_LENGTH)
            else -> return null
        }
        return key.takeIf { k -> k.length == KEY_LENGTH && k.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' } }
    }

    /** The copy's file name for [key]. */
    fun cacheFileOf(key: String): String = VAULT + key + DB

    /**
     * The names a switch may delete, out of [atRest] (records and file sets `kept-<key><kind>`, copies `vault-<key>.db`
     * with their journals). [read]: the names whose content the run carried before this switch (records copied to
     * memory, the copy the open vault carried). [ask]: the yes in force, for the account of [askedKey] where it names
     * one. [holdsWork]: whether a copy holds changes never sent, records to finish or a stop, or cannot tell.
     * [forbidden]: the keys whose server's policy forbids a copy here: nothing of them is spared (but the lock note).
     *
     * - A name of another form is none of core's: it goes, as before. The lock note (`-unsaved`) always stays.
     * - A copy (`vault-<name>.db` and its journals) is a copy whatever its name holds: it goes only as a copy goes
     *   below, never as a name of another form, so one whose mark cannot be read stays.
     * - What was read goes: its content is in the run.
     * - Loss lines go when the locked or the open line's yes names them (on its key: their "messages"); on any other
     *   ask they stay unless read. The lock note's mark of them drops with them, by the deleter ([ContentStores.unshownLinesAsked]).
     * - A copy goes when it holds no work, or when a yes names it (the locked or the stopped line on its key, or "Remove it").
     * - The record of applied saves (bookkeeping, no work) goes with its copy at rest here, whenever that copy goes.
     * - Any other record goes when a yes names its account's work ("Remove it": where its key has a copy here).
     */
    fun mayDelete(
        atRest: Set<String>,
        read: Set<String>,
        ask: SwitchAsk,
        askedKey: String?,
        holdsWork: (String) -> Boolean,
        forbidden: Set<String>,
    ): Set<String> {
        val copies = atRest.filter { isCopy(it) && keyOf(it) != null }.map { base(it) }.toSet()
        fun copyAsked(key: String?): Boolean = when (ask) {
            SwitchAsk.EVERY_COPY -> true
            SwitchAsk.LOCKED_WORK, SwitchAsk.STOPPED_COPY -> key != null && key == askedKey
            SwitchAsk.OPEN_WORK, SwitchAsk.NONE -> false
        }
        fun recordAsked(key: String): Boolean = when (ask) {
            SwitchAsk.EVERY_COPY -> cacheFileOf(key) in copies
            SwitchAsk.LOCKED_WORK, SwitchAsk.OPEN_WORK, SwitchAsk.STOPPED_COPY -> key == askedKey
            SwitchAsk.NONE -> false
        }
        return atRest.filter { name ->
            val b = base(name)
            if (b.startsWith(KEPT) && b.endsWith(ContentStores.UNSAVED)) return@filter false
            // A copy whose name holds no key of core's form is still a copy: only what decides a copy decides it.
            if (isCopy(b) && keyOf(b) == null) return@filter name in read || b in read || copyAsked(null) || !holdsWork(b)
            val key = keyOf(name) ?: return@filter true
            when {
                key in forbidden -> true
                name in read || b in read -> true
                isCopy(b) -> copyAsked(key) || !holdsWork(b)
                b.endsWith(ContentStores.UNSHOWN_LINES) -> (ask == SwitchAsk.LOCKED_WORK || ask == SwitchAsk.OPEN_WORK) && key == askedKey
                b.endsWith(ContentStores.APPLIED) -> cacheFileOf(key).let { c -> c in copies && (c in read || copyAsked(key) || !holdsWork(c)) }
                else -> recordAsked(key)
            }
        }.toSet()
    }
}
