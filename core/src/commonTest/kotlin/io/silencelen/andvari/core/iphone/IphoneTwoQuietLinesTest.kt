package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.InstanceLabel
import io.silencelen.andvari.core.app.KitReason
import io.silencelen.andvari.core.app.KitScreen
import io.silencelen.andvari.core.app.KitStep
import io.silencelen.andvari.core.app.LockedScreen
import io.silencelen.andvari.core.app.MasterPasswordPrompt
import io.silencelen.andvari.core.app.ServerKind
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail

/** True for a control or invisible character, which a message writes as its number. */
private fun unseenInMessage(c: Char): Boolean {
    val n = c.code
    return n < 0x20 || n == 0x0085 || n == 0x061C || n == 0xFEFF || n in 0x200B..0x200F || n in 0x2028..0x202E || n in 0x2060..0x2069
}

/** [s] with every control or invisible character written as its number, so that a message reads as it is. */
private fun visible(s: String?): String =
    s?.map { c -> if (unseenInMessage(c)) "<U+" + c.code.toString(16).uppercase().padStart(4, '0') + ">" else c.toString() }?.joinToString("") ?: "null"

/** Every miss of one screen, gathered so that its red names each one. */
private class QuietLinesMisses(private val screen: String) {
    private val misses = ArrayList<String>()

    fun miss(what: String) {
        misses += what
    }

    fun check(ok: Boolean, what: () -> String) {
        if (!ok) misses += what()
    }

    fun same(expected: Any?, actual: Any?, what: String) {
        if (expected != actual) misses += "$what: expected <${visible(expected?.toString())}>, was <${visible(actual?.toString())}>"
    }

    /** Fails with every miss, the first one named on the message's first line. */
    fun none() {
        if (misses.isEmpty()) return
        fail("$screen: ${misses.size} missing; first: ${misses.first()}" + Char(10) + misses.joinToString(Char(10).toString()) { "- $it" })
    }
}

/** The iPhone's model and screens over [scene], with the engine's fake read directly. */
private class QuietLinesBed(scene: FakeScene) {
    val crashes = Crashes()
    val faulty = FaultyEngine(fake(scene))
    val m = model(faulty, crashes)
    val screens = IphoneScreens(m, crashes.scope, {})

    /** A form whose taps hold whatever the screen's key is now, so that a hand-built list can be read. */
    val form = IphoneForm(m, null, {}, {})

    fun seen() = m.onSnapshot(faulty.snapshot)

    fun all(list: IphoneRowList = screens.rows): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }

    /** The lock's rows read from a snapshot that shows [locked] in the engine's place. */
    fun lockList(locked: LockedScreen): IphoneRowList {
        val s = faulty.snapshot
        val set = AppSnapshot(AppPhase.LOCKED, null, locked, null, s.instance, s.oldData, false)
        return IphoneLockRows.locked(form, m, "case", { set }, screens.actions)
    }

    /** The link-device password step's rows read from a snapshot that shows [made] in place of the screen on show. */
    fun linkPasswordList(made: EntryScreen.LinkDevicePassword): IphoneRowList {
        val s = faulty.snapshot
        val snap = AppSnapshot(AppPhase.ENTRY, made, null, null, s.instance, s.oldData, s.busy)
        return IphoneEntryRows.linkPassword(screens.form, screens.rows.screenKey, { snap }, screens.actions)
    }

    /** The journey's kit page read from a snapshot that shows [kit] in place of the kit on show. */
    fun kitList(kit: KitScreen): IphoneRowList {
        val stood = assertIs<EntryScreen.Kit>(faulty.snapshot.entry, "the bed: the journey's kit")
        val s = faulty.snapshot
        val snap = AppSnapshot(AppPhase.ENTRY, EntryScreen.Kit(assertNotNull(stood.flow), kit), null, null, s.instance, s.oldData, false)
        return IphoneKitRows.entry(screens.form, m, screens.rows.screenKey, { snap }, screens.actions)
    }

    /** The sign-in's password sent for an account that asks for a two-step code: the code step is on show. */
    fun toSignInCode() {
        faulty.fake.script.publicInstance.addAccount(CODE_ACCOUNT, CODE_PASSWORD).twoStepCode = CODE
        // A text is typed into a row the phone has drawn: the list is read first.
        assertTrue(all().any { it.id == "signIn.email" }, "the bed: the address is drawn")
        screens.typed("signIn.email", CODE_ACCOUNT)
        val send = assertIs<IphoneRow.Press>(all().single { it.id == "signIn.send" }, "the bed: the send")
        send.tap.press(mapOf("signIn.email" to CODE_ACCOUNT, "signIn.password" to CODE_PASSWORD))
        seen()
        assertTrue(assertIs<EntryScreen.SignIn>(faulty.snapshot.entry, "the bed: the sign-in").codeNeeded, "the bed: the code step is on show")
    }

    companion object {
        const val CODE_ACCOUNT = "ada@example.com"
        const val CODE_PASSWORD = "  correct horse  "
        const val CODE = "654321"
    }
}

