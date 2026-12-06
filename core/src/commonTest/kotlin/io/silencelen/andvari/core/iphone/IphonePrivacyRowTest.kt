package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.trust.LinkUrl
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The open vault's Settings: the press that opens the product's privacy page in the system's browser. */
class IphonePrivacyRowTest {
    /** The fake as it is; the engine's snapshot and the content's state are only read, to see whether a tap changed them. */
    private class PrivacyApi(val fake: FakeAppApi) : AppApi by fake

    private class PrivacyBed(scene: FakeScene = FakeScene.VAULTS) {
        val crashes = Crashes()
        val api = PrivacyApi(fake(scene))
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})

        /** What the engine did since the last [mark]: a new snapshot, a new state of the content. */
        val engineMoves = ArrayList<String>()
        private var snapshotSeen: AppSnapshot? = null
        private var stateSeen: ContentState? = null

        init {
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        fun ids(): List<String> = all().map { it.id }.filter { !it.startsWith("frame.") }
        fun press(id: String): IphoneRow.Press = assertIs<IphoneRow.Press>(all().single { it.id == id }, id)
        fun fakeContent(): FakeVaultContent = assertNotNull(api.fake.fakeContent, "the bed: the vault is open")

        fun open() {
            press(IphoneVaultRows.SETTINGS).tap.press(emptyMap())
            seen()
            assertTrue(m.settingsOnShow(), "the bed: the page")
        }

        fun mark() {
            engineMoves.clear()
            snapshotSeen = api.fake.snapshot
            stateSeen = api.fake.content?.state
        }

        fun note() {
            if (api.fake.snapshot !== snapshotSeen) engineMoves += "snapshot"
            if (api.fake.content?.state !== stateSeen) engineMoves += "content"
        }
    }

    private fun privacyRowOf(b: PrivacyBed): IphoneRow.Press {
        val ids = b.ids()
        assertEquals(1, ids.count { it == IphoneVaultRows.SETTINGS_PRIVACY }, "once: $ids")
        return b.press(IphoneVaultRows.SETTINGS_PRIVACY)
    }

    /** Attack: the row missing, twice, not a press that opens an address, not enabled, or labelled with another line. */
    @Test
    fun thePrivacyRowIsOneEnabledPressThatOpensAnAddress() {
        val b = PrivacyBed()
        b.open()
        val p = privacyRowOf(b)
        assertTrue(p.opensAddress, "opens an address")
        assertTrue(p.enabled, "enabled")
        assertEquals(IphonePressStyle.QUIET, p.style)
        assertEquals(IphonePlaceholder.PRIVACY_POLICY, assertIs<IphoneText.Ph>(p.label, "label").placeholder)
        b.crashes.none()
    }

    /** Attack: the tap handing out nothing, another address, or one the rule for an opened address would change. */
    @Test
    fun aTapOnThePrivacyRowHandsOutThePrivacyPage() {
        val b = PrivacyBed()
        b.open()
        val address = privacyRowOf(b).tap.address()
        assertEquals(LinkUrl.PRIVACY_PAGE, address, "the privacy page")
        assertTrue(LinkUrl.PRIVACY_PAGE.startsWith("https://"), "https")
        val open = assertIs<IphoneSiteOpen.Address>(IphoneSiteOpening.of(LinkUrl.PRIVACY_PAGE), "an address")
        assertEquals(LinkUrl.PRIVACY_PAGE, open.address, "passes unchanged")
        b.crashes.none()
    }

    /** Attack: the row left out with the settings that ask the server, on a copy stopped at a jump of its counter. */
    @Test
    fun thePrivacyRowStandsOnAStoppedCopyToo() {
        val b = PrivacyBed()
        b.fakeContent().stopAtJump()
        b.seen()
        assertTrue(assertNotNull(b.api.snapshot.account).restoredStop.isNotEmpty(), "the bed: stopped")
        b.open()
        val p = privacyRowOf(b)
        assertTrue(p.enabled, "enabled")
        assertEquals(LinkUrl.PRIVACY_PAGE, p.tap.address())
        b.crashes.none()
    }

    /** Attack: the tap asking the engine for anything, or leaving the page. */
    @Test
    fun aTapOnThePrivacyRowAsksNothingOfTheEngine() {
        val b = PrivacyBed()
        b.open()
        val p = privacyRowOf(b)
        b.mark()
        p.tap.press(emptyMap())
        assertEquals(LinkUrl.PRIVACY_PAGE, p.tap.address())
        b.seen()
        b.note()
        assertTrue(b.engineMoves.isEmpty(), "nothing asked of the engine: ${b.engineMoves}")
        assertTrue(b.m.settingsOnShow(), "the page stays")
        assertEquals(1, b.ids().count { it == IphoneVaultRows.SETTINGS_PRIVACY }, "the row stays")
        b.crashes.none()
    }

    /** Attack: the privacy page on another site than the product's, or at another path. */
    @Test
    fun thePrivacyPageIsOnTheProductsSite() {
        assertTrue(LinkUrl.PRIVACY_PAGE.startsWith(LinkUrl.JOIN_BASE), LinkUrl.PRIVACY_PAGE)
        assertTrue(LinkUrl.PRIVACY_PAGE.endsWith("/privacy/"), LinkUrl.PRIVACY_PAGE)
        assertEquals(LinkUrl.JOIN_BASE.length + "/privacy/".length, LinkUrl.PRIVACY_PAGE.length, "nothing between")
    }
}
