package io.silencelen.andvari.app.trust

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.ContactRow
import io.silencelen.andvari.core.app.MembersScreen
import io.silencelen.andvari.core.app.SharedVaultRow
import io.silencelen.andvari.core.app.SharedVaultsApi
import io.silencelen.andvari.core.app.UncomparedShareWarning
import io.silencelen.andvari.core.app.VaultActionResult
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.trust.MemberRole
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame

/**
 * Add on a vault's members page on the phone, for a contact whose codes were never compared: the page's warning, with
 * its own Cancel and Share now, comes from the model's own answer to the press, and only for the vault and the person
 * it was asked for. What the page draws is [TrustModel.membersWarningOn] for the members screen on show; its two
 * buttons call [TrustModel.shareMembersWarning] and [TrustModel.cancelMembersWarning] with what it drew.
 */
class MembersUncomparedWarningTest {

    /** The stand-in, with each confirmation counted and, where [frozen], no new picture sent after the bed is set. */
    private class Watched(val inner: FakeAppApi) : AppApi by inner {
        var confirms = 0
        var frozen: MutableStateFlow<AppSnapshot>? = null
        override val snapshots: StateFlow<AppSnapshot> get() = frozen ?: inner.snapshots
        override val vaults: SharedVaultsApi = object : SharedVaultsApi by inner.vaults {
            override suspend fun confirmUncomparedShare(warning: UncomparedShareWarning): VaultActionResult {
                confirms += 1
                return inner.vaults.confirmUncomparedShare(warning)
            }
        }

        /** The picture on show: the frozen one, or the stand-in's newest. */
        val shown: AppSnapshot get() = (frozen ?: inner.snapshots).value
    }

    private class Bed(val api: Watched, val m: TrustModel)

