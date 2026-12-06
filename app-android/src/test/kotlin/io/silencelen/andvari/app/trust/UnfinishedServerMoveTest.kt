package io.silencelen.andvari.app.trust

import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.InstanceCardState
import io.silencelen.andvari.core.app.MoveResult
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A followed server move whose data on this phone has not reached the new address: nothing opens until it has. The
 * phone says so, with the address it moved from and the one it moved to, before the server's card (which reads "not
 * verified" meanwhile), on every screen that draws the card and on the lock screen; "Try again" finishes the move, and
 * "Forget this server" stays beside it. A try that still does not finish says its own line, never the stand-in.
 */
class UnfinishedServerMoveTest {
    private val dir = "src/main/kotlin/io/silencelen/andvari/app/trust/"

    private fun src(name: String): String = File(dir + name).readText()

    private fun body(file: String, head: String): String = src(file).substringAfter(head).substringBefore("\n}\n")

    private fun at(scene: FakeScene): Pair<FakeAppApi, TrustModel> {
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, scene)
        return api to TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L }, { false }, {}).also { it.onSnapshot(api.snapshot) }
    }

    /** The text of the words of the entry [name] in the placeholder enum of [file], as the source holds it. */
    private fun wordsIn(file: File, name: String): String {
        val entry = Regex("""(?m)^\s*$name\(\s*"(?:[^"\\]|\\.)*"\s*,\s*words\s*=\s*"((?:[^"\\]|\\.)*)"""")
        return assertNotNull(entry.find(file.readText()), "$name in $file").groupValues[1]
    }

    @Test
    fun aFollowedMoveThatDidNotFinishNamesBothAddressesAndTryAgainFinishesIt() {
        val (api, m) = at(FakeScene.CARD_MOVED)
        api.script.namespaceMoveFails = true
        api.script.storeBuild = false
        val from = assertNotNull(api.snapshot.instance).label.origin
        val moved = assertIs<InstanceCardState.Moved>(assertNotNull(api.snapshot.instance).card)
        var r: MoveResult? = null
        m.run({ instance.followMove(moved) }) { r = it }
        assertEquals(MoveResult.NOT_FINISHED, r)

        var instance = assertNotNull(api.snapshot.instance)
        val move = assertNotNull(instance.unfinishedMove)
        val to = instance.label.origin
        assertNotEquals(from, to)
        val line = assertIs<UiText.Ph>(unfinishedMoveLine(instance, move))
        assertEquals(Placeholder.MOVE_UNFINISHED, line.placeholder)
        assertEquals(listOf(from, to), line.args)
        assertTrue(line.shown().contains(from) && line.shown().contains(to), line.shown())
        assertEquals(Placeholder.MOVE_NOT_FINISHED_AGAIN, assertIs<UiText.Ph>(m.said.value?.text).placeholder, "the follow's own answer")

        // Try again while the data still cannot move: its own line, not the stand-in.
        r = null
        m.run({ this.instance.finishMove(move) }) { r = it }
        assertEquals(MoveResult.NOT_FINISHED, r)
        val again = assertIs<UiText.Ph>(m.said.value?.text)
        assertEquals(Placeholder.MOVE_NOT_FINISHED_AGAIN, again.placeholder)
        assertNotEquals(Placeholder.REFUSAL, again.placeholder)

        // Try again once it can: the move is finished and the line goes.
        api.script.namespaceMoveFails = false
        instance = assertNotNull(api.snapshot.instance)
        val still = assertNotNull(instance.unfinishedMove)
        r = null
        m.run({ this.instance.finishMove(still) }) { r = it }
        assertTrue(assertNotNull(r).done, "finished: $r")
        assertNull(assertNotNull(api.snapshot.instance).unfinishedMove)
    }

    @Test
    fun notFinishedIsSaidAsItselfNeverAsTheStandIn() {
        val shown = assertIs<UiText.Ph>(UiText.forResult(MoveResult.NOT_FINISHED, 0))
        assertEquals(Placeholder.MOVE_NOT_FINISHED_AGAIN, shown.placeholder)
        assertNull(shown.ownGloss)
    }

    @Test
    fun theServersCardChecksTheUnfinishedMoveFirstWithTryAgainAndForget() {
        val card = body("EntryScreens.kt", "internal fun InstanceCard(")
        val first = card.indexOf("instance.unfinishedMove?.let { return UnfinishedMoveCard(model, s, instance, it) }")
        assertTrue(first >= 0, card)
        assertTrue(first < card.indexOf("when (val card = instance.card)"), "checked before the card")
        val drawn = body("EntryScreens.kt", "internal fun UnfinishedMoveCard(")
        val said = drawn.indexOf("Say(unfinishedMoveLine(instance, move)")
        val tryAgain = drawn.indexOf("Main(UiText.ph(Placeholder.TRY_AGAIN)")
        val forget = drawn.indexOf("ForgetServerButton(model, s, instance)")
        assertTrue(said >= 0 && tryAgain > said && forget > tryAgain, drawn)
        assertTrue(drawn.contains("this.instance.finishMove(move)"), drawn)
    }

    @Test
    fun theLockScreenChecksTheUnfinishedMoveBeforeTheCard() {
        val lock = body("AccountScreens.kt", "internal fun LockScreen(")
        val move = lock.indexOf("if (instance != null && unfinished != null) UnfinishedMoveCard(model, s, instance, unfinished)")
        assertTrue(move >= 0, lock)
        assertTrue(lock.contains("val unfinished = instance?.unfinishedMove"))
        assertTrue(move < lock.indexOf("else when (instance?.card)"), "checked before the card")
    }

    @Test
    fun bothLinesSayTheDesktopsWordsByteForByte() {
        val desktop = File("../app-desktop/src/main/kotlin/io/silencelen/andvari/desktop/trust/UiText.kt")
        val phone = File(dir + "UiText.kt")
        for (name in listOf("MOVE_UNFINISHED", "MOVE_NOT_FINISHED_AGAIN")) {
            val theirs = wordsIn(desktop, name).toByteArray(Charsets.UTF_8)
            val ours = wordsIn(phone, name).toByteArray(Charsets.UTF_8)
            assertTrue(theirs.contentEquals(ours), name)
        }
    }
}
