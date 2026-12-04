package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.CardInput
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.NoteInput
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.client.CardData
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.iphone.IphoneTrustModel.EditField
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The notes in the iPhone's item editor, for a login, a card and a note: the last field, of many lines, starting with
 * the item's present notes read at the ask, saved exactly as typed, and never saved empty where their start was not
 * handed out by this editor.
 */
class IphoneItemNotesFieldTest {
    /** The fake, counting the saves asked of its content and not reading the secret fields of [unread]. */
    private class Reading(val fake: FakeAppApi) : AppApi by fake {
        val saves = ArrayList<String?>()
        val unread = HashSet<SecretField>()
        private var handed: Content? = null

        inner class Content(val inner: VaultContent) : VaultContent by inner {
            override fun revealSecret(itemId: String, field: SecretField): String? =
                if (field in unread) null else inner.revealSecret(itemId, field)

            override suspend fun saveLogin(itemId: String?, input: LoginInput, vaultId: String?): ActionResult {
                saves += itemId
                return inner.saveLogin(itemId, input, vaultId)
            }

            override suspend fun saveCard(itemId: String?, input: CardInput, vaultId: String?): ActionResult {
                saves += itemId
                return inner.saveCard(itemId, input, vaultId)
            }

            override suspend fun saveNote(itemId: String?, input: NoteInput, vaultId: String?): ActionResult {
                saves += itemId
                return inner.saveNote(itemId, input, vaultId)
            }
        }

        override val content: VaultContent?
            get() {
                val c = fake.content ?: return null
                val h = handed
                return if (h != null && h.inner === c) h else Content(c).also { handed = it }
            }
    }

    private class Bed {
        val crashes = Crashes()
        val api = Reading(fake(FakeScene.VAULTS))
        val m: IphoneTrustModel = model(api, crashes, HandClock(1_000L).read)
        val screens = IphoneScreens(m, crashes.scope, {})
        val actions = IphoneActions(m)
        val v = FakeVaultContent.PERSONAL_VAULT_ID
        val login: String
        val bare: String
        val card: String
        val note: String

        init {
            val f = fake()
            login = f.seed(
                v,
                ItemDoc(type = "login", name = "Bank", notes = NOTES, favorite = true, login = LoginData("rowan-k", "k9-held-word", listOf("https://bank.example"))),
            )
            bare = f.seed(v, ItemDoc(type = "login", name = "Bare", login = LoginData(null, null, emptyList())))
            card = f.seed(v, ItemDoc(type = "card", name = "Visa", notes = NOTES, card = CardData(number = "4111111111111111", expMonth = "07", expYear = "2031")))
            note = f.seedNote(v, "Plans", NOTES)
            seen()
        }

        val kinds: List<String> get() = listOf(login, card, note)

