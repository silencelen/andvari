package io.silencelen.andvari.cli.e2e

import io.silencelen.andvari.core.client.restore.RestorePreview
import io.silencelen.andvari.core.client.restore.RestoreResult

/*
 * THE TEST SEAM of a restore that names the passkeys a file of another account brings (the tool's tests): the ONE file of
 * these tests that names an API before it exists.
 *
 * Every entry marked PLACEHOLDER is a guess at an API the change adds. Whoever builds it replaces the RIGHT-HAND SIDE of a
 * placeholder with the real call and changes nothing else, in this file or any other. Each entry says what it must MEAN;
 * a real API that cannot keep that meaning is a question for a written security review, not an edit.
 *
 * Rules for the mappings below (they are part of the tests):
 * - The mapping hands the product's own list on as it is: nothing is added, dropped, merged, de-duplicated or sorted
 *   here, and no site id or item id is worked out here from anything but the product's own entry.
 * - The list is the product's list of its own (not the list of what a restore leaves out, and not a count).
 * - Never catch `Exception` or `Throwable` here.
 */

/**
 * One passkey a restore brings in from a file whose account is not this one: the item's id as the FILE gives it (never
 * the new id) and the passkey's site id (`login.passkey.rpId`) as the file gives it.
 */
data class IncomingPasskey(val itemId: String, val rpId: String)

object PlantedPasskeyCliSeam {
    /**
     * PLACEHOLDER K1: what a restore's preview names, in a list of its own, as the passkeys [preview]'s file brings in when
     * the file's account (its `origin` and `userId`) is not this account or is not given: one entry per item holding one,
     * every vault of the file, before anything is sent. Empty for a file of this account. Today the preview names none.
     */
    @Suppress("UNUSED_PARAMETER")
    fun incomingPasskeys(preview: RestorePreview): List<IncomingPasskey> = preview.incomingPasskeys.map { IncomingPasskey(it.itemId, it.rpId) }

    /**
     * PLACEHOLDER K2: the same list at the end of a finished run ([RestoreResult.Done]), for the vaults it ran. Empty for a
     * file of this account. Today a run names none.
     */
    @Suppress("UNUSED_PARAMETER")
    fun incomingPasskeys(done: RestoreResult.Done): List<IncomingPasskey> = done.incomingPasskeys.map { IncomingPasskey(it.itemId, it.rpId) }
}
