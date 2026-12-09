package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.engine.KEPT_KIT_KEY_PREFIX
import io.silencelen.andvari.core.client.JsonDeviceState
import java.io.File
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The record of a recovery kit kept for a day lives apart from the rest of the device state, in a folder that backups
 * and roaming profiles skip: Windows' local (non-roaming) application data, Linux's cache folder with its cache tag, and
 * on macOS memory only until the Time Machine mark is proven on a Mac. Everything else stays where it was.
 */
class HeldKitApartTest {
    private val record = "r1|piece|1700000000000|c2VhbGVk"
    private fun key(user: String = "u1") = KEPT_KIT_KEY_PREFIX + "https://h.example|" + user

    private fun temp(name: String): File = Files.createTempDirectory(name).toFile()

    private fun posix(dir: File) = Files.getFileStore(dir.toPath()).supportsFileAttributeView("posix")

    /** Every file under [dir], read as text, that holds [needle]. */
    private fun filesHolding(dir: File, needle: String): List<File> =
        dir.walkTopDown().maxDepth(8).filter { it.isFile && it.readText().contains(needle) }.toList()

    @Test fun windowsKeepsItUnderTheLocalApplicationDataThatNeverRoams() {
        val local = "X:\\profile\\AppData\\Local"
        val env = mapOf("LOCALAPPDATA" to local, "APPDATA" to "X:\\profile\\AppData\\Roaming")
        assertEquals(File(File(local, "andvari"), "held"), HeldKitPlace.folder(HeldKitPlace.Os.WINDOWS, env::get, "X:\\profile"))
        // Without the variable: the same folder under the profile, never the roaming one.
        assertEquals(File(File(File(File("X:\\profile", "AppData"), "Local"), "andvari"), "held"),
            HeldKitPlace.folder(HeldKitPlace.Os.WINDOWS, emptyMap<String, String>()::get, "X:\\profile"))
    }

    @Test fun linuxKeepsItInTheCacheFolderAnAbsoluteXdgCacheHomeNamesOrElseDotCache() {
        val env = mapOf("XDG_CACHE_HOME" to "/var/tmp/alice-cache")
        assertEquals(File(File("/var/tmp/alice-cache", "andvari"), "held"), HeldKitPlace.folder(HeldKitPlace.Os.OTHER, env::get, "/home/alice"))
        assertEquals(File(File(File("/home/alice", ".cache"), "andvari"), "held"),
            HeldKitPlace.folder(HeldKitPlace.Os.OTHER, emptyMap<String, String>()::get, "/home/alice"))
        // A relative value is not a place (the base directory rules say to ignore it).
        assertEquals(File(File(File("/home/alice", ".cache"), "andvari"), "held"),
            HeldKitPlace.folder(HeldKitPlace.Os.OTHER, mapOf("XDG_CACHE_HOME" to "cache")::get, "/home/alice"))
    }

    @Test fun macOsKeepsItInMemoryOnlyWhileTheSwitchIsOff() {
        assertFalse(HeldKitPlace.MAC_ON_DISK, "off until a run on a real Mac shows the folder excluded")
        assertNull(HeldKitPlace.folder(HeldKitPlace.Os.MAC, emptyMap<String, String>()::get, "/Users/alice"))
        assertEquals(File(File(File(File("/Users/alice", "Library"), "Caches"), "andvari"), "held"),
            HeldKitPlace.folder(HeldKitPlace.Os.MAC, emptyMap<String, String>()::get, "/Users/alice", macOnDisk = true))
        assertEquals(HeldKitPlace.Os.MAC, HeldKitPlace.os("Mac OS X"))
        assertEquals(HeldKitPlace.Os.WINDOWS, HeldKitPlace.os("Windows 11"))
        assertEquals(HeldKitPlace.Os.OTHER, HeldKitPlace.os("Linux"))
    }

    @Test fun onMacOsNothingOfTheKeptKitIsWrittenToDisk() {
        val root = temp("held-mac-root")
        val profile = temp("held-mac-profile")
        val home = DesktopHome(root = File(profile, ".andvari-desktop"), keyStore = NoKeyStore, log = {},
            heldDir = HeldKitPlace.forHome(File(profile, ".andvari-desktop"), HeldKitPlace.Os.MAC, emptyMap<String, String>()::get, profile.path))
        assertNull(home.heldDir)
        val state = home.engineState
        state.set(key(), record)
        assertEquals(record, state.get(key()))
        assertTrue(key() in assertNotNull(state.keys()))
        assertEquals(emptyList(), filesHolding(root, record) + filesHolding(profile, record), "nothing on disk")
        assertEquals(emptyList(), filesHolding(root, KEPT_KIT_KEY_PREFIX) + filesHolding(profile, KEPT_KIT_KEY_PREFIX))
    }

