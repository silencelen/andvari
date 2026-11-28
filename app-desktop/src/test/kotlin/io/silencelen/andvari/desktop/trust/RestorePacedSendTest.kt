package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.client.restore.RestoreStop
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * A shared vault's making that the server paces (`429 rate_limited` with a wait): an answer given before the server looked
 * at the entry, so the vault's first entry stays held. The restore waits the server's time out and sends the same bytes
 * again, as often as before (ten more times); nothing is signed for a send again. After the last try it says what it said
 * before: the vault was not made, with the server's code.
 */
internal class RestorePacedSendTest : RestoreTestKit() {
    @Test fun aPacedVaultIsSentAgainByteForByteUntilTheLastTryAndThenSaidNotMade() {
        val w = world("paced-same-bytes")
        val f = flow(w, backup(1, familyItems = 2))
        open(f)
        f.choose(personal.vaultId, false)
        f.choose(family.vaultId, true)
        w.server.vaultCreationWait = 0
        runBlocking { f.confirm() }
        w.server.vaultCreationWait = null
        val stop = f.views.value.stop
        assertEquals(
            listOf("sends" to 11, "different bodies" to 1).toString(),
            listOf("sends" to w.server.pacedBodies.size, "different bodies" to w.server.pacedBodies.toSet().size).toString(),
            "stop: $stop",
        )
        assertEquals("rate_limited", assertIs<RestoreStop.VaultNotCreated>(stop).code)
    }
}
