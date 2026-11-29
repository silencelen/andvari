package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.fake.FakeScene
import kotlinx.coroutines.CompletableDeferred
import java.lang.reflect.Modifier
import java.util.IdentityHashMap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/**
 * What the person typed to delete their account (the address, the master password, the code) is held by the model only
 * for as long as the deletion's call is under way: once the call is answered, after a lock, the background, an
 * excursion or the model's end, nothing the model reaches holds any of it.
 */
class IphoneDeletionNoTextTest {
    /** The chain of fields from [root] to the first String equal to one of [targets], not walking into [stop]; null when none. */
    private fun pathTo(root: Any, stop: List<Any>, targets: Set<String>): String? {
        val parent = IdentityHashMap<Any, Pair<Any, String>?>()
        val queue = ArrayDeque<Any>()
        parent[root] = null
        queue.add(root)
        while (queue.isNotEmpty() && parent.size < 400_000) {
            val o = queue.removeFirst()
            if (o is String) {
                if (o in targets) {
                    val chain = ArrayList<String>()
                    var cur: Any? = o
                    while (cur != null) {
                        val p = parent[cur]
                        chain += cur.javaClass.name + (p?.second?.let { ".$it" } ?: "")
                        cur = p?.first
                    }
                    return chain.reversed().joinToString(" -> ")
                }
                continue
            }
            if (stop.any { it === o } || o is CharArray || o is ByteArray || o is Class<*> || o is ClassLoader || o is Thread || o is Number || o is Boolean || o is Enum<*>) continue
            val next = ArrayList<Pair<String, Any>>()
            val c = o.javaClass
            if (c.isArray) {
                if (!c.componentType.isPrimitive) (o as Array<*>).forEachIndexed { i, v -> if (v != null) next += "[$i]" to v }
            } else {
                if (o is Collection<*>) runCatching { o.forEach { if (it != null) next += "elem" to it } }
                if (o is Map<*, *>) runCatching { o.forEach { (k, v) -> if (k != null) next += "key" to k; if (v != null) next += "val" to v } }
                var k: Class<*>? = c
                while (k != null && k != Any::class.java) {
                    for (f in k.declaredFields) {
                        if (Modifier.isStatic(f.modifiers) || f.type.isPrimitive) continue
                        val v = try {
                            f.isAccessible = true
                            f.get(o)
                        } catch (e: Exception) {
                            null
                        }
                        if (v != null) next += "(${k.simpleName}.${f.name})" to v
                    }
                    k = k.superclass
                }
            }
            for ((name, v) in next) if (!parent.containsKey(v)) {
                parent[v] = o to name
                queue.add(v)
            }
        }
        return null
    }

    /** Made at run time, so that no constant of the fake or of the case is the same object or text. */
    private fun typed(tag: String): String = buildString { append("typed-"); append(tag); append('-'); append(System.nanoTime()) }

    /**
     * Attack: the person types their address, master password and code to delete the account, and while the server's
     * answer is awaited the vault locks, the app goes to the background or on an excursion, or the model ends. The
     * texts outlive the deletion in something the model keeps (a closed ask, a kept block, a job of its scope), and a
     * later reader of the app's memory finds the master password. Once the call is answered, on every road, nothing
     * the model reaches holds any of the three texts. (While the call is under way, the call itself holds them: the
     * bed finds them then.)
     */
    @Test
    fun theDeletionsTypedTextsAreHeldNoLongerThanItsCall() {
        val roads = listOf<Pair<String, (IphoneTrustModel) -> Unit>>(
            "the person's lock" to { m -> m.lock() },
            "the background" to { m -> m.backgrounded() },
            "an excursion" to { m -> m.wentAway() },
            "the model's end" to { m -> m.close() },
        )
        val left = LinkedHashMap<String, String>()
        for ((road, act) in roads) {
            val api = Ends(fake(FakeScene.DELETION))
            val m = model(api)
            val screen = assertNotNull(api.snapshot.account?.deletion)
            val email = typed("address@x.test")
            val password = typed("master-password")
            val code = typed("code")
            api.hold = CompletableDeferred()
            m.deleteAccount(screen, email, password, code)
            assertEquals(1, api.count("delete"), "$road: the bed: the deletion is under way")
            val targets = setOf(email, password, code)
            assertNotNull(pathTo(m, listOf(api, api.fake), targets), "$road: the bed finds the typed texts while the call is under way")
            act(m)
            api.release()
            if (road != "the model's end") m.onSnapshot(api.snapshot)
            pathTo(m, listOf(api, api.fake), targets)?.let { left[road] = it }
        }
        assertEquals(emptyMap(), left, "nothing the model reaches holds a typed text once the deletion is answered")
    }
}
