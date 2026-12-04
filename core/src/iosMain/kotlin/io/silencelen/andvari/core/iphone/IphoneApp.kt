package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.client.session.IosClocks
import io.silencelen.andvari.core.ios.AndvariBridgeApp
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel

/**
 * The iPhone app's screen model, built once per process over the app's seam ([AndvariBridgeApp.app]), and the watcher
 * Swift reads it through ([IphoneScreens]). The model runs on the main queue, as the engine does, under a supervisor:
 * a fault that escapes a coroutine of the model's is said above the screen ([IphoneTrustModel.fault]), never thrown
 * into Swift, where it would end the process. After [close] a new model is built at the next [screens].
 *
 * The files Swift opens or saves ([AndvariBridgeApp.files]) read this model's content ([contentNow]): none before a
 * model is built, and none after its lock, a failed lock or its end.
 *
 * COMPILED, NEVER RUN: this compiles for both iPhone targets on Linux; nothing of it has been linked or run.
 */
object IphoneApp {
    /** A join base no link matches: where the bundle names none, no link is this app's ([AppLinkRule]). */
    private const val NO_LINK_BASE = ""

    private var built: IphoneScreens? = null
    private var builtScope: CoroutineScope? = null

    /**
     * The watcher over the model, built at the first call that can build it and the same one afterwards until [close];
     * null while the seam cannot be built yet ([AndvariBridgeApp.app] says when to call again). [onChange] is the
     * callback of the watcher this call builds; a later call hands the one already built, with its callback. Must be
     * called on the main thread. [keptAppearance] and [keepAppearance] are the phone's read and write of the appearance
     * this device keeps ([IphoneAppearance.kept]), handed as they are to the model this call builds.
     */
    @Throws(Exception::class)
    fun screens(onChange: (IphoneScreenPart) -> Unit, keptAppearance: () -> String?, keepAppearance: (String) -> Unit): IphoneScreens? {
        built?.let { return it }
        val seam = AndvariBridgeApp.app() ?: return null
        var model: IphoneTrustModel? = null
        val scope = CoroutineScope(
            SupervisorJob() + Dispatchers.Main.immediate + CoroutineExceptionHandler { _, t -> if (Contained.isFault(t)) model?.fault(null) },
        )
        val m = IphoneTrustModel(seam.api, scope, seam.joinBase ?: NO_LINK_BASE, IosClocks::monotonicMs, { seam.savedSignInUnreadable }, { seam.signedInAgain() }, keptAppearance, keepAppearance)
        model = m
        val screens = IphoneScreens(m, scope, onChange)
        built = screens
        builtScope = scope
        return screens
    }

    /** The open vault's content as the model hands it now; null without a model, while locked, and after the end. */
    internal fun contentNow(): VaultContent? = built?.let { it.model.contentNow() }

    /** The end of the model and its watcher: nothing of it is called afterwards, and the next [screens] builds anew. */
    @Throws(Exception::class)
    fun close() {
        val screens = built ?: return
        val scope = builtScope
        built = null
        builtScope = null
        try {
            screens.close()
        } finally {
            scope?.cancel()
        }
    }
}
