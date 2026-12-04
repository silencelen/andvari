package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.EntryApi
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.LockedScreen
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import kotlin.coroutines.Continuation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The shape of the iPhone's plain calls ([IphoneActions]) as Swift receives it, read by reflection: a suspending
 * method, a default argument, two methods of one name or a name Swift's memory rules read as "returns a new object"
 * would each reach Swift in a form its screens cannot call as written. And every thing a person can do on the first
 * screens the contract offers has its method, so that a member added to the contract later turns this red.
 *
 * JVM only: it uses Java reflection.
 */
class IphoneActionsShapeTest {
    private val layer = IphoneActions::class.java

    /**
     * An internal function is public in the bytecode under its own name with the module's suffix after a dollar sign;
     * Swift never sees it. Only that suffix is left out: a public member whose name holds a dollar sign for another
     * reason is still a call Swift can make.
     */
    private val public: List<Method> = layer.declaredMethods.filter { Modifier.isPublic(it.modifiers) && !it.isSynthetic && !it.name.endsWith("\$andvari_core") }

    /** The name Swift sees: a getter's property name, or the method's own. */
    private fun swiftName(m: Method): String =
        if (m.name.startsWith("get") && m.name.length > 3 && m.parameterCount == 0) m.name.substring(3).replaceFirstChar { it.lowercase() } else m.name

    @Test
    fun noMethodSuspendsTakesADefaultOrSharesAName() {
        assertTrue(public.isNotEmpty(), "the bed: the layer's methods are read")
        val suspending = public.filter { m -> m.parameterTypes.any { Continuation::class.java.isAssignableFrom(it) } }
        assertEquals(emptyList(), suspending.map { it.name }, "no method suspends")
        val defaults = layer.declaredMethods.filter { it.name.contains("\$default") }
        assertEquals(emptyList(), defaults.map { it.name }, "no default argument")
        val twice = public.groupBy { it.name }.filterValues { it.size > 1 }.keys
        assertEquals(emptySet(), twice, "no two methods share a name")
        val swiftTwice = public.groupBy { swiftName(it) }.filterValues { it.size > 1 }.keys
        assertEquals(emptySet(), swiftTwice, "no method shares a name with a getter")
    }

    @Test
    fun noNameBeginsAsSwiftsMemoryRulesReadAnOwnedObject() {
        val forbidden = listOf("new", "copy", "init", "alloc", "mutableCopy")
        val bad = public.flatMap { listOf(it.name, swiftName(it)) }.filter { n -> forbidden.any { n.startsWith(it) } }
        assertEquals(emptyList(), bad, "no name with a forbidden beginning")
    }

    @Test
    fun theLayerHoldsNothingButTheModel() {
        val fields = layer.declaredFields.filter { !Modifier.isStatic(it.modifiers) }
        assertEquals(listOf(IphoneTrustModel::class.java), fields.map { it.type }, "one field: ${fields.map { it.name }}")
        assertEquals(emptyList(), layer.declaredFields.filter { Modifier.isStatic(it.modifiers) }.map { it.name }, "nothing static either")
    }

    @Test
    fun everyThingAPersonCanDoOnTheFirstScreensHasItsMethod() {
        val screens = setOf(
            EntryScreen.FirstRun::class.java, EntryScreen.SignInChoice::class.java, EntryScreen.SignInServer::class.java,
            EntryScreen.SignIn::class.java, EntryScreen.LinkRequired::class.java, EntryScreen.TrustGate::class.java,
            EntryScreen.Server::class.java,
        )
        val entry = EntryApi::class.java.declaredMethods.filter { it.parameterTypes.firstOrNull() in screens }.map { it.name }
        val locked = AppApi::class.java.declaredMethods.filter { it.parameterTypes.firstOrNull() == LockedScreen::class.java }.map { it.name }
        assertTrue(entry.size >= 14, "the bed: the entry screens' members are read: $entry")
        assertTrue(locked.size >= 3, "the bed: the lock screen's members are read: $locked")
        val wanted = (entry + locked + listOf("back", "startOver")).toSortedSet()
        val names = public.map { it.name }.toSet()
        assertEquals(sortedSetOf<String>(), wanted.filter { it !in names }.toSortedSet(), "every member has its method")
    }

    /** The calls of the model that Swift makes as they are, by the name Swift sees. */
    private val modelCalls = listOf(
        "start", "openedAsTheApp", "returnedToForeground", "networkReturned", "touched", "tick", "backgrounded",
        "wentAway", "lock", "uncoverKit", "openLink", "isAppLink", "onSnapshot", "dismissWentWrong", "clearSaid",
        "autofillProviderIs", "takeAutofillSettingsAsk", "autofillSettingsAnswered",
    )

    /** The steps of a sign-out's confirmation, by the name Swift sees. */
    private val signOutCalls = listOf("open", "refresh", "close", "back", "confirm", "sendFirst", "tryAgain", "asksTwice")

    private fun swiftNames(c: Class<*>): Set<String> = c.methods.filter { Modifier.isPublic(it.modifiers) && !it.isSynthetic }.map { swiftName(it) }.toSet()

    /**
     * The table of faults ([faultRows]) holds every plain call Swift makes: each of the layer's methods and getters, read
     * here, and each of the model's, the watcher's and the sign-out confirmation's calls that Swift makes as they are.
     * A call added to the layer and left out of the table turns this red.
     */
    @Test
    fun everyPlainCallIsInTheTableOfFaults() {
        val table = faultRows.map { it.name }
        assertEquals(table.size, table.toSet().size, "no call twice: $table")
        val layerCalls = public.map { "actions." + swiftName(it) }.toSet()
        val named = modelCalls.map { "model.$it" } + "screens.close" + signOutCalls.map { "signOut.$it" }
        assertEquals(sortedSetOf<String>(), (layerCalls + named).filter { it !in table }.toSortedSet(), "every call is in the table")
        assertEquals(sortedSetOf<String>(), table.filter { it !in layerCalls && it !in named }.toSortedSet(), "the table holds nothing else")
        assertEquals(emptyList(), modelCalls.filter { it !in swiftNames(IphoneTrustModel::class.java) }, "the model's calls are there")
        assertTrue("close" in swiftNames(IphoneScreens::class.java), "the watcher's end is there")
        assertEquals(emptyList(), signOutCalls.filter { it !in swiftNames(SignOutAsk::class.java) }, "the confirmation's steps are there")
    }
}
