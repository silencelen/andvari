package android.os

/** Stands in for the platform's trace class on the JVM, whose native part does not exist there; the Compose runtime calls it. */
object Trace {
    @JvmStatic fun beginSection(sectionName: String) {}
    @JvmStatic fun endSection() {}
    @JvmStatic fun isEnabled(): Boolean = false
}