/**
 * The two quiet lines on each master-password step. The lock, the sign-in and its code step, the device link's password
 * step and the kit's password step each draw one naming row: the account, where the screen names one, cleaned of hidden
 * characters, and the server's full address exactly as held. Each describes its password field by them for a screen
 * reader, in the words of the placeholders byte for byte. None draws the server's name, the self-named mark or the long
 * line that named the account, the server's name and its address in one sentence.
 */
class IphoneTwoQuietLinesTest {
    /**
     * Every text [r] carries, an entry's too: the password field's description, and the naming row's account and address
     * as held and its lines as spoken.
     */
    private fun textsOf(r: IphoneRow): List<IphoneText> = when (r) {
        is IphoneRow.Title -> listOf(r.text)
        is IphoneRow.Line -> listOf(r.text)
        is IphoneRow.Moment -> listOf(r.label)
        is IphoneRow.Notice -> listOf(r.text)
        is IphoneRow.Press -> listOfNotNull(r.label, r.under)
        is IphoneRow.Back -> listOf(r.label)
        is IphoneRow.Input -> listOfNotNull(r.label, r.described)
        is IphoneRow.Tick -> listOf(r.label)
        is IphoneRow.Pick -> listOfNotNull(r.label, r.detail)
        is IphoneRow.Waiting -> listOf(r.text)
        is IphoneRow.Code -> listOf(r.label)
        is IphoneRow.Field -> listOf(r.label, r.value)
        is IphoneRow.Scan -> listOf(r.label)
        is IphoneRow.Picture -> listOfNotNull(r.label)
        is IphoneRow.Ask -> listOf(r.question)
        is IphoneRow.Many -> r.entries.flatMap { listOfNotNull(it.title, it.detail, it.mark) }
        is IphoneRow.Header -> listOf(r.line)
        is IphoneRow.Naming -> listOfNotNull(r.account?.let { IphoneText.Plain(it) }, IphoneText.Plain(r.origin), r.spokenAccount, r.spokenServer)
        is IphoneRow.Mark, is IphoneRow.Gap -> emptyList()
    }

    /**
     * A naming row and a password field's description stand on the five master-password steps and nowhere else. The
     * checks of other screens' tests that a password, a code, a name or a hostile text is shown nowhere do not read these
     * two places, so a naming row or a described field on another screen must come with its screen's tests reading it;
     * until they do, this test is red. Every scene is walked as the scene walkers walk it, the rows inside an ask and a
     * notice too. The vault's kit is not reached by any scene: a bed reaches it by making a kit whose save fails.
     *
     * Attack: a naming row or a described field under any other id on any scene, or a step the scenes reach drawn without
     * its naming row or its described field.
     */
    @Test
    fun onlyTheMasterPasswordStepsDrawANamingRowOrDescribeAField() {
        val namings = setOf("lock.naming", "signIn.naming", "linkPassword.naming", "kit.naming", "vault.kit.naming")
        val described = setOf("lock.password", "signIn.password", "linkPassword.password", "kit.password", "vault.kit.password")
        val reached = (namings + described).filter { !it.startsWith(IphoneKitRows.VAULT) }
        val met = HashSet<String>()
        val misses = ArrayList<String>()
        for (scene in FakeScene.entries) {
            val b = QuietLinesBed(scene)
            for (r in b.all()) {
                if (r is IphoneRow.Naming) {
                    if (r.id in namings) met += r.id else misses += "$scene: ${r.id} is a naming row"
                }
                if (r is IphoneRow.Input && r.described != null) {
                    if (r.id in described) met += r.id else misses += "$scene: ${r.id} is a described field"
                }
            }
        }
        for (id in reached) if (id !in met) misses += "no scene draws $id"
        if (misses.isNotEmpty()) fail("${misses.size} found; first: ${misses.first()}" + Char(10) + misses.joinToString(Char(10).toString()))
    }

