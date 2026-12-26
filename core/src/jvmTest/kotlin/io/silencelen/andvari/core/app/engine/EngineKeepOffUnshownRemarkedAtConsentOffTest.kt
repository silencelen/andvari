package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.content.ContentCopy
import io.silencelen.andvari.core.app.content.ContentNoticeKind
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.content.UnsavedAtLock
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.engine.RestoredStopRig.signUp
import io.silencelen.andvari.core.app.engine.RestoredStopRig.stoppedByMark
import io.silencelen.andvari.core.app.engine.RestoredStopRig.unlock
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
 * On a computer, a line of loss said while the platform's consent to keep data at rest reads on lies at rest, and the
 * lock's note on disk counts nothing for it. When the consent then goes off over the open vault, the platform moves the
 * record of unshown lines to memory, where a quit loses it, and the quit does not count such lines. The moment the
 * engine hears of the consent going off, the note must count the lines still carried (its mark of unshown lines above
 * 0), with no new line said, so that the next start says the plain line that earlier messages could not be shown.
 */
class EngineKeepOffUnshownRemarkedAtConsentOffTest {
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

    /** The consent goes off and the engine is told, as the platform does it; the vault stays open, in memory. */
    private fun RestoredStopRig.Env.consentOff() {
        consent.on = false
        desktop().atRestConsentChanged()
        assertEquals(AppPhase.UNLOCKED, app.snapshot.phase, "bed: the vault stays open")
        assertFalse(assertNotNull(app.vault).keptAtRest, "bed: the vault goes on in memory")
    }

    @Test fun aLineCarriedThroughTheStoppedCopysEndIsCountedWhenTheConsentGoesOff() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto, desktop = true)
        e.stoppedByMark()
        e.sayALossLine()
        assertTrue(LOSS_LINE in e.carried(), "bed: the line is said and carried; carried: ${e.carried()}")

        val ask = assertNotNull(e.desktop().keepOffCheck(), "bed: a stopped copy is asked about first")
        assertEquals(PlainResult.DONE, e.desktop().keepOffConfirmed(ask))
        assertTrue(LOSS_LINE in e.carried(), "bed: the new content carries the line; carried: ${e.carried()}")
        assertEquals(0, e.markOnDisk(), "bed: written while the consent still read on, the note counts nothing")

        e.consentOff()
        assertTrue(LOSS_LINE in e.carried(), "bed: the line is still carried; carried: ${e.carried()}")
        assertTrue(
            e.markOnDisk() > 0,
            "the consent went off, so the carried line now lies in the platform's memory and the lock note on disk " +
                "counts it, with no new line said; mark on disk: ${e.markOnDisk()}",
        )
    }

    @Test fun aLineSaidWhileTheConsentWasOnOverAVaultInMemoryIsCountedWhenItGoesOff() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto, desktop = true)
        e.signUp()
        e.app.lock()
        e.consent.on = false
        e.desktop().atRestConsentChanged()
        e.unlock()
        assertFalse(assertNotNull(e.app.vault).keptAtRest, "bed: opened with the consent off, the vault is composed in memory")

        e.consent.on = true
        e.desktop().atRestConsentChanged()
        assertFalse(assertNotNull(e.app.vault).keptAtRest, "bed: a consent turned on changes nothing until the next opening")
        e.sayALossLine()
        assertTrue(LOSS_LINE in e.carried(), "bed: the line is said and carried; carried: ${e.carried()}")
        assertEquals(0, e.markOnDisk(), "bed: written while the consent read on, the note counts nothing")

        e.consentOff()
        assertTrue(LOSS_LINE in e.carried(), "bed: the line is still carried; carried: ${e.carried()}")
        assertTrue(
            e.markOnDisk() > 0,
            "the consent went off, so the carried line now lies in the platform's memory and the lock note on disk " +
                "counts it, with no new line said; mark on disk: ${e.markOnDisk()}",
        )
    }

    /**
     * The other way: a line carried while the consent read off is counted on the note; the consent goes on and the
     * platform moves the record to rest. The note must then count nothing, so that a new start after a kill reads the
     * record and says the line itself, never setting a readable record aside for a stale mark.
     */
    @Test fun aLineCarriedWhileTheConsentWasOffIsReadAgainAfterItGoesOn() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto, desktop = true)
        e.signUp()
        e.app.lock()
        e.consent.on = false
        e.desktop().atRestConsentChanged()
        e.unlock()
        assertFalse(assertNotNull(e.app.vault).keptAtRest, "bed: opened with the consent off, the vault is composed in memory")
        e.sayALossLine()
        assertTrue(LOSS_LINE in e.carried(), "bed: the line is said and carried; carried: ${e.carried()}")
        assertTrue(e.markOnDisk() > 0, "bed: written while the consent read off, the note counts the line; mark: ${e.markOnDisk()}")

        e.consent.on = true
        e.desktop().atRestConsentChanged()
        assertTrue(LOSS_LINE in e.carried(), "bed: the line is still carried; carried: ${e.carried()}")
        assertEquals(0, e.markOnDisk(), "the consent went on, so the record lies at rest and the lock note on disk counts nothing")

        // A new start over the same stores, with no lock first (a kill): the record is read and the line said itself.
        val again = RestoredStopRig.env(crypto, from = e, desktop = true)
        again.unlock()
        assertTrue(LOSS_LINE in again.carried(), "the next start says the line itself; carried: ${again.carried()}")
        assertFalse(ContentCopy.unshownLinesUnreadable() in again.carried(), "and not the plain line; carried: ${again.carried()}")
    }
}