    @Test fun onLinuxTheRecordGoesToItsOwnOwnerOnlyFolderWithTheCacheTagAndNothingElseMoves() {
        val profile = temp("held-linux-profile")
        val root = File(profile, ".andvari-desktop")
        val cache = temp("held-linux-cache")
        val heldDir = assertNotNull(HeldKitPlace.forHome(root, HeldKitPlace.Os.OTHER, mapOf("XDG_CACHE_HOME" to cache.path)::get, profile.path))
        assertEquals(File(File(cache, "andvari"), "held"), heldDir, "the home at its usual place takes the platform's folder")
        val other = temp("held-linux-other")
        assertEquals(File(other, "held"), HeldKitPlace.forHome(other, HeldKitPlace.Os.OTHER, mapOf("XDG_CACHE_HOME" to cache.path)::get, profile.path),
            "a home at another root keeps everything under that root")
        val home = DesktopHome(root = root, keyStore = NoKeyStore, log = {}, heldDir = heldDir)
        val state = home.engineState
        state.set("pin|https://h.example", "pinned")
        state.set(key(), record)
        val main = JsonDeviceState(home.stateFile())
        assertNull(main.get(key()), "the kit is not in the device state any more")
        assertEquals("pinned", main.get("pin|https://h.example"), "the rest of the state stays where it was")
        assertEquals(listOf(heldDir), filesHolding(root, record).map { it.parentFile } + filesHolding(cache, record).map { it.parentFile })
        val tag = File(heldDir, "CACHEDIR.TAG")
        assertTrue(tag.readText().startsWith("Signature: 8a477f597d28d172789f06886806bc55"), tag.readText())
        if (posix(heldDir)) {
            assertEquals("rwx------", PosixFilePermissions.toString(Files.getPosixFilePermissions(heldDir.toPath())))
            assertEquals("rwx------", PosixFilePermissions.toString(Files.getPosixFilePermissions(heldDir.parentFile.toPath())))
        }
        state.set(key(), null)
        assertNull(state.get(key()))
        assertFalse(key() in assertNotNull(state.keys()))
    }

    @Test fun onWindowsTheFolderIsMadeAndTakesNoCacheTag() {
        val local = temp("held-windows-local")
        val heldDir = assertNotNull(HeldKitPlace.folder(HeldKitPlace.Os.WINDOWS, mapOf("LOCALAPPDATA" to local.path)::get, "/nowhere"))
        HeldKitPlace.prepare(heldDir, HeldKitPlace.Os.WINDOWS, mark = { error("no mark on Windows") })
        assertTrue(heldDir.isDirectory)
        assertFalse(File(heldDir, "CACHEDIR.TAG").exists())
    }

    @Test fun onMacOsWithTheSwitchOnTheFolderGetsTheTimeMachineMark() {
        val dir = File(temp("held-mac-on"), "held")
        val marked = ArrayList<File>()
        HeldKitPlace.prepare(dir, HeldKitPlace.Os.MAC, mark = { marked += it; true })
        assertEquals(listOf(dir), marked)
        assertFalse(File(dir, "CACHEDIR.TAG").exists())
    }

    @Test fun aRecordLeftAtTheFormerPlaceIsRemovedAtTheFirstStart() {
        val profile = temp("held-old-profile")
        val root = File(profile, ".andvari-desktop")
        val cache = temp("held-old-cache")
        val before = DesktopHome(root = root, keyStore = NoKeyStore, log = {}, heldDir = null)
        val main = JsonDeviceState(before.stateFile())
        main.set(key("u1"), record)
        main.set(key("u2"), record)
        main.set("pin|https://h.example", "pinned")
        val home = DesktopHome(root = root, keyStore = NoKeyStore, log = {},
            heldDir = HeldKitPlace.forHome(root, HeldKitPlace.Os.OTHER, mapOf("XDG_CACHE_HOME" to cache.path)::get, profile.path))
        home.engineState
        assertNull(main.get(key("u1")))
        assertNull(main.get(key("u2")))
        assertEquals("pinned", main.get("pin|https://h.example"))
        assertEquals(emptyList(), filesHolding(root, KEPT_KIT_KEY_PREFIX) + filesHolding(cache, KEPT_KIT_KEY_PREFIX), "not carried over either")
    }

    @Test fun theMacMarkIsSetUnderItsExactNameWithTimeMachinesExactValue() {
        val dir = temp("held-mac-mark")
        val calls = ArrayList<Triple<String, String, ByteArray>>()
        val written = excludeFromBackups(dir, mac = true, setXattr = { path, name, value -> calls += Triple(path, name, value.copyOf()); 0 })
        assertTrue(written)
        val (path, name, value) = calls.single()
        assertEquals(dir.absolutePath, path)
        assertEquals("com.apple.metadata:com_apple_backup_excludeItem", name, "no namespace prefix of any kind")
        assertFalse(name.startsWith("user."))
        // The bytes `xattr -px com.apple.metadata:com_apple_backup_excludeItem` prints after `tmutil addexclusion`.
        val expected = ("62706c6973743030" + "5f1011" + "636f6d2e6170706c652e6261636b757064" + "08" +
            "000000000000" + "0101" + "0000000000000001" + "0000000000000000" + "000000000000001c")
        assertEquals(122, expected.length)
        assertContentEquals(expected.chunked(2).map { it.toInt(16).toByte() }.toByteArray(), value)
    }

    @Test fun theMacProbePrintsItsFolderOnMacOsAndSkipsElsewhere() {
        val out = ArrayList<String>()
        macBackupExclusionProbe("Linux", { out += it }, {})
        assertEquals(listOf("PROBE_SKIPPED"), out)
        out.clear()
        // Through the real macOS branch: here the system refuses the name, which is logged, and the probe still ends.
        macBackupExclusionProbe("Mac OS X", { out += it }, {})
        val line = out.single()
        assertTrue(line.startsWith("PROBE_DIR="), line)
        assertTrue(File(line.removePrefix("PROBE_DIR=")).isDirectory, line)
    }

    @Test fun aRefusedMacMarkIsLoggedWithoutThePathAndNeverThrows() {
        val dir = temp("held-mac-refused")
        val logged = ArrayList<String>()
        assertFalse(excludeFromBackups(dir, mac = true, log = { logged += it }, setXattr = { _, _, _ -> -1 }))
        assertEquals(1, logged.size)
        assertFalse(logged.single().contains(dir.name), logged.single())
        assertFalse(excludeFromBackups(dir, mac = true, log = { logged += it }, setXattr = { _, _, _ -> throw UnsatisfiedLinkError("no libc") }))
        assertEquals(2, logged.size)
        assertFalse(logged.last().contains(dir.name), logged.last())
    }
}