    /** The long line's own words: each piece of its sentence between two slots that holds a word or more. */
    private fun longLineWords(): List<String> {
        val pieces = ArrayList<String>()
        var piece = ""
        var inSlot = false
        for (c in CopyKey.MASTER_PASSWORD_FOR.english) {
            when {
                c == '{' -> {
                    inSlot = true
                    pieces += piece
                    piece = ""
                }
                c == '}' -> inSlot = false
                !inSlot -> piece += c
            }
        }
        pieces += piece
        return pieces.map { it.trim() }.filter { it.length >= 4 }
    }

    /** The account a line names for [email]: the email cleaned, or null where nothing but blanks is left of it. */
    private fun accountFor(email: String?): String? = email?.let(::cleanEmail)?.takeIf { it.isNotBlank() }

    /** The password field's spoken description for [account] on [origin]. */
    private fun description(account: String?, origin: String): String =
        if (account == null) "Server, $origin" else "Account, $account, Server, $origin"

    /** The naming row [id] of [rows]: its account, its origin as held, and each line's spoken label byte for byte. */
    private fun checkNaming(g: QuietLinesMisses, rows: List<IphoneRow>, id: String, account: String?, origin: String, where: String) {
        val row = rows.firstOrNull { it.id == id }
        if (row !is IphoneRow.Naming) {
            g.miss("$where: no naming row $id (${rows.map { it.id }})")
            return
        }
        g.same(account, row.account, "$where: $id's account")
        g.same(origin, row.origin, "$where: $id's origin, exactly as held")
        g.same(account?.let { "Account, $it" }, row.spokenAccount?.shown(), "$where: $id's account line spoken")
        g.same("Server, $origin", row.spokenServer.shown(), "$where: $id's server line spoken")
    }

    /** The password field [id] of [rows], described by [account] and [origin]. */
    private fun checkDescribed(g: QuietLinesMisses, rows: List<IphoneRow>, id: String, account: String?, origin: String, where: String) {
        val field = rows.firstOrNull { it.id == id }
        if (field !is IphoneRow.Input) {
            g.miss("$where: no field $id (${rows.map { it.id }})")
            return
        }
        g.same(description(account, origin), field.described?.shown(), "$where: $id described")
    }

    /** No text of [rows] holds the server's [name], the long line's words or the self-named mark. */
    private fun checkQuiet(g: QuietLinesMisses, rows: List<IphoneRow>, name: String, origin: String, where: String) {
        val words = longLineWords()
        g.check(words.isNotEmpty()) { "the bed: the long line has words of its own: ${CopyKey.MASTER_PASSWORD_FOR.english}" }
        val selfNamed = IphoneText.of(CopyKey.AS_THE_SERVER_NAMES_ITSELF).shown()
        for (r in rows) {
            for (t in textsOf(r)) {
                val shown = t.shown()
                // The address may hold the name's letters, as a server named inside its own address does: the address is
                // taken out first, with its break marks.
                val besideOrigin = shown.filter { it != Char(0x200B) }.replace(origin, "")
                if (name.isNotBlank() && besideOrigin.contains(name)) g.miss("$where: ${r.id} draws the server's name '$name': '${visible(shown)}'")
                for (w in words) if (shown.contains(w)) g.miss("$where: ${r.id} draws the long line's words '$w': '${visible(shown)}'")
                if (shown.contains(selfNamed)) g.miss("$where: ${r.id} draws the self-named mark '$selfNamed'")
            }
        }
    }

