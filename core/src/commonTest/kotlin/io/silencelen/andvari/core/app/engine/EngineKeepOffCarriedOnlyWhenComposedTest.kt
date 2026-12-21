package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.DesktopAppApi
import io.silencelen.andvari.core.app.engine.RestoredStopRig.cacheName
import io.silencelen.andvari.core.app.engine.RestoredStopRig.copyAtRest
import io.silencelen.andvari.core.client.session.KeptPolicies
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The consent to keep a copy goes off over a vault open on its copy at rest, while the kept policy cannot be read: no
 * vault is composed again (the copy stays closed until the policy is read), so nothing of the copy was carried, and the
 * copy is not named as the one carried. The platform then deletes nothing of it as carried.
 */
class EngineKeepOffCarriedOnlyWhenComposedTest {
    private val crypto = createCryptoProvider()

    @Test fun aCopyIsNamedCarriedOnlyWhenAVaultWasComposedOverIt() = runBlocking<Unit> {
        val e = RestoredStopRig.env(crypto, desktop = true)
        e.copyAtRest()
        val name = e.cacheName()
        val api = e.app as DesktopAppApi
        assertEquals(name, api.keepOffCarries(), "bed: before the consent goes, the open vault's copy is the one it carries")
        e.state.set(KeptPolicies.KEY_PREFIX + e.instance.origin, "not a policy")
        assertTrue(e.app.policies.unreadable(e.instance.origin), "bed: the kept policy cannot be read")

        e.consent.on = false
        e.app.atRestConsentChanged()

        assertNull(e.app.vault, "bed: no vault is composed over the copy")
        assertNull(api.keepOffCarries(), "with no vault composed, the copy is not named as carried")
    }
}
