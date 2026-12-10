package io.silencelen.andvari.app.trust

import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The phone hands the engine its main check: true on the main thread only (the one `Dispatchers.Main` runs on), and in
 * the apps' mode, so a change of what the screens show that starts on another thread is made again on the main thread,
 * never thrown.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK])
class EngineMainCheckTest {
    @Test
    fun theCheckIsTrueOnTheMainThreadOnly() {
        assertTrue(TrustSeam.mainCheck(), "on the main thread")
        val off = AtomicReference<Boolean>()
        val t = Thread { off.set(TrustSeam.mainCheck()) }
        t.start()
        t.join(10_000)
        assertFalse(t.isAlive, "the other thread ended within 10 s")
        assertEquals(false, off.get(), "off the main thread")
    }

    @Test
    fun theCompositionRootPassesTheCheck() {
        val seam = File("src/main/kotlin/io/silencelen/andvari/app/trust/TrustSeam.kt").readText()
        val body = seam.substringAfter("private fun build(").substringBefore("\n    }\n")
        assertTrue(body.contains("mainCheck = mainCheck"), "the engine is built with the main thread's check")
        assertFalse(body.contains("offMainFails"), "in the apps' mode: posted again and logged, never thrown")
    }
}