    /** The lock's rows in [list] for [prompt], whose account line names [account]. */
    private fun checkLock(g: QuietLinesMisses, b: QuietLinesBed, list: IphoneRowList, prompt: MasterPasswordPrompt, account: String?, where: String) {
        val rows = b.all(list).filter { it.id.startsWith("lock.") }
        val ids = rows.map { it.id }
        val mark = ids.indexOf("lock.mark")
        g.check(mark >= 0) { "$where: the bed: the Mark is drawn: $ids" }
        g.check(mark >= 0 && ids.indexOf("lock.naming") == mark + 1) { "$where: lock.naming right after lock.mark: $ids" }
        g.check("lock.title" !in ids) { "$where: no lock.title: $ids" }
        val origin = prompt.instance.origin
        checkNaming(g, rows, "lock.naming", account, origin, where)
        checkDescribed(g, rows, "lock.password", account, origin, where)
        checkQuiet(g, rows, prompt.instance.name, origin, where)
    }

    /** Attack: the long title kept, the naming row missing or out of place, an account or an address other than the prompt's, or a field not described. */
    @Test
    fun theLockNamesItsAccountAndItsServerInTwoQuietLines() {
        val g = QuietLinesMisses("the lock")
        val b = QuietLinesBed(FakeScene.LOCKED)
        val shown = assertNotNull(b.faulty.snapshot.locked, "the bed: the lock screen is on show")
        checkLock(g, b, b.screens.rows, shown.prompt, accountFor(shown.prompt.email), "the scene's lock")
        val kind = shown.prompt.instance.kind
        val cases = listOf(
            Triple("an email with hidden characters", MasterPasswordPrompt(HIDDEN_EMAIL, InstanceLabel(NAME, PLAIN_ORIGIN, kind, true)), CLEAN_EMAIL),
            Triple("no email", MasterPasswordPrompt(null, InstanceLabel(NAME, PLAIN_ORIGIN, kind, true)), null),
            Triple("an email blank once cleaned", MasterPasswordPrompt(BLANK_EMAIL, InstanceLabel(NAME, PLAIN_ORIGIN, kind, false)), null),
            Triple("an address with a port", MasterPasswordPrompt(CLEAN_EMAIL, InstanceLabel(NAME, PORT_ORIGIN, kind, false)), CLEAN_EMAIL),
            Triple("an international name in ASCII", MasterPasswordPrompt(CLEAN_EMAIL, InstanceLabel(NAME, IDN_ORIGIN, kind, false)), CLEAN_EMAIL),
        )
        for ((what, prompt, account) in cases) {
            checkLock(g, b, b.lockList(LockedScreen(prompt, false, false, false, false)), prompt, account, what)
        }
        b.crashes.none()
        g.none()
    }

    /** The sign-in's head in [all]: the title by its key, the naming row with the server line alone, and none of the old rows. */
    private fun checkSignInHead(g: QuietLinesMisses, all: List<IphoneRow>, screen: EntryScreen.SignIn, where: String) {
        val rows = all.filter { it.id.startsWith("signIn.") }
        val ids = rows.map { it.id }
        val title = rows.firstOrNull { it.id == "signIn.title" }
        if (title !is IphoneRow.Title) {
            g.miss("$where: signIn.title stays: $ids")
        } else {
            g.same(IphoneText.of(CopyKey.SIGN_IN_PASSWORD).shown(), title.text.shown(), "$where: signIn.title's text")
        }
        val t = ids.indexOf("signIn.title")
        val n = ids.indexOf("signIn.naming")
        val e = ids.indexOf("signIn.email")
        g.check(t >= 0 && n > t && e > n) { "$where: signIn.naming after signIn.title and before signIn.email: $ids" }
        for (gone in listOf("signIn.instance", "signIn.origin", "signIn.selfNamed")) g.check(gone !in ids) { "$where: no $gone: $ids" }
        val label = screen.prompt.instance
        checkNaming(g, rows, "signIn.naming", null, label.origin, where)
        checkQuiet(g, rows, label.name, label.origin, where)
    }

