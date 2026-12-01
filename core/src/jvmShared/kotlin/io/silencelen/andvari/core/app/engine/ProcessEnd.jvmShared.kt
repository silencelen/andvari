package io.silencelen.andvari.core.app.engine

/**
 * The desktop and Android: [Runtime.halt] ends the process without running shutdown hooks or finalizers (an exit would
 * run them, and they can block or fail).
 */
internal actual fun haltProcess(): Nothing {
    Runtime.getRuntime().halt(PROCESS_END_STATUS)
    // Never reached: halt does not return. The loop only gives the function its type; it throws nothing a caller could catch.
    while (true) {
    }
}

/**
 * Calling this loads and initializes this file's class, which holds [haltProcess], and resolves [Runtime] from it.
 * [Runtime] and the class its halt goes through are made when the virtual machine starts; halt allocates nothing.
 */
internal actual fun readyHaltProcess() {
    Runtime.getRuntime()
}
