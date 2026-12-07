package io.silencelen.andvari.hostile.iphone

import io.silencelen.andvari.cli.e2e.Steps
import io.silencelen.andvari.core.app.AccountPrompt
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.CompareScreen
import io.silencelen.andvari.core.app.ComparisonResult
import io.silencelen.andvari.core.app.InviteResult
import io.silencelen.andvari.core.app.LinkCreateResult
import io.silencelen.andvari.core.app.OpenedInvite
import io.silencelen.andvari.core.app.OwnNameResult
import io.silencelen.andvari.core.app.PayloadSource
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.ShareChoice
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.VaultActionResult
import io.silencelen.andvari.core.app.VaultLogState
import io.silencelen.andvari.core.app.engine.AppEngine
import io.silencelen.andvari.core.app.engine.EngineDesktopAppApi
import io.silencelen.andvari.core.app.engine.dialingTransport
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.iphone.LinkAct
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.core.trust.MemberRole
import io.silencelen.andvari.hostile.World
import io.silencelen.andvari.hostile.world
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A shared vault between a computer and the iPhone, over the REAL engine on both sides and the real server in its test
 * mode: Alice on the desktop app's engine (driven as the desktop drives it), Bob on the iPhone through its model. A
 * connect link with the vault attached, pasted on the iPhone; Bob taken out of the vault and added again.
 */
class IphoneSharedVaultWalkTest {
    private val crypto = createCryptoProvider()

    private fun World.desktop(tag: String): EngineDesktopAppApi {
        val state = MemoryDeviceState()
        val engine = AppEngine(AppPlatform.LINUX, "Desk $tag", dialingTransport(state, server.httpFor(proxy.dial(tag)), AppPlatform.LINUX), state, MemoryDeviceState(),
            crypto, server::now, baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.IO)
        return kept(EngineDesktopAppApi(engine)).also { it.start() }
    }

    private suspend fun World.signedInDesktop(tag: String, email: String): EngineDesktopAppApi {
        val app = desktop(tag)
        app.entry.openOwnServer(app.at())
        assertEquals(ServerResult.DONE, app.entry.submitServerAddress(app.at(), origin))
        assertEquals(ServerResult.DONE, app.entry.confirmTrustGate(app.at()))
        assertEquals(ServerResult.DONE, app.entry.signInHere(app.at()))
        assertEquals(SignInAnswer.DONE, app.entry.submitSignIn(app.at(), email, Steps.PASSWORD))
        assertEquals(AppPhase.UNLOCKED, app.snapshot.phase, "the vault opens")
        return app
    }

    private fun EngineDesktopAppApi.account() = assertNotNull(snapshot.account, "the vault is open")

    /** What the iPhone shows of the account now. */
    private suspend fun IphoneWalk.account() = assertNotNull(snapshot().account, "the vault is open on the iPhone")

    /** Wait, a bounded while, for [what] to hold on the iPhone's main thread. */
    private suspend fun IphoneWalk.until(what: String, holds: () -> Boolean) {
        for (i in 0 until 400) {
            if (onMain { holds() }) return
            delay(50)
        }
        error("$what never came: ${world.proxy.tail()}")
    }

    /** Nothing went wrong on the iPhone and no vault id is drawn; nothing escaped. */
    private fun IphoneWalk.quiet(at: String) {
        assertNull(m.wentWrong.value, "$at: nothing went wrong (no vault id drawn)")
        crashes.none()
    }

    /** The incoming vault on the iPhone is accepted through the model; the vault and its item are listed. */
    private suspend fun IphoneWalk.acceptFamily(familyId: String, at: String) {
        assertEquals(ActionResult.Ok, sync())
        draw()
        val incoming = assertNotNull(account().prompts.filterIsInstance<AccountPrompt.IncomingVault>().singleOrNull { it.vaultId == familyId },
            "$at: the vault is offered: ${account().prompts}")
        assertEquals(VaultActionResult.DONE, intent { vaults.acceptIncoming(incoming) }, "$at: accepted: ${world.proxy.tail()}")
        assertEquals(ActionResult.Ok, sync())
        assertNotNull(account().vaults.singleOrNull { it.vaultId == familyId && it.name == "Family" }, "$at: the iPhone holds the vault")
        assertTrue("Router" in names(), "$at: and lists its item: ${names()}")
        quiet(at)
    }

