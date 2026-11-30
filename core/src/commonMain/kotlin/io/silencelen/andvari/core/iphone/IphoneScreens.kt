package io.silencelen.andvari.core.iphone

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** What changed of what an iPhone screen draws ([IphoneScreens]): each but [FORM] names one flow of the model's. */
enum class IphoneScreenPart {
    /** The engine's snapshot ([IphoneTrustModel.snapshots]); called only when the snapshot changed. */
    SNAPSHOT,
    SAID,
    WENT_WRONG,
    CONTENT,
    SAVED_SIGN_IN_UNREADABLE,
    KIT_COVERED,
    KIT_COVERED_BY_FAULT,
    KIT_IDLE_WARNING,
    KEEP_SCREEN_ON,
    KIT_REFUSAL,
    SIGN_IN_CODE_SPENT,
    REMOVE_HELD_ASKED,
    FORGET_UNKNOWN_ASKED,
    NAME_ASK,

    /**
     * The form of the list on show changed (a tick, a pick, an echoed text, a reset number, a press that became busy or
     * free, a line the form says): the list is read again, and the model's snapshot is as it was. It names no flow of
     * the model's.
     */
    FORM,
}

/** The model's flows a Swift screen draws, each with the part it is: every part but [IphoneScreenPart.FORM]. */
internal fun watchedOf(model: IphoneTrustModel): List<Pair<IphoneScreenPart, StateFlow<*>>> = listOf(
    IphoneScreenPart.SNAPSHOT to model.snapshots,
    IphoneScreenPart.SAID to model.said,
    IphoneScreenPart.WENT_WRONG to model.wentWrong,
    IphoneScreenPart.CONTENT to model.content,
    IphoneScreenPart.SAVED_SIGN_IN_UNREADABLE to model.savedSignInUnreadable,
    IphoneScreenPart.KIT_COVERED to model.kitCovered,
    IphoneScreenPart.KIT_COVERED_BY_FAULT to model.kitCoveredByFault,
    IphoneScreenPart.KIT_IDLE_WARNING to model.kitIdleWarning,
    IphoneScreenPart.KEEP_SCREEN_ON to model.keepScreenOn,
    IphoneScreenPart.KIT_REFUSAL to model.kitRefusal,
    IphoneScreenPart.SIGN_IN_CODE_SPENT to model.signInCodeSpent,
    IphoneScreenPart.REMOVE_HELD_ASKED to model.removeHeldAsked,
    IphoneScreenPart.FORGET_UNKNOWN_ASKED to model.forgetUnknownAsked,
    IphoneScreenPart.NAME_ASK to model.nameAsk,
)

/**
 * What Swift reads of the iPhone's screen model: one watcher over [model] that calls [onChange] once for each change of
 * anything a Swift screen draws ([IphoneScreenPart]), and never without a change: a change of one of the model's flows
 * as that flow's part, a change of a form of the rows as [IphoneScreenPart.FORM]. It runs on the scope the model was
 * built on, so that a snapshot is handed only after the model's own subscription has followed it; it ends with [close],
 * which ends the model too, and nothing is called after it. A throw in [onChange] is contained as the model contains a
 * fault: said once above the screen ([IphoneTrustModel.fault]), never thrown into the scope.
 *
 * Drawing stays Swift's: the watcher hands the change, and Swift draws and calls [IphoneTrustModel.onSnapshot] with the
 * snapshot it drew, also while the app is away.
 */
class IphoneScreens internal constructor(
    val model: IphoneTrustModel,
    scope: CoroutineScope,
    private val onChange: (IphoneScreenPart) -> Unit,
    internal val watched: List<Pair<IphoneScreenPart, StateFlow<*>>> = watchedOf(model),
) {
    /** What a Swift screen calls on the model: its plain methods and typed parts ([IphoneActions]). */
    val actions: IphoneActions = IphoneActions(model)

    private var closed = false

    /** The model's line this watcher said for a throw of [onChange], while it is on show: said once. */
    private var faultSaid: WentWrong? = null

    /** The fault of a throw is being said: a call it causes, and throws again, says nothing more. */
    private var sayingFault = false

    private val watching: Job

    init {
        // The values as they stand now: only a change from them is a call. Launched after the model's own subscription,
        // on its scope, so a new snapshot reaches the model first.
        val now = watched.map { it.second.value }
        watching = scope.launch {
            val watcher = this
            watched.forEachIndexed { i, (part, flow) ->
                launch {
                    var last = now[i]
                    flow.collect { v ->
                        // The model ended by its own close too: the watcher ends with it and calls nothing more.
                        if (model.isClosed) {
                            closed = true
                            watcher.cancel()
                        } else if (v != last) {
                            last = v
                            call(part)
                        }
                    }
                }
            }
        }
    }

    private fun call(part: IphoneScreenPart) {
        if (closed) return
        try {
            onChange(part)
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            // The lock is said by the model as the lock; anything else is a fault, said once while it is on show.
            if (!Contained.isFault(t) || sayingFault) return
            val said = faultSaid
            if (said != null && model.wentWrong.value === said) return
            sayingFault = true
            try {
                model.fault(null)
                faultSaid = model.wentWrong.value
            } finally {
                sayingFault = false
            }
        }
    }

    // ---- the screen as rows ([IphoneRowList]) ----

    /**
     * What the screen's rows keep beside typed text ([IphoneForm]): a change of it calls [onChange] as
     * [IphoneScreenPart.FORM], which names no flow of the model's, so that Swift asks for the rows again and the model's
     * snapshot is left as it was. A tap of it also holds its key against the model's screen now, so that a tap pressed
     * after the screen moved, before Swift read the new list, does nothing.
     */
    internal val form = IphoneForm(model, { IphoneScreenRows.keyOf(model.placeOf(model.snapshots.value)) }, { shown = it }) { call(IphoneScreenPart.FORM) }

    /**
     * The gallery's own form: reading the gallery leaves [form] as it is, and reading [rows] leaves this one. A change
     * of it is told as [IphoneScreenPart.FORM] too.
     */
    internal val galleryForm = IphoneForm(model, null, { shown = it }) { call(IphoneScreenPart.FORM) }

    /** The form whose list was read last: the one [tick] and [typed] reach. */
    private var shown: IphoneForm = form

    private val galleryRows = IphoneGallery(galleryForm)

    /** The screen on show, as rows. Reading it asks the engine nothing. */
    val rows: IphoneRowList get() = model.snapshots.value.let { s -> IphoneScreenRows.of(form, model, model.placeOf(s), s, actions) { model.snapshots.value } }

    /**
     * For the shared code's own tests: a [IphoneRow.Tick] of the newest list was ticked or cleared; another id changes
     * nothing. Swift ticks through the row's [IphoneRow.Tick.tap].
     */
    internal fun tick(id: String, on: Boolean) = shown.tick(id, on)

    /**
     * For the shared code's own tests: the text of an echoed [IphoneRow.Input] of the newest list changed. Any other id
     * (a secret kind above all) changes nothing and is kept nowhere. Swift hands the text to the row's [IphoneRow.Input.tap].
     */
    internal fun typed(id: String, text: String) = shown.typed(id, text)

    /** How many pages the gallery of rows has. */
    val galleryPages: Int get() = IphoneGallery.PAGES

    /** One page of the gallery of rows: every kind of row and every behaviour; a page out of range is the nearest one. */
    fun gallery(page: Int): IphoneRowList = galleryRows.page(page)

    /** The end of the model and of this watcher: nothing is called after it. */
    fun close() {
        if (closed) return
        closed = true
        watching.cancel()
        model.close()
    }
}