        fun fake(): FakeVaultContent = assertNotNull(api.fake.fakeContent, "the bed: the vault is open")
        fun seen() = m.onSnapshot(api.snapshot)
        fun rows(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        fun ids(): List<String> = rows().map { it.id }.filter { !it.startsWith("frame.") }
        fun row(id: String): IphoneRow = rows().single { it.id == id }

        fun open(id: String) {
            if (m.itemOnShow.value != null) actions.closeItem()
            assertIs<IphoneRow.Many>(row(IphoneVaultRows.ITEMS)).entries.single { it.id == id }.tap.press(emptyMap())
            assertEquals(id, m.itemOnShow.value?.itemId, "the bed: the page of $id")
        }

        fun edit(item: String): Long {
            assertIs<IphoneRow.Press>(row("$EDIT$item")).tap.press(emptyMap())
            return assertNotNull(m.itemOnShow.value?.editor, "the bed: an editor stands").number
        }

        fun input(n: Long, field: String): IphoneRow.Input = assertIs(row("$EDIT$n.$field"))
        fun start(n: Long, field: String): IphoneStartTap = assertNotNull(input(n, field).start, "the bed: $field has a start")
        fun marks(): Set<EditField> = assertNotNull(m.itemOnShow.value?.editor, "the bed: an editor stands").handedOut.toSet()

        /** The save press of the editor [n] tapped with [typed]; every input it names as one that may be empty gets the empty text unless typed. */
        fun save(n: Long, name: String, typed: Map<String, String>) {
            val p = assertIs<IphoneRow.Press>(row("$EDIT$n.save"))
            val empty = p.mayBeEmpty.associateWith { "" }
            p.tap.press(mapOf("$EDIT$n.name" to name) + empty + typed.mapKeys { "$EDIT$n.${it.key}" })
        }

        fun leave(n: Long) {
            assertIs<IphoneRow.Back>(row("$EDIT$n.back")).tap.press(emptyMap())
            assertIs<IphoneRow.Ask>(row("$EDIT$n.leave.ask")).yes.tap.press(emptyMap())
            assertNull(m.itemOnShow.value?.editor, "the bed: the editor closed")
        }

        /** Every value of the item but its name and time, its secrets read from the engine. */
        fun view(item: String): Map<String, Any?> {
            val f = fake()
            val d = assertNotNull(f.itemDetail(item), "the bed: the item stands")
            return mapOf(
                "password" to f.revealSecret(item, SecretField.PASSWORD).orEmpty(),
                "totp" to f.revealSecret(item, SecretField.TOTP_SECRET).orEmpty(),
                "number" to f.revealSecret(item, SecretField.CARD_NUMBER).orEmpty(),
                "code" to f.revealSecret(item, SecretField.CARD_CODE).orEmpty(),
                "notes" to f.revealSecret(item, SecretField.NOTES).orEmpty(),
                "rest" to d.copy(name = "", updatedAt = 0L, hasNotes = false),
            )
        }

        fun nameOf(item: String): String = assertNotNull(fake().itemDetail(item)).name
    }

    private companion object {
        const val EDIT = "vault.item.edit."
        const val NOTES = "k9-one\nk9-two\nk9-three"
        val LOGIN = listOf("username", "password", "address", "totp")
        val CARD = listOf("cardholder", "cardNumber", "expMonth", "expYear", "cardCode", "postalCode")
    }

    // ---- 1. drawn ----

    /** Attack: the notes missing for a kind, not last, of one line, learned, echoed, with no start, or not named by the save. */
    @Test
    fun drawnLastForEveryKind() {
        val b = Bed()
        for (item in b.kinds) {
            b.open(item)
            val n = b.edit(item)
            val ids = b.ids()
            val at = ids.indexOf("$EDIT$n.notes")
            assertTrue(at > 0, "$item: the notes stand")
            val next = ids.first { it == "$EDIT$n.save" || it.startsWith("${IphoneItemEditRows.EDITOR}.$n.") }
            assertEquals(next, ids.getOrNull(at + 1), "$item: the notes directly before the files, or else the save")
            val input = b.input(n, "notes")
            assertEquals(IphoneInputKind.NO_LEARN, input.kind, item)
            assertTrue(input.lines, "$item: many lines")
            assertEquals(IphonePlaceholder.ITEM_NOTES, assertIs<IphoneText.Ph>(input.label).placeholder, item)
            assertFalse(input.echo, "$item: not echoed")
            assertNotNull(input.start, "$item: a start")
            val p = assertIs<IphoneRow.Press>(b.row("$EDIT$n.save"))
            assertEquals(listOf("$EDIT$n.name"), p.sends)
            val fields = when (item) {
                b.login -> LOGIN + "notes"
                b.card -> CARD + "notes"
                else -> listOf("notes")
            }
            assertEquals(fields.map { "$EDIT$n.$it" }, p.mayBeEmpty, item)
            b.leave(n)
        }
        b.crashes.none()
    }

    // ---- 2. the start ----