    /**
     * Alice makes "Family" with an item and a connect link with it attached; Bob pastes the link on the iPhone and
     * answers through the model, which asks for his name first (the server keeps none for an account made elsewhere);
     * once the codes matched and both sides synced, the vault and its item are listed on the iPhone. Alice takes Bob out
     * through her app: after the iPhone's sync its item is not listed and the vault is no longer Bob's (the engine keeps
     * its row as removed by its owner, the copy in the holding area), nothing went wrong, no vault id is drawn. Alice adds Bob again; the iPhone accepts what the engine then offers, and the vault and its item are back.
     */
    @Test fun aVaultSharedThroughALinkPastedOnTheIphoneGoesWithTheRemovalAndComesBackWhenAddedAgain() = world {
        operator()
        member("alice")
        member("bob")
        val ada = signedInDesktop("ada", "alice@example.org")
        try {
            IphoneWalk(this, "iphone").use { p ->
                p.signIn("bob@example.org")

                assertEquals(VaultActionResult.DONE, ada.vaults.createVault("Family"), "the vault is made: ${proxy.tail()}")
                ada.content!!.refresh()
                val family = assertNotNull(ada.account().vaults.singleOrNull { it.name == "Family" }, "Alice's shared vault")
                assertEquals(ActionResult.Ok, ada.content!!.saveLogin(null, login("Router"), family.vaultId))
                assertEquals(ActionResult.Ok, ada.content!!.syncQuietly())

                assertEquals(PlainResult.DONE, ada.links.openLinks())
                assertEquals(OwnNameResult.DONE, ada.links.setOwnName("Ada"))
                assertEquals(LinkCreateResult.DONE, ada.links.createConnectLink(listOf(ShareChoice(family.vaultId, MemberRole.READER)), 60), "the link: ${proxy.tail()}")
                val url = assertNotNull(ada.links.linkToShare(assertNotNull(ada.account().links?.links?.singleOrNull(), "the links screen lists it")))

                // Pasted on the iPhone (the real engine's link names the test server's base, which is not the app link's
                // host, so it is pasted, never opened through the app-link door).
                assertEquals(InviteResult.DONE, p.intent { links.openInvite(url, PayloadSource.PASTED) }, "the pasted link opens: ${proxy.tail()}")
                val opened = assertIs<OpenedInvite.Connect>(p.account().opened, "\"Connect with …?\"")
                val mark = proxy.mark()
                p.onMain { p.m.linkAct(LinkAct.connect(opened)) }
                assertNotNull(p.m.nameAsk.value, "the model asks for Bob's name first")
                assertEquals(emptyList(), proxy.requests(tag = "iphone", since = mark).map { it.route }.filter { it == WireRoute.LINK_ANSWER }, "nothing was answered yet")
                p.onMain { p.m.giveOwnName("Bo") }
                p.until("the connection") { p.api.snapshot.account?.opened is OpenedInvite.Connected }
                p.draw()
                val bobSide = assertIs<OpenedInvite.Connected>(p.account().opened).contact
                assertNull(p.m.nameAsk.value, "the question for the name is closed")

                assertEquals(PlainResult.DONE, ada.links.openLinks())
                val answered = assertNotNull(ada.account().links?.answered?.singleOrNull(), "Alice processed the answer: ${proxy.tail()}")
                assertEquals("Bo", answered.contact.label)
                assertEquals(PlainResult.DONE, ada.contacts.openCompare(answered.contact))
                assertEquals(PlainResult.DONE, p.intent { contacts.openCompare(bobSide) })
                val adaScreen = assertIs<CompareScreen.Ready>(ada.account().comparing, "Alice's code")
                val bobScreen = assertIs<CompareScreen.Ready>(p.account().comparing, "Bob's code: ${proxy.tail()}")
                assertEquals(ComparisonResult.DONE, ada.contacts.submitComparison(adaScreen, bobScreen.code))
                assertEquals(ComparisonResult.DONE, p.intent { contacts.submitComparison(bobScreen, adaScreen.code) })
                p.quiet("connected")

                ada.content!!.syncQuietly()
                p.acceptFamily(family.vaultId, "shared")

                // Alice takes Bob out.
                ada.content!!.syncQuietly()
                val familyRow = assertNotNull(ada.account().vaults.singleOrNull { it.vaultId == family.vaultId })
                assertEquals(VaultActionResult.DONE, ada.vaults.openMembers(familyRow))
                val bobId = p.onMain { assertNotNull(p.engineApi.keeper.session).userId }
                val bobRow = assertNotNull(ada.account().members?.members?.singleOrNull { it.userId == bobId }, "Bob is a member: ${ada.account().members?.members?.map { it.userId }}")
                assertEquals(VaultActionResult.DONE, ada.vaults.removeMember(bobRow), "removed: ${proxy.tail()}")
                ada.vaults.closeMembers()
                assertEquals(ActionResult.Ok, p.sync())
                p.draw()
                // The engine keeps the vault's row as removed by its owner, its copy in the holding area for 30 days
                // (design §3.12): it is no vault of Bob's any more, and its item is not among the vault's items.
                val removed = p.account().vaults.singleOrNull { it.vaultId == family.vaultId }
                println("after the removal the iPhone shows the vault as ${removed?.let { "${it.log} role ${it.role} removedByOwner ${it.removedByOwner} heldUntil ${it.heldUntilMs}" }}; " +
                    "it lists ${p.names()}; held ${p.onMain { p.content().state.held.size }}")
                assertTrue(removed == null || (removed.role == null && removed.log == VaultLogState.REMOVED && removed.removedByOwner),
                    "the vault is no longer Bob's: ${removed?.log} ${removed?.role}")
                assertTrue("Router" !in p.names(), "its item is not listed: ${p.names()}")
                p.quiet("removed")

                // Alice adds Bob again.
                ada.content!!.syncQuietly()
                val contact = run {
                    assertEquals(PlainResult.DONE, ada.contacts.openContacts())
                    assertNotNull(ada.account().contacts?.contacts?.singleOrNull(), "Bob is Alice's contact")
                }
                val again = assertNotNull(ada.account().vaults.singleOrNull { it.vaultId == family.vaultId })
                assertEquals(VaultActionResult.DONE, ada.vaults.openMembers(again))
                assertEquals(VaultActionResult.DONE, ada.vaults.addMember(assertNotNull(ada.account().members), contact, MemberRole.READER), "added again: ${proxy.tail()}")
                ada.vaults.closeMembers()
                assertEquals(ActionResult.Ok, p.sync())
                p.draw()
                val offered = p.account().prompts.filterIsInstance<AccountPrompt.IncomingVault>().any { it.vaultId == family.vaultId }
                val held = p.onMain { p.content().state.held.map { it.toString() } }
                println("after Bob was added again the iPhone is offered an invitation: $offered; it holds: $held; prompts ${p.account().prompts.map { it::class.simpleName }}")
                p.acceptFamily(family.vaultId, "added again")
            }
        } finally {
            ada.close()
        }
    }
}
