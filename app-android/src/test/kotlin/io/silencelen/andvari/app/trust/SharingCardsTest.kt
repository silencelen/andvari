package io.silencelen.andvari.app.trust

import java.io.File
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Sharing as cards that each hold their own actions, read from the page's code the way [SharingBodyTest] reads it:
 * - one card per shared vault: its tile and name as the card's head, the role line under them;
 * - its members as rows, the name at the left and the role at the right, with no gold links under them;
 * - a tap on a member's row opens a small menu (Change role, Make owner, Remove), only where those links show today;
 * - each menu item opens the question its link opens today, held under the same conditions; Remove in the error colour;
 * - "Add someone" with its icon;
 * - the vault's settings in the card's own three-dot menu at the head's right, under the conditions its page offers
 *   them today, and no gear;
 * - "Create a shared vault" as a card of its own, titled with those words;
 * - People, Links and the recently deleted vaults as one card of three rows, each with its icon and a chevron;
 * - no Close under the members: the card is always open.
 *
 * What it reads: a menu item is a `DropdownMenuItem(` call, named by the first word key (`Placeholder.X` or
 * `CopyKey.X`) after it; a function is a top-level declaration of its file, up to its closing brace at the start of a
 * line; a card is a `SettingsCard`.
 */
class SharingCardsTest {
    private class Item(val key: String, val at: Int, val code: String)

    private fun src(name: String) = File("src/main/kotlin/io/silencelen/andvari/app/trust/$name").readText()

    /** Sharing in the account's shell: its list and a vault's own page. */
    private fun sharing() = src("AccountScreens.kt").substringAfter("SignedInPage.SHARING ->").substringBefore("SignedInPage.SETTINGS ->")

    private fun vaults() = src("VaultScreens.kt")

    /** The top-level declaration of [code] that holds [at]; empty when [at] is not in it. */
    private fun around(code: String, at: Int): String {
        if (at < 0) return ""
        val from = code.lastIndexOf("\n}\n", at).let { if (it < 0) 0 else it + 3 }
        val to = code.indexOf("\n}\n", at).let { if (it < 0) code.length else it }
        return code.substring(from, to)
    }

    /** Each menu item of [code]: the first word key it names, where it starts, its code up to the next item or its function's end. */
    private fun items(code: String): List<Item> {
        val key = Regex("""(?:Placeholder|CopyKey)\.([A-Z0-9_]+)""")
        val out = ArrayList<Item>()
        var at = code.indexOf("DropdownMenuItem(")
        while (at >= 0) {
            val next = code.indexOf("DropdownMenuItem(", at + 1)
            val end = code.indexOf("\n}\n", at).let { if (it < 0) code.length else it }
            val part = code.substring(at, if (next in 0 until end) next else end)
            key.find(part)?.let { out += Item(it.groupValues[1], at, part) }
            at = next
        }
        return out
    }

    private fun itemAt(code: String, key: String): Int = items(code).firstOrNull { it.key == key }?.at ?: -1

    private fun itemCode(code: String, key: String): String = items(code).firstOrNull { it.key == key }?.code.orEmpty()

    /** An icon by its name, from any of the icon sets. */
    private fun icon(name: String) = Regex("""Icons(\.\w+)+\.$name\b""")

    /** Whether the function [fn] stands in a card: it opens one itself, or [all] calls it inside one. */
    private fun inACard(fn: String, all: String): Boolean {
        if (Regex("""SettingsCard\s*\{""").containsMatchIn(fn)) return true
        val name = Regex("""fun (\w+)\(""").find(fn)?.groupValues?.get(1) ?: return false
        return Regex("""SettingsCard\s*\{\s*$name\(""").containsMatchIn(all)
    }

    /** Whether a loop over the account's vaults in [loops] opens a card for each, itself or through the function of [all] it calls. */
    private fun eachVaultOpensACard(loops: String, all: String): Boolean {
        val loop = Regex("""for \(\w+ in account\.vaults\)|account\.vaults\.forEach\s*\{\s*(?:\w+\s*->)?""")
        return loop.findAll(loops).any { m ->
            val body = loops.substring(m.range.last + 1, minOf(loops.length, m.range.last + 241))
            if (Regex("""^\s*\{?\s*SettingsCard\s*\{""").containsMatchIn(body)) return@any true
            val call = Regex("""^\s*\{?\s*(\w+)\(""").find(body)?.groupValues?.get(1) ?: return@any false
            Regex("""SettingsCard\s*\{""").containsMatchIn(around(all, all.indexOf("fun $call(")))
        }
    }

