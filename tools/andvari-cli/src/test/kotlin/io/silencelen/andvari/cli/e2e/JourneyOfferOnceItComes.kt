package io.silencelen.andvari.cli.e2e

import io.silencelen.andvari.core.client.account.RecoverySettings
import kotlinx.coroutines.delay
import kotlin.test.assertNotNull

/**
 * The server's offer of operator recovery in a journey, once it comes. A read that got no answer reads the same as an
 * offer the server does not make, and under load that happened right after a sign-up although the server offers
 * recovery. A journey that turns operator recovery on as one of its first steps therefore waits for the offer with a
 * bounded number of asks, says on standard error each time it had to ask again, and fails as before when the offer
 * never comes.
 */
suspend fun RecoverySettings.journeyOfferOnceItComes() = run {
    var offer = operatorOffer()
    var asks = 1
    while (offer == null && asks < JOURNEY_OFFER_ASKS) {
        System.err.println("OFFER-ASKED-AGAIN journey try $asks")
        System.err.println(FailedSends.tail(10))
        delay(JOURNEY_OFFER_WAIT_MS)
        offer = operatorOffer()
        asks++
    }
    assertNotNull(offer, "a private card with a recovery key offers operator recovery; it never came in $JOURNEY_OFFER_ASKS asks\n${FailedSends.tail(10)}")
}

private const val JOURNEY_OFFER_ASKS = 20
private const val JOURNEY_OFFER_WAIT_MS = 250L
