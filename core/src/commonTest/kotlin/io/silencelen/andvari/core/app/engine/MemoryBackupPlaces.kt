package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.client.BackupPlaces
import io.silencelen.andvari.core.client.BackupScratch
import io.silencelen.andvari.core.client.BackupSource

/** Places for a backup that lie in memory: [opened] names each file a backup asked for, in order. */
internal class MemoryBackupPlaces : BackupPlaces {
    val opened = ArrayList<String>()

    override fun parts(): BackupScratch = file("parts")

    override fun container(): BackupScratch = file("container")

    private fun file(name: String): BackupScratch {
        opened += name
        return MemoryFile()
    }

    /** One of these files: what was written into it, in order. */
    private class MemoryFile : BackupScratch {
        private val runs = ArrayList<ByteArray>()

        override fun write(bytes: ByteArray) {
            runs += bytes.copyOf()
        }

        override fun source(): BackupSource {
            val whole = ByteArray(runs.sumOf { it.size })
            var at = 0
            for (r in runs) {
                r.copyInto(whole, at)
                at += r.size
            }
            return BackupSource.of(whole)
        }

        override fun delete() {
            runs.clear()
        }
    }
}