    private fun at(): Bed {
        val api = Watched(FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.VAULTS))
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L }, { false }, {})
        m.onSnapshot(api.snapshot)
        return Bed(api, m)
    }

    private fun Bed.vault(name: String): SharedVaultRow = assertNotNull(api.snapshot.account).vaults.first { it.name == name }

    private fun Bed.membersOf(name: String) {
        val row = vault(name)
        m.run({ vaults.openMembers(row) })
        m.run({ contacts.openContacts() })
        assertEquals(row.vaultId, assertNotNull(api.snapshot.account?.members).vault.vaultId, "bed: the members page is open")
    }

    private fun Bed.contact(label: String): ContactRow = assertNotNull(api.snapshot.account?.contacts).contacts.first { it.label == label }

    private fun Bed.memberCount(vault: String, label: String): Int {
        val me = assertNotNull(api.inner.script.publicInstance.accounts[FakeScenes.EMAIL])
        val who = me.contacts.first { it.label == label }
        return me.vaults.first { it.name == vault }.members.count { it.userId == who.userId }
    }

    /** The members screen of the picture on show. */
    private fun Bed.page(s: AppSnapshot = api.shown): MembersScreen = assertNotNull(s.account?.members)

    /** Add on [label] as the page presses it. */
    private fun Bed.add(label: String) {
        m.addMember(page(api.snapshot), contact(label), MemberRole.READER)
    }

    @Test
    fun addOnAnUncomparedContactShowsTheWarningOnTheMembersPage() {
        val b = at()
        b.membersOf("Family")
        b.add("Cy")
        b.m.onSnapshot(b.api.snapshot)
        val held = assertNotNull(b.m.membersWarningOn(b.page()), "the members page shows the warning")
        assertEquals(b.vault("Family").vaultId, held.warning.vaultId)
        assertEquals(b.contact("Cy").userId, held.warning.userId)
        assertEquals(MemberRole.READER, held.warning.role)
        assertSame(b.api.snapshot.account?.shareWarning, held.warning)
        assertEquals(0, b.memberCount("Family", "Cy"), "nothing is shared before Share now")
    }

    @Test
    fun shareNowThereAddsTheMemberOnceAndTheWarningGoes() {
        val b = at()
        b.membersOf("Family")
        b.add("Cy")
        val held = assertNotNull(b.m.membersWarningOn(b.page()))
        b.m.shareMembersWarning(held)
        b.m.shareMembersWarning(held)
        assertEquals(1, b.api.confirms, "one press reaches the engine; the second finds nothing to answer")
        assertEquals(1, b.memberCount("Family", "Cy"))
        assertEquals(0, b.memberCount("Work", "Cy"))
        b.m.onSnapshot(b.api.snapshot)
        assertNull(b.m.membersWarningOn(b.page()), "the warning is gone")
    }

    @Test
    fun cancelThereAddsNothingAndTheWarningGoes() {
        val b = at()
        b.membersOf("Family")
        b.add("Cy")
        b.m.cancelMembersWarning(assertNotNull(b.m.membersWarningOn(b.page())))
        assertEquals(0, b.api.confirms)
        assertEquals(0, b.memberCount("Family", "Cy"))
        assertNull(b.api.snapshot.account?.shareWarning, "the engine's warning is withdrawn")
        b.m.onSnapshot(b.api.snapshot)
        assertNull(b.m.membersWarningOn(b.page()), "the warning is gone")
    }

    @Test
    fun theWarningIsShownFromTheAnswerWhenNoNewPictureComes() {
        val b = at()
        b.membersOf("Family")
        val before = b.api.snapshot
        b.api.frozen = MutableStateFlow(before)
        b.add("Cy")
        assertSame(before, b.api.shown, "bed: no new picture was sent after the add")
        assertNull(before.account?.shareWarning, "bed: the picture on show holds no warning")
        b.m.onSnapshot(before)
        val held = assertNotNull(b.m.membersWarningOn(b.page(before)))
        b.m.shareMembersWarning(held)
        assertEquals(1, b.memberCount("Family", "Cy"))
    }

    @Test
    fun aWarningForOneVaultIsNotAnsweredOnAnotherVaultsPageAndLeavingClearsIt() {
        val b = at()
        b.membersOf("Family")
        b.add("Cy")
        val held = assertNotNull(b.m.membersWarning.value)
        val workRow = b.vault("Work")
        b.m.run({ vaults.openMembers(workRow) })
        assertNull(b.m.membersWarningOn(b.page()), "Work's page does not answer Family's warning")
        b.m.onSnapshot(b.api.snapshot)
        assertNull(b.m.membersWarning.value, "leaving Family's page cleared it")
        assertNull(b.api.snapshot.account?.shareWarning, "the warning left behind is withdrawn")
        assertNull(b.m.shareMembersWarning(held), "a press kept from before answers nothing")
        assertEquals(0, b.api.confirms)
        assertEquals(0, b.memberCount("Family", "Cy"))

        b.membersOf("Family")
        b.add("Cy")
        b.m.act { vaults.closeMembers() }
        b.m.onSnapshot(b.api.snapshot)
        assertNull(b.m.membersWarning.value, "closing the page cleared it")
        assertNull(b.api.snapshot.account?.shareWarning)
        assertEquals(0, b.memberCount("Family", "Cy"))
    }

    @Test
    fun aWarningWhoseContactWasComparedMeanwhileIsNotAnswered() {
        val b = at()
        b.membersOf("Family")
        b.add("Cy")
        val held = assertNotNull(b.m.membersWarning.value)
        val me = assertNotNull(b.api.inner.script.publicInstance.accounts[FakeScenes.EMAIL])
        me.contacts.first { it.label == "Cy" }.compared = true
        b.api.inner.script.changed()
        b.m.onSnapshot(b.api.snapshot)
        assertNull(b.m.membersWarning.value)
        assertNull(b.m.shareMembersWarning(held))
        assertEquals(0, b.api.confirms)
    }

    @Test
    fun addOnAComparedContactAddsAtOnceWithNoWarning() {
        val b = at()
        b.membersOf("Family")
        val me = assertNotNull(b.api.inner.script.publicInstance.accounts[FakeScenes.EMAIL])
        me.contacts.first { it.label == "Cy" }.compared = true
        b.api.inner.script.changed()
        b.add("Cy")
        assertEquals(1, b.memberCount("Family", "Cy"), "added at once")
        assertNull(b.api.snapshot.account?.shareWarning)
        assertNull(b.m.membersWarning.value)
        assertEquals(0, b.api.confirms)
    }

    @Test
    fun aWarningRaisedByAnotherAskIsNotTheMembersPagesAndStaysTheEnginesAsBefore() {
        val b = at()
        b.membersOf("Family")
        val cy = b.contact("Cy")
        b.m.run({ vaults.addMember(assertNotNull(snapshot.account?.members), cy, MemberRole.READER) })
        val raised = assertNotNull(b.api.snapshot.account?.shareWarning)
        b.m.onSnapshot(b.api.snapshot)
        assertNull(b.m.membersWarningOn(b.page()), "the members page shows no warning it did not ask for")
        assertSame(raised, b.api.snapshot.account?.shareWarning, "the engine's warning is left as it was")
        assertEquals(0, b.memberCount("Family", "Cy"))
    }
}
