package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.OpenedInvite
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.flow.StateFlow
import java.lang.reflect.Modifier
import java.util.IdentityHashMap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The name asked before a link is the person's own text, the one text a value of the model may carry
 * ([NameAsk.typed]). It is held there only, for the field, and goes with the ask: at the lock, and on every way out.
 */
class IphoneNameAskNoTextTest {
    private val typed = " Ada "

    /**
     * Every text the model reaches through its own fields: its flows' values, its own values and asks, lists and arrays;
     * not the engine behind it (which keeps the name once the person gave it), nor the kit's hold (chars of its own).
     */
    private fun textsHeldBy(m: IphoneTrustModel): List<String> {
        val seen = IdentityHashMap<Any, Unit>()
        val texts = ArrayList<String>()
        fun walk(o: Any?, depth: Int) {
            if (o == null || depth > 12 || seen.containsKey(o)) return
            seen[o] = Unit
            when (o) {
                is String -> texts += o
                is CharArray -> texts += String(o)
                is StateFlow<*> -> walk(o.value, depth + 1)
                is Collection<*> -> o.forEach { walk(it, depth + 1) }
                is Array<*> -> o.forEach { walk(it, depth + 1) }
                is Enum<*> -> Unit
                else -> {
                    if (o !== m && !o.javaClass.name.startsWith("io.silencelen.andvari.core.iphone.")) return
                    var c: Class<*>? = o.javaClass
                    while (c != null && !c.name.startsWith("java.")) {
                        for (f in c.declaredFields) {
                            if (Modifier.isStatic(f.modifiers)) continue
                            if (o === m && f.name in setOf("api", "scope", "kitHold", "joinBase")) continue
                            f.isAccessible = true
                            walk(f.get(o), depth + 1)
                        }
                        c = c.superclass
                    }
                }
            }
        }
        walk(m, 0)
        return texts
    }

    private fun holdsTyped(m: IphoneTrustModel) = textsHeldBy(m).any { typed in it }

    /** The name ask on show with a refused name typed into it, which the bed finds held. */
    private fun asked(scene: FakeScene = FakeScene.VAULTS, clock: HandClock = HandClock()): Pair<Ends, IphoneTrustModel> {
        val api = Ends(fake(scene))
        val m = model(api, clock = clock.read)
        val origin = assertNotNull(api.snapshot.instance).label.origin
        assertNotNull(api.fake.script.server(origin)).accounts.values.single { it.email.equals(FakeScenes.EMAIL, ignoreCase = true) }.nameHere = null
        val act = if (scene == FakeScene.OPENED_CONNECT) LinkAct.connect(api.snapshot.account?.opened as OpenedInvite.Connect) else LinkAct.makeConnectLink(emptyList(), 60)
        m.linkAct(act)
        m.giveOwnName(typed)
        assertEquals(CopyKey.LINK_NAME_NOT_A_NAME, assertNotNull(m.nameAsk.value).refused)
        assertEquals(typed, m.nameAsk.value?.typed)
        assertTrue(holdsTyped(m), "the bed finds the typed text in the ask")
        return api to m
    }

    /**
     * Attack (P6): the person's typed name outlives the ask, in a flow, a kept act or a line said. On every way out (the
     * person's cancel, the lock by the person, by the idle window, the background, the app going away, the model's end,
     * another ask, the link it was for put away, the name given) the ask is gone and nothing the model holds carries the
     * text; nothing said holds it either, a line being a value with no text.
     */
    @Test
    fun theTypedNameIsHeldOnlyByTheAskAndGoesOnEveryWayOut() {
        val roads: List<Pair<String, () -> Pair<Ends, IphoneTrustModel>>> = listOf(
            "cancel" to { asked().also { (_, m) -> m.dropNameAsk() } },
            "the person's lock" to { asked().also { (_, m) -> m.act { lock() } } },
            "the idle lock" to {
                val clock = HandClock()
                asked(clock = clock).also { (api, m) ->
                    clock.now += m.autoLockMs() + 1
                    m.tick()
                    assertEquals(AppPhase.LOCKED, api.snapshot.phase)
                }
            },
            "the background" to { asked().also { (_, m) -> m.backgrounded() } },
            "the app went away" to { asked().also { (_, m) -> m.wentAway() } },
            "the model ended" to { asked().also { (_, m) -> m.close() } },
            "another ask" to { asked().also { (_, m) -> m.signOutAsk().open() } },
            "the link put away" to {
                asked(FakeScene.OPENED_CONNECT).also { (api, m) ->
                    m.act { links.dismissOpened() }
                    m.onSnapshot(api.snapshot)
                }
            },
            "the name given" to { asked().also { (_, m) -> m.giveOwnName("Ada L") } },
        )
        for ((road, run) in roads) {
            val (_, m) = run()
            assertNull(m.nameAsk.value, "$road: the ask is gone")
            assertFalse(holdsTyped(m), "$road: nothing the model holds carries the typed text")
            assertNull(m.said.value?.words?.own, "$road: no line of the model's own")
        }
    }
}
