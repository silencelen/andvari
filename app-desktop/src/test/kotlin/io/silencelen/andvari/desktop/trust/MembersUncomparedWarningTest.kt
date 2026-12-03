package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.ContactRow
import io.silencelen.andvari.core.app.DesktopAppApi
import io.silencelen.andvari.core.app.SharedVaultRow
import io.silencelen.andvari.core.app.SharedVaultsApi
import io.silencelen.andvari.core.app.UncomparedShareWarning
import io.silencelen.andvari.core.app.VaultActionResult
import io.silencelen.andvari.core.app.fake.FakeDesktopAppApi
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
import kotlin.test.assertTrue

/**
 * Add on a vault's members page, for a contact whose codes were never compared: the engine's warning is drawn on that
 * page with its own Cancel and Share now, from the model's own answer to the press, and only for the vault and the
 * person it was asked for. Drawn with the Sharing page's vaults card and pressed through the taps the buttons call.
 */
class MembersUncomparedWarningTest {

    /** The stand-in, with each confirmation counted and, where [frozen], no new picture sent after the bed is set. */
    private class Watched(val inner: FakeDesktopAppApi) : DesktopAppApi by inner {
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
        val api = Watched(FakeScenes.desktopAt(FakeScene.VAULTS))
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L })
        m.onSnapshot(api.snapshot)
        return Bed(api, m)
    }

    private fun Bed.vault(name: String): SharedVaultRow = assertNotNull(api.snapshot.account).vaults.first { it.name == name }

    /** The members page of [name], with the contacts listed so each one's Add is on it. */
    private fun Bed.membersOf(name: String) {
        m.run({ vaults.openMembers(vault(name)) })
        m.run({ contacts.openContacts() })
        assertEquals(vault(name).vaultId, assertNotNull(api.snapshot.account?.members).vault.vaultId, "bed: the members page is open")
    }

    private fun Bed.contact(label: String): ContactRow = assertNotNull(api.snapshot.account?.contacts).contacts.first { it.label == label }

    /** Times the stand-in holds [label] as a member of [vault]. */
    private fun Bed.memberCount(vault: String, label: String): Int {
        val me = assertNotNull(api.inner.script.publicInstance.accounts[FakeScenes.EMAIL])
        val who = me.contacts.first { it.label == label }
        return me.vaults.first { it.name == vault }.members.count { it.userId == who.userId }
    }

    /** What the members page drew of the warning: the warning, its Share now and its Cancel, as the buttons call them. */
    private class Drawn(val held: TrustModel.MembersWarning, val shareNow: () -> Unit, val cancel: () -> Unit)

    /** The Sharing page's vaults card drawn once from [s] (the picture on show); the warnings it drew. */
    private fun Bed.draw(s: AppSnapshot = api.shown): List<Drawn> {
        val drawn = ArrayList<Drawn>()
        val taps = MembersWarningTaps { held, shareNow, cancel -> drawn += Drawn(held, shareNow, cancel) }
        val account = assertNotNull(s.account)
        val scene = androidx.compose.ui.ImageComposeScene(700, 8000, androidx.compose.ui.unit.Density(1f)) {
            androidx.compose.runtime.CompositionLocalProvider(LocalMembersWarningTaps provides taps) {
                androidx.compose.material3.MaterialTheme { SharedVaultsSection(m, s, account) }
            }
        }
        try {
            scene.render()
        } finally {
            scene.close()
        }
        return drawn
    }

    /** Add on [label] as the page presses it. */
    private fun Bed.add(label: String) {
        val screen = assertNotNull(api.snapshot.account?.members)
        m.addMember(screen, contact(label), MemberRole.READER)
    }

    @Test
    fun addOnAnUncomparedContactDrawsTheWarningOnTheMembersPage() {
        val b = at()
        b.membersOf("Family")
        b.add("Cy")
        val drawn = b.draw().single()
        assertEquals(b.vault("Family").vaultId, drawn.held.warning.vaultId)
        assertEquals(b.contact("Cy").userId, drawn.held.warning.userId)
        assertEquals(MemberRole.READER, drawn.held.warning.role)
        assertSame(b.api.snapshot.account?.shareWarning, drawn.held.warning, "the engine's own warning, nothing of the page's making")
        assertEquals(0, b.memberCount("Family", "Cy"), "nothing is shared before Share now")
    }

    @Test
    fun shareNowThereAddsTheMemberOnceAndTheWarningGoes() {
        val b = at()
        b.membersOf("Family")
        b.add("Cy")
        val drawn = b.draw().single()
        drawn.shareNow()
        drawn.shareNow()
        assertEquals(1, b.api.confirms, "one press reaches the engine; the second finds nothing to answer")
        assertEquals(1, b.memberCount("Family", "Cy"), "Cy is a member of Family, once")
        assertEquals(0, b.memberCount("Work", "Cy"), "into no other vault")
        assertNull(b.api.snapshot.account?.shareWarning)
        b.m.onSnapshot(b.api.snapshot)
        assertTrue(b.draw().isEmpty(), "the warning is gone")
    }

    @Test
    fun cancelThereAddsNothingAndTheWarningGoes() {
        val b = at()
        b.membersOf("Family")
        b.add("Cy")
        b.draw().single().cancel()
        assertEquals(0, b.api.confirms)
        assertEquals(0, b.memberCount("Family", "Cy"), "nothing is shared")
        assertNull(b.api.snapshot.account?.shareWarning, "the engine's warning is withdrawn")
        b.m.onSnapshot(b.api.snapshot)
        assertTrue(b.draw().isEmpty(), "the warning is gone")
    }

    @Test
    fun theWarningIsDrawnFromTheAnswerWhenNoNewPictureComes() {
        val b = at()
        b.membersOf("Family")
        val before = b.api.snapshot
        b.api.frozen = MutableStateFlow(before)
        b.add("Cy")
        assertSame(before, b.api.shown, "bed: no new picture was sent after the add")
        assertNull(before.account?.shareWarning, "bed: the picture on show holds no warning")
        b.m.onSnapshot(before)
        val drawn = b.draw(before).single()
        assertEquals(b.contact("Cy").userId, drawn.held.warning.userId)
        drawn.shareNow()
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
        val work = assertNotNull(b.api.snapshot.account?.members)
        assertNull(b.m.membersWarningOn(work), "Work's page does not answer Family's warning")
        b.m.onSnapshot(b.api.snapshot)
        assertTrue(b.draw().isEmpty(), "nothing is drawn on Work's page")
        assertNull(b.m.membersWarning.value, "leaving Family's page cleared it")
        assertNull(b.api.snapshot.account?.shareWarning, "the warning left behind is withdrawn")
        assertEquals(null, b.m.shareMembersWarning(held), "a press kept from before answers nothing")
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
        assertEquals(null, b.m.shareMembersWarning(held))
        assertEquals(0, b.api.confirms)
    }

    @Test
    fun addOnAComparedContactAddsAtOnceWithNoWarningAndTheLinksCardStillDrawsALinkWarning() {
        val b = at()
        b.membersOf("Family")
        val me = assertNotNull(b.api.inner.script.publicInstance.accounts[FakeScenes.EMAIL])
        me.contacts.first { it.label == "Cy" }.compared = true
        b.api.inner.script.changed()
        b.add("Cy")
        assertEquals(1, b.memberCount("Family", "Cy"), "added at once")
        assertNull(b.api.snapshot.account?.shareWarning)
        assertNull(b.m.membersWarning.value)
        b.m.onSnapshot(b.api.snapshot)
        assertTrue(b.draw().isEmpty(), "no warning")
        assertEquals(0, b.api.confirms)
    }

    @Test
    fun aWarningRaisedByAnotherAskIsNotTheMembersPagesAndStaysTheEnginesAsBefore() {
        val b = at()
        b.membersOf("Family")
        // Raised by an ask that is not this page's Add press: the page neither draws nor answers it.
        val cy = b.contact("Cy")
        b.m.run({ vaults.addMember(assertNotNull(snapshot.account?.members), cy, MemberRole.READER) })
        val raised = assertNotNull(b.api.snapshot.account?.shareWarning)
        b.m.onSnapshot(b.api.snapshot)
        assertNull(b.m.membersWarning.value)
        assertTrue(b.draw().isEmpty(), "the members page draws no warning it did not ask for")
        assertSame(raised, b.api.snapshot.account?.shareWarning, "the engine's warning is left as it was")
        assertEquals(0, b.memberCount("Family", "Cy"))
    }
}
