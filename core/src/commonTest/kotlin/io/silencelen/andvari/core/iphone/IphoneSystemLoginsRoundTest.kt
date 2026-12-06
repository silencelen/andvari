package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame

/**
 * The round of the system's list of logins: it grows when the same lists must be handed to the system again (the phone's
 * AutoFill provider turned on, or a write the system did not take), once per such event, and each growth reaches the
 * phone's code as a change of the provider's part does. Over the iPhone's engine fake.
 */
class IphoneSystemLoginsRoundTest {
    private class Bed {
        val crashes = Crashes()
        val api: FakeAppApi
        val m: IphoneTrustModel
        val parts = ArrayList<IphoneScreenPart>()
        val screens: IphoneScreens

        init {
            val (a, model) = openVault(crashes)
            api = a
            m = model
            runBlocking { fake.refresh() }
            m.onSnapshot(api.snapshot)
            screens = IphoneScreens(m, crashes.scope, { parts += it })
        }

        val fake: FakeVaultContent get() = assertNotNull(api.fakeContent, "the bed: a vault is open")

        fun held(): IphoneSystemLogins.Hold = assertIs<IphoneSystemLogins.Hold>(m.systemLogins(), "held")

        fun round(): Int = held().round

        /** The round after [step], with the lists checked to be the ones before it. */
        fun roundAfter(step: () -> Unit): Int {
            val before = held()
            step()
            val after = held()
            assertEquals(before.list, after.list, "the same logins")
            assertEquals(before.passkeys, after.passkeys, "the same passkeys")
            return after.round
        }
    }

    private fun noThrow(label: String, f: () -> Unit) = assertNull(runCatching(f).exceptionOrNull(), "$label: nothing thrown")

    /** Attack: the provider switched on and the lists kept as handed, so the system never gets them. */
    @Test
    fun switchedOffThenOnGrowsTheRoundByOneWithTheSameLists() {
        val b = Bed()
        b.m.autofillProviderIs(false)
        val start = b.round()
        assertEquals(start + 1, b.roundAfter { b.m.autofillProviderIs(true) })
        b.crashes.none()
    }

    /** Attack: every report that the provider is on handed the lists again. */
    @Test
    fun toldOnTwiceGrowsOnceAtTheFirst() {
        val b = Bed()
        b.m.autofillProviderIs(false)
        val start = b.round()
        assertEquals(start + 1, b.roundAfter { b.m.autofillProviderIs(true) }, "the first")
        assertEquals(start + 1, b.roundAfter { b.m.autofillProviderIs(true) }, "the second")
        b.crashes.none()
    }

    /** Attack: a provider first known as on, with no earlier off, counted as no change. */
    @Test
    fun neverToldThenOnGrowsOnce() {
        val b = Bed()
        assertNull(b.m.autofillProvider.value, "the bed: never told")
        val start = b.round()
        assertEquals(start + 1, b.roundAfter { b.m.autofillProviderIs(true) })
        assertEquals(start + 1, b.roundAfter { b.m.autofillProviderIs(true) }, "told again")
        b.crashes.none()
    }

    /** Attack: a write not taken never asked again, or asked again for ever while the store keeps failing. */
    @Test
    fun aWriteNotTakenGrowsOncePerStreakOfFailures() {
        val b = Bed()
        b.m.autofillProviderIs(true)
        val start = b.round()
        assertEquals(start + 1, b.roundAfter { b.m.systemLoginsWritten(taken = false) }, "the first failure")
        assertEquals(start + 1, b.roundAfter { b.m.systemLoginsWritten(taken = false) }, "a second failure right after")
        assertEquals(start + 1, b.roundAfter { b.m.systemLoginsWritten(taken = true) }, "taken")
        assertEquals(start + 2, b.roundAfter { b.m.systemLoginsWritten(taken = false) }, "a new streak")
        b.crashes.none()
    }

    /** Attack: a failure while the provider is off asked again, or that failure kept the switch-on from asking. */
    @Test
    fun aWriteNotTakenWhileOffGrowsNothingAndTheSwitchOnDoes() {
        val b = Bed()
        b.m.autofillProviderIs(false)
        val start = b.round()
        assertEquals(start, b.roundAfter { b.m.systemLoginsWritten(taken = false) }, "off")
        assertEquals(start + 1, b.roundAfter { b.m.autofillProviderIs(true) }, "on")
        b.crashes.none()
    }

    /** Attack: a write taken asked again, or a closed model changed or thrown into the phone's code. */
    @Test
    fun aWriteTakenGrowsNothingAndAClosedModelTakesNothing() {
        val b = Bed()
        val start = b.round()
        assertEquals(start, b.roundAfter { b.m.systemLoginsWritten(taken = true) })

        val closed = Bed()
        closed.m.autofillProviderIs(true)
        val seen = closed.m.autofillProviderAndRound.value
        closed.screens.close()
        closed.parts.clear()
        noThrow("closed, a failure") { closed.m.systemLoginsWritten(taken = false) }
        noThrow("closed, taken") { closed.m.systemLoginsWritten(taken = true) }
        noThrow("closed, off") { closed.m.autofillProviderIs(false) }
        noThrow("closed, on") { closed.m.autofillProviderIs(true) }
        assertEquals(seen, closed.m.autofillProviderAndRound.value, "nothing changed")
        assertEquals(true, closed.m.autofillProvider.value, "the provider as it was")
        assertEquals(emptyList(), closed.parts, "nothing reported")
        b.crashes.none()
        closed.crashes.none()
    }

    /** Attack: a grown round that the phone's code never hears of, or hears of twice. */
    @Test
    fun aGrowthIsReportedAsTheProvidersPartOnce() {
        val b = Bed()
        b.m.autofillProviderIs(false)
        b.parts.clear()
        b.m.autofillProviderIs(true)
        assertEquals(listOf(IphoneScreenPart.AUTOFILL_PROVIDER), b.parts, "switched on")

        b.parts.clear()
        b.m.systemLoginsWritten(taken = false)
        assertEquals(listOf(IphoneScreenPart.AUTOFILL_PROVIDER), b.parts, "a write not taken")

        b.parts.clear()
        b.m.systemLoginsWritten(taken = false)
        b.m.systemLoginsWritten(taken = true)
        b.m.autofillProviderIs(true)
        assertEquals(emptyList(), b.parts, "no growth, no report")
        assertSame(b.m.autofillProviderAndRound, b.screens.watched.single { it.first == IphoneScreenPart.AUTOFILL_PROVIDER }.second)
        b.crashes.none()
    }
}
