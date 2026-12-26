package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.AttachmentRules
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.client.items.DurableCache
import io.silencelen.andvari.core.client.items.ItemRig
import io.silencelen.andvari.core.crypto.KdfParams
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A sync nobody asked for whose changes the server refused leaves two things on the page: the line that some of this
 * device's changes were refused ([ContentState.error]) and, for each vault, the notice that names it
 * ([ContentState.vaultNotices]). A screen reader says only the notices, so the line must always bring a new one.
 *
 * Real: the content layer over the item engine. Stand-in: the item server ([ItemRig]).
 */
class RefusedChangeNoticeStandsTest {
    private class Host(val r: ItemRig) : ContentHost {
        override fun wallMs(): Long = r.now
        override fun attachmentLimits() = AttachmentRules.limits(null, null)
        override fun origin(): String = "https://vault.example.com"
        override fun userId(): String = r.userId
        override fun accountId(): String = "0123456789abcdef0123456789abcdef"
        override fun backupKdfParams(): KdfParams? = null
        override fun offlineCacheAllowed(): Boolean = true
    }

    private class Bed {
        val r = ItemRig(DurableCache())
        val c: EngineVaultContent

        init {
            r.openShared()
            r.server.echo = true
            c = EngineVaultContent(r.engine, r.crypto, Host(r))
        }

        /** Saves each login while the server can't be reached; a sync nobody asked for then has them refused. */
        fun refused(vararg logins: Pair<String, String>) = runBlocking<Unit> {
            r.server.offline = true
            for ((name, vaultId) in logins) c.saveLogin(null, LoginInput(name, "me", "pw", listOf("https://example.com"), "", "", false), vaultId)
            r.server.offline = false
            r.server.denyVaults += logins.map { it.second }
            c.syncQuietly()
        }

        /**
         * The page's failure line ([ContentState.error]), read through a function on purpose: after an assertNull on the
         * property itself, the compiler takes the property for null, and a later assertNotNull on it throws even when a line
         * is there.
         */
        fun line(): String? = c.state.error

        fun notices(): Set<String> = c.state.vaultNotices.map { it.id }.toSet()
    }

    /** Attack: the line comes up alone, so a person who does not see it never learns that their change was refused. */
    @Test
    fun theLineOfRefusedChangesNeverComesUpWithoutANewNotice() {
        for (names in listOf(listOf("Door"), listOf("Door", "Gate"))) {
            val b = Bed()
            assertNull(b.line(), "the bed: nothing refused yet")
            assertEquals(emptySet(), b.notices(), "the bed: no notice")
            b.refused(*names.map { it to b.r.shared }.toTypedArray())
            assertNotNull(b.line(), "$names: the line")
            assertEquals(1, b.notices().size, "$names: with the notice that names the vault")
        }
    }

    /** Attack: a second refusal finds the line up already, or closed, and brings no notice of its own. */
    @Test
    fun aSecondRefusalBringsANoticeOfItsOwn() {
        for (closed in listOf(false, true)) {
            val b = Bed()
            b.refused("Door" to b.r.shared)
            val first = b.notices()
            assertEquals(1, first.size, "the bed: refused once")
            if (closed) {
                b.c.dismissError()
                b.c.dismissVaultNotice(first.single())
                assertNull(b.line(), "the bed: both closed")
                assertEquals(emptySet(), b.notices(), "the bed: both closed")
            }
            b.refused("Gate" to b.r.shared)
            assertNotNull(b.line(), "closed $closed: the line")
            assertTrue(b.notices().any { it !in first }, "closed $closed: with a new notice")
        }
    }

    /** Attack: changes in two vaults are refused in one sync, and only one of the vaults is named. */
    @Test
    fun changesRefusedInTwoVaultsBringANoticeForEach() {
        val b = Bed()
        b.refused("Door" to b.r.shared, "Bank" to b.r.personal)
        assertNotNull(b.line(), "the line")
        assertEquals(2, b.notices().size, "a notice for each vault")
    }
}
