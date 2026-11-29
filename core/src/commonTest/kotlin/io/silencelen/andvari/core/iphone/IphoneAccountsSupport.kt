package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlin.test.assertEquals

/** A second account on the fake's public server, which the walks below sign in to after the first one signed out. */
internal const val OTHER_EMAIL = "bo@example.com"

/**
 * From the first screen, through the model, sign in to [email] on the fake's public server (added there first) until
 * its vault is open; the model follows every snapshot on the way.
 */
internal fun signInThroughTheModel(api: FakeAppApi, m: IphoneTrustModel, email: String = OTHER_EMAIL) {
    api.script.publicInstance.addAccount(email, FakeScenes.PASSWORD)
    var steps = 0
    while (api.snapshot.phase != AppPhase.UNLOCKED && steps++ < 8) {
        when (val e = api.snapshot.entry) {
            is EntryScreen.FirstRun -> m.act { entry.openSignIn(e) }
            is EntryScreen.SignInChoice -> m.act { entry.openPasswordSignIn(e) }
            is EntryScreen.SignInServer -> m.run({ entry.choosePublicInstance(e) })
            is EntryScreen.SignIn -> m.run({ entry.submitSignIn(e, email, FakeScenes.PASSWORD) })
            else -> error("the sign-in went to ${e?.let { it::class.simpleName }}: ${m.said.value?.result}")
        }
        m.onSnapshot(api.snapshot)
    }
    assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "signed in to $email")
    assertEquals(email, api.snapshot.account?.email)
}

/** The item names and vault names a content state lists. */
internal fun namesIn(s: ContentState): List<String> = s.items.map { it.name } + s.vaults.map { it.name }