    /** Attack: the title following the typed address, an account line on the sign-in, the old head kept, or the password field described by anything but the typed address, cleaned. */
    @Test
    fun theSignInNamesItsServerAloneAndDescribesThePasswordByTheTypedAddress() {
        val g = QuietLinesMisses("the sign-in")
        val b = QuietLinesBed(FakeScene.SIGN_IN)
        val screen = assertIs<EntryScreen.SignIn>(b.faulty.snapshot.entry, "the bed: the sign-in is on show")
        val origin = screen.prompt.instance.origin
        val before = b.all()
        checkSignInHead(g, before, screen, "before typing")
        checkDescribed(g, before, "signIn.password", null, origin, "before typing")
        b.screens.typed("signIn.email", CLEAN_EMAIL)
        val after = b.all()
        checkSignInHead(g, after, screen, "after typing")
        checkDescribed(g, after, "signIn.password", CLEAN_EMAIL, origin, "after typing")
        b.screens.typed("signIn.email", HIDDEN_EMAIL)
        checkDescribed(g, b.all(), "signIn.password", CLEAN_EMAIL, origin, "a typed address with hidden characters")
        b.crashes.none()

        // The code step draws the same head.
        val c = QuietLinesBed(FakeScene.SIGN_IN)
        c.toSignInCode()
        checkSignInHead(g, c.all(), assertIs<EntryScreen.SignIn>(c.faulty.snapshot.entry, "the bed: the code step"), "the code step")
        c.crashes.none()
        g.none()
    }

    /** The device link's password step in [list] for [prompt], whose account line names [account]. */
    private fun checkLinkPassword(g: QuietLinesMisses, b: QuietLinesBed, list: IphoneRowList, prompt: MasterPasswordPrompt, account: String?, where: String) {
        val rows = b.all(list).filter { it.id.startsWith("linkPassword.") }
        val ids = rows.map { it.id }
        val mark = ids.indexOf("linkPassword.mark")
        g.check(mark >= 0) { "$where: the bed: the Mark is drawn: $ids" }
        g.check(mark >= 0 && ids.indexOf("linkPassword.naming") == mark + 1) { "$where: linkPassword.naming right after linkPassword.mark: $ids" }
        for (gone in listOf("linkPassword.title", "linkPassword.instance", "linkPassword.origin", "linkPassword.selfNamed")) {
            g.check(gone !in ids) { "$where: no $gone: $ids" }
        }
        val origin = prompt.instance.origin
        checkNaming(g, rows, "linkPassword.naming", account, origin, where)
        checkDescribed(g, rows, "linkPassword.password", account, origin, where)
        checkQuiet(g, rows, prompt.instance.name, origin, where)
    }

    /** Attack: the long title, the server's name or the self-named mark kept, the naming row missing, or the field not described. */
    @Test
    fun theLinkDevicePasswordStepNamesItsAccountAndItsServer() {
        val g = QuietLinesMisses("the link-device password step")
        val b = QuietLinesBed(FakeScene.LINK_DEVICE_PASSWORD)
        val on = assertIs<EntryScreen.LinkDevicePassword>(b.faulty.snapshot.entry, "the bed: the password step is on show")
        checkLinkPassword(g, b, b.screens.rows, on.prompt, accountFor(on.prompt.email), "the scene's step")
        val flow = assertNotNull(on.flow, "the bed: the screen's journey")
        val kind = on.prompt.instance.kind
        val cases = listOf(
            Triple("no email, a self-named server", MasterPasswordPrompt(null, InstanceLabel(NAME, PLAIN_ORIGIN, kind, true)), null),
            Triple("an email with hidden characters, an address with a port", MasterPasswordPrompt(HIDDEN_EMAIL, InstanceLabel(NAME, PORT_ORIGIN, kind, true)), CLEAN_EMAIL),
            Triple("an international name in ASCII", MasterPasswordPrompt(CLEAN_EMAIL, InstanceLabel(NAME, IDN_ORIGIN, kind, false)), CLEAN_EMAIL),
        )
        for ((what, prompt, account) in cases) {
            checkLinkPassword(g, b, b.linkPasswordList(EntryScreen.LinkDevicePassword(flow, prompt, false)), prompt, account, what)
        }
        b.crashes.none()
        g.none()
    }

