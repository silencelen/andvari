package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.InviteResult
import io.silencelen.andvari.core.app.ServerKind
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The app link on the iPhone's model: only `https://<join host>/l` is taken, and only once a person can see it. */
class IphoneAppLinkTest {
    private fun friendsLink(api: FakeAppApi): String =
        api.script.connectInvite(api.script.addServer("https://vault.friends.example", "Friends", ServerKind.PRIVATE_SERVER), "Cy")

    /**
     * Attack: a link that only looks like the app link (a device link, plain http, another host or one that only ends
     * like it, a port, another path, user information before the host, another letter case, a percent-encoded path, a
     * backslash, a kit's text) is taken as the app link. Each is refused; the app link itself, with its fragment, is taken.
     */
    @Test
    fun theOnlyAppLinkIsSlashLOnTheJoinHost() {
        val m = model(fake(FakeScene.FIRST_RUN))
        assertTrue(m.isAppLink("https://andvaripass.com/l#v2.a.b.c"), "the app link is taken")
        assertTrue(m.isAppLink("https://andvaripass.com/l"))
        val refused = listOf(
            "https://andvaripass.com/d#v2.a.b",
            "http://andvaripass.com/l#v2.a.b.c",
            "https://andvaripass.com.evil.example/l#v2.a.b.c",
            "https://evil-andvaripass.com/l#v2.a.b.c",
            "https://evilandvaripass.com/l#v2.a.b.c",
            "https://andvaripass.com:444/l#v2.a.b.c",
            "https://andvaripass.com:443/l#v2.a.b.c",
            "https://andvaripass.com:/l#v2.a.b.c",
            "https://andvaripass.com/l/x#v2.a.b.c",
            "https://andvaripass.com/l/#v2.a.b.c",
            "https://andvaripass.com/link#v2.a.b.c",
            "https://andvaripass.com/#v2.a.b.c",
            "https://andvaripass.com#v2.a.b.c",
            "https://user@andvaripass.com/l#v2.a.b.c",
            "https://andvaripass.com@evil.example/l#v2.a.b.c",
            "https://user:pw@andvaripass.com/l#v2.a.b.c",
            "HTTPS://andvaripass.com/l#v2.a.b.c",
            "https://Andvaripass.com/l#v2.a.b.c",
            "https://ANDVARIPASS.COM/l#v2.a.b.c",
            "https://andvaripass.com/L#v2.a.b.c",
            "https://andvaripass.com/%6c#v2.a.b.c",
            "https://andvaripass.com/%6C",
            "https://andvaripass.com\\l#v2.a.b.c",
            "https://andvaripass.com/l\\#v2.a.b.c",
            "https://andvaripass.com/l#v2 a",
            " https://andvaripass.com/l#v2.a.b.c",
            "https://andvaripass.com/l#v2.a.b.c ",
            "https://andvaripass.com./l#v2.a.b.c",
            "https:/andvaripass.com/l#v2.a.b.c",
            "https:///l#v2.a.b.c",
            "andvari-kit:2:a:b:c:d",
            "",
        )
        for (url in refused) assertFalse(m.isAppLink(url), "refused: <$url>")
    }

    /**
     * Attack: a device link (`/d`) tapped on the phone starts a device link, or is kept for later. It is dropped
     * unopened and the screen stays; in the same bed, the app link is handed to the engine.
     */
    @Test
    fun aTappedDeviceLinkStartsNothingAndAnAppLinkDoes() {
        val fake = fake(FakeScene.FIRST_RUN)
        val api = CountingLinks(fake)
        val m = model(api)
        val account = fake.script.publicInstance.addAccount("bo@example.com", FakeScenes.PASSWORD)
        val before = api.snapshot.entry
        m.openLink(fake.script.deviceLinkFrom(account, "Laptop"))
        assertNull(m.heldLink, "dropped, not kept for later")
        assertTrue(api.opened.isEmpty(), "never handed to the engine")
        assertTrue(api.snapshot.entry === before, "the screen did not change")
        val link = friendsLink(fake)
        m.openLink(link)
        assertEquals(listOf(link), api.opened, "the app link is opened at once on the first screen")
        assertNull(m.heldLink)
    }

