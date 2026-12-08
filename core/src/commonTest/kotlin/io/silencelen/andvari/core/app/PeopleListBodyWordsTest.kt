package io.silencelen.andvari.core.app

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The people list's line after a sign-in that did not link from another device, in each of its three forms (no admin
 * recovery, admin recovery, and a recovery record that could not be read), byte for byte as approved.
 */
class PeopleListBodyWordsTest {
    @Test
    fun withoutAdminRecovery() {
        assertEquals("You signed in without linking from another device, so andvari can't check this list yet. It may be missing people, or show someone you removed or don't know. Untick anyone you don't recognize.", CopyKey.PEOPLE_BODY.english)
    }

    @Test
    fun withAdminRecovery() {
        assertEquals("You signed in without linking from another device, so andvari can't check this list yet. It may be missing people, or show someone you removed or don't know. Because you chose admin recovery, the server's admin could have added someone. Untick anyone you don't recognize.", CopyKey.PEOPLE_BODY_OPERATOR.english)
    }

    @Test
    fun whenTheRecoveryRecordIsNotKnown() {
        assertEquals("You signed in without linking from another device, so andvari can't check this list yet. It may be missing people, or show someone you removed or don't know. If you chose admin recovery, the server's admin could have added someone. Untick anyone you don't recognize.", CopyKey.PEOPLE_BODY_OPERATOR_UNKNOWN.english)
    }
}
