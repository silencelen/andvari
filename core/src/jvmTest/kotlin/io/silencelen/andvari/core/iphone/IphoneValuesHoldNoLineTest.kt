package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.ServerKind
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.client.items.VaultAccess
import io.silencelen.andvari.core.client.items.VaultStanding
import io.silencelen.andvari.core.crypto.KeysGoneException
import kotlinx.coroutines.launch
import java.lang.reflect.Modifier
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Nothing a server sends becomes a line on the iPhone's model: its values hold engine values and its own enum only. */
class IphoneValuesHoldNoLineTest {
    /** Every value type the model hands a screen, over all its evenings. */
    private val valueTypes: List<Class<*>> = listOf(
        ModelLine::class.java, SaidSection::class.java, Place::class.java, Words::class.java, Said::class.java,
        WentWrong::class.java, KitRefusal::class.java, LinkActKind::class.java, LinkAct::class.java, NameAsk::class.java,
        SignOutStep::class.java, SignOutAskState::class.java, ForgetUnknownAsk::class.java,
    )

    private fun instanceFields(c: Class<*>) = c.declaredFields.filter { !Modifier.isStatic(it.modifiers) && !it.isSynthetic }

    /**
     * Attack: a value type of the model holds a sentence (a `String` a screen would show), which the model could fill
     * from a served answer. Of all their fields, exactly two are text, and neither is a line: a vault's id, never shown,
     * and what the person typed into the name's field. The check finds text fields where there are any: it finds those.
     */
    @Test
    fun noValueTypeOfTheModelHoldsAString() {
        val text = valueTypes.flatMap { c -> instanceFields(c).filter { CharSequence::class.java.isAssignableFrom(it.type) }.map { "${c.simpleName}.${it.name}" } }
        assertEquals(setOf("WentWrong.vaultId", "NameAsk.typed"), text.toSet(), "the only text: an id and the person's own")
        for (c in valueTypes.filter { it.isEnum }) assertTrue(instanceFields(c).isEmpty(), "${c.simpleName} carries no field: no gloss, no words")
        // No field holds a list or a map of text either, nor any type outside the engine's, the model's and plain values.
        // The one untyped field is the engine's journey a said line goes with (EntryScreen.journey, compared by identity):
        // this test pins that it is the only one. The walk below meets no screen with a journey, so it never sees that
        // field set; it checks the fields it does meet.
        val untyped = ArrayList<String>()
        for (c in valueTypes) for (f in instanceFields(c)) {
            val t = f.type
            if (t == Any::class.java) {
                untyped += "${c.simpleName}.${f.name}"
                continue
            }
            val known = t.isPrimitive || t == String::class.java || t.isEnum || t == List::class.java || t == kotlin.reflect.KClass::class.java ||
                t.name.startsWith("io.silencelen.andvari.core.app.") || t.name.startsWith("io.silencelen.andvari.core.iphone.")
            assertTrue(known, "${c.simpleName}.${f.name}: ${t.name}")
        }
        assertEquals(listOf("Said.journey"), untyped, "the only untyped field: the journey a said line goes with")
        assertEquals(listOf("shares"), valueTypes.flatMap { c -> instanceFields(c).filter { it.type == List::class.java }.map { it.name } }, "the one list: the engine's share choices")
    }

    /**
     * Attack: what the fake's server serves (its name, a vault's name, an account's name, an exception's message) ends
     * up in a value the model hands a screen. A walk through the spine's answers, overtakings, faults and links gathers
     * every [Said] and [WentWrong] the model handed; none holds a served string in a field of its own, and every field
     * holds an engine value or one of the model's.
     */
    @Test
    fun nothingTheFakeServesBecomesALine() {
        val served = listOf("SERVED-NAME-7f3a", "SERVED-VAULT-91c2", "SERVED-FAULT-44d0")
        val crashes = Crashes()
        val api = fake(FakeScene.LOCKED)
        val m = model(api, crashes)
        val saids = ArrayList<Said>()
        val wrongs = ArrayList<WentWrong>()
        crashes.scope.launch { m.said.collect { if (it != null) saids += it } }
        crashes.scope.launch { m.wentWrong.collect { if (it != null) wrongs += it } }

        m.run({ unlock(assertNotNull(snapshot.locked), "wrong") })
        m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
        val fc = assertNotNull(api.fakeContent)
        fc.addSharedVault("vault-served", served[1], VaultAccess.ROLE_OWNER, VaultStanding.VERIFIED)
        assertEquals(served[1], assertNotNull(m.content.value).vaultName("vault-served"), "the bed serves it: the content shows the vault's name")
        val friends = api.script.addServer("https://vault.friends.example", served[0], ServerKind.PRIVATE_SERVER)
        m.openLink(api.script.connectInvite(friends, served[0]))
        m.run<io.silencelen.andvari.core.app.PlainResult>({ throw IllegalStateException(served[2]) })
        m.fault("vault-served")
        api.script.forceNext(io.silencelen.andvari.core.app.VaultActionResult.NOT_ALLOWED)
        m.run({ vaults.createVault(served[1]) })
        m.run<io.silencelen.andvari.core.app.PlainResult>({ throw KeysGoneException(served[2]) })
        m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        m.run({ signOut() })
        assertIs<EntryScreen.FirstRun>(api.snapshot.entry)
        crashes.none()

        assertTrue(saids.size >= 4, "the walk handed answers: ${saids.size}")
        assertTrue(wrongs.isNotEmpty(), "and a fault above the screen")
        assertTrue(saids.any { it.words.own == ModelLine.LOCK_OVERTOOK } && saids.any { it.words.own == ModelLine.WENT_WRONG })
        for (v in saids + wrongs + saids.map { it.words } + saids.map { it.place }) {
            for (f in instanceFields(v.javaClass)) {
                f.isAccessible = true
                val value = f.get(v) ?: continue
                if (value is String) {
                    assertTrue(value !in served && served.none { it in value }, "${v.javaClass.simpleName}.${f.name} holds a served string")
                    assertEquals("vault-served", value, "the only text a walk can meet: the vault's id the test named")
                } else {
                    val n = value.javaClass.name
                    val known = value is Number || value is Boolean || value is kotlin.reflect.KClass<*> || n.startsWith("io.silencelen.andvari.core.app.") ||
                        n.startsWith("io.silencelen.andvari.core.iphone.")
                    assertTrue(known, "${v.javaClass.simpleName}.${f.name}: $n")
                }
            }
        }
    }
}
