package io.silencelen.andvari.desktop.trust

import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The kit keeps every "something went wrong" line its models log: a test that did not take one fails at its end, and
 * a test that causes a fault on purpose takes exactly its line. Each case takes what it caused, so the kit's own check
 * after it passes.
 */
internal class KitFaultLinesTest : RestoreTestKit() {
    private class KitFault : RuntimeException()

    private class OtherKitFault : RuntimeException()

    private val kitFault = "something went wrong :: KitFault"
    private val otherKitFault = "something went wrong :: OtherKitFault"

    @Test
    fun aFaultInTheKitsModelIsKeptAndNamedByTheCheck() {
        val w = world("kept")
        w.m.fault.fault(KitFault(), null)
        assertNotNull(w.m.said.value, "the model says that something went wrong")
        val e = assertFailsWith<AssertionError> { checkNoUntakenFault() }
        val message = e.message.orEmpty()
        assertTrue("this test did not cause it" in message, "the check says in plain words why it fails: $message")
        assertTrue(kitFault in message, "the check names the line: $message")
        takeFault(kitFault)
    }

    @Test
    fun takingTheLineEmptiesTheList() {
        val w = world("taken")
        w.m.fault.fault(KitFault(), null)
        takeFault(kitFault)
        checkNoUntakenFault()
    }

    @Test
    fun takingALineThatWasNotLoggedFails() {
        val w = world("not-there")
        assertFailsWith<AssertionError> { takeFault(kitFault) }
        w.m.fault.fault(KitFault(), null)
        val e = assertFailsWith<AssertionError> { takeFault(otherKitFault) }
        val message = e.message.orEmpty()
        assertTrue(otherKitFault in message, "the failure names the line asked for: $message")
        assertTrue(kitFault in message, "the failure names the line that was logged: $message")
        takeFault(kitFault)
        checkNoUntakenFault()
    }

    @Test
    fun theSameFaultTwiceInARowIsLoggedOnce() {
        val w = world("twice")
        w.m.fault.fault(KitFault(), null)
        w.m.fault.fault(KitFault(), null)
        takeFault(kitFault)
        assertFailsWith<AssertionError> { takeFault(kitFault) }
        checkNoUntakenFault()
    }

    @Test
    fun theSameFaultAfterAnotherIsLoggedAgain() {
        val w = world("again")
        w.m.fault.fault(KitFault(), null)
        w.m.fault.fault(OtherKitFault(), null)
        w.m.fault.fault(KitFault(), null)
        takeFault(kitFault)
        takeFault(otherKitFault)
        takeFault(kitFault)
        assertFailsWith<AssertionError> { takeFault(kitFault) }
        checkNoUntakenFault()
    }

    @Test
    fun theScreensRoadsAndASecondModelAreKeptToo() {
        val w = world("roads")
        w.m.quietly { throw KitFault() }
        w.m.faultedInBackground(OtherKitFault())
        val second = world("second")
        second.m.readOr(0) { throw KitFault() }
        takeFault(kitFault)
        takeFault("$otherKitFault (background)")
        takeFault(kitFault)
        checkNoUntakenFault()
    }
}
