package io.silencelen.andvari.core.app

import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The fake plays the engine's held check of a Settings kit: set aside, held at a lock, and back on the same check. */
class FakeKitHeldCheckTest {
    private fun atTheCheck(): FakeAppApi {
        val app = FakeScenes.at(FakeScene.VAULTS)
        assertEquals(RecoveryChangeResult.DONE, await { app.recovery.makeKit(PW) })
        app.kit.proceedToConfirm(assertNotNull(app.account.kit))
        assertEquals(KitStep.CONFIRM, assertNotNull(app.account.kit).step)
        return app
    }

    @Test
    fun setAsideAtTheCheckHoldsItAndItComesBackOnTheSameCheckSayingSo() {
        val app = atTheCheck()
        val asked = assertNotNull(app.account.kit).groupsToType
        assertFalse(app.account.heldKitWaiting)
        assertEquals(KitAside.CHECK_HELD, app.kit.setKitAside(assertNotNull(app.account.kit)))
        assertNull(app.account.kit)
        assertTrue(app.account.heldKitWaiting)
        assertEquals(KitConfirmResult.DONE, app.kit.resumeHeldKit())
        val back = assertNotNull(app.account.kit)
        assertEquals(KitStep.CONFIRM, back.step)
        assertEquals(asked, back.groupsToType)
        assertEquals(CopyKey.KIT_CHECK_RESUMED, back.resumedLine)
        assertNull(app.kit.kitDocument(back))
        assertFalse(app.account.heldKitWaiting)
    }

    @Test
    fun aLockAtTheCheckHoldsItForAfterTheUnlock() {
        val app = atTheCheck()
        val asked = assertNotNull(app.account.kit).groupsToType
        app.lock()
        assertEquals(VaultUnlockResult.DONE, await { app.unlock(app.snapshot.locked!!, PW) })
        val back = (app.snapshot.entry as? EntryScreen.Kit)?.kit
        assertNotNull(back, "back at the check before the vault")
        assertEquals(KitStep.CONFIRM, back.step)
        assertEquals(asked, back.groupsToType)
        assertEquals(CopyKey.KIT_CHECK_RESUMED, back.resumedLine)
        assertNull(app.kit.kitDocument(back))
    }

    @Test
    fun setAsideAtTheRevealHoldsItAndItComesBackOnTheSameRevealAndANewKitEndsAHeldCheck() {
        val app = FakeScenes.at(FakeScene.VAULTS)
        assertEquals(RecoveryChangeResult.DONE, await { app.recovery.makeKit(PW) })
        val reveal = assertNotNull(app.account.kit)
        val groups = assertNotNull(app.kit.kitDocument(reveal)).groups
        assertEquals(KitAside.REVEAL_HELD, app.kit.setKitAside(reveal))
        assertNull(app.account.kit)
        assertTrue(app.account.heldKitWaiting)
        assertTrue(app.account.heldKitAtReveal)
        assertEquals(KitConfirmResult.DONE, app.kit.resumeHeldKit())
        val back = assertNotNull(app.account.kit)
        assertEquals(KitStep.REVEAL, back.step)
        assertEquals(CopyKey.KIT_REVEAL_RESUMED, back.resumedLine)
        assertEquals(groups, assertNotNull(app.kit.kitDocument(back)).groups)
        assertFalse(app.account.heldKitWaiting)
        assertFalse(app.account.heldKitAtReveal)
        app.kit.proceedToConfirm(back)
        assertEquals(KitAside.CHECK_HELD, app.kit.setKitAside(assertNotNull(app.account.kit)))
        assertTrue(app.account.heldKitWaiting)
        assertFalse(app.account.heldKitAtReveal)
        assertEquals(RecoveryChangeResult.DONE, await { app.recovery.makeKit(PW) })
        assertFalse(app.account.heldKitWaiting)
        assertEquals(KitStep.REVEAL, assertNotNull(app.account.kit).step)
    }

    @Test
    fun aLockAtTheRevealHoldsItForAfterTheUnlockOnTheSameReveal() {
        val app = FakeScenes.at(FakeScene.VAULTS)
        assertEquals(RecoveryChangeResult.DONE, await { app.recovery.makeKit(PW) })
        val groups = assertNotNull(app.kit.kitDocument(assertNotNull(app.account.kit))).groups
        app.lock()
        assertEquals(VaultUnlockResult.DONE, await { app.unlock(app.snapshot.locked!!, PW) })
        val back = (app.snapshot.entry as? EntryScreen.Kit)?.kit
        assertNotNull(back, "back at the reveal before the vault")
        assertEquals(KitStep.REVEAL, back.step)
        assertEquals(CopyKey.KIT_REVEAL_RESUMED, back.resumedLine)
        assertEquals(groups, assertNotNull(app.kit.kitDocument(back)).groups)
    }
}
