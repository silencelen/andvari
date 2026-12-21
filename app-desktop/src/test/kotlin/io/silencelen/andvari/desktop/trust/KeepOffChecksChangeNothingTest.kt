package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.KeepOffCheck
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/**
 * A check changes nothing: in each phase, readable and unreadable, keepOffCheck(), keepOffCarries() and
 * keepOffAskedCopy(check) each leave this computer's store holding the same records and file sets, carried as before,
 * and every file under the app's folder as it was, by path and sha256. A readable half-done restore record is among them.
 */
class KeepOffChecksChangeNothingTest {
    private fun MatrixCase.unchangedBy(name: String, call: () -> Unit) {
        with(KeepOffMatrix) {
            val files = r.disk()
            val held = r.held()
            call()
            assertEquals(held, r.held(), "$what: $name registers, carries and drops no record")
            assertEquals(files, r.disk(), "$what: $name changes no file, by path and sha256")
        }
    }

    private fun checksChangeNothing(phase: MatrixPhase) = runBlocking<Unit> {
        with(KeepOffMatrix) {
            matrix(MatrixState.values().toList()) { s ->
                val c = setUp(phase, s)
                val api = c.r.api
                var check: KeepOffCheck? = null
                c.unchangedBy("keepOffCheck") { check = api.keepOffCheck() }
                if (phase == MatrixPhase.LOCKED || phase == MatrixPhase.STOPPED || (phase == MatrixPhase.OPEN && s == MatrixState.UNREADABLE)) {
                    assertNotNull(check, "bed: ${c.what}: the switch-off has a question here")
                }
                c.unchangedBy("keepOffCarries") { api.keepOffCarries() }
                check?.let { asked -> c.unchangedBy("keepOffAskedCopy") { api.keepOffAskedCopy(asked) } }
                if (phase == MatrixPhase.REMOVE_IT) api.close()
            }
        }
    }

    @Test
    fun entryAfterSignInAgainTheChecksChangeNothing() = checksChangeNothing(MatrixPhase.ENTRY)

    @Test
    fun lockedTheChecksChangeNothing() = checksChangeNothing(MatrixPhase.LOCKED)

    @Test
    fun openWithAVaultComposedTheChecksChangeNothing() = checksChangeNothing(MatrixPhase.OPEN)

    @Test
    fun openWithNoVaultComposedTheChecksChangeNothing() = checksChangeNothing(MatrixPhase.NO_VAULT)

    @Test
    fun aStoppedCopyTheChecksChangeNothing() = checksChangeNothing(MatrixPhase.STOPPED)

    @Test
    fun settingsUnreadableTheChecksChangeNothing() = checksChangeNothing(MatrixPhase.REMOVE_IT)
}
