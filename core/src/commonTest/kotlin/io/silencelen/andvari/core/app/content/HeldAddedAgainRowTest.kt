package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.AttachmentRules
import io.silencelen.andvari.core.client.items.ItemRig
import io.silencelen.andvari.core.client.items.TrustBed
import io.silencelen.andvari.core.client.items.TrustBed.Companion.DAY
import io.silencelen.andvari.core.client.items.ok
import io.silencelen.andvari.core.client.log.Adoption
import io.silencelen.andvari.core.client.log.AppendOutcome
import io.silencelen.andvari.core.client.log.LogAction
import io.silencelen.andvari.core.crypto.KdfParams
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The row of a kept copy says that its person was added to the vault again and has not answered
 * ([HeldVaultRow.addedAgain]), so that a screen can tell a copy that waits for an answer by a day from one that is only
 * kept: from the adding until the answer, and never before or after.
 *
 * Real: the content layer over the item engine and the trust engine on a stand-in log server ([TrustBed]), with the clock
 * the test drives. Stand-in: the item server and the session host.
 */
class HeldAddedAgainRowTest {
    private class Host(val r: ItemRig) : ContentHost {
        override fun wallMs(): Long = r.now
        override fun attachmentLimits() = AttachmentRules.limits(null, null)
        override fun origin(): String = "https://vault.example.com"
        override fun userId(): String = r.userId
        override fun accountId(): String = "0123456789abcdef0123456789abcdef"
        override fun backupKdfParams(): KdfParams? = null
    }

    @Test
    fun aKeptCopysRowSaysThatItWaitsForAnAnswerFromTheAddingUntilTheAnswer() = runBlocking<Unit> {
        val bed = TrustBed()
        val r = bed.rig
        val c = EngineVaultContent(r.engine, r.crypto, Host(r))
        val s = bed.share { listOf(bed.row(it, r.id(), "wifi", 7)) }
        bed.removeMe(s)
        r.engine.sync().ok()
        c.refresh()
        assertFalse(c.state.held.single().addedAgain, "removed from the vault: only kept")

        r.now += 15 * DAY
        check(bed.owner.append(s.vaultId, LogAction.Add(r.userId, "writer")) is AppendOutcome.Appended)
        bed.logs.refresh(s.vaultId, null, null, force = true)
        r.server.queue.add(r.response(r.server.rev + 1, vaults = listOf(bed.vaultRow(s)), grants = listOf(bed.grantRow(s))))
        c.refresh()
        assertTrue(c.state.held.single().addedAgain, "added again, and not answered")

        bed.logs.answerIncoming(bed.logs.adoption(s.vaultId) as Adoption.AskAccept, accept = false)
        r.server.queue.add(r.response(r.server.rev + 1, removed = listOf(s.vaultId)))
        c.refresh()
        assertFalse(c.state.held.single().addedAgain, "declined: only kept again")
    }
}