    @Test
    fun eachSharedVaultIsACardOfItsOwn_itsTileAndNameTheHead_theRoleLineUnder() {
        val list = sharing()
        assertFalse("SettingsCard { SharedVaultsSection(" in list, "the shared vaults are a card each, not one card around the whole list")
        val all = src("AccountScreens.kt") + "\n" + vaults()
        assertTrue(eachVaultOpensACard(list + "\n" + vaults(), all), "each shared vault opens a card of its own")
        val head = around(vaults(), vaults().indexOf("ItemTile(TileMark.Letter(vaultRowMark("))
        val tile = head.indexOf("ItemTile(TileMark.Letter(vaultRowMark(")
        assertTrue(
            tile >= 0 && "vaultRowName(" in head && head.indexOf("sharedVaultRoleLine(") > tile,
            "the card's head: the tile and the name, then the role line under them",
        )
    }

    @Test
    fun membersAreRows_nameLeftRoleRight_withNoGoldLinksUnderThem() {
        val code = vaults()
        for (p in listOf("LINK_ROLE_SWITCH", "VAULT_OFFER_OWNERSHIP", "VAULT_REMOVE_MEMBER")) {
            assertFalse("Quieter(UiText.ph(Placeholder.$p)" in code, "no gold link under a member: $p")
        }
        val row = around(code, itemAt(code, "LINK_ROLE_SWITCH"))
        val joined = "personLine(m.who).shown() + \"  " + Char(0xB7) + "  \" + roleWord(m.role)"
        assertTrue(
            "personLine(m.who)" in row && "roleWord(m.role)" in row && joined !in row,
            "a member's row: the name and the role as two texts, not one line",
        )
        assertTrue("weight(1f)" in row || "SpaceBetween" in row, "the name at the left, the role at the right")
    }

    @Test
    fun aTapOnAMembersRowOpensItsMenu_onlyWhereTodaysLinksShow() {
        val code = vaults()
        val at = listOf("LINK_ROLE_SWITCH", "VAULT_OFFER_OWNERSHIP", "VAULT_REMOVE_MEMBER").map { itemAt(code, it) }
        assertTrue(at.all { it >= 0 }, "a member's menu holds Change role, Make owner and Remove: $at")
        assertTrue(at == at.sorted(), "Change role, Make owner, then Remove: $at")
        val row = around(code, at[0])
        assertTrue("clickable(" in row && "DropdownMenu(" in row, "a tap on the member's row opens the menu")
        val guard = "screen.canManage && m.who !is PersonName.You && !m.deletedByOperator"
        val g = row.indexOf(guard)
        assertTrue(
            g >= 0 && g < row.indexOf("DropdownMenu("),
            "the menu only where today's links show: an owner viewing another member the operator has not deleted; none on the person's own row",
        )
    }

    @Test
    fun eachMemberMenuItemOpensTheQuestionItsLinkOpens_underTheSameConditions() {
        val code = vaults()
        val change = itemCode(code, "LINK_ROLE_SWITCH")
        val owner = itemCode(code, "VAULT_OFFER_OWNERSHIP")
        val remove = itemCode(code, "VAULT_REMOVE_MEMBER")
        assertTrue("changingRole = m to next" in change, "Change role opens the role question, as its link does today")
        assertTrue("offering = m" in owner, "Make owner opens the ownership offer's question, as its link does today")
        assertTrue("removing = m" in remove, "Remove opens the remove question, as its link does today")
        for ((name, item) in listOf("Change role" to change, "Make owner" to owner)) {
            assertTrue("!s.busy" in item && "m.role != RoleInVault.OWNER" in item, "$name: held while busy and on an owner's row, as its link is today")
        }
        assertTrue("!s.busy" in remove, "Remove: held while busy, as its link is today")
        assertTrue("colorScheme.error" in remove, "Remove in the error colour")
    }

    @Test
    fun addSomeoneIsThere_withItsIcon() {
        val code = vaults()
        val at = icon("PersonAdd").find(code)?.range?.first ?: -1
        assertTrue(at >= 0, "Add someone with the PersonAdd icon")
        val fn = around(code, at)
        assertTrue("Placeholder.VAULT_ADD_MEMBER" in fn && "openContacts()" in fn, "Add someone, beside its icon, opens the contacts as today")
    }

