package io.silencelen.andvari.app

import android.app.Application
import android.os.Looper
import org.robolectric.TestLifecycleApplication
import java.lang.reflect.Method

/**
 * The Application of every Robolectric test in this module (named in src/test/resources/robolectric.properties), which
 * puts each test under [MainThreadWatch]. Robolectric calls [beforeTest] once it has made the Application, and
 * [afterTest] after the test's own @After methods and its own tearDownApplication (DefaultTestLifecycle,
 * RobolectricTestRunner.afterTest). An error thrown from [afterTest] fails the test; a test that failed already keeps
 * its own failure first, with this one added to it as suppressed (SandboxTestRunner).
 */
class WatchedTestApplication : Application(), TestLifecycleApplication {
    override fun beforeTest(method: Method) = MainThreadWatch.begin()

    override fun prepareTest(test: Any) = Unit

    override fun afterTest(method: Method) = MainThreadWatch.end("${method.declaringClass.simpleName}.${method.name}")
}

/**
 * Watches the main thread for the length of one test. On a phone an exception that reaches the main thread's
 * uncaught-exception handler kills the app: a coroutine's death on the main dispatcher, a Compose effect's death. This
 * runner only prints it. So [begin] sets the main thread's own handler to one that records each such exception, and
 * [end] puts back the handler it found and fails the test with every exception still recorded, the first as the cause.
 *
 * A test that makes a death on purpose takes it with [takeDeaths] before it ends. A test that sets the main thread's
 * handler itself gets every death while its own handler is set (the handler set last answers, as on a phone); when it
 * puts back the handler it found, this watch's handler is back in place.
 */
object MainThreadWatch {
    private val deaths = ArrayList<Throwable>()
    private var watched: Thread? = null
    private var found: Thread.UncaughtExceptionHandler? = null
    private val record = Thread.UncaughtExceptionHandler { _, e -> synchronized(deaths) { deaths += e } }

    /** True while a test is watched and the main thread's handler is this watch's own. */
    val watching: Boolean get() = watched?.uncaughtExceptionHandler === record

    fun begin() {
        val main = Looper.getMainLooper().thread
        synchronized(deaths) { deaths.clear() }
        watched = main
        // A thread with no handler of its own answers with its group; that one is put back as no handler at all.
        found = main.uncaughtExceptionHandler.takeUnless { it === main.threadGroup }
        main.uncaughtExceptionHandler = record
    }

    /** Every death recorded so far in this test, taken: the watch no longer counts them. */
    fun takeDeaths(): List<Throwable> = synchronized(deaths) { deaths.toList().also { deaths.clear() } }

    fun end(test: String) {
        val main = watched ?: return
        watched = null
        main.uncaughtExceptionHandler = found
        found = null
        val left = takeDeaths()
        if (left.isEmpty()) return
        val error = AssertionError(
            "$test: ${left.size} uncaught exception(s) reached the main thread (on a phone, each kills the app): " +
                left.joinToString("; ") { "${it.javaClass.name}: ${it.message}" },
            left.first(),
        )
        left.drop(1).forEach { error.addSuppressed(it) }
        throw error
    }
}
