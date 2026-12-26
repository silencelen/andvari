package io.silencelen.andvari.app

import android.app.Activity
import android.os.Looper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.robolectric.Shadows.shadowOf
import java.time.Duration
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * For tests that draw a real Compose window (an activity with setContent) outside a compose test rule. Such a window
 * recomposes through Compose's one main dispatcher, which this runner can leave unable to run between tests: [rearm]
 * in @Before puts it back, and [assertLive] after a test's last frame proves it ran, so a check that something is not
 * shown after a change is a real check. The two dispatcher functions repeat the autofill rig's own
 * (FillConfirmRig.rearmComposeDispatcher and assertComposeLive) line for line.
 */
object ComposeLiveness {
    private fun frame() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))

    /**
     * Compose's main dispatcher (AndroidUiDispatcher.Main) is one per process and posts its own run on the main looper,
     * counting that run as posted until it runs. Between tests this runner empties the main looper, so a run posted at
     * the end of an earlier test is dropped while the dispatcher still counts it as posted: it never posts again, so
     * nothing it holds runs and nothing recomposes after a state change. A phone never empties the looper under it. So,
     * before a test builds anything: when the dispatcher counts a run as posted and the main looper holds no message at
     * all, the dispatcher's own run is posted again on its own handler, as it was before the runner dropped it, and the
     * looper is run on past a frame. Compose then drives every recomposition by its own machinery.
     *
     * It fails closed: every field it reads is read on every call, a missing field throws, and a field that holds
     * nothing of its kind is a named red, so a library bump goes red and is never a silent skip.
     */
    fun rearm() {
        val d = androidx.compose.ui.platform.AndroidUiDispatcher.Main[kotlin.coroutines.ContinuationInterceptor]
            ?: fail("rig: the re-arm found no ContinuationInterceptor in AndroidUiDispatcher.Main, so Compose's main dispatcher cannot be read (fail closed)")
        fun field(name: String) = d.javaClass.getDeclaredField(name).apply { isAccessible = true }
        val trampolinePosted = field("scheduledTrampolineDispatch").getBoolean(d)
        val framePosted = field("scheduledFrameDispatch").getBoolean(d)
        val handler = field("handler").get(d) as? android.os.Handler
            ?: fail("rig: the re-arm found no Handler in AndroidUiDispatcher's field \"handler\" (fail closed)")
        val dispatchRun = field("dispatchCallback").get(d) as? Runnable
            ?: fail("rig: the re-arm found no Runnable in AndroidUiDispatcher's field \"dispatchCallback\" (fail closed)")
        val looper = shadowOf(Looper.getMainLooper())
        if ((trampolinePosted || framePosted) && looper.isIdle && looper.nextScheduledTaskTime == Duration.ZERO) {
            handler.post(dispatchRun)
            frame()
        }
    }

    /**
     * Liveness: a probe launched on Compose's main dispatcher (AndroidUiDispatcher.Main)
     * that awaits a frame through withFrameNanos (public API, no reflection); frames run; the probe must have RUN, which
     * proves the dispatcher's trampoline and its frame road both ran after the case's last action; then it is cancelled.
     * Called after the last frame of every case that makes an absence check: under a wedged dispatcher those checks
     * pass with nothing recomposed, and this goes red. It never re-arms.
     */
    fun assertLive(case: String) {
        var ran = false
        val probe = CoroutineScope(androidx.compose.ui.platform.AndroidUiDispatcher.Main).launch {
            androidx.compose.runtime.withFrameNanos { }
            ran = true
        }
        try {
            frame()
            frame()
            assertTrue(ran, "$case: liveness: a probe on Compose's main dispatcher awaiting withFrameNanos did not run after the case's last frame (the dispatcher is wedged, so the case's absence checks proved nothing)")
        } finally {
            probe.cancel()
        }
    }

    /** Cross-test: no dialog is showing, neither in the runner's shown list nor as its latest. */
    fun assertNoDialogShowing(case: String) {
        val showing = (org.robolectric.shadows.ShadowDialog.getShownDialogs() + listOfNotNull(org.robolectric.shadows.ShadowDialog.getLatestDialog()))
            .distinct().filter { it.isShowing }
        assertTrue(showing.isEmpty(), "$case: no dialog is showing (cross-test), but ${showing.size} show, over ${showing.map { ownerName(it) }}")
    }

    /** What [dialog]'s context unwraps to, for a failure's message. */
    private fun ownerName(dialog: android.app.Dialog): String =
        unwrapToActivity(dialog)?.let { "${it.javaClass.simpleName}@${Integer.toHexString(System.identityHashCode(it))}" } ?: "no activity"

    /** [dialog]'s context unwrapped through ContextWrapper.baseContext, repeatedly, to an activity; null when none. */
    private fun unwrapToActivity(dialog: android.app.Dialog): Activity? {
        var c: android.content.Context? = dialog.context
        while (c != null && c !is Activity) c = (c as? android.content.ContextWrapper)?.baseContext
        return c as? Activity
    }

    /**
     * Cross-test: [dialog] unwraps (ContextWrapper.baseContext, repeatedly) to one of [own], the windows THIS test
     * launched, or red. Every dialog a check reads goes through here first.
     */
    fun assertOwnDialog(case: String, dialog: android.app.Dialog, own: Collection<Activity>): Activity {
        val owner = unwrapToActivity(dialog) ?: fail("$case: the dialog's context (${dialog.context.javaClass.name}) unwraps to no activity")
        assertTrue(
            own.any { it === owner },
            "$case: the dialog belongs to ${ownerName(dialog)}, not to a window this test launched (${own.map { it.javaClass.simpleName }})",
        )
        return owner
    }
}
