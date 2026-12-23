package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.content.ContentNoticeKind
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.content.UnsavedAtLock
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.stoppedByMark
import io.silencelen.andvari.core.client.items.ItemCacheNames
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * On a computer, "Keep me signed in" turned off over an open vault whose copy at rest is stopped at a jump of the
 * server's counter. The answer to the question composes the vault again in memory while the platform's consent still
 * reads on; the platform then turns its consent off and tells the engine, which composes nothing again (the vault is
 * not kept at rest any more). A line of loss said after that lies in the platform's memory, where a quit loses it, and
 * the quit does not count such lines: the lock's note on disk must count it (its mark of unshown lines above 0), so that
 * the next start says the plain line that earlier messages could not be shown.
 */
class EngineKeepOffUnshownMarkAfterConsentOffTest {
    private companion object {
        /** A line of loss the person has not seen yet. */
        const val LOSS_LINE = "A change to Doc wasn't saved."
    }

    private val crypto = createCryptoProvider()

    private fun RestoredStopRig.Env.desktop() = assertIs<EngineDesktopAppApi>(app)

    /**
     * A line of loss said and not yet seen. The bed only: the content's own saying of such a line is reached by its name
     * through reflection and says it, carried until shown.
     */
    private fun RestoredStopRig.Env.sayALossLine() {
        val controller = controller()
        val say = controller.javaClass.declaredMethods.single { it.name == "say" }.apply { isAccessible = true }
        say.invoke(controller, LOSS_LINE, ContentNoticeKind.RECORDS, emptyList<Any>(), true, emptyList<Any>())
    }

    /** The open content's controller, reached by its name. */
    private fun RestoredStopRig.Env.controller(): Any {
        val content = assertNotNull(app.content, "bed: the vault is open")
        return content.javaClass.getDeclaredField("controller").apply { isAccessible = true }.get(content)
    }

    /** The lines of loss the open content carries until shown, reached by their name. */
    private fun RestoredStopRig.Env.carried(): Collection<*> {
        val controller = controller()
        val field = controller.javaClass.getDeclaredField("carriedLines").apply { isAccessible = true }
        return assertIs<Collection<*>>(field.get(controller), "bed: the carried lines")
    }

    /** The mark of unshown lines in the account's lock note as it lies on disk, read by a holder made anew from it. */
    private fun RestoredStopRig.Env.markOnDisk(): Int {
        val (origin, userId) = account()
        val prefix = ItemCacheNames.keptPrefix(crypto, origin, userId)
        return UnsavedAtLock(records.record(prefix + ContentStores.UNSAVED)).unshownMark()
    }

    @Test fun aLossLineSaidAfterTheConsentWentOffIsCountedOnTheLockNote() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto, desktop = true)
        e.stoppedByMark()
        val ask = assertNotNull(e.desktop().keepOffCheck(), "bed: a stopped copy is asked about first")
        assertEquals(PlainResult.DONE, e.desktop().keepOffConfirmed(ask))
        e.consent.on = false
        e.desktop().atRestConsentChanged()
        assertEquals(AppPhase.UNLOCKED, e.app.snapshot.phase, "bed: the vault stays open")
        assertFalse(assertNotNull(e.app.vault).keptAtRest, "bed: the vault goes on in memory")

        e.sayALossLine()
        assertTrue(LOSS_LINE in e.carried(), "bed: the line is said and carried; carried: ${e.carried()}")
        assertTrue(
            e.markOnDisk() > 0,
            "the line now lies in the platform's memory, so the lock note on disk counts it; mark on disk: ${e.markOnDisk()}",
        )
    }
}
