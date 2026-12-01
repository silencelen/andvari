package io.silencelen.andvari.core.app.engine

/**
 * Ends this process at once with [PROCESS_END_STATUS]. No shutdown hook, finalizer, exit handler or uncaught-error
 * handler runs, and nothing in Kotlin, a coroutine handler or the app around it can catch it or let the caller go on.
 *
 * The engine ends the app this way when a vault's close throws an error that is not an [Exception] (out of memory, a
 * stack overflow): such an error says that the next line may fail too, so the vault could stay open in memory while
 * the app shows itself locked. Ending the process takes the keys with it; the next start is locked.
 */
internal expect fun haltProcess(): Nothing

/** The status the process ends with at [haltProcess]: not 0, so whatever watches the process sees an abnormal end. */
internal const val PROCESS_END_STATUS: Int = 70

/**
 * What the engine calls to end the process; always [haltProcess] in the app. Only the core's own tests replace it, with
 * a function that records the call and throws: its type says that no replacement can return and let the close go on.
 */
internal var endProcess: () -> Nothing = ::haltProcess

/**
 * Makes the end ready before it is needed; the engine calls it when it is made. The end is asked for when memory may
 * have run out, and a first use then would have to load this file and [haltProcess]'s file and make the seam's value,
 * which can itself throw for want of memory instead of ending. This reads the seam once, so that this file and the value
 * exist, and readies the platform's end ([readyHaltProcess]). It keeps nothing: the engine reads [endProcess] again when
 * it ends the process, so a replaced end still counts.
 */
@Suppress("UNUSED_EXPRESSION")
internal fun readyProcessEnd() {
    endProcess
    readyHaltProcess()
}

/** Loads and readies what [haltProcess] runs, without running it; it allocates nothing that [haltProcess] then needs. */
internal expect fun readyHaltProcess()
