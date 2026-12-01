package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.KitDocument
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.lang.reflect.Modifier
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The kit as the iPhone's model holds it, read by reflection, and the clock the model reads. */
class IphoneKitHoldNoTextTest {
    private fun fields(c: Class<*>) = generateSequence(c) { it.superclass }.takeWhile { it != Any::class.java }
        .flatMap { it.declaredFields.asSequence() }.filter { !Modifier.isStatic(it.modifiers) }.onEach { it.isAccessible = true }.toList()

    /** Every object the model reaches through its own fields, its flows' values and the hold's, one level into lists and arrays. */
    private fun reached(m: IphoneTrustModel): List<Any> {
        val out = ArrayList<Any>()
        fun add(v: Any?) {
            when (v) {
                null -> Unit
                is StateFlow<*> -> add(v.value)
                is Array<*> -> { out += v; v.forEach { if (it != null) out += it } }
                is Collection<*> -> v.forEach { if (it != null) out += it }
                else -> out += v
            }
        }
        for (f in fields(IphoneTrustModel::class.java)) add(f.get(m))
        for (f in fields(KitHold::class.java)) add(f.get(m.kitHold))
        return out
    }

    /**
     * Attack: the hold keeps the kit as text (a `String` that cannot be wiped), keeps the engine's document, or some
     * value of the model still carries a group after the wipe. Its fields hold no text at all; while the kit is held,
     * its groups are reachable as chars (the bed), and after the wipe no object the model reaches holds the document, a
     * group as text, or a group's chars.
     */
    @Test
    fun theKitIsHeldAsCharsAndNothingTheModelHoldsCarriesItAfterTheWipe() {
        for (f in fields(KitHold::class.java)) {
            assertFalse(CharSequence::class.java.isAssignableFrom(f.type), "KitHold.${f.name} holds text")
            assertFalse(f.type == KitDocument::class.java, "KitHold.${f.name} keeps the engine's document")
            assertFalse(f.type == List::class.java || f.type == Collection::class.java, "KitHold.${f.name}: a list could hold text")
        }
        val b = KitBed(FakeScene.KIT_REVEAL)
        val kit = assertNotNull(b.kit)
        val doc = assertNotNull(b.fake.kit.kitDocument(kit))
        assertTrue(b.m.kitHold.reveal(kit))
        val groups = doc.groups
        val heldChars = reached(b.m).filterIsInstance<CharArray>().map { it.concatToString() }
        assertTrue(groups.all { it in heldChars }, "the bed: every group is held, as chars")
        assertTrue(reached(b.m).none { it is String && it in groups }, "never as text")

        b.m.act { lock() }
        b.seen()
        val after = reached(b.m)
        assertTrue(after.none { it === doc || it is KitDocument }, "no document")
        assertTrue(after.none { it is String && groups.any { g -> g in it } }, "no group as text")
        assertTrue(after.filterIsInstance<CharArray>().none { a -> groups.any { g -> g in a.concatToString() } }, "no group as chars")
    }

    /**
     * Everything reachable from [root], deeply: fields, lists, maps, arrays, the scope's jobs and the continuations of
     * the work under way. The engine's stand-in ([stop], and every object of its package) is not walked into, except a
     * frame of its own work, which is followed only to the frame that called it: what the stand-in itself keeps is not
     * the model's.
     */
    private fun deeplyReached(root: Any, stop: List<Any>): List<Any> {
        val seen = java.util.IdentityHashMap<Any, Boolean>()
        val out = ArrayList<Any>()
        val queue = ArrayDeque<Any>()
        queue.add(root)
        val frameCaller = Class.forName("kotlin.coroutines.jvm.internal.BaseContinuationImpl").getDeclaredField("completion").also { it.isAccessible = true }
        while (queue.isNotEmpty() && seen.size < 400_000) {
            val o = queue.removeFirst()
            if (seen.put(o, true) != null || stop.any { it === o }) continue
            val c = o.javaClass
            if (c.name.startsWith("io.silencelen.andvari.core.app.fake.")) {
                if (frameCaller.declaringClass.isInstance(o)) frameCaller.get(o)?.let { queue.add(it) }
                continue
            }
            out += o
            if (o is String || o is CharArray || o is ByteArray || o is Class<*> || o is ClassLoader || o is Thread || o is Number || o is Boolean || o is Char || o is Enum<*>) continue
            if (c.isArray) {
                if (!c.componentType.isPrimitive) (o as Array<*>).forEach { if (it != null) queue.add(it) }
                continue
            }
            if (o is Collection<*>) runCatching { o.forEach { if (it != null) queue.add(it) } }
            if (o is Map<*, *>) runCatching { o.forEach { (k, v) -> k?.let { queue.add(it) }; v?.let { queue.add(it) } } }
            if (c.name.startsWith("java.") || c.name.startsWith("jdk.") || c.name.startsWith("sun.")) continue
            for (f in runCatching { fields(c) }.getOrDefault(emptyList())) if (!f.type.isPrimitive) runCatching { f.get(o) }.getOrNull()?.let { queue.add(it) }
        }
        return out
    }