    /**
     * Attack: a link tapped at the lock screen is opened over it (the person cannot see what it opens), or lost, or
     * opened twice. It waits, and is opened once the vault is open, once only.
     */
    @Test
    fun aLinkTappedWhileLockedWaitsForTheUnlockAndIsOpenedOnce() {
        val fake = fake(FakeScene.LOCKED)
        val api = CountingLinks(fake)
        val m = model(api)
        val link = friendsLink(fake)
        m.openLink(link)
        assertEquals(link, m.heldLink, "the engine holds no link across a lock: the model keeps it")
        assertTrue(api.opened.isEmpty(), "not opened over the lock screen")
        m.onSnapshot(api.snapshot)
        assertTrue(api.opened.isEmpty())
        m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
        m.onSnapshot(api.snapshot)
        assertNull(m.heldLink, "opened once the vault is open")
        assertEquals(listOf(link), api.opened)
        assertNotNull(api.snapshot.account?.opened, "the invite is on show")
        m.onSnapshot(api.snapshot)
        m.onSnapshot(api.snapshot)
        assertEquals(1, api.opened.size, "once only")
    }

    /**
     * Attack: a link tapped while the app starts, over a kit, over the server's setup or over a device link's own
     * screens is opened there, where it cannot be seen or where the screen cannot be left. It waits over each, and is
     * opened on the first screen a person can see.
     */
    @Test
    fun aLinkWaitsOverEveryScreenThatCannotShowWhatItOpens() {
        // Starting: nothing is on show yet.
        val starting = FakeAppApi(AppPlatform.IOS, null)
        val api = CountingLinks(starting)
        val m = model(api)
        assertEquals(AppPhase.STARTING, api.snapshot.phase)
        val link = friendsLink(starting)
        m.openLink(link)
        assertEquals(link, m.heldLink)
        val waits = listOf(
            fake(FakeScene.KIT_REVEAL).snapshot,
            FakeScenes.desktopAt(FakeScene.SERVER_SETUP_NOT_UPLOADED).snapshot,
            fake(FakeScene.LINK_DEVICE_WAITING).snapshot,
            fake(FakeScene.LINK_DEVICE_CODE).snapshot,
            fake(FakeScene.LINK_DEVICE_PASSWORD).snapshot,
            fake(FakeScene.LOCKED).snapshot,
        )
        assertIs<EntryScreen.Kit>(waits[0].entry)
        assertIs<EntryScreen.ServerSetup>(waits[1].entry)
        assertIs<EntryScreen.LinkDeviceWaiting>(waits[2].entry)
        assertIs<EntryScreen.LinkDeviceCode>(waits[3].entry)
        assertIs<EntryScreen.LinkDevicePassword>(waits[4].entry)
        for (s in waits) {
            m.onSnapshot(s)
            assertTrue(api.opened.isEmpty(), "waits over ${s.entry?.let { it::class.simpleName } ?: s.phase}")
            assertEquals(link, m.heldLink)
        }
        // The first screen can show it: opened there, once.
        starting.start()
        assertIs<EntryScreen.FirstRun>(api.snapshot.entry)
        assertTrue(api.opened.isEmpty())
        m.onSnapshot(api.snapshot)
        assertEquals(listOf(link), api.opened)
        assertFalse(api.snapshot.entry is EntryScreen.FirstRun, "the link's screen is on show")
        assertNull(m.heldLink)
    }

    /**
     * Attack: an answer of STALE (the engine could not take the link after all) loses the link. It keeps it for the
     * next chance, which opens it; a link answered otherwise is not kept.
     */
    @Test
    fun aStaleAnswerKeepsTheLinkForTheNextChance() {
        val (fake, _) = openVault()
        val api = CountingLinks(fake)
        val m = model(api)
        val link = friendsLink(fake)
        fake.script.forceNext(InviteResult.STALE)
        m.openLink(link)
        assertEquals(listOf(link), api.opened, "handed to the engine")
        assertEquals(link, m.heldLink, "STALE keeps it")
        m.onSnapshot(api.snapshot)
        assertEquals(listOf(link, link), api.opened, "the next chance opens it")
        assertNull(m.heldLink, "answered: not kept")
        assertNotNull(api.snapshot.account?.opened)
    }

