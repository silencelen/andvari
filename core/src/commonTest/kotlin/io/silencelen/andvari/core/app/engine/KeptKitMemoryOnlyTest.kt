package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.client.DeviceState
import io.silencelen.andvari.core.client.MemoryDeviceState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

/**
 * Where the kept kit's record goes when a device folder could not be proven out of backups: into memory only, while every
 * other key stays in the device state as before.
 */
class KeptKitMemoryOnlyTest {
    private val kitKey = KEPT_KIT_KEY_PREFIX + "origin|user"
    private val record = "r1|piece|1|sealed"

    /** A device state that cannot list its keys. */
    private class Unlisted : DeviceState {
        val map = HashMap<String, String>()
        override fun get(key: String): String? = map[key]
        override fun set(key: String, value: String?) {
            if (value == null) map.remove(key) else map[key] = value
        }
    }

    /** A device state whose listing fails. */
    private class ListFails : DeviceState {
        val map = HashMap<String, String>()
        override fun get(key: String): String? = map[key]
        override fun set(key: String, value: String?) {
            if (value == null) map.remove(key) else map[key] = value
        }
        override fun keys(): Set<String>? = throw IllegalStateException("cannot list")
    }

    @Test
    fun a_folder_out_of_backups_keeps_the_record_in_the_device_state_itself() {
        val main = MemoryDeviceState()
        val state = keptKitState(main, outOfBackups = true)
        assertSame(main, state)
        state.set(kitKey, record)
        assertEquals(record, main.get(kitKey))
    }

    @Test
    fun a_folder_not_out_of_backups_keeps_the_record_in_memory_only() {
        val main = MemoryDeviceState()
        val state = keptKitState(main, outOfBackups = false)
        state.set(kitKey, record)
        assertEquals(record, state.get(kitKey))
        assertNull(main.get(kitKey))
        state.set(kitKey, null)
        assertNull(state.get(kitKey))
        assertNull(main.get(kitKey))
    }

    @Test
    fun any_other_key_goes_to_the_device_state_both_ways() {
        for (outOfBackups in listOf(true, false)) {
            val main = MemoryDeviceState()
            val state = keptKitState(main, outOfBackups)
            state.set("ovh.pin|origin", "pin-1")
            assertEquals("pin-1", main.get("ovh.pin|origin"))
            assertEquals("pin-1", state.get("ovh.pin|origin"))
        }
    }

    @Test
    fun a_record_left_in_the_device_state_is_removed_when_the_wrapper_is_made() {
        val main = MemoryDeviceState()
        main.set(kitKey, record)
        main.set("ovh.pin|origin", "pin-1")
        val state = KeptKitMemoryOnly(main)
        assertNull(main.get(kitKey))
        assertNull(state.get(kitKey))
        assertEquals("pin-1", main.get("ovh.pin|origin"))
    }

    @Test
    fun keys_list_the_device_state_s_other_keys_and_the_records_in_memory() {
        val main = MemoryDeviceState()
        main.set("ovh.pin|origin", "pin-1")
        val state = KeptKitMemoryOnly(main)
        state.set(kitKey, record)
        assertEquals(setOf("ovh.pin|origin", kitKey), state.keys())

        val unlisted = Unlisted()
        val over = KeptKitMemoryOnly(unlisted)
        over.set(kitKey, record)
        assertNull(over.keys())
    }

    @Test
    fun a_device_state_whose_listing_fails_does_not_stop_the_wrapper() {
        val main = ListFails()
        main.set(kitKey, record)
        val state = KeptKitMemoryOnly(main)
        state.set(KEPT_KIT_KEY_PREFIX + "origin|other", "r1|piece|2|sealed")
        assertEquals("r1|piece|2|sealed", state.get(KEPT_KIT_KEY_PREFIX + "origin|other"))
        assertNull(main.get(KEPT_KIT_KEY_PREFIX + "origin|other"))
        // Not reachable through the wrapper: it stays sealed in the file and ends unread.
        assertNull(state.get(kitKey))
    }
}
