package io.silencelen.andvari.core.ios

/**
 * The four steps the first start of an install is made of on the iPhone ([FirstStart]). The host answers each one with
 * the platform's own calls: the install marker in the new path's folder of the app's container, the system's word on
 * the protected data, the Keychain's delete of the session-grade store, and the file that marks the install.
 */
internal interface FirstStartSteps {
    /** The install marker is there: an earlier start of this install already settled it. */
    fun markerThere(): Boolean

    /** The protected data can be read now (false in a launch the system started before the first unlock). */
    fun protectedDataReadable(): Boolean

    /** The session-grade store's item an earlier install of the new path left in the Keychain goes. True when it is gone or was never there. */
    fun deleteEarlierInstall(): Boolean

    /** The install marker is written. True when it is there now. */
    fun writeMarker(): Boolean

    /** The mark that the Face ID keys an earlier install left are known to be gone is there (beside the install marker). */
    fun earlierKeysMarkThere(): Boolean

    /** The Face ID keys of the new path's tags go ([FaceIdEarlierInstall]). True only when none is left. */
    fun deleteEarlierKeys(): Boolean

    /** The mark that the earlier install's Face ID keys are gone is written. True when it is there now. */
    fun writeEarlierKeysMark(): Boolean
}

/**
 * The first start of an install on the iPhone (a fresh install, or a reinstall: the Keychain outlives an uninstall, the
 * app's container does not) deletes what an earlier install of the new path left in the Keychain, the session-grade
 * store, before anything reads it: otherwise a reinstall would find a session whose device state (its pins) is gone.
 *
 * The marker is in the new path's folder of the app's container; its existence can be seen before the first unlock.
 * Nothing is deleted unless it is absent AND the protected data can be read now (a launch the system started before the
 * first unlock cannot delete an item it cannot reach either). The marker is written only after the delete succeeded or
 * found nothing.
 *
 * There is no "the private store already holds state" escape: the new path's device state is in the same folder as its
 * marker, so a missing marker means a container with nothing of the new path in it. A marker that could not be written
 * makes the next start delete again: a sign-in lost, never a stale one kept.
 *
 * The Face ID keys an earlier install left outlive it too. They never decide whether the app is built (a Keychain that
 * cannot list them, as in an app not yet entitled to its group, would otherwise keep the person out for good): they are
 * deleted at the first start, and when that fails at every later start that can read the protected data, until it has
 * once succeeded, under a mark of their own beside the install marker. Until that mark is there the Face ID key wrap
 * makes no key and opens none ([FaceIdKeyWrap]), so a retry can never delete a key this install made, and no key from
 * before this install opens anything.
 */
internal object FirstStart {
    /** True when the start is settled and the app may be built; false when nothing may be built yet. */
    fun settled(steps: FirstStartSteps): Boolean {
        if (!steps.markerThere()) {
            if (!steps.protectedDataReadable()) return false
            if (!steps.deleteEarlierInstall()) return false
            // Settled whether or not the marker could be written: then the next start deletes again.
            steps.writeMarker()
        }
        earlierKeys(steps)
        return true
    }

    /** The earlier install's Face ID keys, until they are once known to be gone: a failure here never stops the start. */
    private fun earlierKeys(steps: FirstStartSteps) {
        if (steps.earlierKeysMarkThere()) return
        if (!steps.protectedDataReadable()) return
        if (runCatching { steps.deleteEarlierKeys() }.getOrDefault(false)) runCatching { steps.writeEarlierKeysMark() }
    }
}