    /** Attack: the lines joined or trimmed, the start read at the build, filled for an item without notes, answered after leaving or in a later editor. */
    @Test
    fun startAnswersThePresentNotesAtTheAsk() {
        val b = Bed()
        for (item in b.kinds) {
            b.open(item)
            val n = b.edit(item)
            val tap = b.start(n, "notes")
            assertEquals(NOTES, tap.start(), "$item: three lines")
            assertTrue(EditField.NOTES in b.marks(), "$item: marked")
            b.leave(n)
            assertNull(tap.start(), "$item: after the leaving yes")
            val k = b.edit(item)
            assertNull(tap.start(), "$item: in a later editor")
            assertTrue(b.marks().isEmpty(), "$item: the later editor holds no mark")
            b.leave(k)
        }
        // Read at the ask: notes changed after the build are answered as they are now.
        b.open(b.login)
        val n = b.edit(b.login)
        val tap = b.start(n, "notes")
        b.api.unread += SecretField.NOTES
        assertNull(tap.start(), "read at the ask, not at the build")
        b.api.unread -= SecretField.NOTES
        b.leave(n)
        b.open(b.bare)
        val k = b.edit(b.bare)
        assertEquals("", b.start(k, "notes").start(), "no notes: the empty text")
        assertTrue(EditField.NOTES in b.marks(), "the empty start is handed out")
        b.crashes.none()
    }

    // ---- 3. as typed ----

    /** Attack: line breaks trimmed or changed, another value lost with the notes. */
    @Test
    fun savedExactlyAsTyped() {
        val typed = "\nk9-first\n\nk9-second\n"
        for (pick in 0 until 3) {
            val b = Bed()
            val item = b.kinds[pick]
            val before = b.view(item)
            val name = b.nameOf(item)
            b.open(item)
            val n = b.edit(item)
            assertEquals(NOTES, b.start(n, "notes").start())
            b.save(n, name, mapOf("notes" to typed))
            assertEquals(listOf<String?>(item), b.api.saves, "$item: saved")
            assertEquals(before + ("notes" to typed), b.view(item), "$item: the notes alone changed")
            assertEquals(name, b.nameOf(item))
            b.crashes.none()
        }
    }

    // ---- 4. never saw it, never lost it ----

    /** Attack: empty notes whose start was never handed out saved over the notes; asked and emptied not saved; typed and never asked dropped. */
    @Test
    fun notesNeverStartedAreNeverSavedEmpty() {
        for (pick in 0 until 3) {
            // Never asked, sent empty: the notes stand.
            val b = Bed()
            val item = b.kinds[pick]
            val before = b.view(item)
            b.open(item)
            val n = b.edit(item)
            b.save(n, b.nameOf(item), mapOf("notes" to ""))
            assertEquals(listOf<String?>(item), b.api.saves, "$item: saved")
            assertEquals(before, b.view(item), "$item: the notes stand")
            b.crashes.none()

            // Asked, sent back empty: the notes are gone.
            val c = Bed()
            val was = c.view(item)
            c.open(item)
            val k = c.edit(item)
            assertEquals(NOTES, c.start(k, "notes").start())
            c.save(k, c.nameOf(item), mapOf("notes" to ""))
            assertEquals(listOf<String?>(item), c.api.saves, "$item: saved")
            assertEquals(was + ("notes" to ""), c.view(item), "$item: the notes emptied")
            c.crashes.none()

            // Typed, never asked: the text is saved.
            val d = Bed()
            val held = d.view(item)
            d.open(item)
            val j = d.edit(item)
            d.save(j, d.nameOf(item), mapOf("notes" to "k9-new"))
            assertEquals(listOf<String?>(item), d.api.saves, "$item: saved")
            assertEquals(held + ("notes" to "k9-new"), d.view(item), "$item: the typed text")
            d.crashes.none()
        }
    }

    // ---- 5. notes that cannot be read at the ask ----