    /**
     * Attack: a link is written somewhere and comes back in a later model (a restart), to be opened without a tap. A
     * new model over the same engine holds none; the old one held it (so it could be kept) until it was opened.
     */
    @Test
    fun nothingOfALinkOutlivesTheModel() {
        val fake = fake(FakeScene.LOCKED)
        val api = CountingLinks(fake)
        val first = model(api)
        first.openLink(friendsLink(fake))
        assertNotNull(first.heldLink, "the first model keeps it")
        val second = model(api)
        assertNull(second.heldLink, "a new model starts with none")
        runBlocking { fake.unlock(assertNotNull(fake.snapshot.locked), FakeScenes.PASSWORD) }
        second.onSnapshot(api.snapshot)
        assertTrue(api.opened.isEmpty(), "the new model opens nothing")
        first.onSnapshot(api.snapshot)
        assertEquals(1, api.opened.size, "the model it was tapped in opens it")
    }

    /** The fake, whose first opening of an app link throws a fault of the shared code. */
    private class FirstOpeningThrows(val fake: FakeAppApi) : AppApi by fake {
        val opened = ArrayList<String>()

        override suspend fun openAppLink(url: String): InviteResult {
            opened += url
            if (opened.size == 1) throw IllegalStateException("a fault of the shared code")
            return fake.openAppLink(url)
        }
    }

    /**
     * Attack: a fault of the shared code in the opening of a link leaves the model believing a link is still being
     * opened, so every later tap is kept and never opened until the app is started again. The fault is said once, the
     * link is still kept, and the next chance and a new tap open it.
     */
    @Test
    fun aFaultInTheOpeningOfALinkLeavesLaterLinksOpenable() {
        val crashes = Crashes()
        val fake = fake(FakeScene.FIRST_RUN)
        val api = FirstOpeningThrows(fake)
        val m = model(api, crashes)
        val link = friendsLink(fake)
        m.openLink(link)
        crashes.none()
        assertEquals(1, api.opened.size, "tried once")
        assertEquals(ModelLine.WENT_WRONG, m.wentWrong.value?.line, "the fault is said")
        assertEquals(link, m.heldLink, "the link is still kept")
        m.onSnapshot(api.snapshot)
        assertEquals(2, api.opened.size, "the next chance opens it")
        assertNull(m.heldLink)
        m.openLink(link)
        crashes.none()
        assertEquals(3, api.opened.size, "and a new tap is opened")
    }

    /** The fake, whose first opening of an app link waits until [gate] is let go. */
    private class FirstOpeningWaits(val fake: FakeAppApi) : AppApi by fake {
        val opened = ArrayList<String>()
        val gate = CompletableDeferred<Unit>()

        override suspend fun openAppLink(url: String): InviteResult {
            opened += url
            if (opened.size == 1) gate.await()
            return fake.openAppLink(url)
        }
    }

    /**
     * Attack: a second link tapped while the first is being opened is dropped unopened when the first one's answer
     * arrives. Only the link that was answered goes: the second is kept, and opened at the next chance.
     */
    @Test
    fun aLinkTappedWhileAnotherIsOpeningIsKeptAndOpened() {
        val fake = fake(FakeScene.FIRST_RUN)
        val api = FirstOpeningWaits(fake)
        val m = model(api)
        val first = friendsLink(fake)
        val second = fake.script.connectInvite(fake.script.addServer("https://vault.others.example", "Others", ServerKind.PRIVATE_SERVER), "Di")
        m.openLink(first)
        m.openLink(second)
        assertEquals(listOf(first), api.opened, "one opening at a time")
        assertEquals(second, m.heldLink, "the second tap is kept")
        api.gate.complete(Unit)
        assertEquals(second, m.heldLink, "the first one's answer leaves the second kept")
        m.onSnapshot(api.snapshot)
        assertEquals(listOf(first, second), api.opened, "the second is opened at the next chance")
        assertNull(m.heldLink)
    }
}
