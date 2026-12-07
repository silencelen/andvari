package io.silencelen.andvari.hostile

import io.silencelen.andvari.cli.e2e.Steps
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.engine.AppEngine
import io.silencelen.andvari.core.app.engine.EngineDesktopAppApi
import io.silencelen.andvari.core.app.engine.dialingTransport
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import io.ktor.client.plugins.api.createClientPlugin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runBlocking
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A world stops every client that was started for it when it closes. Every listener of the harness binds port 0, so a
 * port a closed world held can be handed to a listener of a later world in the same test run; an app engine that
 * outlived its world went on polling its old proxy port (the links screen's answers, every few seconds) and its
 * requests then landed on that later world's listener, where a check of "nothing was sent since a mark" counted them.
 *
 * A desktop engine is started as the links tests start theirs, signed in, its links screen open and its poll seen to
 * run; the world closes. From then on the engine's scope is no longer active, and the engine's own network client (every
 * request the engine makes, to any address, passes it) sends nothing for two poll periods and a second.
 */
class WorldClosesItsClientsTest {
    private val crypto = createCryptoProvider()

    private inline fun <reified T : EntryScreen> EngineDesktopAppApi.at(): T = assertIs<T>(snapshot.entry, "on ${snapshot.entry}")

    @Test fun anEngineStartedForAWorldStopsWhenTheWorldClosesAndSendsNothingAfter() {
        val sent = AtomicInteger()
        var app: EngineDesktopAppApi? = null
        var period = 0L
        try {
            world {
                operator()
                member("alice")
                // The engine's network, counting every request it starts, whatever address it is for.
                val http = server.httpFor(proxy.dial("ada")).config {
                    install(createClientPlugin("counts the engine's requests") { onRequest { _, _ -> sent.incrementAndGet() } })
                }
                val state = MemoryDeviceState()
                val engine = AppEngine(AppPlatform.LINUX, "Desk ada", dialingTransport(state, http, AppPlatform.LINUX), state, MemoryDeviceState(),
                    crypto, server::now, baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.IO)
                val a = kept(EngineDesktopAppApi(engine)).also { app = it; it.start() }
                a.entry.openOwnServer(a.at())
                assertEquals(ServerResult.DONE, a.entry.submitServerAddress(a.at(), origin))
                assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(a.at()))
                assertEquals(ServerResult.DONE, a.entry.signInHere(a.at()))
                assertEquals(SignInAnswer.DONE, a.entry.submitSignIn(a.at(), "alice@example.org", Steps.PASSWORD))
                assertEquals(AppPhase.UNLOCKED, a.snapshot.phase, "the vault opens")

                // The links screen opens, and its poll reads the answers on its own.
                assertEquals(PlainResult.DONE, a.links.openLinks())
                period = a.linksFlow.answersPollMs
                val mark = proxy.mark()
                val end = System.currentTimeMillis() + 3 * period
                while (proxy.requests(WireRoute.LINK_ANSWERS, "ada", mark).isEmpty()) {
                    assertTrue(System.currentTimeMillis() < end, "the links screen's poll reads the answers within ${3 * period} ms: ${proxy.tail()}")
                    delay(100)
                }
            }
            val engine = assertNotNull(app, "the engine was started")
            val atClose = sent.get()
            runBlocking { delay(2 * period + 1_000) }
            val after = sent.get() - atClose
            val running = engine.scope.isActive
            assertEquals("scope stopped, 0 requests", "scope ${if (running) "still active" else "stopped"}, $after requests",
                "the world's close stopped the engine, and it sent nothing in ${2 * period + 1_000} ms after")
        } finally {
            app?.let { runCatching { it.close() } }
        }
    }
}
