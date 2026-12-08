package io.silencelen.andvari.core.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * The notice after three wrong entries on the check of a kit shown with a refusal takes the same case as the notice of a
 * lock's wipe: after a registration or a recovery, here or where this device cannot take the account now (with the
 * refusal's own line beside it).
 */
class KitWipedNoticeThreeWrongTest {
    private val email = "ada@example.com"
    private val refusal = CopyKey.KIT_RECOVERED_NOT_KEPT

    private fun both(recovery: Boolean, kitLine: CopyKey?): Pair<KitWipedNotice, KitWipedNotice> =
        KitWipedNotice.of(recovery, email, kitLine) to KitWipedNotice.of(recovery, email, kitLine, threeWrong = true)

    @Test
    fun afterARegistrationHere() {
        val (lock, three) = both(recovery = false, kitLine = null)
        assertEquals(CopyKey.KIT_WIPED_AFTER_REGISTRATION, lock.line)
        assertEquals(CopyKey.KIT_THREE_WRONG_AFTER_REGISTRATION, three.line)
        assertNull(three.whyHere)
    }

    @Test
    fun afterARecoveryHere() {
        val (lock, three) = both(recovery = true, kitLine = null)
        assertEquals(CopyKey.KIT_WIPED_AFTER_RECOVERY, lock.line)
        assertEquals(CopyKey.KIT_THREE_WRONG_AFTER_RECOVERY, three.line)
        assertNull(three.whyHere)
    }

    @Test
    fun afterARegistrationNotHere() {
        val (lock, three) = both(recovery = false, kitLine = refusal)
        assertEquals(CopyKey.KIT_WIPED_AFTER_REGISTRATION_NOT_HERE, lock.line)
        assertEquals(CopyKey.KIT_THREE_WRONG_AFTER_REGISTRATION_NOT_HERE, three.line)
        assertEquals(lock.whyHere, assertNotNull(three.whyHere), "the same line says why")
    }

    @Test
    fun afterARecoveryNotHere() {
        val (lock, three) = both(recovery = true, kitLine = refusal)
        assertEquals(CopyKey.KIT_WIPED_AFTER_RECOVERY_NOT_HERE, lock.line)
        assertEquals(CopyKey.KIT_THREE_WRONG_AFTER_RECOVERY_NOT_HERE, three.line)
        assertEquals(lock.whyHere, assertNotNull(three.whyHere), "the same line says why")
    }
}