    /**
     * The kit's password step under prefix [p] in [list] for [kit], whose account line names [account]; [name] is the
     * server's name no row may draw, or blank where it is not checked.
     */
    private fun checkKit(g: QuietLinesMisses, b: QuietLinesBed, list: IphoneRowList, p: String, kit: KitScreen, account: String?, name: String, where: String) {
        val rows = b.all(list).filter { it.id.startsWith(p) }
        val ids = rows.map { it.id }
        g.same(listOf("notMade", "notMadeGap", "naming", "password", "retry").map { p + it }, ids, "$where: ${p}naming where ${p}account stood, before ${p}password")
        g.check(p + "account" !in ids) { "$where: no ${p}account: $ids" }
        val origin = kit.instance.origin
        checkNaming(g, rows, p + "naming", account, origin, where)
        checkDescribed(g, rows, p + "password", account, origin, where)
        checkQuiet(g, rows, name, origin, where)
    }

    /** Attack: the long account line kept, the naming row missing or out of place under either prefix, or the field not described. */
    @Test
    fun theKitsPasswordStepNamesItsAccountAndItsServerUnderBothPrefixes() {
        val g = QuietLinesMisses("the kit's password step")
        val journey = QuietLinesBed(FakeScene.KIT_NOT_MADE)
        val journeyKit = assertNotNull((journey.faulty.snapshot.entry as? EntryScreen.Kit)?.kit, "the bed: the journey's kit")
        assertEquals(KitStep.NOT_MADE, journeyKit.step, "the bed: the journey's kit is not made")
        // The fake names its server with the app's own name, which the page's own words hold: the server's name is
        // checked on the kits held with a name of their own, below, drawn by the same rows.
        checkKit(g, journey, journey.screens.rows, IphoneKitRows.ENTRY, journeyKit, accountFor(journeyKit.email), "", "the journey's kit")

        val vault = QuietLinesBed(FakeScene.VAULTS)
        vault.faulty.fake.script.kitCommitFails = true
        vault.m.run({ recovery.makeKit(FakeScenes.PASSWORD) })
        vault.seen()
        val vaultKit = assertNotNull(vault.faulty.snapshot.account?.kit, "the bed: a kit with the vault open")
        assertEquals(KitStep.NOT_MADE, vaultKit.step, "the bed: the vault's kit is not made")
        checkKit(g, vault, vault.screens.rows, IphoneKitRows.VAULT, vaultKit, accountFor(vaultKit.email), "", "the vault's kit")

        val cases = listOf(
            Triple("an email with hidden characters, an address with a port", HIDDEN_EMAIL, PORT_ORIGIN),
            Triple("an international name in ASCII", CLEAN_EMAIL, IDN_ORIGIN),
        )
        for ((what, email, origin) in cases) {
            val k = KitScreen(KitReason.NEVER_SAVED, KitStep.NOT_MADE, email, InstanceLabel(NAME, origin, journeyKit.instance.kind, true), emptyList(), 0)
            checkKit(g, journey, journey.kitList(k), IphoneKitRows.ENTRY, k, CLEAN_EMAIL, k.instance.name, what)
        }
        journey.crashes.none()
        vault.crashes.none()
        g.none()
    }

    /** Attack: a hidden character left in the email as shown, as spoken, in the field's description or in the row. */
    @Test
    fun anEmailIsShownSpokenAndDescribedWithEachHiddenCharacterTakenOut() {
        val label = InstanceLabel(NAME, PLAIN_ORIGIN, ServerKind.PUBLIC_SERVER, false)
        val emails = listOf(HIDDEN_EMAIL) + HIDDEN.map { "alex@" + it + "example.com" }
        for (email in emails) {
            val what = visible(email)
            assertEquals(CLEAN_EMAIL, cleanEmail(email), "$what: cleaned")
            for ((how, n) in listOf("naming" to naming(email, label), "promptNaming" to promptNaming(MasterPasswordPrompt(email, label)))) {
                assertEquals(CLEAN_EMAIL, n.account, "$what, $how: the account shown")
                assertEquals("Account, $CLEAN_EMAIL", n.spokenAccount?.shown(), "$what, $how: the account line spoken")
                assertEquals("Server, $PLAIN_ORIGIN", n.spokenServer.shown(), "$what, $how: the server line spoken")
                assertEquals("Account, $CLEAN_EMAIL, Server, $PLAIN_ORIGIN", n.fieldDescription.shown(), "$what, $how: the field's description")
                val row = n.row("case.naming")
                assertEquals("case.naming", row.id, "$what, $how: the row's id")
                assertEquals(CLEAN_EMAIL, row.account, "$what, $how: the row's account")
                assertEquals(PLAIN_ORIGIN, row.origin, "$what, $how: the row's origin")
                assertEquals("Account, $CLEAN_EMAIL", row.spokenAccount?.shown(), "$what, $how: the row's account line spoken")
                assertEquals("Server, $PLAIN_ORIGIN", row.spokenServer.shown(), "$what, $how: the row's server line spoken")
            }
        }
    }

