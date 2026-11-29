package io.silencelen.andvari.core.ios

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The first start of an install on the iPhone ([FirstStart]): what an earlier install of the new path left in the
 * Keychain goes before anything is built, only once the protected data can be read, and a marker then keeps it to once.
 * Over a device whose Keychain item, marker and protected data are plain fields that outlive a "process".
 */
class FirstStartTest {
    /** What outlives a process: the Keychain item and the marker file. */
    private class Disk {
        /** The session-grade store's item: null when there is none. */
        var item: String? = "an earlier install's sign-in"
        var marker = false
        var keysMark = false
        val log = ArrayList<String>()
    }

    /** One process's steps over [disk]: what the device answers now. */
    private class Device(
        val disk: Disk,
        var readable: Boolean = true,
        var deleteAccepted: Boolean = true,
        var markerWritable: Boolean = true,
        /** The process ends (the step throws) just before the marker is written. */
        var endsBeforeMarker: Boolean = false,
    ) : FirstStartSteps {
        override fun markerThere(): Boolean = disk.marker

        override fun protectedDataReadable(): Boolean = readable

        override fun deleteEarlierInstall(): Boolean {
            disk.log += "delete"
            if (!deleteAccepted) return false
            disk.item = null
            return true
        }

        override fun writeMarker(): Boolean {
            if (endsBeforeMarker) throw ProcessEnded()
            if (!markerWritable) return false
            disk.log += "marker"
            disk.marker = true
            return true
        }

        // The earlier install's Face ID keys: none here, and their mark is written ([FaceIdFirstStartTest] has the cases).
        override fun earlierKeysMarkThere(): Boolean = disk.keysMark

        override fun deleteEarlierKeys(): Boolean = true

        override fun writeEarlierKeysMark(): Boolean {
            disk.keysMark = true
            return true
        }
    }

    private class ProcessEnded : RuntimeException("the process ended")

    /** A start as the host makes it: the app is built only once the start is settled. */
    private fun start(d: Device, build: () -> Unit = {}): Boolean {
        val settled = FirstStart.settled(d)
        if (settled) {
            d.disk.log += "built"
            build()
        }
        return settled
    }

    /**
     * (F1) A launch the system started before the first unlock cannot read the protected data: nothing is deleted, no
     * marker is written, and the start is not settled. Once the data can be read, the same device deletes.
     */
    @Test fun beforeTheFirstUnlockNothingIsDeletedAndNoMarkerIsWritten() {
        val disk = Disk()
        val d = Device(disk, readable = false)
        assertFalse(start(d), "not settled: nothing may be built yet")
        assertEquals("an earlier install's sign-in", disk.item, "nothing deleted")
        assertFalse(disk.marker, "no marker")
        assertEquals(emptyList(), disk.log)
        d.readable = true
        assertTrue(start(d))
        assertNull(disk.item, "once the data can be read, the earlier install's item goes")
        assertEquals(listOf("delete", "marker", "built"), disk.log)
    }

    /**
     * (F2) A Keychain that refuses the delete: not settled, and no marker, so the next start tries again. In the same
     * bed, an accepted delete settles it.
     */
    @Test fun aRefusedDeleteLeavesTheStartUnsettledWithNoMarker() {
        val disk = Disk()
        val d = Device(disk, deleteAccepted = false)
        assertFalse(start(d), "a refused delete is not settled")
        assertFalse(disk.marker, "no marker")
        assertEquals("an earlier install's sign-in", disk.item)
        d.deleteAccepted = true
        assertTrue(start(d), "an accepted delete settles it")
        assertNull(disk.item)
        assertTrue(disk.marker)
        assertEquals(listOf("delete", "delete", "marker", "built"), disk.log)
    }

    /**
     * (F3) A marker is there: settled, and nothing is deleted even with the protected data readable. In the same bed, a
     * device with no marker deletes.
     */
    @Test fun aMarkerSettlesItWithNothingDeleted() {
        val disk = Disk().apply { marker = true }
        assertTrue(start(Device(disk, readable = true)))
        assertEquals("an earlier install's sign-in", disk.item, "nothing deleted")
        assertEquals(listOf("built"), disk.log)
        assertTrue(start(Device(Disk(), readable = false).also { it.disk.marker = true }), "a marker settles it before the first unlock too")
        val fresh = Disk()
        assertTrue(start(Device(fresh)))
        assertNull(fresh.item, "with no marker the same device deletes")
    }

    /**
     * (F4) A marker that cannot be written: this start is settled all the same, and the next start deletes again (a
     * sign-in lost, never a stale one kept).
     */
    @Test fun aMarkerThatCannotBeWrittenSettlesNowAndTheNextStartDeletesAgain() {
        val disk = Disk()
        assertTrue(start(Device(disk, markerWritable = false)), "settled this time")
        assertFalse(disk.marker)
        disk.item = "this install's sign-in"
        assertTrue(start(Device(disk)))
        assertNull(disk.item, "the next start deletes again")
        assertEquals(listOf("delete", "built", "delete", "marker", "built"), disk.log)
    }

    /**
     * (R1) The earlier install's item is deleted and the process ends before the marker is written: the next start
     * deletes again before anything is built.
     */
    @Test fun aProcessEndedBetweenTheDeleteAndTheMarkerDeletesAgainBeforeAnythingIsBuilt() {
        val disk = Disk()
        assertFailsWith<ProcessEnded> { start(Device(disk, endsBeforeMarker = true)) }
        assertNull(disk.item)
        assertFalse(disk.marker, "the marker was never written")
        assertEquals(listOf("delete"), disk.log, "nothing was built")
        // An item put back before the next start shows that the next start really deletes, not that it finds nothing.
        disk.item = "left before the marker"
        assertTrue(start(Device(disk)))
        assertNull(disk.item, "the next start deletes again")
        assertEquals(listOf("delete", "delete", "marker", "built"), disk.log, "and deletes before anything is built")
    }

    /**
     * (R2) The marker is written and the build fails: the next start deletes nothing, so this install's later sign-in is
     * kept. In the same bed, a start with no marker deletes.
     */
    @Test fun aBuildThatFailsAfterTheMarkerKeepsThisInstallsLaterSignIn() {
        val disk = Disk()
        assertFailsWith<ProcessEnded> { start(Device(disk)) { throw ProcessEnded() } }
        assertTrue(disk.marker)
        disk.item = "this install's later sign-in"
        assertTrue(start(Device(disk)))
        assertEquals("this install's later sign-in", disk.item, "kept")
        assertEquals(listOf("delete", "marker", "built", "built"), disk.log)
        disk.marker = false
        assertTrue(start(Device(disk)))
        assertNull(disk.item, "with no marker the same device deletes")
    }
}
