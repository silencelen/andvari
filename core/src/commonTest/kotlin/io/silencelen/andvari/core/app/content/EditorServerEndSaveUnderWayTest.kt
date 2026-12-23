package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.content.EditorDraftBed.Companion.NAME
import io.silencelen.andvari.core.app.content.EditorDraftBed.Companion.TYPED_USERNAME
import io.silencelen.andvari.core.app.waitFor
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The server's end of the sign-in ([CloseRoad.SERVER_END]) notes an open editor's work not saved with the gates of the
 * lock's note ([ContentController.editorAtClose]): while the editor's own Save of that work runs, the save stands for
 * it, so the close notes nothing and the account's next content says no end. The control: the same editor with no save
 * running is noted, and the next content says it by the item's name.
 */
class EditorServerEndSaveUnderWayTest {
    private fun scene(block: suspend CoroutineScope.() -> Unit) = runBlocking { withTimeout(60_000) { block() } }

    /**
     * [save] started and held at its first upload or put to the server; there the server's end comes as the vault's
     * close runs it: the editor noted on [CloseRoad.SERVER_END], then the content, the item engine and the keys closed
     * ([EditorDraftBed.lock], whose own note passes over a draft that is saving). The server then answers nothing, and
     * the save ends. Answers what the note of the end answered.
     */
    private suspend fun CoroutineScope.serverEndWhileTheSaveIsHeld(b: EditorDraftBed, save: suspend () -> ActionResult): Boolean {
        val entered = CompletableDeferred<String>()
        val release = CompletableDeferred<Unit>()
        b.r.server.hold = { route ->
            if ((route == "upload" || route == "push") && !entered.isCompleted) {
                entered.complete(route)
                release.await()
            }
        }
        val run = async { runCatching { save() } }
        val reached = waitFor("the save to reach the server") { select<Boolean> { entered.onAwait { true }; run.onAwait { false } } }
        if (!reached) fail("bed: the save ended before it reached the server: ${run.await()}")
        val noted = b.c.editorAtClose(CloseRoad.SERVER_END)
        b.lock()
        b.r.server.noConnection = true
        release.complete(Unit)
        waitFor("the save to end after the close") { run.await() }
        b.r.server.hold = null
        b.r.server.noConnection = false
        return noted
    }

    @Test
    fun withTheEditorsOwnSaveUnderWay_theServersEndNotesNothing_andTheNextContentSaysNoEnd() = scene {
        val b = EditorDraftBed(durable = false)
        val login = b.serveLogin()
        val form = b.openEditor(login)
        val noted = serverEndWhileTheSaveIsHeld(b) { EditorSaveSeam.saveLogin(b.c, login, b.typed(form, TYPED_USERNAME), b.r.personal) }
        assertFalse(noted, "a save of the draft runs: the server's end notes nothing")
        b.unlockAgain()
        assertEquals(emptyList(), b.c.state.editorEnds.map { it.road to it.name }, "nothing held for the next content")
        val said = b.c.state.notice.orEmpty()
        assertFalse(said.contains("This device was signed out"), said)
        assertTrue(b.c.state.lockCut.none { it.kind == LockCutKind.EDIT || it.kind == LockCutKind.ADDING }, "nor as a lock's: ${b.c.state.lockCut.map { it.kind }}")
    }

    @Test
    fun withNoSaveRunning_theServersEndNotesTheEditor_andTheNextContentSaysItByName() = scene {
        val b = EditorDraftBed(durable = false)
        val login = b.serveLogin()
        b.openEditor(login)
        assertTrue(b.c.editorAtClose(CloseRoad.SERVER_END), "the editor's work is noted")
        b.lock()
        b.unlockAgain()
        assertEquals(listOf(CloseRoad.SERVER_END to NAME), b.c.state.editorEnds.map { it.road to it.name })
        assertEquals(SignedOutWords.EDIT.replace("{0}", NAME), b.c.state.notice)
        assertTrue(b.c.state.lockCut.isEmpty(), "never as a lock's cut")
    }
}