    @Test
    fun theVaultsSettingsAreInTheCardsThreeDotMenu_underTodaysConditions_andThereIsNoGear() {
        val code = vaults()
        val at = icon("MoreVert").find(code)?.range?.first ?: -1
        assertTrue(at >= 0, "the card's own three-dot menu")
        assertFalse("Icons.Default.Settings" in code || "icons.filled.Settings" in code, "no gear on a shared vault's card")
        val fn = around(code, at)
        val dots = icon("MoreVert").find(fn)?.range?.first ?: -1
        assertTrue(fn.indexOf("vaultRowName(") in 0 until dots, "the three-dot menu at the head's right, after the name")
        assertFalse(Regex("""MoreVert\s*,\s*(?:contentDescription\s*=\s*)?null""").containsMatchIn(fn), "the three-dot menu has a spoken label")
        val rename = itemAt(fn, "VAULT_RENAME")
        val move = itemCode(fn, "MOVE_EVERYTHING")
        val delete = itemCode(fn, "VAULT_DELETE")
        val leave = itemCode(fn, "VAULT_LEAVE")
        assertTrue(
            rename >= 0 && move.isNotEmpty() && delete.isNotEmpty() && leave.isNotEmpty(),
            "the menu holds Rename, Move everything, Delete this vault and Leave this vault",
        )
        assertTrue(
            "canRename" in fn || "v.role == RoleInVault.OWNER && v.writable && !v.deleted" in fn,
            "Rename: an owner's, on an open vault that is writable and not deleted, as today",
        )
        assertTrue("moveEverythingOffered(v)" in fn && "vaults.openMoveEverything(v)" in move, "Move everything: where it is offered today, opening the same screen")
        assertTrue(
            ("owner && !v.deleted && v.writable" in fn || "v.role == RoleInVault.OWNER && !v.deleted && v.writable" in fn) && "vaults.deleteVault(v)" in delete,
            "Delete this vault: an owner's, on a writable vault not deleted, as today",
        )
        assertTrue(
            "v.role != null && !owner && v.log != VaultLogState.REMOVED && v.log != VaultLogState.PURGED" in fn && "leaving.press()" in leave,
            "Leave this vault: another member's, asked first, as today",
        )
        assertTrue("colorScheme.error" in delete && "colorScheme.error" in leave, "Delete and Leave in the error colour")
    }

    @Test
    fun createASharedVaultIsACardOfItsOwn_titledWithItsWords() {
        val title = Regex("""Say\((?:UiText\.ph\()?Placeholder\.VAULT_CREATE\)?\s*,\s*style\s*=\s*sectionTitleStyle\(\)\)""")
        val shell = src("AccountScreens.kt")
        val file = listOf(vaults(), shell).firstOrNull { title.containsMatchIn(it) }.orEmpty()
        assertTrue(file.isNotEmpty(), "a card's title in the words Create a shared vault")
        val fn = around(file, title.find(file)?.range?.first ?: -1)
        val t = title.find(fn)?.range?.first ?: -1
        val field = fn.indexOf("Placeholder.VAULT_NAME_FIELD", t)
        val press = fn.indexOf("vaults.createVault(", t)
        assertTrue(t >= 0 && field > t && press > field, "under the title its field, then its button")
        val open = fn.lastIndexOf("SettingsCard", t)
        val ownCard = if (open >= 0) fn.substring(open, t).let { "account.vaults" !in it && "vaultRowName(" !in it } else inACard(fn, shell + "\n" + vaults())
        assertTrue(ownCard, "in a card of their own, apart from the vaults' cards")
    }

    @Test
    fun peopleLinksAndRecentlyDeletedAreOneCardOfThreeRows() {
        val files = listOf("AccountScreens.kt", "VaultScreens.kt", "PeopleScreens.kt", "LinksScreens.kt", "VaultHome.kt").map { src(it) }
        val rows = files.flatMap { f -> icon("People").findAll(f).map { around(f, it.range.first) }.toList() }
            .firstOrNull { icon("Link").containsMatchIn(it) && icon("Restore").containsMatchIn(it) && Regex("""Placeholder\.PEOPLE\b""").containsMatchIn(it) }.orEmpty()
        assertTrue(rows.isNotEmpty(), "one card holds People, Links and the recently deleted vaults as rows, each with its icon")
        val at = listOf("PEOPLE", "LINKS", "RECENTLY_DELETED").map { Regex("""Placeholder\.$it\b""").find(rows)?.range?.first ?: -1 }
        assertTrue(at.all { it >= 0 } && at == at.sorted(), "People, then Links, then Recently deleted: $at")
        assertTrue(icon("ChevronRight").containsMatchIn(rows) || icon("KeyboardArrowRight").containsMatchIn(rows), "each row with a chevron")
        assertTrue("56.dp" in rows && "HorizontalDivider(" in rows, "rows 56 dp high, with dividers between them")
        assertTrue(inACard(rows, files.joinToString("\n")), "the three rows in one card")
    }

