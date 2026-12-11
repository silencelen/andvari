package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.client.AttachmentRef
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.client.VaultItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The shared planner of a backup's attached files (every core writer plans through it) over documents a co-member wrote:
 * a document that names one file twice, and one that names a file the server binds to an item of another vault. The
 * plan takes each (item, file) once, and a file only under an item the server binds it to; what it does not take is
 * named, and counts nothing against the 64 MiB cap, so a planted reference can never push the person's own files out of
 * the backup.
 */
class ExportPlannerDupRefsTest {
    private val family = "cccccccc-cccc-4ccc-8ccc-cccccccccccc"
    private val alpha = "dddddddd-dddd-4ddd-8ddd-dddddddddddd"
    private val mib = 1024L * 1024

    private fun ref(id: String, name: String, size: Long) = AttachmentRef(id, name, size, "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA")

    private fun item(id: String, vault: String, name: String, vararg refs: AttachmentRef) =
        VaultItem(id, vault, 1, 1, ItemDoc("login", name, login = LoginData("me", "pw"), attachments = refs.toList()))

    private val x = "44444444-4444-4444-8444-0000000000a1"
    private val y = "44444444-4444-4444-8444-0000000000a2"
    private val z = "44444444-4444-4444-8444-0000000000a3"

    @Test
    fun aDocumentNamingOneFileTwiceIsPlannedOnce() {
        val gate = item("i-gate", family, "Garden gate", ref(x, "plan.pdf", 10), ref(x, "plan.pdf", 10))
        val plan = BackupDupRefsTestSeam.plan(listOf(gate), mapOf("i-gate" to listOf(x)))
        assertEquals(listOf("i-gate" to x), plan.pairs)
    }

    @Test
    fun aFileOfAnotherVaultIsPlannedOnlyUnderItsOwnItem_whateverTheOrder_andTheOtherReferenceIsNamed() {
        // Alpha comes first in export order and names Family's file; its row lists nothing.
        val copy = item("i-copy", alpha, "Alpha copy", ref(x, "plan.pdf", 10))
        val gate = item("i-gate", family, "Garden gate", ref(x, "plan.pdf", 10))
        val plan = BackupDupRefsTestSeam.plan(listOf(copy, gate), mapOf("i-gate" to listOf(x), "i-copy" to emptyList()))
        assertEquals(listOf("i-gate" to x), plan.pairs)
        assertTrue(WriterLeftOut("i-copy", "plan.pdf", WriterLeftOutReason.OTHER_VAULT) in plan.leftOut, "${plan.leftOut}")
    }

    @Test
    fun aFileOfAVaultNotInThePlanIsNotPlannedAtAll() {
        // Only Alpha is backed up: the file is bound to no item the plan holds.
        val copy = item("i-copy", alpha, "Alpha copy", ref(x, "plan.pdf", 10))
        val plan = BackupDupRefsTestSeam.plan(listOf(copy), mapOf("i-copy" to emptyList()))
        assertEquals(emptyList(), plan.pairs)
        assertTrue(WriterLeftOut("i-copy", "plan.pdf", WriterLeftOutReason.OTHER_VAULT) in plan.leftOut, "${plan.leftOut}")
    }

    @Test
    fun aReferenceNamedTwiceTakesNoRoomUnderTheCapTwice() {
        // 30 MiB named twice, then 20 MiB: the whole plan is 50 MiB, under the 64 MiB cap.
        val a = item("i-a", family, "A", ref(x, "x.bin", 30 * mib), ref(x, "x.bin", 30 * mib))
        val b = item("i-b", family, "B", ref(y, "y.bin", 20 * mib))
        val plan = BackupDupRefsTestSeam.plan(listOf(a, b), mapOf("i-a" to listOf(x), "i-b" to listOf(y)))
        assertEquals(listOf("i-a" to x, "i-b" to y), plan.pairs)
        assertEquals(emptyList(), plan.overCap, "nothing is over the cap")
    }

    @Test
    fun aPlantedReferenceToAnotherVaultsFileTakesNoRoomUnderTheCap() {
        // A 60 MiB file of Family named first by Alpha's planted item; the person's own 30 MiB file comes after it.
        val copy = item("i-copy", alpha, "Alpha copy", ref(z, "big.bin", 60 * mib))
        val own = item("i-own", alpha, "Own", ref(y, "own.bin", 30 * mib))
        val plan = BackupDupRefsTestSeam.plan(listOf(copy, own), mapOf("i-copy" to emptyList(), "i-own" to listOf(y)))
        assertEquals(listOf("i-own" to y), plan.pairs, "the person's own file is planned")
        assertTrue("own.bin" !in plan.overCap, "${plan.overCap}")
    }

    @Test
    fun control_anItemAndItsConflictCopyInOneVaultAreEachPlanned() {
        val a = item("i-a", family, "Bank", ref(x, "scan.pdf", 10))
        val b = item("i-b", family, "Bank (conflict copy)", ref(x, "scan.pdf", 10))
        val plan = BackupDupRefsTestSeam.plan(listOf(a, b), mapOf("i-a" to listOf(x), "i-b" to listOf(x)))
        assertEquals(listOf("i-a" to x, "i-b" to x), plan.pairs)
        assertEquals(emptyList(), plan.leftOut)
    }
}
