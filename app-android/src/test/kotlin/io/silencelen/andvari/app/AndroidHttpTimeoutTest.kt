package io.silencelen.andvari.app

import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.pluginOrNull
import kotlin.test.Test
import kotlin.test.assertNotNull

/**
 * The app's own client ([androidHttpClient]) has the HttpTimeout plugin, so the shared wire client's flat bound on a
 * route that carries no bytes ends such a request after a minute (an accept whose write gets no answer is then not
 * known and opens a kept copy), where OkHttp's call timeout alone would hold it for over an hour.
 */
class AndroidHttpTimeoutTest {
    @Test
    fun theAppsClientHasTheTimeoutPlugin() {
        val client = androidHttpClient()
        try {
            assertNotNull(client.pluginOrNull(HttpTimeout), "the HttpTimeout plugin is installed")
        } finally {
            client.close()
        }
    }
}