    @Test
    fun noCloseUnderTheMembers_theCardIsAlwaysOpen() {
        assertFalse(
            Regex("""Placeholder\.CLOSE\)[^\n]*closeMembers\(\)""").containsMatchIn(vaults()),
            "no Close under the members: the card is always open",
        )
    }

    // The details: what each card holds, and the spoken words. Read the same way as above; the
    // shapes these cases name:
    // - the three-dot menu is the top-level declaration that holds the MoreVert icon, its items its DropdownMenuItem calls;
    // - a state shown both ways (the Members row's click label, its arrow and its press) is one `if (open) .. else ..` on
    //   a line, by one state's name;
    // - an entry of UiText's Placeholder enum is matched as one whole line, byte for byte.

    /** The three-dot menu's declaration: the top-level one of VaultScreens.kt that holds the MoreVert icon; empty while there is none. */
    private fun dotsMenu(): String = vaults().let { code -> around(code, icon("MoreVert").find(code)?.range?.first ?: -1) }

    /**
     * The state's name of one `if (open) A else B` on a line of [fn] whose unfolded side holds [unfolded] and whose folded
     * side holds [folded] (or `if (!open) B else A`); null when there is none.
     */
    private fun byState(fn: String, unfolded: String, folded: String): String? =
        Regex("""if \((!?)(\w+)\)([^\n]*?)\belse\b([^\n]*)""").findAll(fn).firstOrNull { m ->
            val (neg, _, yes, no) = m.destructured
            if (neg.isEmpty()) unfolded in yes && folded in no else folded in yes && unfolded in no
        }?.groupValues?.get(2)

    /** Whether UiText's Placeholder enum holds [entry] as a whole line, byte for byte, within a few lines of the Members entry. */
    private fun nextToMembers(entry: String): Boolean {
        val ui = src("UiText.kt")
        val members = ui.indexOf("""VAULT_MEMBERS("members", words = "Members"),""")
        val at = ui.indexOf("\n    $entry\n")
        if (members < 0 || at < 0) return false
        return ui.substring(minOf(members, at), maxOf(members, at)).count { it == '\n' } <= 6
    }

    @Test
    fun theThreeDotMenuHoldsEveryVaultActionButMembers_inTodaysOrder_theGivingUpGroupLastAfterADivider() {
        val fn = dotsMenu()
        val all = items(fn)
        val keys = all.map { it.key }
        val more = listOf("VAULT_CANCEL_OFFER", "VAULT_RESTORE", "VAULT_SAVE_ELSEWHERE", "REMOVE_FROM_THIS_DEVICE")
        assertTrue(keys.containsAll(more), "the three-dot menu also holds Cancel the offer, Restore, Save elsewhere and Remove from this device: $keys")
        assertFalse("VAULT_MEMBERS" in keys, "Members is not in the three-dot menu: it is the card's own row")
        val order = listOf("VAULT_CANCEL_OFFER", "VAULT_RESTORE", "MOVE_EVERYTHING", "VAULT_SAVE_ELSEWHERE", "REMOVE_FROM_THIS_DEVICE").map { itemAt(fn, it) }
        assertTrue(order.all { it >= 0 } && order == order.sorted(), "today's order: Cancel the offer, Restore, Move everything, Save elsewhere, Remove from this device: $order")
        val cancel = itemCode(fn, "VAULT_CANCEL_OFFER")
        val restore = itemCode(fn, "VAULT_RESTORE")
        val save = itemCode(fn, "VAULT_SAVE_ELSEWHERE")
        val remove = itemCode(fn, "REMOVE_FROM_THIS_DEVICE")
        assertTrue("!o.toMe && owner" in fn && "vaults.cancelOffer(v)" in cancel, "Cancel the offer: the owner's, on an offer to someone else, as today")
        assertTrue("owner && v.deleted" in fn && "vaults.restoreVault(v)" in restore, "Restore: the owner's, on a deleted vault, as today")
        assertTrue(
            "v.canSaveElsewhere" in fn && "mustWarnBeforeCopy(v)" in save && "vaults.saveItemsElsewhere(v, null)" in save && "CopyKey.CHECK_WHAT_YOU_COPY" in fn,
            "Save elsewhere: where the vault can be saved elsewhere, with today's warning first where it is due",
        )
        assertTrue("v.canRemoveFromDevice" in fn && "removeQuestion(v.lostWithCopy)" in fn, "Remove from this device: where it can be removed, asked first as today")
        for ((name, item) in listOf("Cancel the offer" to cancel, "Restore" to restore, "Save elsewhere" to save, "Remove from this device" to remove)) {
            assertTrue("enabled = !s.busy" in item, "$name: held while busy, as today")
        }
        val giving = listOf("REMOVE_FROM_THIS_DEVICE", "VAULT_DELETE", "VAULT_LEAVE")
        val first = itemAt(fn, "REMOVE_FROM_THIS_DEVICE")
        val rest = all.filter { it.key !in giving }
        assertTrue(
            rest.all { it.at < first } && all.filter { it.key in giving }.all { it.at >= first },
            "the giving-up group last: Remove from this device, then Delete this vault or Leave this vault",
        )
        val lastOther = rest.maxOfOrNull { it.at } ?: -1
        assertTrue(fn.lastIndexOf("HorizontalDivider(", first) > lastOther, "a divider before the giving-up group")
        for (k in giving) assertTrue("colorScheme.error" in itemCode(fn, k), "the giving-up group in the error colour: $k")
        assertTrue("LeaveQuestionDialog(" in fn, "Leave this vault asks first, as today")
    }

