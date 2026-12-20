package io.silencelen.andvari.app.trust

import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Sharing's body as the current app's: one card per section, the vaults first, each vault as the current app's row. */
class SharingBodyTest {
    private fun src(name: String) = File("src/main/kotlin/io/silencelen/andvari/app/trust/$name").readText()

    @Test
    fun eachSectionIsACardOfItsOwnInTheCurrentAppsOrder() {
        val page = src("AccountScreens.kt")
        val sharing = page.substring(page.indexOf("SignedInPage.SHARING ->"), page.indexOf("SignedInPage.SETTINGS ->"))
        val order = listOf(
            "SharedVaultsSection(model, s, account)", "SharingRowsCard(model, s, account)",
        ).map { sharing.indexOf(it) }
        assertTrue(order.all { it >= 0 } && order == order.sorted(), "$order")
        // People, Links and the recently deleted vaults are one card of rows, in that order; the recently deleted row is
        // there only while the vault content is open (nothing at all while the vault is locked); its view stands in the card.
        val vaults = src("VaultScreens.kt")
        val rows = vaults.substring(vaults.indexOf("internal fun SharingRowsCard("))
        val inCard = listOf(
            "SettingsCard {", "DeletedVaultsView(", "UiText.ph(Placeholder.PEOPLE)", "UiText.ph(Placeholder.LINKS)", "if (c != null && state != null) {", "UiText.ph(Placeholder.RECENTLY_DELETED)",
        ).map { rows.indexOf(it) }
        assertTrue(inCard.all { it >= 0 } && inCard == inCard.sorted(), "$inCard")
        // Inside a card a section's top is the card's frame, and its title is the card's title.
        for (f in listOf("VaultScreens.kt", "PeopleScreens.kt", "LinksScreens.kt")) {
            assertTrue(src(f).contains("style = sectionTitleStyle())"), f)
        }
    }

    @Test
    fun aVaultsOwnPageOpensOnAVaultThatIsThereAndFallsBackToTheListOtherwise() {
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.VAULTS)
        val account = assertNotNull(api.snapshot.account)
        val family = account.vaults.first { it.name == "Family" }
        assertEquals(family.vaultId, sharingVaultShown(account, family.vaultId)?.vaultId)
        assertNull(sharingVaultShown(account, null), "no page is open")
        assertNull(sharingVaultShown(account, "a-vault-deleted-on-another-device"), "a vault gone from the list shows the list")
    }

    @Test
    fun theListRowsOpenTheVaultsPageAndItsActionsAreThere() {
        val vaults = src("VaultScreens.kt")
        val list = vaults.substringAfter("internal fun SharedVaultsSection(").substringBefore("\n}\n")
        // A card for every shared vault, "Move everything" above the cards; no page per vault.
        assertTrue(list.contains("for (v in account.vaults) SharedVaultCard(model, s, account, v)"))
        assertTrue(list.contains("MoveEverythingView("))
        assertFalse(vaults.contains("SharedVaultSettings("), "the vault's own page is gone: its settings are in the card")
        // The card: the head with the menu of the vault's actions, what the row says (the unfinished move left to the
        // offer above while it stands), what waits for this person's answer, and the Members row with the members in place.
        val card = vaults.substringAfter("private fun SharedVaultCard(").substringBefore("\n}\n")
        for (part in listOf("VaultSettingsHead(model, s, v)", "VaultStateLines(v, moveOfferedAbove = ", "VaultAnswers(model, s, v)", "VaultMembersRow(model, s, account, v)")) {
            assertTrue(card.contains(part), part)
        }
        val head = vaults.substringAfter("private fun VaultSettingsHead(").substringBefore("\n}\n")
        for (call in listOf("vaults.cancelOffer(v)", "vaults.restoreVault(v)", "vaults.deleteVault(v)", "vaults.leaveVault(v)")) assertTrue(head.contains(call), call)
        assertTrue(vaults.substringAfter("private fun VaultMembersRow(").substringBefore("\n}\n").contains("MembersView("))
        // Each action that answers or changes something is on exactly one of the two.
        for (call in listOf("vaults.acceptOwnership(v)", "vaults.cancelOffer(v)", "vaults.deleteVault(v)", "vaults.leaveVault(v)", "vaults.restoreVault(v)", "vaults.openMembers(v)")) {
            assertEquals(1, Regex(Regex.escape(call)).findAll(vaults).count(), call)
        }
        // With no page per vault, Sharing's arrow, like the system Back, returns to the vault.
        val shell = src("AccountScreens.kt")
        assertTrue(shell.contains("SignedInPage.SHARING -> PageScaffold(UiText.ph(Placeholder.SHARING), onBack = { page = SignedInPage.VAULT })"))
        assertTrue(shell.contains("ActiveBackHandler(model, enabled = page != SignedInPage.VAULT) { page = SignedInPage.VAULT }") && "sharingVaultId" !in shell)
    }

    @Test
    fun aSharedVaultsSecondLineSaysItIsSharedAndTheRoleInIt() {
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.VAULTS)
        val vaults = assertNotNull(api.snapshot.account).vaults
        assertTrue(vaults.isNotEmpty())
        val shared = UiText.ph(Placeholder.LIST_SHARED_VAULT).shown()
        for (v in vaults) {
            val line = sharedVaultRoleLine(v)
            assertEquals(listOfNotNull(shared, v.role?.name?.lowercase()).joinToString(" ·" + kotlin.text.Typography.nbsp), line)
        }
        assertTrue(vaults.any { it.role != null }, "the scene has a vault with a role")
    }
}
