package io.silencelen.andvari.core.client.restore

import io.silencelen.andvari.core.client.AttachmentRef
import io.silencelen.andvari.core.client.BackupAttachmentEntry
import io.silencelen.andvari.core.client.BackupItem
import io.silencelen.andvari.core.client.ItemDoc
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A crafted file carries file X's good entry under the item that names it, and a stray entry of X under an item of
 * another vault, left out for its own reason (that item does not name X, or the entry names no part). Which vaults carry
 * X is judged only over the entries no other reason leaves out: the good entry restores under its item, and the stray
 * one alone is named, with its own reason. Two good entries of X under items of two vaults are still both left out, and
 * so are entries of X named twice under an item of one vault and once under an item of another: X lands nowhere.
 */
class RestoreStrayEntryOtherVaultTest {
    private val x = "44444444-4444-4444-8444-4444444444f1"
    private val vaultA = "aaaaaaaa-0000-4000-8000-0000000000a1"
    private val vaultB = "bbbbbbbb-0000-4000-8000-0000000000b1"
    private val ref = AttachmentRef(x, "scan.pdf", 4, "AAAA")

    private fun item(id: String, vault: String, name: String, vararg refs: AttachmentRef) =
        BackupItem(id, vault, 1, 0, ItemDoc(type = "login", name = name, attachments = refs.toList()))

    private fun entry(section: Int, itemId: String) = BackupAttachmentEntry(section, x, itemId, "scan.pdf", 4, "AAAA")

    private fun judged(items: List<BackupItem>, entries: List<BackupAttachmentEntry>): List<Pair<Int, RestoreFileLeftOutReason>> =
        BackupRestore.arranged(items, entries).map { it.index to it.value.second }

    private val real = item("11111111-0000-4000-8000-000000000001", vaultA, "Bank", ref)

    @Test fun aStrayEntryUnderAnotherVaultsItemThatDoesNotNameTheFile_isNamed_andTheGoodEntryRestores() {
        val other = item("11111111-0000-4000-8000-000000000002", vaultB, "Mail")
        val entries = listOf(entry(1, real.itemId), entry(2, other.itemId))
        assertEquals(listOf(1 to RestoreFileLeftOutReason.NOT_NAMED_BY_ITEM), judged(listOf(real, other), entries))
    }

    @Test fun aStrayEntryNamingNoPartUnderAnotherVaultsItem_isNamed_andTheGoodEntryRestores() {
        val other = item("11111111-0000-4000-8000-000000000003", vaultB, "Planted", ref)
        val entries = listOf(entry(1, real.itemId), entry(0, other.itemId))
        assertEquals(listOf(1 to RestoreFileLeftOutReason.NO_SECTION), judged(listOf(real, other), entries))
    }

    @Test fun aFileNamedTwiceUnderOneVaultsItemAndOnceUnderAnotherVaultsItem_landsNowhere_andIsNamedUnderBoth() {
        val twice = item("11111111-0000-4000-8000-000000000005", vaultA, "Bank", ref, ref)
        val other = item("11111111-0000-4000-8000-000000000006", vaultB, "Planted", ref)
        val entries = listOf(entry(1, twice.itemId), entry(1, twice.itemId), entry(1, other.itemId))
        assertEquals(
            listOf(
                0 to RestoreFileLeftOutReason.DUPLICATE,
                1 to RestoreFileLeftOutReason.DUPLICATE,
                2 to RestoreFileLeftOutReason.OTHER_VAULT,
            ),
            judged(listOf(twice, other), entries),
        )
    }

    @Test fun control_twoGoodEntriesUnderItemsOfTwoVaults_areBothLeftOut() {
        val other = item("11111111-0000-4000-8000-000000000004", vaultB, "Planted", ref)
        val entries = listOf(entry(1, real.itemId), entry(2, other.itemId))
        assertEquals(
            listOf(0 to RestoreFileLeftOutReason.OTHER_VAULT, 1 to RestoreFileLeftOutReason.OTHER_VAULT),
            judged(listOf(real, other), entries),
        )
    }
}