    @Test
    fun theVaultsOwnPageIsGone_noRoadFromSharingToAPagePerVault() {
        val holding = File("src/main/kotlin").walk().filter { it.isFile && it.extension == "kt" }
            .filter { "SharedVaultSettings(" in it.readText() }.map { it.name }.toList()
        assertTrue(holding.isEmpty(), "the vault's own page is gone: no SharedVaultSettings( in the app's code: $holding")
        val list = sharing()
        val pages = Regex("""PageScaffold\(""").findAll(list).count()
        assertTrue(pages == 1 && "PageScaffold(UiText.ph(Placeholder.SHARING)" in list, "Sharing draws one page, its list, and no page per vault: $pages")
        assertFalse(Regex("""sharingVaultId\s*=\s*it\b""").containsMatchIn(src("AccountScreens.kt")), "nothing on Sharing opens a page per vault")
    }

    @Test
    fun eachVaultsCardHasAMembersRow_itsArrowAndLabelByState_unfoldingItsMembersInTheCard() {
        val code = vaults()
        val row = Regex("""Placeholder\.VAULT_MEMBERS\b""").findAll(code).map { around(code, it.range.first) }
            .firstOrNull { icon("People").containsMatchIn(it) }.orEmpty()
        assertTrue(row.isNotEmpty(), "each vault's card has a Members row: the People icon and the word Members")
        assertTrue(icon("ExpandMore").containsMatchIn(row) && icon("ExpandLess").containsMatchIn(row), "the Members row has Material's expand arrow, down while folded and up while unfolded")
        assertTrue(Regex("""\b(?:ExpandMore|ExpandLess)\s*,\s*(?:contentDescription\s*=\s*)?null""").containsMatchIn(row), "the arrow is never spoken: its content description is null")
        assertFalse(icon("ChevronRight").containsMatchIn(row) || icon("KeyboardArrowRight").containsMatchIn(row), "no chevron on the Members row")
        val label = byState(row, "Placeholder.VAULT_MEMBERS_HIDE", "Placeholder.VAULT_MEMBERS_SHOW")
        assertTrue(Regex("""onClickLabel\s*=""").containsMatchIn(row) && label != null, "the row's click label: Show members while folded, Hide members while unfolded")
        val arrow = byState(row, "ExpandLess", "ExpandMore")
        val press = byState(row, "vaults.closeMembers()", "vaults.openMembers(v)")
        assertTrue(arrow == label && press == label, "the arrow and the press by the label's state: a tap unfolds (openMembers(v)) or folds (closeMembers()): $label, $arrow, $press")
        val open = Regex("""members\b[^\n]{0,80}?\.vault\??\.vaultId\s*==\s*v\.vaultId|v\.vaultId\s*==\s*[\w?.]*members\??\.vault\??\.vaultId""")
        val calls = Regex("""(?<!fun )MembersView\(""").findAll(code).map { around(code, it.range.first) }.toList()
        assertTrue(calls.isNotEmpty() && calls.all { open.containsMatchIn(it) }, "the members view only in the card of the vault whose members are open, by today's model")
        for (entry in listOf(
            """VAULT_MEMBERS_SHOW("the Members row's click label while folded", words = "Show members"),""",
            """VAULT_MEMBERS_HIDE("the Members row's click label while unfolded", words = "Hide members"),""",
        )) {
            assertTrue(nextToMembers(entry), "the entry, byte for byte, next to Members: $entry")
        }
    }

