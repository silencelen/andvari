package io.silencelen.andvari.core.iphone

import kotlinx.coroutines.CancellationException

/**
 * What a screen keeps beside the text a person types, as the phone's view keeps it: ticks, the chosen pick of each
 * group, flags (a question that is open, "answer now" pressed, a notice closed), the echoed texts, each input's reset
 * number, a line said by the screen itself, and the presses in flight. It belongs to one [IphoneRowList.screenKey]: a
 * list of another key drops all of it but the runs in flight, and an answer of a run started before that changes nothing
 * of the new form.
 *
 * A tap acts only while the form it was built for has not been dropped since, where [keyNow] gives the key of the screen
 * on show now, while that key is still the tap's, and while exactly one row of the newest list of this form still draws
 * the same tap (same kind, same id, a pick's same group) enabled at the same place (at the top of the list, or inside the
 * body, the yes or the no of the question of one id, or as the dismiss or the action of the notice of one id); it then
 * acts as that newest tap does. Where two rows of one list claim one offer, neither is offered: that is a fault of the
 * screen's code, and the wrong action never runs for it. A tap built outside a list read is never offered. Reading the
 * same screen again with nothing changed therefore leaves every tap of the earlier list acting. A run in flight keeps its
 * press of its key busy until it ends, whatever lists are read in between.
 *
 * Every change calls [changed] once, so that Swift asks for the rows again; every list read calls [listed]. Taps run
 * inside the containment of a plain call of [IphoneActions]: a fault is said once above the screen, the lock is said as
 * the lock, a cancellation leaves the call. It keeps no typed text but that of an echoed input of the newest list; a
 * secret kind is never echoed ([IphoneRow.Input.echo]).
 */
