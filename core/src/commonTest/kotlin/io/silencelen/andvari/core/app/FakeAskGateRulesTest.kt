package io.silencelen.andvari.core.app

import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeAskGate
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * More of the fake's ask rules: the lock notice belongs to the account the ask locked, turning the setting on while it
 * is on leaves a waiting ask alone, the typed password is wiped whatever the answer, and the biometric answer is held
 * to the form of a signature over a random challenge.
 */
class FakeAskGateRulesTest {
    private fun open(platform: AppPlatform? = null): FakeAppApi {
        val app = if (platform == null) FakeScenes.desktopAt(FakeScene.VAULTS) else FakeScenes.onPlatform(platform, FakeScene.VAULTS)
        assertEquals(AppPhase.UNLOCKED, app.snapshot.phase, "the scene opened the vault")
        return app
    }

    private fun FakeAppApi.asking(): AskState.Asking = assertIs<AskState.Asking>(snapshot.ask, "an ask is on show")

    private fun FakeAppApi.userId(): String = assertNotNull(session?.account).userId

    @Test
    fun theLockNoticeBelongsToTheAccountTheAskLocked() {
        val app = open()
        val mine = app.userId()
        val gate = FakeAskGate(app)
        gate.use("item-1", SecretUse.SHOW, action = { })
        repeat(FakeAskGate.LOCK_AFTER) { gate.answerWithPassword("pw-bad".toCharArray()) }
        assertEquals(AppPhase.LOCKED, app.snapshot.phase)
        assertEquals(AskNotice.ASK_LOCKED_AFTER_WRONG_ANSWERS, gate.noticeFor(mine))
        assertNull(gate.noticeFor("another-account"), "another account's lock screen shows no notice")
        assertNull(gate.noticeFor(null), "no account, no notice")
        gate.fullUnlock("another-account")
        assertEquals(AskNotice.ASK_LOCKED_AFTER_WRONG_ANSWERS, gate.noticeFor(mine), "another account's unlock leaves it")
        assertTrue(gate.masterPasswordOnly(mine))
        gate.fullUnlock(mine)
        assertNull(gate.noticeFor(mine), "the account's own master-password unlock takes it away")
    }

    @Test
    fun turningTheSettingOnWhileItIsOnLeavesAWaitingAskAlone() {
        val app = open()
        var ran = 0
        app.useSecret("item-1", SecretUse.SHOW) { ran++ }
        app.setAskAgain(true)
        assertEquals(SecretUse.SHOW, app.asking().use, "the show still waits on its ask")
        assertTrue(app.snapshot.askAgainOn)
        app.answerAskWithPassword(PW.toCharArray())
        assertEquals(1, ran, "and its yes still shows")
    }

    @Test
    fun turningTheSettingOnTakesAwayTheAskToTurnItOff() {
        val app = open()
        app.setAskAgain(false)
        assertEquals(SecretUse.SETTING_OFF, app.asking().use)
        app.setAskAgain(true)
        assertNull(app.snapshot.ask, "the ask to turn it off is gone")
        app.answerAskWithPassword(PW.toCharArray())
        assertTrue(app.snapshot.askAgainOn, "and the setting stays on")
    }

    @Test
    fun aCorrectAnswerIsWipedToo() {
        val app = open()
        var ran = 0
        app.useSecret("item-1", SecretUse.CLIPBOARD_COPY) { ran++ }
        val typed = PW.toCharArray()
        app.answerAskWithPassword(typed)
        assertEquals(1, ran, "the answer was right")
        assertTrue(typed.all { it == Char(0) }, "the typed password is wiped after a correct answer")
    }

    @Test
    fun anAnswerWithNoAskOnShowIsWipedToo() {
        val app = open()
        assertNull(app.snapshot.ask)
        val typed = PW.toCharArray()
        app.answerAskWithPassword(typed)
        assertTrue(typed.all { it == Char(0) }, "the typed password is wiped when nothing was asked")
    }

    @Test
    fun eachChallengeIsAtLeastSixteenRandomBytes() {
        val app = open(AppPlatform.ANDROID)
        app.useSecret("item-1", SecretUse.SHOW) { }
        val seen = HashSet<String>()
        repeat(8) {
            val bytes = assertNotNull(app.askChallenge()).bytes()
            assertTrue(bytes.size >= 16, "a challenge holds at least 16 bytes")
            assertTrue(seen.add(bytes.joinToString(",")), "no challenge comes twice")
        }
    }

    @Test
    fun withTheSignatureFormOnlyASignatureShapedAnswerIsTheYes() {
        val app = open(AppPlatform.ANDROID)
        app.askSignatureForm = true
        var ran = 0
        app.useSecret("item-1", SecretUse.SHOW) { ran++ }
        for (wrong in listOf(byteArrayOf(1), ByteArray(64) { 1 }, der(trailing = 1), der(rLead = 0x80.toByte()), der(rLength = 34))) {
            val c = assertNotNull(app.askChallenge())
            app.answerAskWithBiometric(answer(c) { wrong })
            assertEquals(0, ran, "an answer not shaped as a signature opens nothing")
            assertEquals(0, app.asking().wrongTries, "and is not counted")
        }
        val echoed = assertNotNull(app.askChallenge())
        app.answerAskWithBiometric(answer(echoed) { it.reversedArray() })
        assertEquals(0, ran, "the challenge's own bytes turned around are no signature")
        val c = assertNotNull(app.askChallenge())
        app.answerAskWithBiometric(answer(c) { der() })
        assertEquals(1, ran, "a signature-shaped answer on the fresh challenge is the yes")
    }

    /**
     * An ECDSA P-256 signature in the DER form a platform key gives: a sequence of two positive integers of at most
     * 33 bytes. [rLead] is the first byte of the first integer, [rLength] its length, [trailing] bytes after the end.
     */
    private fun der(rLead: Byte = 0x11, rLength: Int = 32, trailing: Int = 0): ByteArray {
        val r = ByteArray(rLength) { 0x22 }.also { it[0] = rLead }
        val s = ByteArray(32) { 0x33 }
        val body = byteArrayOf(0x02, rLength.toByte()) + r + byteArrayOf(0x02, 32) + s
        return byteArrayOf(0x30, body.size.toByte()) + body + ByteArray(trailing)
    }

    private fun answer(to: AskChallenge, sign: (ByteArray) -> ByteArray): BiometricAnswer = object : BiometricAnswer {
        override val challenge: AskChallenge = to

        override fun useKey(input: ByteArray): ByteArray = sign(input)
    }
}