    @Test
    fun aMembersRowSaysManageAsItsClickLabel_onlyUnderTodaysGuard_andNoOtherRowIsClickable() {
        val code = vaults()
        val row = around(code, itemAt(code, "LINK_ROLE_SWITCH"))
        val label = Regex("""onClickLabel\s*=\s*[^\n]*Placeholder\.VAULT_MEMBER_MANAGE\b[^\n]*personLine\(m\.who\)""").find(row)?.range?.first ?: -1
        assertTrue(label >= 0, "a member's row: its click label is Manage with the member's name")
        assertFalse(Regex("""contentDescription\s*=\s*[^\n]*VAULT_MEMBER_MANAGE""").containsMatchIn(row), "Manage is the row's click label, not its content description")
        val guard = row.indexOf("screen.canManage && m.who !is PersonName.You && !m.deletedByOperator")
        val clicks = Regex("""\bclickable\(""").findAll(row).map { it.range.first }.toList()
        assertTrue(
            clicks.size == 1 && guard in 0 until clicks[0] && guard < label,
            "the row is clickable, with its label, only under today's guard; a row that opens nothing has no clickable: $clicks",
        )
        val entry = """VAULT_MEMBER_MANAGE("the click label of another member's row, for an owner (person)", words = "Manage {0}"),"""
        assertTrue(nextToMembers(entry), "the entry, byte for byte, next to Members: $entry")
    }

    @Test
    fun theThreeDotButtonSaysTheVaultsSettings_asTheGearDoesToday() {
        val said = Regex("""Icons(\.\w+)+\.MoreVert\s*,\s*(?:contentDescription\s*=\s*)?UiText\.ph\(Placeholder\.VAULT_SETTINGS,\s*(?:name|vaultRowName\(v\))\)\.shown\(\)""")
        assertTrue(said.containsMatchIn(vaults()), "the three-dot button's content description: Settings for the vault's name, as the gear's is today")
    }

    // The uncompared share warning: a card of its own in the app's caution look, directly above the
    // three-row card, whichever view is open, and drawn once on the page. A function is read as above, by [around].

    /** A call of UncomparedWarningView, its declaration not counted. */
    private val warningCall = Regex("""(?<!fun )\bUncomparedWarningView\(""")

    /**
     * The warning card's function: the top-level declaration of a Sharing file that reads `account.shareWarning`, holds
     * the caution look's `errorContainer` and calls UncomparedWarningView; empty while there is none.
     */
    private fun warningCard(): String = listOf("AccountScreens.kt", "VaultScreens.kt", "LinksScreens.kt").map { src(it) }
        .flatMap { f -> Regex("""\baccount\.shareWarning\b""").findAll(f).map { around(f, it.range.first) }.toList() }
        .firstOrNull { "errorContainer" in it && warningCall.containsMatchIn(it) }.orEmpty()

    @Test
    fun theShareWarningIsACardOfItsOwnAboveTheRows_inTheCautionLook() {
        val card = warningCard()
        val name = Regex("""fun (\w+)\(""").find(card)?.groupValues?.get(1)
        val list = sharing()
        val rows = list.indexOf("SharingRowsCard(")
        val call = if (name == null) -1 else Regex("""(?<!fun )\b$name\(""").find(list)?.range?.first ?: -1
        assertTrue(call in 0 until rows, "in Sharing, a call that draws the warning card comes before the three-row card: $name at $call, the rows at $rows")
        val none = Regex("""account\.shareWarning\s*\?\.let\b|account\.shareWarning\s*\?:\s*return\b|if\s*\(\s*account\.shareWarning\s*==\s*null\s*\)\s*return\b""")
        assertTrue(
            "account.shareWarning" in card && "errorContainer" in card && warningCall.containsMatchIn(card) && none.containsMatchIn(card),
            "the warning card holds account.shareWarning, the caution look's errorContainer and UncomparedWarningView, and draws nothing while there is no warning",
        )
        val rowsCard = around(vaults(), vaults().indexOf("fun SharingRowsCard("))
        assertTrue(
            rowsCard.isNotEmpty() && !warningCall.containsMatchIn(rowsCard) && "shareWarning" !in rowsCard,
            "the three-row card holds no warning of its own: it stands in its own card above",
        )
    }