    /** Attack: unreadable notes answered empty and marked; a mark kept after a later ask could not read the value. */
    @Test
    fun aStartNotReadMarksNothingAndTakesAMarkOff() {
        for (pick in 0 until 3) {
            for (readableAtSave in listOf(true, false)) {
                val b = Bed()
                val item = b.kinds[pick]
                val before = b.view(item)
                b.open(item)
                val n = b.edit(item)
                b.api.unread += SecretField.NOTES
                assertNull(b.start(n, "notes").start(), "$item: null")
                assertTrue(b.marks().isEmpty(), "$item: not marked")
                if (readableAtSave) b.api.unread -= SecretField.NOTES
                b.save(n, b.nameOf(item), emptyMap())
                if (readableAtSave) {
                    assertEquals(listOf<String?>(item), b.api.saves)
                    assertEquals(before, b.view(item), "$item: read anew, the notes stand")
                } else {
                    assertTrue(b.api.saves.isEmpty(), "$item: nothing saved")
                    assertEquals(ModelLine.VAULT_WENT_WRONG, ownSaid(b.api, b.m), "$item: the model's line")
                    assertEquals(n, b.m.itemOnShow.value?.editor?.number, "$item: the editor stands")
                    assertEquals(before, b.view(item))
                }
                b.crashes.none()
            }
        }
        // Handed out at a first ask, not readable at a second: the mark is gone and an empty save keeps the value.
        for ((secret, field) in listOf(SecretField.NOTES to "notes", SecretField.PASSWORD to "password")) {
            for (pick in if (field == "notes") 0 until 3 else 0 until 1) {
                val b = Bed()
                val item = b.kinds[pick]
                val edit = if (field == "notes") EditField.NOTES else EditField.PASSWORD
                val before = b.view(item)
                b.open(item)
                val n = b.edit(item)
                val tap = b.start(n, field)
                assertNotNull(tap.start(), "$item $field: the first ask")
                assertTrue(edit in b.marks(), "$item $field: marked")
                b.api.unread += secret
                assertNull(tap.start(), "$item $field: the second ask")
                assertFalse(edit in b.marks(), "$item $field: the mark is gone")
                b.api.unread -= secret
                b.save(n, b.nameOf(item), emptyMap())
                assertEquals(listOf<String?>(item), b.api.saves, "$item $field: saved")
                assertEquals(before, b.view(item), "$item $field: the value stands")
                b.crashes.none()
            }
        }
    }

    // ---- 6. ids, scenes, nothing held ----

    /** Attack: an id twice, a scene that no longer builds, the notes kept in the editor's hold or a row. */
    @Test
    fun idsScenesAndNothingHeld() {
        val b = Bed()
        for (item in b.kinds + b.bare) {
            b.open(item)
            val n = b.edit(item)
            b.start(n, "notes").start()
            assertEquals(b.ids().toSet().size, b.ids().size, "$item: no id twice")
            val page = assertNotNull(b.m.itemOnShow.value)
            assertFalse(page.toString().contains("k9-two"), "$item: the page's hold")
            assertFalse(assertNotNull(page.editor).toString().contains("k9-two"), "$item: the editor's hold")
            assertTrue(b.rows().none { it.toString().contains("k9-two") }, "$item: no row")
            assertIs<IphoneRow.Back>(b.row("$EDIT$n.back")).tap.press(emptyMap())
            assertEquals(b.ids().toSet().size, b.ids().size, "$item with the question: no id twice")
            assertIs<IphoneRow.Ask>(b.row("$EDIT$n.leave.ask")).yes.tap.press(emptyMap())
        }
        for (scene in FakeScene.entries) {
            val c = Crashes()
            val m = model(fake(scene), c)
            assertTrue(IphoneScreens(m, c.scope, {}).rows.rows.isNotEmpty(), "$scene builds")
            c.none()
        }
        b.crashes.none()
    }

    // ---- 7. a line break at each end ----

    /** Attack: the notes trimmed at the start, at the save or in the engine's read-back. */
    @Test
    fun notesThatBeginAndEndWithALineBreakStandAsTheyAre() {
        val text = "\nk9-edge-one\nk9-edge-two\n"
        val b = Bed()
        val item = b.fake().seedNote(b.v, "Edges", text)
        b.seen()
        assertEquals(text, b.fake().revealSecret(item, SecretField.NOTES), "the bed: stored with both breaks")
        val before = b.view(item)
        b.open(item)
        val n = b.edit(item)
        val start = b.start(n, "notes").start()
        assertEquals(text, start, "the start, character for character")
        b.save(n, "Edges", mapOf("notes" to assertNotNull(start)))
        assertEquals(listOf<String?>(item), b.api.saves, "saved")
        assertEquals(before, b.view(item), "stored unchanged")
        assertEquals(text, b.fake().revealSecret(item, SecretField.NOTES))
        b.crashes.none()
    }
}