    /** Attack: an email blank once cleaned drawn as an empty account line, spoken, or describing the field. */
    @Test
    fun anEmailBlankOnceCleanedGivesNoAccountLine() {
        val label = InstanceLabel(NAME, PLAIN_ORIGIN, ServerKind.PUBLIC_SERVER, false)
        for (email in listOf(BLANK_EMAIL, " ", "", null)) {
            val what = visible(email)
            for ((how, n) in listOf("naming" to naming(email, label), "promptNaming" to promptNaming(MasterPasswordPrompt(email, label)))) {
                assertNull(n.account, "$what, $how: no account")
                assertNull(n.spokenAccount, "$what, $how: no account line spoken")
                assertEquals("Server, $PLAIN_ORIGIN", n.spokenServer.shown(), "$what, $how: the server line spoken")
                assertEquals("Server, $PLAIN_ORIGIN", n.fieldDescription.shown(), "$what, $how: the field described by the server alone")
                val row = n.row("case.naming")
                assertNull(row.account, "$what, $how: the row's account")
                assertNull(row.spokenAccount, "$what, $how: the row's account line spoken")
                assertEquals(PLAIN_ORIGIN, row.origin, "$what, $how: the row's origin")
            }
        }
    }

    /** Attack: an address with a port, or an international name held in ASCII, changed on its way to the lines. */
    @Test
    fun anAddressWithAPortOrAnInternationalNameIsNamedExactlyAsHeld() {
        for (origin in listOf(PORT_ORIGIN, IDN_ORIGIN)) {
            val n = naming(CLEAN_EMAIL, InstanceLabel(NAME, origin, ServerKind.PUBLIC_SERVER, false))
            assertEquals(origin, n.origin, "$origin: held")
            assertEquals("Server, $origin", n.spokenServer.shown(), "$origin: the server line spoken")
            assertEquals("Account, $CLEAN_EMAIL, Server, $origin", n.fieldDescription.shown(), "$origin: the field's description")
            assertEquals(origin, n.row("case.naming").origin, "$origin: the row's origin")
        }
    }

    private companion object {
        /** A server's name that no address of these cases holds. */
        const val NAME = "Quiet Harbor"
        const val PLAIN_ORIGIN = "https://vault.example.org"
        const val PORT_ORIGIN = "http://vault.example:8443"
        const val IDN_ORIGIN = "https://xn--bcher-kva.example"
        const val CLEAN_EMAIL = "alex@example.com"

        /** The characters hidden in an email that the lines take out, each written as its number. */
        val HIDDEN: List<Char> = listOf(0x202E, 0x2066, 0x200B, 0x2060, 0xFEFF, 0x000A, 0x2028).map { Char(it) }

        /** [CLEAN_EMAIL] with each of [HIDDEN] inside it. */
        val HIDDEN_EMAIL: String =
            "al" + HIDDEN[0] + "ex" + HIDDEN[1] + "@" + HIDDEN[2] + "exa" + HIDDEN[3] + "mple" + HIDDEN[4] + "." + HIDDEN[5] + "co" + HIDDEN[6] + "m"

        /** An email of nothing but hidden characters and a space. */
        val BLANK_EMAIL: String = HIDDEN.joinToString("") + " "
    }
}