    @Test
    fun linksDropsItsOwnCopy_theWarningIsDrawnOnceOnThePage() {
        val links = src("LinksScreens.kt")
        val section = around(links, links.indexOf("fun LinksSection("))
        assertTrue(
            section.isNotEmpty() && !warningCall.containsMatchIn(section) && "shareWarning" !in section,
            "Links draws no copy of the warning at its top: it stands once, in its own card above the rows",
        )
        val calls = File("src/main/kotlin").walk().filter { it.isFile && it.extension == "kt" }
            .flatMap { f -> warningCall.findAll(f.readText()).map { f.name } }.toList()
        assertTrue(calls.size == 1, "UncomparedWarningView is called exactly once in the app's code, its declaration not counted: $calls")
    }

    // One view shown at a time in the three-row card, a wrapped member name's role level with the name's first line, the
    // role line's dot kept with the word after it, and Rename first in the three-dot menu. A function is read as above,
    // by [around]; a press is read whole, by [pressAfter] below.

    @Test
    fun oneViewShownAtATime_linksStaysOpenBeneathTheOthers_andTheCardDrawsItLast() {
        val code = vaults()
        val card = around(code, code.indexOf("fun SharingRowsCard("))
        val people = pressAfter(card, "PEOPLE")
        assertTrue(
            "closeDeletedVaults()" in people && "contacts.openContacts()" in people && "closeLinks()" !in people,
            "the People row's press closes the recently deleted view, not Links, and opens People: $people",
        )
        val links = pressAfter(card, "LINKS")
        assertTrue(
            "contacts.closeContacts()" in links && "closeDeletedVaults()" in links && "links.openLinks()" in links,
            "the Links row's press closes People and the recently deleted view, and opens Links: $links",
        )
        val deleted = pressAfter(card, "RECENTLY_DELETED")
        val launch = "scope.launchOvertakable { answer = actionAnswer(c.openDeletedVaults()) }"
        assertTrue(
            deleted.substringAfter("{").trimStart().startsWith(launch) && "contacts.closeContacts()" in deleted && "closeLinks()" !in deleted,
            "the Recently deleted row's press starts with its open, then closes People, not Links: $deleted",
        )
        for ((name, press) in listOf("People" to people, "Links" to links)) {
            assertTrue("!s.busy) {" in press && "model.run(" in press, "$name: held while busy and run through the model, as today")
        }
        assertTrue("!state.busy) {" in deleted && "model.act" in deleted, "Recently deleted: held while the content is busy, as today, its close through the model")
        val addIcon = icon("PersonAdd").find(code)?.range?.first ?: -1
        val onClick = if (addIcon < 0) -1 else code.lastIndexOf("onClick = {", addIcon)
        val add = if (onClick < 0) "" else braced(code, onClick + "onClick = ".length)
        assertTrue(
            "contacts.openContacts()" in add && "model.run(" in add && "closeLinks()" !in add,
            "the members' Add someone press opens People through the model and leaves Links open: $add",
        )
        val chain = Regex("""when\s*\{\s*peopleOpen\s*->\s*PeopleSection\([^\n]*\)\s*[^\n]*deleted != null\s*->\s*DeletedVaultsView\([^\n]*\)\s*linksOpen\s*->\s*LinksSection\(""")
        val elses = Regex("""if\s*\(peopleOpen\)\s*PeopleSection\([^\n]*\)\s*else\s+if\s*\([^\n]*deleted != null\)\s*DeletedVaultsView\([^\n]*\)\s*else\s+if\s*\(linksOpen\)\s*LinksSection\(""")
        assertTrue(chain.containsMatchIn(card) || elses.containsMatchIn(card), "the card draws one view: People, else the deleted view, else Links, never two")
        for (view in listOf("PeopleSection", "LinksSection", "DeletedVaultsView")) {
            assertTrue(Regex("""(?<!fun )\b$view\(""").findAll(card).count() == 1, "the card calls $view once")
        }
    }

