package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountPrompt
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.ConnectResult
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.LinkCreateResult
import io.silencelen.andvari.core.app.LinkLifetimes
import io.silencelen.andvari.core.app.LinksApi
import io.silencelen.andvari.core.app.OpenedInvite
import io.silencelen.andvari.core.app.OwnLinkKind
import io.silencelen.andvari.core.app.fake.FakeAccount
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * On a phone signed in to an account made on another device, the phone does not know the name the account goes by in
 * its links, and the server serves none. Before anything is made or sent, the model asks for it, once, never invents
 * one, keeps a refused name's text for its field, and then goes on with what the person was doing. Android's model
 * cases, over the iPhone's fake.
 */
class IphoneLinkNameAskTest {
    private fun at(scene: FakeScene, wrap: (FakeAppApi) -> AppApi = { it }): Pair<FakeAppApi, IphoneTrustModel> {
        val fake = fake(scene)
        return fake to model(wrap(fake))
    }

    /** As on a second device: this phone keeps no name for the signed-in account. */
    private fun madeElsewhere(api: FakeAppApi): FakeAccount {
        val origin = assertNotNull(api.snapshot.instance).label.origin
        val me = assertNotNull(api.script.server(origin)).accounts.values.single { it.email.equals(FakeScenes.EMAIL, ignoreCase = true) }
        me.nameHere = null
        assertNull(api.links.ownName())
        return me
    }

    private fun ownLinks(api: FakeAppApi) = assertNotNull(assertNotNull(api.snapshot.account).links).links

    /** Attack: a link is made with an invented name, or a refused name is kept. */
    @Test
    fun makingAConnectLinkAsksForTheNameKeepsARefusedOneAndThenMakesTheLink() {
        val (api, m) = at(FakeScene.VAULTS)
        madeElsewhere(api)
        m.run({ links.openLinks() })
        var cleared = false
        m.linkAct(LinkAct.makeConnectLink(emptyList(), 60)) { cleared = it.done }
        val ask = assertNotNull(m.nameAsk.value, "the question for the name")
        assertEquals(LinkActKind.MAKE_CONNECT_LINK, ask.act.kind)
        assertNull(ask.refused)
        assertEquals("", ask.typed, "the field starts empty")
        assertTrue(ownLinks(api).isEmpty(), "nothing was made")
        assertNull(m.saidOn(api.snapshot), "no refusal under the top: the question says it")

        m.giveOwnName(" Ada ")
        assertEquals(CopyKey.LINK_NAME_NOT_A_NAME, assertNotNull(m.nameAsk.value).refused)
        assertEquals(" Ada ", assertNotNull(m.nameAsk.value).typed, "what was typed is kept for the field")
        assertNull(api.links.ownName())
        assertTrue(ownLinks(api).isEmpty())

        m.giveOwnName("Ada L")
        assertNull(m.nameAsk.value)
        assertEquals("Ada L", api.links.ownName())
        assertEquals(OwnLinkKind.CONNECT, ownLinks(api).single().kind)
        assertTrue(cleared, "what the screen does after the link was made ran once it was made")

        m.linkAct(LinkAct.makeConnectLink(emptyList(), 60))
        assertNull(m.nameAsk.value)
        assertEquals(2, ownLinks(api).size, "asked once: the next link goes straight on")
    }

    /** Attack: an invitation is sent with no name, or the name is asked and the invitation dropped. */
    @Test
    fun makingAnInvitationAsksForTheNameFirstThenMakesTheInvitation() {
        val (api, m) = at(FakeScene.RECOVERY)
        madeElsewhere(api)
        m.run({ links.openLinks() })
        assertTrue(assertNotNull(assertNotNull(api.snapshot.account).links).invitationsAllowed)
        m.linkAct(LinkAct.makeInvitation(LinkLifetimes.IN_PERSON_MINUTES))
        assertEquals(LinkActKind.MAKE_INVITATION, assertNotNull(m.nameAsk.value).act.kind)
        assertTrue(ownLinks(api).isEmpty())
        m.giveOwnName("Ada")
        assertNull(m.nameAsk.value)
        assertEquals(OwnLinkKind.INVITATION, ownLinks(api).single().kind)
    }

    /** A phone whose engine says it has a name, but whose call still answers NAME_NEEDED (nothing sent). */
    private class NameNotReallyKept(val fake: FakeAppApi) : AppApi by fake {
        override val links: LinksApi = object : LinksApi by fake.links {
            override fun ownName(): String? = fake.links.ownName() ?: "stale"
        }
    }

