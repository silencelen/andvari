package io.silencelen.andvari.core.app

/**
 * Where the record the app hands its extensions ([FillUnlockRecord]) is kept: one item in the storage the app shares
 * with its extensions (on the iPhone, its App Group). Never throws.
 *
 * Its own type, apart from [FillSnapshotStore]: the record and the fill snapshot are never one file, and an object of
 * this type can never be the fill snapshot's store as well ([delete] answers here, and [FillSnapshotStore.delete] does
 * not, so no class is both).
 */
interface FillUnlockStore {
    /** Replace the record. Answers whether it was written. */
    fun write(bytes: ByteArray): Boolean

    /** The record, or null. For the extensions only: the app never reads it. */
    fun read(): ByteArray?

    /** Remove the record. Answers true only when nothing is left; false when the removal failed (it is tried again). */
    fun delete(): Boolean

    /** A host with no extension to hand a record to: nothing is kept, and nothing is ever left. */
    object None : FillUnlockStore {
        override fun write(bytes: ByteArray) = false
        override fun read(): ByteArray? = null
        override fun delete() = true
    }
}
