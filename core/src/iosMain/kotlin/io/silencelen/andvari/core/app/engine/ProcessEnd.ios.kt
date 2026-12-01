@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package io.silencelen.andvari.core.app.engine

/**
 * The iPhone: `_exit` ends the process without running exit handlers or destructors (`exit` would run them, and they
 * can block or fail).
 */
internal actual fun haltProcess(): Nothing {
    platform.posix._exit(PROCESS_END_STATUS)
    // Never reached: _exit does not return. The loop only gives the function its type; it throws nothing a caller could catch.
    while (true) {
    }
}

/** Nothing to load on the iPhone: the code is compiled ahead of time, and `_exit` is a call into the system's library. */
internal actual fun readyHaltProcess() {
}
