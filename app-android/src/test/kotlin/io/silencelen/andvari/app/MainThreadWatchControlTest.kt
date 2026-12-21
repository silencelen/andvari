package io.silencelen.andvari.app

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.LaunchedEffect
import io.silencelen.andvari.app.passkey.AndvariPasskeyService
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Controls for [MainThreadWatch]: it is on in every test, and it sees a death on the main thread from each of the two
 * kinds of rig these tests build, an activity's window and a service. Each case makes its death on purpose and takes it
 * with [MainThreadWatch.takeDeaths], so the case passes only when the watch saw exactly that death; a watch that saw
 * nothing makes the case red. So "nothing died" in every other test is no vacuous absence check.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK])
class MainThreadWatchControlTest {
    @Before
    fun rearm() = ComposeLiveness.rearm()

    private fun frame() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))

    @Test
    fun theWatchIsOnInThisTestThroughTheModulesTestApplication() {
        assertIs<WatchedTestApplication>(RuntimeEnvironment.getApplication(), "the module's test Application is in place (robolectric.properties)")
        assertTrue(MainThreadWatch.watching, "the main thread's uncaught-exception handler is the watch's own")
    }

    @Test
    fun anEffectsDeathInAnActivityWindowIsSeenByTheWatch() {
        val c = Robolectric.buildActivity(ComponentActivity::class.java).create()
        try {
            c.get().setContent { LaunchedEffect(Unit) { error("a control fault from an effect") } }
            c.start().resume().visible().windowFocusChanged(true)
            frame()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(
                listOf("a control fault from an effect"),
                MainThreadWatch.takeDeaths().map { it.message },
                "the watch saw the effect's death, and only it",
            )
        } finally {
            c.pause().stop().destroy()
        }
        ComposeLiveness.assertLive("control, an effect's death")
    }

    @Test
    fun aMainDispatcherCoroutinesDeathBesideAServiceIsSeenByTheWatch() {
        val s = Robolectric.buildService(AndvariPasskeyService::class.java).create()
        try {
            CoroutineScope(Dispatchers.Main).launch { error("a control fault from a coroutine") }
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(
                listOf("a control fault from a coroutine"),
                MainThreadWatch.takeDeaths().map { it.message },
                "the watch saw the coroutine's death, and only it",
            )
        } finally {
            s.destroy()
        }
    }
}