    /** Attack: NAME_NEEDED is said as a refusal, or Connect goes on with another link than the one asked about. */
    @Test
    fun connectOnAPastedLinkAsksForTheNameWhenTheCallAnswersNameNeededThenConnectsTheSameLink() {
        val (api, m) = at(FakeScene.OPENED_CONNECT) { NameNotReallyKept(it) }
        val me = madeElsewhere(api)
        val opened = assertNotNull(assertNotNull(api.snapshot.account).opened) as OpenedInvite.Connect
        val contacts = me.contacts.size
        m.linkAct(LinkAct.connect(opened))
        val ask = assertNotNull(m.nameAsk.value, "NAME_NEEDED opens the question")
        assertSame(opened, ask.act.opened, "for the same opened link")
        assertSame(opened, assertNotNull(api.snapshot.account).opened, "the question \"Connect with …?\" stays")
        assertNull(m.saidOn(api.snapshot), "NAME_NEEDED is not said as a refusal")
        assertEquals(contacts, me.contacts.size, "nothing was answered")

        m.giveOwnName("Ada")
        assertNull(m.nameAsk.value)
        assertTrue(assertNotNull(api.snapshot.account).opened is OpenedInvite.Connected, "Connect went on with the same link")
        assertEquals(contacts + 1, me.contacts.size)
    }

    /** Attack: Cancel keeps a name or sends; a question outlives the link it was for. */
    @Test
    fun connectOnAPastedLinkAsksBeforeCallingWhenThisPhoneKeepsNoName() {
        val (api, m) = at(FakeScene.OPENED_CONNECT)
        madeElsewhere(api)
        val opened = assertNotNull(assertNotNull(api.snapshot.account).opened) as OpenedInvite.Connect
        m.linkAct(LinkAct.connect(opened))
        assertNotNull(m.nameAsk.value)
        m.dropNameAsk()
        assertNull(m.nameAsk.value)
        assertNull(api.links.ownName())
        assertSame(opened, assertNotNull(api.snapshot.account).opened)
        m.linkAct(LinkAct.connect(opened))
        m.act { links.dismissOpened() }
        m.onSnapshot(api.snapshot)
        assertNull(m.nameAsk.value, "putting the opened link away closes a question that was for it")
    }

    /** Attack: the answer a sign-in owes is sent without a name, or never sent once the name is given. */
    @Test
    fun theConnectionASignInStillOwesIsSentOnceTheNameIsGiven() {
        val (api, m) = at(FakeScene.PROMPT_CONNECTION_NOT_MADE)
        val me = madeElsewhere(api)
        val owed = assertNotNull(assertNotNull(api.snapshot.account).prompts.filterIsInstance<AccountPrompt.ConnectionNotMade>().singleOrNull())
        assertTrue(owed.canRetry)
        m.linkAct(LinkAct.retryConnection(owed))
        assertEquals(LinkActKind.RETRY_CONNECTION, assertNotNull(m.nameAsk.value).act.kind)
        assertTrue(me.contacts.none { it.label == "Bo" }, "nothing was sent")

        m.giveOwnName("Ada")
        assertNull(m.nameAsk.value)
        assertTrue(assertNotNull(api.snapshot.account).prompts.none { it is AccountPrompt.ConnectionNotMade }, "the owed answer went")
        assertTrue(me.contacts.any { it.label == "Bo" })
        assertNull(m.said.value?.result?.takeIf { it != ConnectResult.DONE }, "nothing refused")
    }

    /** Attack: the question outlives a lock, and a name given after the lock is kept or sent. */
    @Test
    fun aLockWhileTheQuestionIsOpenClosesItAndKeepsNothing() {
        val (api, m) = at(FakeScene.VAULTS)
        madeElsewhere(api)
        m.linkAct(LinkAct.makeConnectLink(emptyList(), 60))
        assertNotNull(m.nameAsk.value)
        m.act { lock() }
        assertEquals(AppPhase.LOCKED, api.snapshot.phase)
        assertNull(m.nameAsk.value, "closed in the same call as the lock")
        m.giveOwnName("Ada")
        assertNull(m.nameAsk.value, "an answer after the lock does nothing")
        assertNull(api.links.ownName())
        assertEquals(CopyKey.LINK_NAME_NEEDED, LinkCreateResult.NAME_NEEDED.sentence)
    }
}