internal class IphoneForm(
    private val model: IphoneTrustModel,
    private val keyNow: (() -> String)?,
    private val listed: (IphoneForm) -> Unit,
    private val changed: () -> Unit,
) {
    var key: String? = null
        private set

    /**
     * Bumped when the form is dropped: a run of an older form answers into nothing but the end of its busy press, and a
     * tap of an older form does nothing.
     */
    private var generation = 0

    /**
     * The taps and scans the newest list draws enabled, each under its [IphoneTap.offer] followed by its place, where
     * exactly one row of that list claims that offer at that place: only what is here acts.
     */
    private var offers = HashMap<List<String>, IphoneTap>()
    private var scans = HashMap<List<String>, IphoneScanRead>()

    /** How many lists this form has read: a tap's place is set by the read it was walked in ([IphoneTap.placedIn]). */
    private var reads = 0

    private val ticks = HashMap<String, Boolean>()
    private val picks = HashMap<String, String>()
    private val flags = HashSet<String>()
    private val echoes = HashMap<String, String>()
    private val resets = HashMap<String, Int>()

    /** The presses whose run has not ended, each with the screen key it was started on; kept across a drop. */
    private val inFlight = HashSet<Pair<String?, String>>()
    private var saidLine: IphoneText? = null

    /** How deep the taps' own calls are nested now (a press's action, a file's maker, a scan's reader); 0 outside them. */
    private var acting = 0

    /** The ids the newest list draws as an echoed input and as an enabled tick: only these take [typed] and [tick]. */
    private var echoIds: Set<String> = emptySet()
    private var tickIds: Set<String> = emptySet()

    /**
     * Drop everything but the runs in flight when [screenKey] is not the form's; the drop calls nothing (the list it is
     * for is being read).
     */
    fun follow(screenKey: String) {
        if (screenKey == key) return
        key = screenKey
        generation++
        ticks.clear()
        picks.clear()
        flags.clear()
        echoes.clear()
        resets.clear()
        saidLine = null
        echoIds = emptySet()
        tickIds = emptySet()
        offers = HashMap()
        scans = HashMap()
    }

    /**
     * The list for [screenKey], built by [build] over this form after the form followed the key. What the list does not
     * draw as an echoed input loses its echoed text at once, as Swift forgets the typed text of an input it no longer has.
     */
    fun list(screenKey: String, centred: Boolean, backRefused: Boolean, keepAwake: Boolean, build: () -> List<IphoneRow>): IphoneRowList {
        follow(screenKey)
        listed(this)
        val rows = build()
        val read = ++reads
        val echo = HashSet<String>()
        val tick = HashSet<String>()
        val offered = HashMap<List<String>, IphoneTap>()
        val scanned = HashMap<List<String>, IphoneScanRead>()
        val claims = HashMap<List<String>, Int>()
        placed(rows, TOP) { r, place ->
            if (r is IphoneRow.Input && r.echo) echo += r.id
            if (r is IphoneRow.Tick && r.enabled) tick += r.id
            val tap = when (r) {
                is IphoneRow.Press -> r.tap
                is IphoneRow.Back -> r.tap
                is IphoneRow.Pick -> r.tap
                else -> null
            }
            if (tap != null) {
                val at = tap.offer + place
                claims[at] = (claims[at] ?: 0) + 1
                // One tap drawn at two places of one list has no place: it is offered at neither.
                tap.place = if (tap.placedIn != read || tap.place == place) place else null
                tap.placedIn = read
                if (tap.live) offered[at] = tap
            }
            if (r is IphoneRow.Scan) {
                val scan = r.read
                val at = scan.offer + place
                claims[at] = (claims[at] ?: 0) + 1
                scan.place = if (scan.placedIn != read || scan.place == place) place else null
                scan.placedIn = read
                if (scan.enabled) scanned[at] = scan
            }
        }
        // Two rows that claim one offer at one place: neither is offered, so that neither runs the other's action.
        for ((at, n) in claims) {
            if (n > 1) {
                offered -= at
                scanned -= at
            }
        }
        echoIds = echo
        tickIds = tick
        offers = offered
        scans = scanned
        echoes.keys.retainAll(echo)
        return IphoneRowList(screenKey, rows, centred, backRefused, keepAwake)
    }

    // ---- what Swift hands ----

    fun tick(id: String, on: Boolean) {
        if (id !in tickIds || ticks[id] == on) return
        ticks[id] = on
        changed()
    }

    fun typed(id: String, text: String) {
        if (id !in echoIds || echoes[id] == text) return
        echoes[id] = text
        changed()
    }

    /** A tick of its row: only while the form still holds [tap] (see [holds]). */
    fun tick(tap: IphoneTickTap, on: Boolean) {
        if (holds(tap.key, tap.generation)) tick(tap.id, on)
    }

    /** A text of its echoed row: only while the form still holds [tap] (see [holds]). */
    fun typed(tap: IphoneTextTap, text: String) {
        if (holds(tap.key, tap.generation)) typed(tap.id, text)
    }

    // ---- what a screen's rows read ----

    fun ticked(id: String): Boolean = ticks[id] == true

    fun chosen(group: String): String? = picks[group]

    fun flag(name: String): Boolean = name in flags

    fun echoed(id: String): String = echoes[id] ?: ""

    fun resetOf(id: String): Int = resets[id] ?: 0

    /** A run of [id] started on this form's key has not ended (also one started before the key was left and read again). */
    fun running(id: String): Boolean = (key to id) in inFlight

    val said: IphoneText? get() = saidLine

    /** For the tests: the texts this form keeps. */
    internal val keptTexts: Map<String, String> get() = echoes

    // ---- what a screen's taps change ----

    fun setFlag(name: String, on: Boolean) {
        val was = name in flags
        if (was == on) return
        if (on) flags += name else flags -= name
        changed()
    }

    fun choose(group: String, id: String) {
        if (picks[group] == id) return
        picks[group] = id
        changed()
    }

    /**
     * A line said by the screen itself, only from inside a tap's own call ([acting]): a run that goes on after that call
     * returned, whose form may have been dropped since, says nothing through the form.
     */
    fun say(line: IphoneText?) {
        if (acting == 0 || saidLine === line) return
        saidLine = line
        changed()
    }

    // ---- the rows that carry a tap or keep a state here ----

    fun press(
        id: String,
        label: IphoneText,
        under: IphoneText?,
        style: IphonePressStyle,
        enabled: Boolean,
        busy: Boolean,
        sends: List<String>,
        action: (Map<String, String>, IphoneRun) -> Unit,
    ): IphoneRow.Press {
        val shownBusy = busy || running(id)
        return IphoneRow.Press(id, label, under, style, enabled, shownBusy, sends, false, tapOf(listOf("press", id), id, sends, enabled && !shownBusy, action, null))
    }

    /** A press whose tap makes a file to save ([IphoneTap.file]); its [IphoneTap.press] does nothing. */
    fun filePress(id: String, label: IphoneText, style: IphonePressStyle, enabled: Boolean, sends: List<String>, file: (Map<String, String>) -> IphoneFile?): IphoneRow.Press =
        IphoneRow.Press(id, label, null, style, enabled, false, sends, true, tapOf(listOf("file", id), id, sends, enabled, null, file))

    fun back(id: String, label: IphoneText, enabled: Boolean, action: () -> Unit): IphoneRow.Back =
        IphoneRow.Back(id, label, enabled, tapOf(listOf("back", id), id, emptyList(), enabled && !running(id), { _, run -> action(); run.done() }, null))

    /** One choice of [group]; its tap chooses it. */
    fun pick(id: String, group: String, label: IphoneText, detail: IphoneText?, enabled: Boolean): IphoneRow.Pick =
        IphoneRow.Pick(id, label, detail, chosen(group) == id, enabled, tapOf(listOf("pick", group, id), id, emptyList(), enabled, { _, run -> choose(group, id); run.done() }, null))

    fun tickRow(id: String, label: IphoneText, enabled: Boolean): IphoneRow.Tick = IphoneRow.Tick(id, label, ticked(id), enabled, IphoneTickTap(this, key, generation, id))

    /** An input with this form's reset number for [id]; a secret [kind] is never echoed ([IphoneRow.Input.echo]). */
    fun input(id: String, label: IphoneText, kind: IphoneInputKind, mono: Boolean, eye: Boolean, strength: Boolean, echo: Boolean, returnKey: String?): IphoneRow.Input =
        IphoneRow.Input(id, label, kind, mono, eye, strength, echo, resetOf(id), returnKey, IphoneTextTap(this, key, generation, id))

    fun scan(id: String, label: IphoneText, enabled: Boolean, reader: (String) -> Unit): IphoneRow.Scan =
        IphoneRow.Scan(id, label, enabled, IphoneScanRead(this, key, generation, listOf("scan", id), enabled, reader))

    /**
     * A tap that holds the form being built on: this form's key and generation, and what the tap is ([offer]). It is
     * offered only once a list read walks its row.
     */
    private fun tapOf(offer: List<String>, id: String, sends: List<String>, live: Boolean, action: ((Map<String, String>, IphoneRun) -> Unit)?, file: ((Map<String, String>) -> IphoneFile?)?) =
        IphoneTap(this, key, generation, offer, id, sends, live, action, file)

    // ---- the taps ----

    /**
     * A tap built at [of] for [keyOf] may act: the form has not been dropped since, and the screen on show now (where
     * [keyNow] can tell it) is still of that key.
     */
    private fun holds(keyOf: String?, of: Int): Boolean =
        of == generation && keyOf == key && (keyNow == null || keyNow.invoke() == keyOf)

    /**
     * The tap of the newest list that [tap] stands for, when the form still holds [tap] and exactly one row of that list
     * draws it enabled at the place of [tap]'s own row.
     */
    private fun offered(tap: IphoneTap): IphoneTap? {
        val place = tap.place ?: return null
        return if (holds(tap.key, tap.generation)) offers[tap.offer + place] else null
    }

    /**
     * A press acts as the newest list's same press: its action gets the texts that row [IphoneTap.sends] and no other,
     * and runs only while each of them holds text. One run in flight for each press of each key: a second press before
     * the first ended does nothing.
     */
    fun press(tap: IphoneTap, typed: Map<String, String>) {
        val now = offered(tap) ?: return
        val action = now.action ?: return
        val given = named(now.sends, typed) ?: return
        val running = now.key to now.id
        if (running in inFlight) return
        inFlight += running
        val run = IphoneRun(this, generation, now.key, now.id)
        changed()
        contained({ run.end(emptyList(), true) }) { action(given, run) }
    }

    fun file(tap: IphoneTap, typed: Map<String, String>): IphoneFile? {
        val now = offered(tap) ?: return null
        val make = now.makeFile ?: return null
        val given = named(now.sends, typed) ?: return null
        var made: IphoneFile? = null
        contained({}) { made = make(given) }
        return made
    }

    fun read(scan: IphoneScanRead, text: String) {
        val place = scan.place ?: return
        val now = (if (holds(scan.key, scan.generation)) scans[scan.offer + place] else null) ?: return
        contained({}) { now.reader(text) }
    }

    /**
     * The run of [id] on [keyOf], of form [of], ended: its press is free. Only in the form it started in does the answer
     * spend the inputs [resetIds] names; a run of a dropped form changes nothing else, and calls [changed] only when its
     * key is on show again (its press is drawn free).
     */
    fun ended(of: Int, keyOf: String?, id: String, resetIds: List<String>) {
        inFlight -= (keyOf to id)
        if (of != generation) {
            if (keyOf == key) changed()
            return
        }
        for (r in resetIds) {
            resets[r] = resetOf(r) + 1
            echoes -= r
        }
        changed()
    }

    /** The texts of [sends], each from [typed]; null when one of them is missing or blank. */
    private fun named(sends: List<String>, typed: Map<String, String>): Map<String, String>? {
        val out = LinkedHashMap<String, String>()
        for (id in sends) {
            val t = typed[id]
            if (t == null || t.isBlank()) return null
            out[id] = t
        }
        return out
    }

    /**
     * [block] as a plain call of [IphoneActions] runs: a fault is said once above the screen, the lock is said as the
     * lock where the person is, and a cancellation leaves the call. [after] runs first in every case of a throw.
     */
    private inline fun contained(after: () -> Unit, block: () -> Unit) {
        acting++
        try {
            block()
        } catch (t: Throwable) {
            after()
            when {
                t is CancellationException -> throw t
                Overtaken.isLock(t) -> model.sayLockOvertook()
                else -> model.fault(null)
            }
        } finally {
            acting--
        }
    }

    companion object {
        /** The place of a row drawn straight in the list. */
        private val TOP = listOf("top")

        /**
         * Every row of [rows] with its place: [place] for the rows of [rows] themselves; inside a question of id q, its
         * body at ("body", q) and its answers at ("yes", q) and ("no", q); inside a notice of id n, its controls at
         * ("dismiss", n) and ("action", n).
         */
        private fun placed(rows: List<IphoneRow>, place: List<String>, each: (IphoneRow, List<String>) -> Unit) {
            for (r in rows) {
                each(r, place)
                when (r) {
                    is IphoneRow.Ask -> {
                        placed(r.body, listOf("body", r.id), each)
                        each(r.yes, listOf("yes", r.id))
                        each(r.no, listOf("no", r.id))
                    }
                    is IphoneRow.Notice -> {
                        r.dismiss?.let { each(it, listOf("dismiss", r.id)) }
                        r.action?.let { each(it, listOf("action", r.id)) }
                    }
                    else -> Unit
                }
            }
        }

        /** Every row of [rows], the rows inside an ask and the presses inside a notice too. */
        fun walk(rows: List<IphoneRow>, each: (IphoneRow) -> Unit) {
            for (r in rows) {
                each(r)
                when (r) {
                    is IphoneRow.Ask -> {
                        walk(r.body, each)
                        each(r.yes)
                        each(r.no)
                    }
                    is IphoneRow.Notice -> {
                        r.dismiss?.let(each)
                        r.action?.let(each)
                    }
                    else -> Unit
                }
            }
        }
    }
}

/**
 * One run of a press: it is in flight until [answered] or [done] is called, or until its action throws. Only the first
 * of these counts.
 */
internal class IphoneRun(private val form: IphoneForm, private val generation: Int, private val key: String?, private val id: String) {
    private var over = false

    /** The answer came: the inputs [resetIds] names forget their text (their reset number goes up). */
    fun answered(resetIds: List<String>) = end(resetIds, false)

    /** The run ended with nothing to forget. */
    fun done() = end(emptyList(), false)

    internal fun end(resetIds: List<String>, thrown: Boolean) {
        if (over) return
        over = true
        // A run that threw spends nothing: the typed text stays, as on the phone after a fault that was contained.
        form.ended(generation, key, id, if (thrown) emptyList() else resetIds)
    }
}
