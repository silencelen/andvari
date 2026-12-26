package io.silencelen.andvari.core.app.fake

import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.client.session.SignOutOutcome
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The fake's sign-out its server did not confirm: the scene for the pictures shows the first screen's notice, and the
 * script's knob ends a sign-out with the outcome it is given, the notice following whether the server ended it. Each new
 * entry is read by its name.
 */
class FakeSignOutNotConfirmedTest {
    private val notConfirmed = "SIGN_OUT_NOT_CONFIRMED"

    private fun firstRun(app: FakeAppApi): EntryScreen.FirstRun = assertIs(app.snapshot.entry, "the first screen: ${app.snapshot.entry}")

    /** Attack: the scene missing, still signed in, or on a first screen that says nothing or something else. */
    @Test
    fun theSceneShowsTheNoticeUntilDismissed() {
        val scene = assertNotNull(FakeScene.entries.firstOrNull { it.name == "FIRST_RUN_SIGN_OUT_NOT_CONFIRMED" }, "the scene FIRST_RUN_SIGN_OUT_NOT_CONFIRMED")
        val app = FakeScenes.at(scene)
        assertNull(app.snapshot.account, "signed out")
        assertEquals(notConfirmed, firstRun(app).notice?.name, "the first screen's notice")
        app.entry.dismissNotice(firstRun(app))
        assertNull(firstRun(app).notice, "the dismiss takes it away")
    }

    /**
     * Attack: a notice after an outcome the server ended or one with no session kept, none after one its server did not
     * confirm, the device's listing at the server not following the same, or a wrong endedAtServer or unconfirmed.
     */
    @Test
    fun theKnobsOutcomeDecidesTheNotice() {
        val knob = assertNotNull(
            FakeScript::class.java.methods.firstOrNull { it.name == "signOutNotConfirmed" && it.parameterCount == 1 },
            "the script's knob signOutNotConfirmed(outcome)",
        )
        val ended = assertNotNull(
            SignOutOutcome::class.java.methods.firstOrNull { it.name == "getEndedAtServer" && it.parameterCount == 0 },
            "SignOutOutcome.endedAtServer",
        )
        val unconfirmed = assertNotNull(
            SignOutOutcome::class.java.methods.firstOrNull { it.name == "getUnconfirmed" && it.parameterCount == 0 },
            "SignOutOutcome.unconfirmed",
        )
        assertTrue(SignOutOutcome.entries.any { it.name == "NO_SESSION" }, "the outcome NO_SESSION: ${SignOutOutcome.entries}")
        for (outcome in SignOutOutcome.entries) {
            val endsThere = outcome == SignOutOutcome.ENDED || outcome == SignOutOutcome.ALREADY_ENDED
            val notConfirmedThere = outcome == SignOutOutcome.NOT_SENT || outcome == SignOutOutcome.NO_ANSWER || outcome == SignOutOutcome.REFUSED
            assertEquals<Any?>(endsThere, ended.invoke(outcome), "$outcome: endedAtServer")
            assertEquals<Any?>(notConfirmedThere, unconfirmed.invoke(outcome), "$outcome: unconfirmed")
            val app = FakeScenes.at(FakeScene.VAULTS)
            val account = assertNotNull(app.storedSession, "$outcome: a session kept before the sign-out").second
            knob.invoke(app.script, outcome)
            assertEquals(PlainResult.DONE, FakeRun.now { app.signOut() }, "$outcome: the sign-out")
            assertNull(app.snapshot.account, "$outcome: signed out")
            assertEquals(if (notConfirmedThere) notConfirmed else null, firstRun(app).notice?.name, "$outcome: the first screen's notice")
            val listed = assertNotNull(account.devices.firstOrNull { it.deviceId == app.deviceId }, "$outcome: this device in the server's list")
            assertEquals(notConfirmedThere, listed.live, "$outcome: still listed as signed in at the server")
        }
    }
}
