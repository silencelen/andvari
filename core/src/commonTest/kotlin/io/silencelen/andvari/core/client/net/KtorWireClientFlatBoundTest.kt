package io.silencelen.andvari.core.client.net

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.HttpTimeoutCapability
import io.ktor.http.HttpStatusCode
import io.silencelen.andvari.core.client.session.BoundedOps
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The wire client bounds each request of a route that carries no bytes either way at [BoundedOps.FLAT_MS] (the
 * per-request timeout the HttpTimeout plugin reads), so that an accept whose write gets no answer ends as no answer and
 * opens a kept copy as one not known does. A route that carries an attachment's bytes keeps the client's own bound,
 * which an attachment's size sets.
 */
class KtorWireClientFlatBoundTest {
    /** The per-request timeout the request of [route] carries, as the engine sees it; null where it carries none. */
    private fun boundOf(route: WireRoute, pathParams: Map<String, String> = emptyMap()): Long? = runBlocking {
        var asked = false
        var bound: Long? = null
        val client = KtorWireClient("https://h.example", HttpClient(MockEngine { req ->
            asked = true
            bound = req.getCapabilityOrNull(HttpTimeoutCapability)?.requestTimeoutMillis
            respond("{}", HttpStatusCode.OK)
        }), "android")
        if (route == WireRoute.ATTACHMENT_UPLOAD) client.callBytes(route, pathParams, null, ByteArray(3), true) { it }
        else client.call(route, pathParams, null, if (route.method == "GET") null else "{}", true) { it }
        assertEquals(true, asked, "$route: the request reached the engine")
        bound
    }

    @Test
    fun theAccountStatesWriteAndReadCarryTheFlatBound() {
        assertEquals(60_000L, BoundedOps.FLAT_MS, "the flat bound")
        assertEquals(60_000L, boundOf(WireRoute.ACCOUNT_STATE_PUT), "the account state's PUT")
        assertEquals(60_000L, boundOf(WireRoute.ACCOUNT_STATE_GET), "the account state's GET")
    }

    @Test
    fun anAttachmentUploadCarriesNoFlatBound() {
        assertEquals(null, boundOf(WireRoute.ATTACHMENT_UPLOAD, mapOf("attachmentId" to "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa")), "an attachment's upload")
    }
}
