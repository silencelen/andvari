package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.client.DeviceState
import io.silencelen.andvari.core.client.MemoryDeviceState

/**
 * The engine's device state for a device whose folder could not be marked out of backups: the kept kit's record (every
 * key that starts with [KEPT_KIT_KEY_PREFIX]) is kept in memory only, and every other key goes to [main] as before. A
 * copy of the record in a backup would still open with the master password of its day after the person changed it, so
 * it must not reach a file that a backup can take. A lock still brings the person back to the same kit while the app
 * lives; a close of the app ends it, and the kit is made again.
 *
 * A record an earlier start wrote to [main] while its folder was marked is removed when this is made, so that it does
 * not stay on disk out of reach. Where [main] cannot list its keys, or the removal fails, this goes on: that record then
 * stays sealed under the account's vault key and ends unread when its day is over.
 */
internal class KeptKitMemoryOnly(private val main: DeviceState) : DeviceState {
    private val memory = MemoryDeviceState()

    init {
        runCatching { main.keys()?.filter(::isKept)?.forEach { main.set(it, null) } }
    }

    private fun isKept(key: String) = key.startsWith(KEPT_KIT_KEY_PREFIX)

    private fun of(key: String): DeviceState = if (isKept(key)) memory else main

    override fun get(key: String): String? = of(key).get(key)

    override fun set(key: String, value: String?) = of(key).set(key, value)

    override fun keys(): Set<String>? {
        val m = main.keys() ?: return null
        return m.filterNot(::isKept).toSet() + memory.keys().filter(::isKept)
    }
}

/**
 * The device state the engine is given: [main] itself where its folder is proven out of backups, else [main] with the
 * kept kit's record in memory only ([KeptKitMemoryOnly]).
 */
internal fun keptKitState(main: DeviceState, outOfBackups: Boolean): DeviceState =
    if (outOfBackups) main else KeptKitMemoryOnly(main)
