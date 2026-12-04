package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.OwnLinkKind
import kotlin.test.Test
import kotlin.test.assertEquals

/** An own link names how many vaults it shares in the page's words, with the one-vault form for one. */
class LinkKindLineTest {
    @Test
    fun oneVaultIsSaidInTheOneFormAndMoreInTheCountedForm() {
        val other = OwnLinkKind.entries.first { it != OwnLinkKind.CONNECT }
        assertEquals("Connect link, sharing 1 vault", linkKindLine(OwnLinkKind.CONNECT, 1).shown())
        assertEquals("Invitation, sharing 1 vault", linkKindLine(other, 1).shown())
        assertEquals("Connect link, sharing 3 vaults", linkKindLine(OwnLinkKind.CONNECT, 3).shown())
        assertEquals("Invitation, sharing 2 vaults", linkKindLine(other, 2).shown())
    }
}
