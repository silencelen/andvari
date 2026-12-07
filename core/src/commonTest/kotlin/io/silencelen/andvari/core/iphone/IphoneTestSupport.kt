package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.InviteResult
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The product origin the iPhone's model is tested with: its `/l` path is the app link. */
internal const val JOIN_BASE = "https://andvaripass.com"

/** A scope on the calling thread that records what escapes it: on the phone, a crash. */
internal class Crashes {
    val seen = ArrayList<Throwable>()
    val scope = CoroutineScope(Dispatchers.Unconfined + CoroutineExceptionHandler { _, t -> seen += t })

    fun none() = assertTrue(seen.isEmpty(), "nothing escaped: $seen")
}

/** The engine's fake on [scene], as the iPhone runs it. */
internal fun fake(scene: FakeScene): FakeAppApi = FakeScenes.onPlatform(AppPlatform.IOS, scene)

/**
 * The iPhone's model over [api], told of the snapshot on show. It asks for quick unlock only at a press: the asks it
 * makes by itself are tested on their own.
 */
internal fun model(
    api: AppApi,
    crashes: Crashes = Crashes(),
    clock: () -> Long = { 0L },
    unreadable: () -> Boolean = { false },
    replaced: () -> Unit = {},
    keptAppearance: () -> String? = { null },
    keepAppearance: (String) -> Unit = {},
): IphoneTrustModel =
    IphoneTrustModel(api, crashes.scope, JOIN_BASE, clock, unreadable, replaced, keptAppearance, keepAppearance).also {
        it.asksQuickByItself = false
        it.onSnapshot(api.snapshot)
    }

/** Signed in on the iPhone's fake with the vault open, through the model. */
internal fun openVault(crashes: Crashes = Crashes()): Pair<FakeAppApi, IphoneTrustModel> {
    val api = fake(FakeScene.LOCKED)
    val m = model(api, crashes)
    m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
    m.onSnapshot(api.snapshot)
    assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
    return api to m
}

/** The model's own line said on the screen on show; null when nothing or another kind of line is said there. */
internal fun ownSaid(api: AppApi, m: IphoneTrustModel): ModelLine? = m.saidOn(api.snapshot)?.words?.own

/** The fake, counting the app links handed to the engine. */
internal class CountingLinks(val fake: FakeAppApi) : AppApi by fake {
    val opened = ArrayList<String>()

    override suspend fun openAppLink(url: String): InviteResult {
        opened += url
        return fake.openAppLink(url)
    }
}
