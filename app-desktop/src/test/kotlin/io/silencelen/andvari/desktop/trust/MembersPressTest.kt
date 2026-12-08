package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.MemberRow
import io.silencelen.andvari.core.app.MembersScreen
import io.silencelen.andvari.core.app.PersonName
import io.silencelen.andvari.core.app.RoleInVault
import io.silencelen.andvari.core.app.fake.FakeDesktopAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.trust.MemberRole
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The Members page of a shared vault, drawn as the window draws it and pressed through the drawn buttons, over the
 * stand-in: adding a contact (as a reader), the reader and writer switch, the remove question with its way out, and a
 * member who may not manage seeing no control.
 */
class MembersPressTest {
    private fun at(): Pair<FakeDesktopAppApi, TrustModel> {
        val api = FakeScenes.desktopAt(FakeScene.VAULTS)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L })
        m.onSnapshot(api.snapshot)
        return api to m
    }

    private fun open(api: FakeDesktopAppApi, m: TrustModel, vault: String): MembersScreen {
        val row = assertNotNull(api.snapshot.account).vaults.first { it.name == vault }
        m.run({ vaults.openMembers(row) })
        m.onSnapshot(api.snapshot)
        return assertNotNull(api.snapshot.account?.members, "the members of $vault are open")
    }

    private fun members(api: FakeDesktopAppApi): List<MemberRow> = assertNotNull(api.snapshot.account?.members).members

    private fun named(api: FakeDesktopAppApi, label: String): MemberRow =
        members(api).first { (it.who as? PersonName.Contact)?.label == label }

    /** The page as drawn from the current snapshot, kept to press its buttons. */
    private fun page(api: FakeDesktopAppApi, m: TrustModel): RestoreTestKit.Drawn {
        m.onSnapshot(api.snapshot)
        val s = api.snapshot
        val account = assertNotNull(s.account)
        return RestoreTestKit.Drawn { SharedVaultsSection(m, s, account) }
    }

    private fun label(ph: Placeholder, vararg values: String): String = UiText.ph(ph, *values).shown()

    private fun pressed(d: RestoreTestKit.Drawn, text: String) = assertTrue(d.press(text), "a button reads: $text")

    @Test
    fun aContactIsAddedAsAReaderAndIsNoLongerOffered() {
        val (api, m) = at()
        open(api, m, "Family")
        val bo = named(api, "Bo")
        // Bo is in the vault now; remove them so that the page offers them again.
        m.run({ vaults.removeMember(bo) })
        open(api, m, "Family")
        m.run({ contacts.openContacts() })
        val add = label(Placeholder.VAULT_ADD_THIS_PERSON, "Bo")
        val before = page(api, m)
        try {
            assertTrue(before.lines().any { it == add }, "the page offers to add Bo: ${before.lines()}")
            pressed(before, add)
        } finally {
            before.close()
        }
        val row = named(api, "Bo")
        assertEquals(RoleInVault.READER, row.role, "a person added from this page joins as a reader")
        val after = page(api, m)
        try {
            val lines = after.lines()
            assertTrue(lines.any { it.startsWith("Bo") && it.endsWith("reader") }, "Bo is listed as a reader: $lines")
            assertTrue(lines.none { it == add }, "Bo is no longer offered: $lines")
        } finally {
            after.close()
        }
    }

    @Test
    fun theSwitchFlipsReaderAndWriterBothWaysAndTheOwnerHasNone() {
        val (api, m) = at()
        open(api, m, "Family")
        val switch = label(Placeholder.LINK_ROLE_SWITCH)
        val dan = members(api).first { it.who is PersonName.Unverified }
        assertEquals(RoleInVault.WRITER, named(api, "Bo").role)
        val first = page(api, m)
        try {
            // The owner's own row has no control: one switch for Bo and one for the other member.
            assertEquals(2, first.lines().count { it == switch }, "two switches are drawn: ${first.lines()}")
            pressed(first, switch)
        } finally {
            first.close()
        }
        assertEquals(RoleInVault.READER, named(api, "Bo").role, "the first switch turned a writer into a reader")
        val second = page(api, m)
        try {
            pressed(second, switch)
        } finally {
            second.close()
        }
        assertEquals(RoleInVault.WRITER, named(api, "Bo").role, "pressed again it turned the reader back into a writer")
        assertEquals(RoleInVault.READER, members(api).first { it.userId == dan.userId }.role, "the other member was left alone")
        val you = members(api).first { it.who is PersonName.You }
        assertEquals(RoleInVault.OWNER, you.role)
        val answer = runBlocking { api.vaults.changeRole(you, MemberRole.READER) }
        assertEquals(io.silencelen.andvari.core.app.VaultActionResult.NOT_ALLOWED, answer, "the owner's role is not switched")
        assertEquals(RoleInVault.OWNER, members(api).first { it.who is PersonName.You }.role)
    }

    @Test
    fun theRemoveQuestionNamesThePersonOverTheWarningWithCancelFirst() {
        val (api, m) = at()
        open(api, m, "Family")
        val bo = named(api, "Bo")
        val question = "Remove {0} from this vault?".replace("{0}", personLine(bo.who).shown())
        val d = page(api, m)
        try {
            pressed(d, label(Placeholder.VAULT_REMOVE_MEMBER))
            val asked = d.topLayerLines()
            assertTrue(question in asked, "the question names the person: $asked")
            assertTrue(CopyKey.REMOVE_MEMBER_WARNING.english in asked, "the warning is the line under it: $asked")
            val cancel = asked.indexOf(UiText.of(CopyKey.CANCEL).shown())
            val move = asked.indexOf(CopyKey.MOVE_EVERYTHING.english)
            assertTrue(cancel >= 0 && move >= 0 && cancel < move, "Cancel comes first: $asked")
            assertTrue(asked.indexOf(question) < asked.indexOf(CopyKey.REMOVE_MEMBER_WARNING.english), "the question is the title: $asked")
        } finally {
            d.close()
        }
        assertEquals(question, UiText.ph(Placeholder.entries.single { it.name == "VAULT_REMOVE_MEMBER_ASK" }, personLine(bo.who).shown()).shown())
    }

    @Test
    fun theRemoveQuestionRemovesOnConfirmAndLeavesTheListOnCancel() {
        val (api, m) = at()
        open(api, m, "Family")
        val remove = label(Placeholder.VAULT_REMOVE_MEMBER)
        val cancel = UiText.of(CopyKey.CANCEL).shown()
        val count = members(api).size
        val askedThenCancelled = page(api, m)
        try {
            pressed(askedThenCancelled, remove)
            val lines = askedThenCancelled.lines()
            assertTrue(lines.any { CopyKey.REMOVE_MEMBER_WARNING.english in it }, "the warning is drawn: $lines")
            assertEquals(count, members(api).size, "asking removes nobody")
            pressed(askedThenCancelled, cancel)
            assertTrue(askedThenCancelled.lines().none { CopyKey.REMOVE_MEMBER_WARNING.english in it }, "Cancel closes the question")
        } finally {
            askedThenCancelled.close()
        }
        assertEquals(count, members(api).size, "Cancel removes nobody")
        assertEquals(RoleInVault.WRITER, named(api, "Bo").role)

        val confirmed = page(api, m)
        try {
            pressed(confirmed, remove)
            assertTrue(confirmed.lines().any { CopyKey.REMOVE_MEMBER_WARNING.english in it }, "the warning is drawn again")
            assertTrue(confirmed.pressLast(remove), "the question's own button removes")
        } finally {
            confirmed.close()
        }
        val left = members(api)
        assertEquals(count - 1, left.size, "one member went")
        assertTrue(left.none { (it.who as? PersonName.Contact)?.label == "Bo" }, "the first member listed, Bo, is gone")
    }

    @Test
    fun aMemberWhoIsNotTheOwnerSeesTheListAndNoControl() {
        val (api, m) = at()
        val screen = open(api, m, "Work")
        assertEquals(false, screen.canManage, "a writer may not manage the members")
        val d = page(api, m)
        try {
            val lines = d.lines()
            assertTrue(lines.any { it.startsWith("Bo") && it.endsWith("owner") }, "the owner is listed: $lines")
            for (control in listOf(
                label(Placeholder.LINK_ROLE_SWITCH), label(Placeholder.VAULT_REMOVE_MEMBER),
                label(Placeholder.VAULT_OFFER_OWNERSHIP), label(Placeholder.VAULT_ADD_MEMBER),
            )) {
                assertTrue(lines.none { it == control }, "no button reads: $control in $lines")
            }
            assertTrue(lines.any { it == label(Placeholder.CLOSE) }, "the page can still be closed: $lines")
        } finally {
            d.close()
        }
        // The same page for the vault this account owns draws them, so the lines above are not just missing text.
        val own = open(api, m, "Family")
        assertTrue(own.canManage)
        val d2 = page(api, m)
        try {
            assertTrue(d2.lines().any { it == label(Placeholder.LINK_ROLE_SWITCH) }, "the owner's page has the switch")
        } finally {
            d2.close()
        }
    }
}
