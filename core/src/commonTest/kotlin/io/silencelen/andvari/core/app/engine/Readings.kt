package io.silencelen.andvari.core.app.engine

/**
 * What a screen read at each step of a sequence, in order: a test walks the engine and the fake through the same sequence
 * and compares their readings. `readings += x` adds [x] as one reading, a list included (the member wins over the
 * standard library's `+=` for a collection, which would add a list's elements one by one).
 *
 * It is a list by delegation, not by extending a list class: `ArrayList` is open on the JVM but final in Kotlin/Native,
 * where the tests are compiled for the iPhone simulator too. Delegation does not forward `equals`, `hashCode` and
 * `toString`, so the class gives all three as a list does: it equals any list of the same content in the same order
 * (another [Readings] or a plain list, in both directions, since a plain list's `equals` accepts any list), its hash code
 * is the list hash code of its content, and it prints as its content does.
 */
internal class Readings private constructor(private val items: MutableList<Any?>) : MutableList<Any?> by items {
    constructor() : this(ArrayList())

    operator fun plusAssign(reading: Any?) {
        items.add(reading)
    }

    override fun equals(other: Any?): Boolean = other === this || (other is List<*> && items == other)

    override fun hashCode(): Int = items.hashCode()

    override fun toString(): String = items.toString()
}
