package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.DesktopAppApi
import io.silencelen.andvari.core.app.IntentResult
import io.silencelen.andvari.core.app.Trouble
import io.silencelen.andvari.core.app.engine.RestoredStopRig.account
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/**
 * The walk of every intent over a copy stopped at a jump of its server's change counter, run against the engine and
 * against the stand-in engine the screens' tests run on, so that a screen's test sees over a stopped copy what the engine
 * answers: the stopped server's own refusal for every intent the rule of what a stopped copy sends refuses, and no such
 * refusal for any other (the Cancel of a request for the operator's help, which a stopped copy still sends, is not
 * refused). The walk is the engine's own table ([EngineStoppedCopyAsksNothingTest.table]), counted against
 * the interfaces by reflection both ways, so that a new intent fails here until it is walked. JVM only (reflection).
 */
abstract class StoppedCopyWalkContract {
    /**
     * An app at an open stopped copy with every page that asks on show; [account] as origin and user id; [atRest] the copy
     * at rest as the scene reads it (null where it reads none).
     */
    protected class Scene(
        val app: DesktopAppApi, val now: Long, val origin: String, val password: String,
        val atRest: () -> Any? = { null }, val account: () -> Pair<String, String>,
    )

    protected abstract suspend fun stoppedScene(): Scene

    /** The engine's walk: its table, its count and its list of the intents the rule refuses. */
    private val walk = EngineStoppedCopyAsksNothingTest()

    @Test fun everyIntentOverAStoppedCopyAnswersTheStoppedServersRefusalExactlyWhereTheRuleRefusesIt() = runBlocking<Unit> {
        val s = stoppedScene()
        val table = walk.table(s.app, s.now, s.origin, s.account, s.password, s.atRest)
        val counted = walk.methods()
        assertEquals(emptyList(), (counted.keys - table.keys).sorted(), "an intent of the interface that the walk does not drive")
        assertEquals(emptyList(), (table.keys - counted.keys).sorted(), "a walked name that the interface no longer has")
        val answers = table.map { (key, f) -> key to runCatching { f() } }
        println("WALK-ANSWERS ${javaClass.simpleName} ${answers.size}")
        val refused = answers.filter { (_, r) -> (r.getOrNull() as? IntentResult)?.trouble == Trouble.SERVER_STOPPED }.map { it.first }
        assertEquals(walk.sendersOverTheStop.sorted(), refused.sorted(), "the intents that answer the stopped server's own refusal")
        val tried = answers.single { it.first == "AppApi.tryOpeningAgain/1" }.second
        assertEquals(walk.tryAgainOverAnOpenCopy, tried.getOrNull(), "the first answer over an open stopped copy: STALE, the vault and the check as they were (${tried.exceptionOrNull()})")
    }
}

/** [StoppedCopyWalkContract] on the engine, over [RestoredStopRig] and the walk's own scene. */
class StoppedCopyWalkOnEngineTest : StoppedCopyWalkContract() {
    override suspend fun stoppedScene(): Scene {
        val e = EngineStoppedCopyAsksNothingTest().scene(stopped = true)
        val walk = EngineStoppedCopyAsksNothingTest()
        return Scene(e.app as DesktopAppApi, e.instance.now, e.server.origin, RestoredStopRig.STRONG, atRest = { walk.atRest(e) }) { e.account() }
    }
}

/** [StoppedCopyWalkContract] on the stand-in engine, at the same pages on show, then the stop at a jump. */
class StoppedCopyWalkOnFakeTest : StoppedCopyWalkContract() {
    override suspend fun stoppedScene(): Scene {
        val f = FakeScenes.desktopAt(FakeScene.VAULTS)
        f.vaults.createVault("Family")
        f.recovery.openRecovery()
        f.devices.openDevices()
        f.settings.openTwoStep()
        f.settings.openDeletion()
        f.contacts.openContacts()
        f.links.openLinks()
        f.links.createInvitation(30)
        f.snapshot.account?.vaults?.firstOrNull()?.let {
            f.vaults.openMembers(it)
            f.vaults.openMoveEverything(it)
        }
        f.script.jumpStopsTheCopy()
        val session = assertNotNull(f.session)
        return Scene(f, 1_764_000_000_000L, session.server.origin, FakeScenes.PASSWORD) { session.server.origin to session.account.userId }
    }
}