    /**
     * Attack: the groups the person typed back are sent to the engine as text, and the work under way keeps that text
     * until the server answers, so a lock (which wipes the hold) leaves three of the kit's groups readable in memory for
     * as long as a slow or hostile server takes. Once the confirm is under way the model keeps nothing of the typed text:
     * after the lock, and after the answer, nothing it reaches holds a typed group. The bed: while the groups are typed,
     * the walk finds them.
     */
    @Test
    fun theTypedGroupsOfAConfirmUnderWayAreGoneWithTheLock() {
        val b = KitBed(FakeScene.KIT_REVEAL)
        val reveal = assertNotNull(b.kit)
        val doc = assertNotNull(b.fake.kit.kitDocument(reveal))
        assertTrue(b.m.kitHold.reveal(reveal))
        val groups = (0 until b.m.kitHold.groupCount).map { assertNotNull(b.m.kitHold.group(it)).copyOf() }
        b.m.act { kit.proceedToConfirm(reveal) }
        b.seen()
        val confirm = assertNotNull(b.kit)
        b.m.kitHold.startTyping(confirm)
        confirm.groupsToType.forEachIndexed { i, g -> b.m.kitHold.type(confirm, i, groups[g - 1]) }
        val typed = confirm.groupsToType.map { doc.groups[it - 1] }
        fun held(): List<Any> = deeplyReached(b.m, listOf(b.fake, b.api)).filter { o ->
            (o is String && o in typed) || (o is CharArray && o.concatToString().let { s -> typed.any { it in s } })
        }
        assertTrue(held().isNotEmpty(), "the bed: the typed groups are found while they are typed")
        b.fake.script.holdNext()
        b.m.confirmTypedKit(confirm)
        assertTrue(b.fake.script.holding, "the bed: the confirm is under way")
        b.m.act { lock() }
        b.seen()
        assertEquals(emptyList(), held().map { it.javaClass.simpleName }, "after the lock, while the engine's call is under way")
        b.fake.script.releaseHold()
        b.seen()
        assertEquals(emptyList(), held().map { it.javaClass.simpleName }, "after the answer")
    }

    /**
     * Attack: the model reads the time of the system somewhere, beside the clock it is made with, so a test's clock
     * (and the iPhone's clock that counts through sleep) is not the one the lock follows. Its sources name no clock of
     * the system; the scan finds one where there is one (the bed: the engine's sources).
     */
    @Test
    fun theModelReadsTimeOnlyThroughItsClock() {
        val clocks = listOf("currentTimeMillis", "nanoTime", "Clock.System", "TimeSource", "kotlinx.datetime", "NSDate", "Instant.now", "measureTime")
        val dir = File("src/commonMain/kotlin/io/silencelen/andvari/core/iphone")
        val files = dir.listFiles { f -> f.extension == "kt" }.orEmpty().toList()
        assertTrue(files.size >= 6, "the model's sources: ${files.map { it.name }}")
        for (f in files) {
            val code = f.readLines().joinToString("\n") { it.substringBefore("//") }
            for (c in clocks) assertFalse(c in code, "${f.name} reads $c")
        }
        val engine = File("src/commonMain/kotlin/io/silencelen/andvari/core").walkTopDown().filter { it.isFile && it.extension == "kt" }
            .count { f -> clocks.any { it in f.readText() } }
        assertTrue(engine > 0, "the bed: the scan finds a clock where one is read")
        // Two places read it: the lock clock, and the sign-out's second-step hold, which keeps its own reading apart.
        assertEquals(2, File(dir, "IphoneTrustModel.kt").readText().split("monotonicMs()").size - 1, "the two places the model reads its clock")
    }
}
