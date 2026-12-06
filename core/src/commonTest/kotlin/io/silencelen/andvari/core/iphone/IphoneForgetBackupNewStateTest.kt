package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.ForgetServerCheck
import io.silencelen.andvari.core.app.InstanceApi
import io.silencelen.andvari.core.app.InstanceSnapshot
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The engine's fake whose check for Forget this server is [standIn]; every forgetting asked of it is counted. */
private class NewStateRecorder(val inner: FaultyEngine, var standIn: ForgetServerCheck?) : AppApi by inner {
    var asks = 0

    override val instance: InstanceApi = object : InstanceApi by inner.instance {
        override suspend fun forgetServer(instance: InstanceSnapshot): PlainResult {
            asks++
            return PlainResult.DONE
        }

        override suspend fun forgetServerConfirmed(check: ForgetServerCheck): PlainResult {
            asks++
            return PlainResult.DONE
        }

        override fun forgetServerCheck(instance: InstanceSnapshot): ForgetServerCheck? = standIn
    }
}

/** The iPhone's model and screens over an open vault, on a clock the case sets, with a stand-in check. */
private class NewStateBed(scene: FakeScene, check: ForgetServerCheck) {
    val crashes = Crashes()
    val api = NewStateRecorder(FaultyEngine(fake(scene)), check)
    var t = 5_000L
    val m = model(api, crashes, clock = { t })
    val screens = IphoneScreens(m, crashes.scope, {})
    val actions: IphoneActions get() = screens.actions

    fun seen() = m.onSnapshot(api.snapshot)

    fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }

    fun ids(): List<String> = all().map { it.id }.filter { !it.startsWith("frame.") }

    inline fun <reified T : IphoneRow> row(id: String): T = assertIs<T>(all().single { it.id == id }, id)

    fun press(id: String) = row<IphoneRow.Press>(id).tap.press(emptyMap())

    fun tap(id: String) {
        press(id)
        seen()
    }
}

private const val CARD_FORGET = "vault.card.forget."
private const val SETTINGS_PAGE = "vault.settings"
private const val SETTINGS_FORGET = "vault.settings.server.forget."

/** What Forget this server draws where no copy is stopped but the kept vault is open and changes would be deleted. */
class IphoneForgetBackupNewStateTest {
    private fun noStop(unsent: Int?, keptOpen: Boolean) = ForgetServerCheck("https://kept.example", false, unsent, false, false, keptOpen)

    private fun question(prefix: String, backup: Boolean): List<String> =
        listOf(prefix + "title", prefix + "name", prefix + "origin", prefix + "line.1") +
            (if (backup) listOf(prefix + "backup") else emptyList()) +
            listOf(prefix + "line.2", prefix + "yes", prefix + "cancel")

    private fun NewStateBed.forgetIds(prefix: String): List<String> = ids().filter { it.startsWith(prefix) }

    /** Attack: the server card over the open vault, with no stop and 3 changes never sent, draws no backup press. */
    @Test
    fun theCardOverTheOpenVaultOffersABackupForChangesNeverSent() {
        val check = noStop(3, true)
        assertTrue(check.backupOffered, "the bed: a backup offered")
        val b = NewStateBed(FakeScene.CARD_STOPPED, check)
        b.press(CARD_FORGET + "forget")
        assertNotNull(b.actions.forgetServerAsked, "the bed: the question is open")
        assertEquals(question(CARD_FORGET, true), b.forgetIds(CARD_FORGET), "the backup press under the first line, then the count, the yes")
        val backup = b.row<IphoneRow.Press>(CARD_FORGET + "backup")
        assertTrue(backup.enabled, "the backup press is enabled")
        assertIs<IphoneRow.Line>(b.all().single { it.id == CARD_FORGET + "line.1" }, "the first line")
        assertIs<IphoneRow.Line>(b.all().single { it.id == CARD_FORGET + "line.2" }, "the count's line")
        backup.tap.press(emptyMap())
        assertNotNull(b.m.contentState.value?.exporting, "the export opens")
        assertNull(b.actions.forgetServerAsked, "no question over the export")
        assertEquals(0, b.api.asks, "the backup forgets nothing")
        b.crashes.none()
    }

    /** Attack: the same check with the kept vault not open still draws a backup press. */
    @Test
    fun theCardWithTheKeptVaultNotOpenDrawsNoBackupPress() {
        val check = noStop(3, false)
        assertFalse(check.backupOffered, "the bed: no backup offered")
        val b = NewStateBed(FakeScene.CARD_STOPPED, check)
        b.press(CARD_FORGET + "forget")
        assertNotNull(b.actions.forgetServerAsked, "the bed: the question is open")
        assertFalse(b.ids().contains(CARD_FORGET + "backup"), "no backup press")
    }

    /** Attack: Settings, no stop, the count cannot be told, draws no backup press or opens no export. */
    @Test
    fun settingsOffersABackupWhereTheCountCannotBeTold() {
        val check = noStop(null, true)
        assertTrue(check.backupOffered, "the bed: a backup offered")
        val b = NewStateBed(FakeScene.VAULTS, check)
        b.tap(SETTINGS_PAGE)
        assertTrue(b.m.settingsOnShow(), "the bed: the Settings page")
        b.tap(SETTINGS_FORGET + "forget")
        assertNotNull(b.actions.forgetServerAsked, "the bed: the question is open")
        assertEquals(question(SETTINGS_FORGET, true), b.forgetIds(SETTINGS_FORGET), "the backup press under the first line, then the count's line, the yes")
        val backup = b.row<IphoneRow.Press>(SETTINGS_FORGET + "backup")
        assertTrue(backup.enabled, "the backup press is enabled")
        assertIs<IphoneRow.Line>(b.all().single { it.id == SETTINGS_FORGET + "line.2" }, "the line for a count that cannot be told")
        backup.tap.press(emptyMap())
        b.seen()
        assertNotNull(b.m.contentState.value?.exporting, "the export opens")
        assertNull(b.actions.forgetServerAsked, "no question over the export")
        assertEquals(0, b.api.asks, "the backup forgets nothing")
        b.crashes.none()
    }

    /** Attack: the same Settings check with the kept vault not open still draws a backup press. */
    @Test
    fun settingsWithTheKeptVaultNotOpenDrawsNoBackupPress() {
        val check = noStop(null, false)
        assertFalse(check.backupOffered, "the bed: no backup offered")
        val b = NewStateBed(FakeScene.VAULTS, check)
        b.tap(SETTINGS_PAGE)
        b.tap(SETTINGS_FORGET + "forget")
        assertNotNull(b.actions.forgetServerAsked, "the bed: the question is open")
        assertFalse(b.ids().contains(SETTINGS_FORGET + "backup"), "no backup press")
    }
}