    @Test
    fun aWrappedMembersRoleStandsLevelWithTheNamesFirstLine_byFirstBaseline() {
        val code = vaults()
        val row = around(code, itemAt(code, "LINK_ROLE_SWITCH"))
        val baseline = Regex("""\.alignByBaseline\(\)""")
        val name = Regex("""Text\(personLine\(m\.who\)\.shown\(\)\s*,\s*Modifier\b[^\n]*""").find(row)
        assertTrue(
            name != null && baseline.containsMatchIn(name.value),
            "the member's name, a Text (which passes its first baseline up), aligned by its baseline",
        )
        val n = name?.range?.first ?: -1
        val role = Regex("""Text\(roleWord\(m\.role\)[^\n]*""").find(row, maxOf(n, 0))
        assertTrue(role != null && baseline.containsMatchIn(role.value), "the role aligned by its baseline too, so it stands level with the name's first line")
        val open = if (n < 0) -1 else row.lastIndexOf("Row(", n)
        val head = if (open < 0) "" else row.substring(open, n)
        assertTrue(open >= 0 && "CenterVertically" !in head, "no CenterVertically on the member row: the role is not centred against the name's lines")
        assertTrue(Regex("""Row\([^\n]*\)\s*\{\s*""").matches(head), "the name is the row's own first child, so its first baseline reaches the row")
    }

    @Test
    fun theRoleLinesDotStaysWithTheWordAfterIt_byANoBreakSpace() {
        val fn = vaults().substringAfter("fun sharedVaultRoleLine(", "").substringBefore("\n\n")
        val dot = Char(0xB7)
        assertTrue(
            Regex("""joinToString\(" $dot"\s*\+\s*(?:kotlin\.text\.)?Typography\.nbsp\)""").containsMatchIn(fn),
            "the role line joins with a space, the dot and Typography.nbsp, so the line breaks before the dot",
        )
        assertFalse(Char(0xA0) in fn || ("\\" + "u00A0") in fn || ("\\" + "u00a0") in fn, "the no-break space by its name, not typed as the character or an escape")
        assertFalse("\" $dot \"" in fn, "no plain space after the dot")
    }

    @Test
    fun renameIsTheThreeDotMenusFirstItem() {
        val fn = dotsMenu()
        val first = fn.indexOf("DropdownMenuItem(")
        assertTrue(first >= 0 && first == itemAt(fn, "VAULT_RENAME"), "Rename is the three-dot menu's first item: ${items(fn).map { it.key }}")
    }

    // A press read whole: from its words to its own closing brace, nested braces counted. A view's own close is read the
    // same way, in its function from the `fun` on.

    /** The code from [open], a `{`, to its own closing brace, nested braces counted; empty when [open] is not a `{` or it never closes. */
    private fun braced(code: String, open: Int): String {
        if (open !in code.indices || code[open] != '{') return ""
        var depth = 0
        for (i in open until code.length) {
            if (code[i] == '{') depth++
            if (code[i] == '}' && --depth == 0) return code.substring(open, i + 1)
        }
        return ""
    }

    /**
     * The press after the first word key [key] (as `Placeholder.X`) in [code]: from the key to the press's own closing
     * brace, its whole body; empty when there is none, or when it runs into the next row (a `HorizontalDivider(`).
     */
    private fun pressAfter(code: String, key: String): String {
        val at = Regex("""Placeholder\.$key\b""").find(code)?.range?.first ?: return ""
        val open = code.indexOf('{', at)
        val body = braced(code, open)
        val part = if (body.isEmpty()) "" else code.substring(at, open) + body
        return if ("HorizontalDivider(" in part) "" else part
    }

    @Test
    fun aViewsOwnCloseBringsTheRowsBack_closingALinksLeftBeneathIt() {
        val peopleFile = src("PeopleScreens.kt")
        val people = around(peopleFile, peopleFile.indexOf("fun PeopleSection(")).substringAfter("fun PeopleSection(", "")
        val close = pressAfter(people, "CLOSE")
        assertTrue(
            "contacts.closeContacts()" in close && "links.closeLinks()" in close && "model.act" in close,
            "People's Close closes People and a Links left open beneath it, through the model, so the rows come back: $close",
        )
        val itemsFile = src("VaultItemsScreens.kt")
        val deleted = around(itemsFile, itemsFile.indexOf("fun DeletedVaultsView(")).substringAfter("fun DeletedVaultsView(", "")
        val back = pressAfter(deleted, "ITEM_BACK")
        val shut = back.indexOf("closeDeletedVaults()")
        val links = back.indexOf("links.closeLinks()")
        assertTrue(
            shut >= 0 && links > shut && "model.act" in back.substring(shut),
            "the deleted vaults' Back closes them and then a Links left open beneath them, through the model, so the rows come back: $back",
        )
    }
}
