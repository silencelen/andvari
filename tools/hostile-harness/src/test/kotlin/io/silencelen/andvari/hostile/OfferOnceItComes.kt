package io.silencelen.andvari.hostile

import io.silencelen.andvari.cli.e2e.FailedSends
import io.silencelen.andvari.core.client.account.RecoverySettings
import kotlinx.coroutines.delay
import kotlin.test.assertNotNull

/**
 * The server's offer of operator recovery, once it comes. A read that got no answer reads the same as an offer the
 * server does not make, and under load that happened right after a sign-up although the server offers recovery. A step
 * that only needs the choice to be ON therefore waits for the offer with a bounded number of asks, and says on
 * standard error each time it had to ask again. A step whose subject is a missing offer keeps asking once.
 */
suspend fun RecoverySettings.offerOnceItComes() = run {
    var offer = operatorOffer()
    var asks = 1
    while (offer == null && asks < OFFER_ASKS) {
        System.err.println("OFFER-ASKED-AGAIN harness try $asks")
        System.err.println(FailedSends.tail(10))
        delay(OFFER_WAIT_MS)
        offer = operatorOffer()
        asks++
    }
    assertNotNull(offer, "the offer never came in $OFFER_ASKS asks\n${FailedSends.tail(10)}")
}

private const val OFFER_ASKS = 20
private const val OFFER_WAIT_MS = 250L
