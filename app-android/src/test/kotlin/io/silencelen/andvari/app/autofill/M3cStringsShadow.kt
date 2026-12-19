package io.silencelen.andvari.app.autofill

import android.content.res.Resources
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.RealObject
import org.robolectric.annotation.Resetter
import org.robolectric.shadows.ShadowResources
import org.robolectric.util.reflector.Direct
import org.robolectric.util.reflector.ForType
import org.robolectric.util.reflector.Reflector.reflector
import org.w3c.dom.Element
import java.lang.reflect.Modifier
import javax.xml.parsers.DocumentBuilderFactory

/**
 * A rig shadow for the ask tests only (applied with @Config(shadows=)): app-android's unit tests run without merged
 * resources, so a material3 dialog cannot get its library words (its pane title is an m3c_* string, its text field reads
 * compose-ui's default_error_message) and throws Resources$NotFoundException.
 *
 * The ANSWERED ids are exactly: material3's R.string fields named m3c_*, gathered by reflection, plus the compose-ui
 * R.string fields named one by one in [COMPOSE_UI_NAMED]. Every other id goes to the real Resources.getText untouched,
 * so a missing app string, or a compose-ui string not named here, still throws.
 *
 * The TEXT comes only from the checked-in fixture [FIXTURE] (a test classpath resource), parsed with the JDK XML parser
 * and decoded as Android decodes a string resource. Any mismatch between R, the answered ids and the fixture fails red;
 * there is no fallback text. It extends Robolectric's own ShadowResources, so everything that one does stays.
 */
@Implements(Resources::class)
class M3cStringsShadow : ShadowResources() {
    @RealObject
    private lateinit var real: Resources

    @Implementation
    protected fun getText(id: Int): CharSequence {
        val name = answeredIds()[id] ?: return reflector(ResourcesReflector::class.java, real).getText(id)
        return texts()[name] ?: throw AssertionError("rig: the answered id $name has no entry in $FIXTURE")
    }

    @ForType(Resources::class)
    interface ResourcesReflector {
        @Direct
        fun getText(id: Int): CharSequence
    }

    companion object {
        /** The checked-in fixture, read from the test classpath. */
        const val FIXTURE = "compose-library-strings.xml"

        /** compose-ui's R.string ids the shadow answers, each NAMED here. Any other compose-ui id passes through. */
        val COMPOSE_UI_NAMED: List<String> = listOf("default_error_message")

        private val m3c: Map<Int, String> by lazy {
            Class.forName("androidx.compose.material3.R\$string").fields
                .filter { Modifier.isStatic(it.modifiers) && it.type == Int::class.javaPrimitiveType && it.name.startsWith("m3c_") }
                .associate { it.getInt(null) to it.name }
        }

        private val named: Map<Int, String> by lazy {
            val r = Class.forName("androidx.compose.ui.R\$string")
            COMPOSE_UI_NAMED.associate { name ->
                val field = try {
                    r.getField(name)
                } catch (e: NoSuchFieldException) {
                    throw AssertionError("rig: compose-ui's R.string has no field $name, which the shadow names", e)
                }
                field.getInt(null) to name
            }
        }

        private val answered: Map<Int, String> by lazy {
            val shared = m3c.keys.intersect(named.keys)
            if (shared.isNotEmpty()) throw AssertionError("rig: ids held by both an m3c_* and a named compose-ui string: $shared")
            m3c + named
        }

        private val text: Map<String, String> by lazy { loadAndCheck() }

        /** material3's R.string ids named m3c_*, each to its field name, read from material3's own R class. */
        fun m3cIds(): Map<Int, String> = m3c

        /** Every id the shadow answers (the m3c_* ids plus the named compose-ui ids), each to its field name. */
        fun answeredIds(): Map<Int, String> = answered

        /** The fixture's text by name, checked against R and the answered set on first use. */
        fun texts(): Map<String, String> = text

        /** Robolectric's own resetter for Resources, which this shadow takes the place of. */
        @Resetter
        @JvmStatic
        fun resetResources() = ShadowResources.reset()

        private fun loadAndCheck(): Map<String, String> {
            val url = M3cStringsShadow::class.java.classLoader?.getResource(FIXTURE)
                ?: throw AssertionError("rig: the fixture $FIXTURE is not on the test classpath")
            val doc = url.openStream().use { DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(it) }
            val root = doc.documentElement
            if (root.tagName != "resources") throw AssertionError("rig: $FIXTURE's root is <${root.tagName}>, not <resources>")
            val fromFixture = LinkedHashMap<String, String>()
            val kids = root.childNodes
            for (i in 0 until kids.length) {
                val node = kids.item(i) as? Element ?: continue
                val name = node.getAttribute("name")
                if (node.tagName != "string" || name.isEmpty()) {
                    throw AssertionError("rig: $FIXTURE holds <${node.tagName} name=\"$name\">; only named <string> entries belong there")
                }
                if (fromFixture.put(name, decode(name, node.textContent)) != null) throw AssertionError("rig: $FIXTURE names $name twice")
            }
            val m3cNoEntry = m3c.values.toSortedSet() - fromFixture.keys
            if (m3cNoEntry.isNotEmpty()) {
                throw AssertionError("rig: material3 m3c_* fields in R with no entry in $FIXTURE (make it again from this build): $m3cNoEntry")
            }
            val answeredNames = answered.values.toSortedSet()
            val answeredNoEntry = answeredNames - fromFixture.keys
            if (answeredNoEntry.isNotEmpty()) throw AssertionError("rig: answered ids with no entry in $FIXTURE: $answeredNoEntry")
            val outside = fromFixture.keys.toSortedSet() - answeredNames
            if (outside.isNotEmpty()) {
                throw AssertionError("rig: $FIXTURE holds names outside the answered set (m3c_* plus $COMPOSE_UI_NAMED): $outside")
            }
            return fromFixture
        }

        /**
         * A string resource's value as Android reads it: trimmed, surrounding double quotes removed, then \' \" \n \t
         * and \\ unescaped. Any other escape fails red rather than being guessed.
         */
        private fun decode(name: String, raw: String): String {
            var s = raw.trim()
            if (s.length >= 2 && s.startsWith('"') && s.endsWith('"')) s = s.substring(1, s.length - 1)
            val out = StringBuilder(s.length)
            var i = 0
            while (i < s.length) {
                val c = s[i]
                if (c != '\\') {
                    out.append(c)
                    i++
                    continue
                }
                if (i + 1 >= s.length) throw AssertionError("rig: $FIXTURE's $name ends in a lone backslash")
                out.append(
                    when (val e = s[i + 1]) {
                        '\'' -> '\''
                        '"' -> '"'
                        '\\' -> '\\'
                        'n' -> '\n'
                        't' -> '\t'
                        else -> throw AssertionError("rig: $FIXTURE's $name holds the escape \\$e, which the shadow does not decode")
                    },
                )
                i += 2
            }
            return out.toString()
        }
    }
}
