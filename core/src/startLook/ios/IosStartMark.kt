@file:OptIn(ExperimentalForeignApi::class)

package io.silencelen.andvari.core.client.session

import io.silencelen.andvari.core.ios.IosHostChoices
import kotlin.concurrent.Volatile
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.get
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.set
import kotlinx.cinterop.usePinned
import platform.CoreCrypto.CC_SHA256
import platform.CoreCrypto.CC_SHA256_DIGEST_LENGTH
import platform.Foundation.NSProcessInfo
import platform.Foundation.isiOSAppOnMac
import platform.posix.*

/**
 * The iPhone's start mark: random bytes that are the same for andvari and its extensions until the iPhone restarts. So two
 * equal answers mean that the iPhone hasn't restarted between the two looks. No clock is asked for that.
 *
 * The bytes are in a small object in the kernel's memory (POSIX shared memory). Its [name] begins with the app group's, so
 * only andvari and its extensions can read or change it. Another app can tell whether it's there, and no more. The kernel
 * keeps the object after the last of them has ended. A restart takes it away, and the next look makes a new one with other
 * bytes.
 *
 * A look answers with the SHA-256 of the bytes, never with the bytes themselves. So the mark can't be made again from an
 * answer that andvari has kept.
 *
 * Every look reads the object anew and remembers nothing of it. Where the system refuses a step, the answer is null.
 */
internal class IosStartMark(private val name: String = NAME, private val sandboxed: Boolean = !simulatorBuild()) {

    /** The mark's id, in hex digits. Makes the mark where there is none. */
    fun look(): String? {
        // On an iPhone the sandbox keeps the name to andvari alone, and andvari asks first whether it does. On a Mac there is
        // no mark. The simulator has no sandbox, so nothing is asked there.
        if (sandboxed && (NSProcessInfo.processInfo.isiOSAppOnMac() || !otherNamesAreRefused())) return null
        repeat(MAKES) {
            when (val seen = read()) {
                is Seen.Whole -> return seen.id
                Seen.Refused -> return null
                Seen.Absent -> Unit
                // The process that began it was ended or suspended halfway. What it wrote was never anyone's answer.
                Seen.Unfinished -> shm_unlink(name)
            }
            if (!make()) return null
        }
        return (read() as? Seen.Whole)?.id
    }

    private sealed class Seen {
        class Whole(val id: String) : Seen()
        data object Absent : Seen()
        data object Unfinished : Seen()
        data object Refused : Seen()
    }

    /** What is under the name now. One that isn't whole yet gets a few moments, so that whoever is making it can finish. */
    private fun read(): Seen {
        repeat(LOOKS) { look ->
            if (look > 0) usleep(PAUSE_US)
            val fd = shm_open(name, O_RDONLY)
            if (fd < 0) return if (errno == ENOENT) Seen.Absent else Seen.Refused
            val at = mmap(null, SIZE.convert(), PROT_READ, MAP_SHARED, fd, 0)
            val why = errno
            close(fd)
            if (at == null || at == MAP_FAILED) {
                // EINVAL is the system's answer for an object that has no size yet.
                if (why != EINVAL) return Seen.Refused
            } else {
                val bytes = at.reinterpret<ByteVar>().readBytes(SIZE)
                munmap(at, SIZE.convert())
                idOf(bytes)?.let { return Seen.Whole(it) }
            }
        }
        return Seen.Unfinished
    }

    /** Makes the object where there is none. False where the system refuses; true also where another process was first. */
    private fun make(): Boolean {
        val fd = shm_open(name, O_RDWR or O_CREAT or O_EXCL, OWNER_ONLY)
        if (fd < 0) return errno == EEXIST
        val at = if (ftruncate(fd, SIZE.convert()) == 0) mmap(null, SIZE.convert(), PROT_READ or PROT_WRITE, MAP_SHARED, fd, 0) else null
        close(fd)
        if (at == null || at == MAP_FAILED) return false
        fill(at.reinterpret())
        munmap(at, SIZE.convert())
        return true
    }

    /**
     * Fills the first half with random bytes, and the second with the opposite of each. Every byte is written once, with the
     * value it keeps.
     */
    private fun fill(at: CPointer<ByteVar>) {
        val half = ByteArray(HALF)
        half.usePinned { arc4random_buf(it.addressOf(0), HALF.convert()) }
        for (i in 0 until HALF) {
            at[i] = half[i]
            at[HALF + i] = half[i].toInt().inv().toByte()
        }
    }

    internal companion object {
        /** The app group's name, a slash and one word. The system allows 31 characters at most. */
        const val NAME: String = IosHostChoices.APP_GROUP + "/boot"

        /**
         * Names outside andvari's app group. The first is another group's. The other two begin with the letters of andvari's
         * own and go on the way another group's name could.
         */
        val OTHER_NAMES: List<String> = listOf("group.com.andvaripass.no/boot", IosHostChoices.APP_GROUP + "x/boot", IosHostChoices.APP_GROUP + ".x/b")

        /**
         * Whether the system has refused all [OTHER_NAMES] to this process. Only a yes is kept: the rule can't change while
         * the process runs.
         */
        @Volatile
        private var refused = false

        /**
         * Whether the system refuses this process each of [OTHER_NAMES]. By the same rule, it refuses andvari's name to every
         * app outside andvari's group. Only "not permitted" (EPERM) counts as a refusal. Any other answer is a no.
         */
        private fun otherNamesAreRefused(): Boolean {
            if (refused) return true
            for (other in OTHER_NAMES) {
                val fd = shm_open(other, O_RDWR or O_CREAT or O_EXCL, OWNER_ONLY)
                val why = errno
                if (fd >= 0) {
                    close(fd)
                    shm_unlink(other)
                    return false
                }
                if (why != EPERM) return false
            }
            refused = true
            return true
        }

        private const val HALF = 16
        private const val SIZE = 2 * HALF
        private const val OWNER_ONLY = 0x180
        private const val LOOKS = 10
        private const val PAUSE_US = 5_000u
        private const val MAKES = 2

        /**
         * The id of these bytes, or null where they aren't whole. Each byte of the second half has to be the opposite of its
         * partner in the first. So they pass only once every byte has the value it keeps.
         */
        fun idOf(bytes: ByteArray): String? {
            if (bytes.size != SIZE) return null
            for (i in 0 until HALF) if (bytes[i].toInt() xor bytes[HALF + i].toInt() != -1) return null
            val hash = UByteArray(CC_SHA256_DIGEST_LENGTH)
            bytes.usePinned { from -> hash.usePinned { to -> CC_SHA256(from.addressOf(0), SIZE.convert(), to.addressOf(0)) } }
            return hash.joinToString("") { it.toString(16).padStart(2, '0') }
        }
    }
}

/** Whether this is the build for the simulator, which has no sandbox. Decided when it's compiled, never while it runs. */
internal expect fun simulatorBuild(): Boolean
