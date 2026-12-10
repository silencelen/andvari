package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.engine.EngineAppApi
import io.silencelen.andvari.desktop.DesktopDiagnostics
import java.awt.EventQueue
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The desktop hands the engine its main check: true on the window's thread only, and in the apps' mode, so a change of
 * what the screens show that starts on another thread is made again on the window's thread (never thrown) and the
 * technical log names it by its code.
 */
class EngineMainCheckTest {
    @Test
    fun theCheckIsTrueOnTheWindowsThreadOnly() {
        assertFalse(TrustSeam.mainCheck(), "off the window's thread")
        val onWindow = AtomicBoolean(false)
        EventQueue.invokeAndWait { onWindow.set(TrustSeam.mainCheck()) }
        assertTrue(onWindow.get(), "on the window's thread")
    }

    @Test
    fun aLockCalledOffTheWindowsThreadIsPostedToItAndLoggedByItsCode() {
        val dir = Files.createTempDirectory("andvari-engine-main").toFile()
        val log = File(dir, "diagnostic.log")
        DesktopDiagnostics.logFileOverride = log
        try {
            val model = TrustSeam.model(DesktopHome(File(dir, "home"), NoKeyStore, log = {}, keyStorePause = {}))
            val engine = model.api as EngineAppApi
            // Off the window's thread: in the apps' mode nothing is thrown.
            engine.lock()
            // What was posted to the window's thread has run once this returns.
            EventQueue.invokeAndWait {}
            val text = log.readText()
            assertTrue(text.contains("engine: engineoffmain"), "the call off the window's thread is logged by its code: $text")
        } finally {
            DesktopDiagnostics.logFileOverride = null
        }
    }

    @Test
    fun theCompositionRootPassesTheCheck() {
        val seam = File("src/main/kotlin/io/silencelen/andvari/desktop/trust/TrustSeam.kt").readText()
        val body = seam.substringAfter("fun model(").substringBefore("\n    }\n")
        assertTrue(body.contains("mainCheck = mainCheck"), "the engine is built with the window's check")
        assertFalse(body.contains("offMainFails"), "in the apps' mode: posted again and logged, never thrown")
    }
}
