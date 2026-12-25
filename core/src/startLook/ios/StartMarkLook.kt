@file:OptIn(ExperimentalForeignApi::class)

package io.silencelen.andvari.core.client.session

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.Foundation.NSBundle
import platform.Foundation.NSDate
import platform.Foundation.NSDateFormatter
import platform.Foundation.NSFileManager
import platform.Foundation.NSProcessInfo
import platform.Foundation.NSUserDefaults
import platform.darwin.sysctlbyname
import platform.posix.*

/**
 * Only for Start look, a test app that is never merged. It says in words what the start mark ([IosStartMark]) does on a real
 * iPhone, under a name in the test app's own group. It never shows a mark, and keeps only a short number made from it.
 */
object StartMarkLook {
    private const val GROUP = "group.com.silencelen.look"
    private const val OWN = "$GROUP/boot"
    private const val SIZELESS = "$GROUP/size"
    private const val APP = "app"
    private const val APPLE = "apple"

    /** Whether this process is in the group. In the second build the app isn't, so it tries the group's mark from outside. */
    private val inside = NSFileManager.defaultManager.containerURLForSecurityApplicationGroupIdentifier(GROUP) != null
    private val kept = if (inside) NSUserDefaults(suiteName = GROUP) else NSUserDefaults.standardUserDefaults

    /** What the app kept the last time it ran. Read once, before this run keeps anything of its own. */
    private val markBefore = kept.stringForKey(APP)
    private val appleBefore = kept.stringForKey(APPLE)

    /** The app's page. */
    fun app(): String = (if (inside) fromInside() else fromOutside()) + "\n\n" + about()

    /** The AutoFill part's page. What it saw is also kept, for the app's page. */
    fun autoFill(): String = "AutoFill: " + part("autofill")

    /** The Safari part's answer. What it saw is also kept, for the app's page. */
    fun safari(): String = "Safari: " + part("safari")

    private fun fromInside(): String {
        val mark = IosStartMark(OWN).look()
        val short = mark?.let(::short)
        val lines = mutableListOf<String>()
        if (short == null) {
            lines += "App: no mark (${why()})"
        } else {
            val seen = kept.stringForKey(APP)?.takeIf { it.startsWith("$short ") } ?: "$short ${now()}".also { kept.setObject(it, APP) }
            val same = markBefore?.startsWith("$short ") == true
            lines += "App: " + (if (same) "the same mark as before" else "a new mark") + ", first seen " + seen.substringAfter(' ')
        }
        for ((name, key) in listOf("AutoFill" to "autofill", "Safari" to "safari")) {
            val held = kept.stringForKey(key)
            lines += "$name: " + when {
                held == null -> "hasn't looked yet"
                short != null && held.startsWith("$short ") -> "the same mark, at " + held.substringAfter(' ')
                else -> "not this mark, at " + held.substringAfter(' ')
            }
        }
        lines += "Make one under andvari's name: " + make(IosStartMark.NAME)
        lines += "Make one under other groups' names: " + others()
        lines += "Make one under this group's name with an x after it: " + make(GROUP + "x/b")
        lines += "Make one under this group's name with .x after it: " + make("$GROUP.x/b")
        lines += "One without a size: " + withoutASize()
        lines += "Apple's id: " + apple()
        return lines.joinToString("\n")
    }

    private fun fromOutside(): String = listOf(
        "This build is outside the group.",
        "Read: " + open(OWN, O_RDONLY),
        "Change: " + open(OWN, O_RDWR),
        "Make: " + make(OWN),
        "Remove: " + answer(shm_unlink(OWN)),
        "Make one under andvari's name: " + make(IosStartMark.NAME),
    ).joinToString("\n")

    private fun part(key: String): String {
        val mark = IosStartMark(OWN).look()
        kept.setObject((mark?.let(::short) ?: "none") + " " + now(), key)
        return if (mark == null) "no mark (${why()})" else "it sees a mark, at ${now()}"
    }

    private fun short(mark: String): String = mark.hashCode().toUInt().toString(16)

    private fun open(name: String, how: Int): String {
        val fd = shm_open(name, how)
        val said = answer(fd)
        if (fd >= 0) close(fd)
        return said
    }

    private fun make(name: String): String {
        val fd = shm_open(name, O_RDWR or O_CREAT or O_EXCL, 0x180)
        val said = answer(fd)
        if (fd >= 0) {
            close(fd)
            shm_unlink(name)
        }
        return said
    }

    /** The system's answer in words, with its error number where that wasn't a yes. */
    private fun answer(result: Int): String {
        val why = errno
        return when {
            result >= 0 -> "ALLOWED"
            why == EPERM -> "refused ($why)"
            why == ENOENT -> "nothing there ($why)"
            else -> "error $why"
        }
    }

    /** What the system answers for each of [IosStartMark.OTHER_NAMES], the names that a look tries first. */
    private fun others(): String = IosStartMark.OTHER_NAMES.joinToString { make(it) }

    /** What the system answers where there was no mark. The mark's own name is only read, so no part gets in another's way. */
    private fun why(): String = "read: " + open(OWN, O_RDONLY) + "; make another in this group: " + make("$GROUP/try") + "; make one under other groups' names: " + others()

    private fun withoutASize(): String {
        shm_unlink(SIZELESS)
        val fd = shm_open(SIZELESS, O_RDWR or O_CREAT or O_EXCL, 0x180)
        if (fd < 0) return "not made ($errno)"
        val at = mmap(null, 32.convert(), PROT_READ, MAP_SHARED, fd, 0)
        val why = errno
        close(fd)
        shm_unlink(SIZELESS)
        if (at == null || at == MAP_FAILED) return "error $why"
        munmap(at, 32.convert())
        return "COULD BE READ"
    }

    /** Whether the system gives an id of its own for this start, and whether the app saw the same one the last time it ran. */
    private fun apple(): String = memScoped {
        val size = alloc<size_tVar>()
        val text = ByteArray(64)
        size.value = text.size.convert()
        val result = text.usePinned { sysctlbyname("kern.bootsessionuuid", it.addressOf(0), size.ptr, null, 0.convert()) }
        val why = errno
        if (result != 0) return@memScoped "not there ($why)"
        val id = text.toKString()
        if (id.isBlank()) return@memScoped "there, but empty"
        val now = short(id)
        kept.setObject(now, APPLE)
        when (appleBefore) {
            null -> "there"
            now -> "there, the same as before"
            else -> "there, a new one"
        }
    }

    private fun about(): String = memScoped {
        val name = alloc<utsname>()
        uname(name.ptr)
        val build = NSBundle.mainBundle.objectForInfoDictionaryKey("CFBundleVersion")
        "${name.machine.toKString()}, ${NSProcessInfo.processInfo.operatingSystemVersionString}\nStart look $build, ${now()}"
    }

    private fun now(): String = NSDateFormatter().apply { dateFormat = "d MMM HH:mm:ss" }.stringFromDate(NSDate())
}
